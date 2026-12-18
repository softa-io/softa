package io.softa.starter.user.service.impl;

import java.time.LocalDateTime;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.softa.framework.base.config.SystemConfig;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.context.ContextUtils;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.message.MessageScope;
import io.softa.framework.base.security.HashUtils;
import io.softa.framework.base.utils.Assert;
import io.softa.framework.base.utils.RandomUtils;
import io.softa.framework.orm.annotation.CrossTenant;
import io.softa.framework.orm.annotation.SkipPermissionCheck;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.service.TenantInfoService;
import io.softa.framework.orm.service.impl.EntityServiceImpl;
import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.starter.message.mail.dto.SendMailDTO;
import io.softa.starter.message.service.MessageService;
import io.softa.starter.message.sms.dto.SendSmsDTO;
import io.softa.starter.user.constant.AccountErrorCodes;
import io.softa.starter.user.dto.AccountLinkResult;
import io.softa.starter.user.dto.InvitationInfo;
import io.softa.starter.user.dto.JoinContacts;
import io.softa.starter.user.dto.JoinEntry;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserInvitation;
import io.softa.starter.user.entity.UserSecurityLog;
import io.softa.starter.user.enums.*;
import io.softa.starter.user.service.*;
import io.softa.starter.user.service.MyCredentialService.Contact;
import io.softa.starter.message.push.service.AppPushDeviceService;
import io.softa.starter.user.util.LoginIdentifiers;
import io.softa.starter.user.template.AccountLinkVariables;
import io.softa.starter.user.service.UserCredentialService;

/**
 * {@link UserInvitationService} — token issuance + acceptance. Runs under {@link SkipPermissionCheck}
 * (called from tenant/system contexts and from the public set-password endpoint). The raw token is
 * only ever emailed; the DB stores its SHA-256 hash. See {@link UserInvitation} for the model notes.
 */
@Slf4j
@Service
public class UserInvitationServiceImpl extends EntityServiceImpl<UserInvitation, Long>
        implements UserInvitationService {

    /** Invitation / reset links are valid for 7 days. */
    /** How long an invitation link lives. Package-visible: the join flow remembers per-link facts as long. */
    static final int EXPIRY_DAYS = 7;
    /** Token entropy: 32 random bytes → URL-safe Base64 (~43 chars). */
    private static final int TOKEN_BYTES = 32;
    /** Cap on the unbind reason. Long enough for a sentence, short enough to stay readable. */
    private static final int MAX_REASON_LENGTH = 500;
    /** The invitation's template code, in both channels — same message, different transport: a tenant
     *  template ({@code MailTemplate}, each tenant's own copy, the platform tenant's included) and the
     *  platform's {@code SmsTemplate}, a row per country. Both are seeded by the host app. */
    private static final String TEMPLATE_INVITE = "user.invitation";
    /** Mail only, and a platform template ({@code PlatformMailTemplate}). A password reset starts from the
     *  login screen by typing an email, so the address is known and an SMS counterpart would add cost
     *  without reach. */
    private static final String TEMPLATE_RESET = "user.password-reset";

    private final UserAccountService accountService;
    private final MessageService messageService;
    /** Optional: the join screens show the inviting company's name; absent tenant-starter → null. */
    private final TenantInfoService tenantInfoService;
    /** The "code was passed" proof that confirmJoin demands and spends. */
    private final JoinProofGuard proofGuard;
    /** Send limits for one-time codes. A reset link spends the same budget — see forgotPassword. */
    private final VerificationCodeGuard codeGuard;
    /** Site origin every invitation / reset link is built on ({@code system.site-url}). */
    private final SystemConfig systemConfig;

    /** Splits the invitation mobile into dial code, country and masked number for the join page. */
    @Autowired
    private JoinMobileFormat mobileFormat;

    @Autowired
    private UserSecurityLogService securityLog;

    @Autowired
    private UserSessionService sessionService;

    @Autowired
    private UserCredentialService credentialService;

    @Autowired
    private AdministratorAccounts administrators;

    @Autowired
    private PasswordChangeNotices passwordNotices;

    /** message-starter's push-device registrations; optional so a unit test may leave them out. */
    @Autowired(required = false)
    private AppPushDeviceService pushDeviceService;

    public UserInvitationServiceImpl(UserAccountService accountService,
                                     MessageService messageService,
                                     @Autowired(required = false) TenantInfoService tenantInfoService,
                                     JoinProofGuard proofGuard,
                                     VerificationCodeGuard codeGuard,
                                     SystemConfig systemConfig) {
        this.accountService = accountService;
        this.messageService = messageService;
        this.tenantInfoService = tenantInfoService;
        this.proofGuard = proofGuard;
        this.codeGuard = codeGuard;
        this.systemConfig = systemConfig;
    }

    /**
     * Statuses of an account the person has accepted: joining is what moves an account onto one
     * of them, and nothing moves it back onto the invitation axis.
     */
    static final Set<AccountStatus> JOINED = Set.of(AccountStatus.ACTIVE, AccountStatus.LOCKED, AccountStatus.FROZEN);

    /**
     * Advance the account's status for an outgoing invitation, returning whether it changed
     * (so the caller only writes when there is something to write).
     *
     * <p>Create→invite is decoupled: creating a user contacts nobody — this explicit Invite
     * does, and it is what advances {@code PENDING → INVITED}. {@code confirmJoin} then flips
     * {@code INVITED → ACTIVE}, giving the three-state axis the account list renders.
     *
     * <p>Only a PENDING account moves. One already on {@code INVITED} must stay invitable
     * (re-sending the link is the normal remedy for a lost or expired mail) yet needs no write;
     * one the person has joined ({@code ACTIVE} / {@code LOCKED} / {@code FROZEN}) is left
     * untouched — re-inviting must never demote a working account.
     *
     * <p>Read off the account's own status: what its holder did in another tenant's account says
     * nothing about this one.
     */
    static boolean applyInviteTransition(UserAccount account) {
        if (account.getStatus() != AccountStatus.PENDING) {
            return false;
        }
        account.setStatus(AccountStatus.INVITED);
        return true;
    }

    @SkipPermissionCheck
    @Override
    @Transactional
    public void invite(Long userId, Long invitedBy) {
        this.invite(userId, invitedBy, true);
    }

    @SkipPermissionCheck
    @Override
    @Transactional
    public void inviteWithoutDeliveryCheck(Long userId, Long invitedBy) {
        this.invite(userId, invitedBy, false);
    }

    private void invite(Long userId, Long invitedBy, boolean requireDelivery) {
        Assert.notNull(userId, "userId is required");
        UserAccount account = accountService.getById(userId)
                .orElseThrow(() -> new BusinessException("User not found."));
        // At least ONE channel must be maintained — the invitation goes to every channel the
        // account has (work mobile SMS + work email), so requiring the email specifically would
        // block an account reachable only by phone. Refusing here (rather than issuing a token
        // nobody receives) is what keeps the account's status honest: it stays PENDING, so the
        // list still reads "not contacted" instead of claiming an invitation went out.
        if (StringUtils.isBlank(account.getEmail()) && StringUtils.isBlank(account.getMobile())) {
            throw new BusinessException(
                    "There's no email or mobile to send the invitation to. Copy the invitation link instead.");
        }
        // An administrator's invitation is an administrator's to send. The scheduled send has no user
        // behind it and passes.
        administrators.requireAdministratorFor(account, "invite");
        // Create→invite is decoupled: creating a user contacts nobody — this explicit Invite does,
        // and it is what advances PENDING → INVITED.
        if (applyInviteTransition(account)) {
            accountService.updateOne(account);
        }
        issue(account, InvitationPurpose.INVITE, invitedBy, null, null, requireDelivery);
    }

    /** Statuses a mis-binding can be corrected from with Unbind & Re-invite. */
    private static final Set<AccountStatus> UNBINDABLE = Set.of(
            AccountStatus.INVITED, AccountStatus.ACTIVE, AccountStatus.LOCKED, AccountStatus.FROZEN);

    @SkipPermissionCheck
    @CrossTenant
    @Override
    @Transactional
    public boolean unbindAndReinvite(Long userId, String reason, Long operatedBy) {
        Assert.notNull(userId, "userId is required");
        Assert.notBlank(reason, "A reason is required to unbind this account.");
        Assert.isTrue(reason.trim().length() <= MAX_REASON_LENGTH,
                "The reason cannot exceed " + MAX_REASON_LENGTH + " characters.");
        // From the employee record, not the caller: the corrected contact is HR's edit
        // to the record, and this operation carries it onto the account. A typo is fixed where
        // it lives rather than retyped here, so the two cannot end up disagreeing.
        // The enterprise email is the record's Work Email; the invitation goes to the record's
        // personal mobile, which is the account's mobile from then on.
        String email = LoginIdentifiers.workContact(accountService.archiveWorkContacts(userId).email());
        String mobile = LoginIdentifiers.collapseMobile(StringUtils.trimToNull(
                accountService.archivePersonalMobile(userId)));
        if (mobile == null) {
            throw new BusinessException(
                    "Enter the employee's personal mobile on their record before re-inviting.");
        }

        UserAccount account = accountService.getById(userId)
                .orElseThrow(() -> new BusinessException("User not found."));
        administrators.requireAdministratorFor(account, "unbind and re-invite");
        // PENDING is excluded on purpose: nobody has accepted, so there is nothing to unbind —
        // correct the contact and Send. DEACTIVATED is excluded because the account is closed;
        // bringing it back is a re-hire, not a re-invitation.
        if (!UNBINDABLE.contains(account.getStatus())) {
            throw new BusinessException("This account cannot be unbound in its current state.");
        }
        // The record has to have changed: re-inviting to the very contacts the last invitation went
        // to reaches the same wrong person again. Asked before anyone is signed out or detached.
        this.refuseUnchangedInvitation(userId, email, mobile);
        // Refused here rather than at the unique index: "this email is already registered" from a
        // constraint violation names no account and arrives after the unbind has been written.
        accountService.findContactHolderInTenant(email, userId)
                .ifPresent(other -> {
                    throw new BusinessException(UserAccountServiceImpl.EMAIL_USED);
                });

        // ① The wrong person is signed out of this account on every device, FIRST: a failure after
        // this point leaves an account nobody is in, which is recoverable. Their accounts in other
        // tenants are other accounts and are not touched.
        sessionService.revokeAccount(userId, SessionRevokeReason.UNBOUND);

        // ② Detach, ③ record the corrected contacts, and reset to "not contacted yet".
        // The password was the previous holder's: the next one starts without it.
        credentialService.clearPassword(account.getId());
        if (pushDeviceService != null) {
            Long accountId = account.getId();
            AfterCommit.run("unregister push devices", () -> pushDeviceService.unregisterAccount(accountId));
        }
        account.setActivationTime(null);
        account.setEmail(email);
        account.setMobile(mobile);
        account.setStatus(AccountStatus.INVITED);
        // updateOne(entity, false): going back to "not joined" means WRITING nulls (activationTime,
        // an email the record no longer has), which the default overload drops.
        accountService.updateOne(account, false);

        // ④ Fresh token, every outstanding one revoked inside issue(). Not refused when nothing could
        // carry it — the wrong person is out either way, and the link can still be copied and passed
        // on — but the caller is told, so nobody waits for a message that was never sent.
        boolean sent = issue(account, InvitationPurpose.REINVITE, operatedBy, reason.trim());
        UserSecurityLog row = securityLog.entry(SecurityAction.UNBIND_AND_REINVITE,
                SecurityLogSource.USER_ACCOUNTS, account);
        row.setReason(reason.trim());
        securityLog.record(row);
        log.warn("Account {} handed back and re-invited by {}{}. Reason: {}", userId, operatedBy,
                sent ? "" : " (the invitation could not be sent)", reason.trim());
        return sent;
    }

    /**
     * Refuse when the record's personal mobile and work email both equal what this account's last
     * invitation went to. Mobiles are compared in their normalised form, a blank email equals a blank
     * one. An account never invited has nothing to compare and is let through. A set-password link —
     * a forgot-password one, or an administrator's — is not an invitation and does not count.
     */
    private void refuseUnchangedInvitation(Long accountId, String email, String mobile) {
        Optional<UserInvitation> last = this.searchList(new Filters().eq(UserInvitation::getUserId, accountId)).stream()
                .filter(invitation -> invitation.getPurpose() == null || !invitation.getPurpose().setsPasswordOnly())
                .max(java.util.Comparator.comparing(UserInvitation::getCreatedTime,
                                java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder()))
                        .thenComparing(UserInvitation::getId, java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder())));
        if (last.isEmpty()) {
            return;
        }
        boolean sameMobile = Objects.equals(LoginIdentifiers.normalize(StringUtils.trimToNull(mobile)),
                LoginIdentifiers.normalize(StringUtils.trimToNull(last.get().getMobile())));
        boolean sameEmail = StringUtils.equalsIgnoreCase(StringUtils.trimToNull(email),
                StringUtils.trimToNull(last.get().getEmail()));
        if (sameMobile && sameEmail) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.INVITATION_UNCHANGED,
                    "The mobile number and email are the same as in the last invitation. "
                            + "Update the employee profile first.");
        }
    }

    @SkipPermissionCheck
    @Override
    @Transactional
    public void revokeInvitation(Long userId) {
        Assert.notNull(userId, "userId is required");
        UserAccount account = accountService.getById(userId)
                .orElseThrow(() -> new BusinessException("User not found."));
        boolean statusChanged = applyRevokeTransition(account);
        // Kill the live link regardless of the status write: revoking an account already sitting
        // on PENDING (a stray token from an earlier cycle) still has to invalidate that token —
        // gating the revoke on the status change would leave it working.
        revokePending(userId);
        if (statusChanged) {
            accountService.updateOne(account);
        }
        log.info("Invitation revoked for user {} — link invalidated, account back to PENDING.", userId);
    }

    /**
     * {@inheritDoc}
     *
     * <p>The send is counted against the address before anyone is looked up, so the limit holds
     * for an address nobody has as well as for one somebody does.
     */
    @SkipPermissionCheck
    @Override
    @Transactional
    public void forgotPassword(String tenantCode, String email) {
        if (StringUtils.isBlank(email)) {
            return;
        }
        codeGuard.beforeSend(LoginIdentifiers.normalize(email));
        Optional<UserAccount> target = this.resolveResetTarget(tenantCode, email);
        if (target.isEmpty()) {
            log.info("forgotPassword for a tenant code and email with nothing to reset — ignored (no enumeration).");
            return;
        }
        issue(target.get(), InvitationPurpose.PASSWORD_RESET, null, null, LoginIdentifiers.normalize(email));
    }

    /**
     * The account a reset link may be mailed for: the one registered with this email in the tenant
     * the code names, joined and active, and of a kind that uses a password at all.
     *
     * <p>An account that never set a password is a target like any other: the link is then how its
     * first password is set.
     */
    private Optional<UserAccount> resolveResetTarget(String tenantCode, String email) {
        if (email == null || !email.contains("@")) {
            return Optional.empty();
        }
        Long tenantId = null;
        if (SystemConfig.env != null && SystemConfig.env.isEnableMultiTenancy()) {
            // An unknown code names nobody: it must not fall through to "any tenant".
            tenantId = tenantInfoService == null ? null : tenantInfoService.findTenantIdByCode(tenantCode);
            if (tenantId == null) {
                return Optional.empty();
            }
        }
        return accountService.findRegisteredInTenant(tenantId, email)
                .filter(account -> account.getStatus() == AccountStatus.ACTIVE)
                .filter(account -> !administrators.codeOnly(account))
                // No user name, nothing to sign in with: a password set here could never be used.
                .filter(account -> StringUtils.isNotBlank(account.getUsername()));
    }

    /**
     * Move the account back for a withdrawn invitation, returning whether it changed.
     *
     * <p>Refuses outright once the person has joined this company: "revoking" them would strand a
     * working account in a pre-activation state nothing can move forward. Ending an existing
     * account is off-boarding — a different action with different obligations (release the
     * work-email binding). Judged by the account, as {@link #applyInviteTransition} is: a person who
     * joined another company has not joined this one.
     *
     * @throws BusinessException when the account has already been activated
     */
    static boolean applyRevokeTransition(UserAccount account) {
        if (JOINED.contains(account.getStatus())) {
            throw new BusinessException("This user has already joined — revoke does not apply.");
        }
        if (account.getStatus() != AccountStatus.INVITED) {
            return false;
        }
        account.setStatus(AccountStatus.PENDING);
        return true;
    }

    /**     * Revoke prior PENDING tokens for the user, issue a fresh one, and email the link.
     *
     * <p>{@link UserInvitation} is multiTenant, so the ORM auto-stamps {@code tenant_id} from the CURRENT
     * request context — with {@code enableMultiTenancy=true}, {@code tenant_id} is readonly and CANNOT be
     * set explicitly. {@link #invite} runs under the target tenant's context (the provisioning
     * orchestrator's {@code inTenantContext(newTenantId)}), so the stamp is correct there.
     *
     * <p><b>Do NOT source the tenant from {@code account.getTenantId()}</b>: UserAccount is non-multiTenant,
     * so its own {@code tenant_id} is readonly-dropped on insert (always null) — reading it and pinning the
     * context to it would stamp the invitation null. The public {@link #forgotPassword} path has no tenant
     * context, so its reset rows carry a null {@code tenant_id} (they are looked up cross-tenant by token,
     * so a null only affects the authed 明细 scoping — a super-admin still sees them; a tenant-admin does not).
     */
    private boolean issue(UserAccount account, InvitationPurpose purpose, Long invitedBy) {
        return this.issue(account, purpose, invitedBy, null);
    }

    private boolean issue(UserAccount account, InvitationPurpose purpose, Long invitedBy, String reason) {
        return this.issue(account, purpose, invitedBy, reason, null);
    }

    private boolean issue(UserAccount account, InvitationPurpose purpose, Long invitedBy, String reason,
                          String deliverTo) {
        return this.issue(account, purpose, invitedBy, reason, deliverTo, false);
    }

    /**
     * @param deliverTo when non-null, the ONE address the link is sent to and recorded under, in
     *                  place of the account's work email / mobile fan-out. A self-service reset
     *                  passes the address that was typed and found the account, so the link goes
     *                  there alone.
     * @param requireDelivery refuse the whole invitation — rolling back the token and the status
     *                  change with it — when no channel could take the message
     * @return whether a channel could take the message ({@link #deliver})
     */
    private boolean issue(UserAccount account, InvitationPurpose purpose, Long invitedBy, String reason,
                          String deliverTo, boolean requireDelivery) {
        String link = this.newLink(account, purpose, invitedBy, reason, deliverTo, true).link();
        return this.deliver(account, purpose, link, deliverTo, requireDelivery);
    }

    @SkipPermissionCheck
    @Override
    @Transactional
    public AccountLinkResult invitationLink(Long userId, Long issuedBy) {
        Assert.notNull(userId, "userId is required");
        UserAccount account = accountService.getById(userId)
                .orElseThrow(() -> new BusinessException("User not found."));
        // A joined account has nothing to accept, and a closed one is re-hired first.
        if (account.getStatus() != AccountStatus.PENDING && account.getStatus() != AccountStatus.INVITED) {
            throw new BusinessException("Only a pending or invited account's link can be copied.");
        }
        // Whoever holds the link is the one who joins: an administrator's is an administrator's to copy.
        administrators.requireAdministratorFor(account, "copy the invitation link of");
        boolean byPassword = this.joinsByPassword(account);
        String refusal = byPassword ? this.passwordJoinRefusal(account) : null;
        if (refusal != null) {
            throw new BusinessException(refusal);
        }
        // Copying is an invitation going out, as Send is: a pending account moves on to Invited.
        if (applyInviteTransition(account)) {
            accountService.updateOne(account);
        }
        // An Unbind & Re-invite stays one: copying its link again must not turn it into a first invitation.
        InvitationPurpose purpose = this.pendingPurpose(userId) == InvitationPurpose.REINVITE
                ? InvitationPurpose.REINVITE : InvitationPurpose.INVITE;
        IssuedLink issued = this.newLink(account, purpose, issuedBy, null, null, false);
        log.info("Invitation link for user {} issued to {} to pass on; the earlier link no longer works.",
                userId, issuedBy);
        return this.linkResult(account, issued, byPassword);
    }

    @SkipPermissionCheck
    @Override
    @Transactional
    public AccountLinkResult resetPasswordLink(Long userId, Long issuedBy) {
        Assert.notNull(userId, "userId is required");
        UserAccount account = accountService.getById(userId)
                .orElseThrow(() -> new BusinessException("User not found."));
        if (Objects.equals(userId, issuedBy)) {
            throw new BusinessException("You cannot reset the password of your own account. "
                    + "Change your password in Personal Settings.");
        }
        switch (account.getStatus()) {
            case ACTIVE, LOCKED -> {
            }
            case PENDING, INVITED -> throw new BusinessException(
                    "This account has not joined yet. Send the invitation or copy the invitation link instead.");
            case FROZEN -> throw new BusinessException("This account is frozen. Unfreeze it first.");
            case null, default -> throw new BusinessException("This account is closed.");
        }
        if (administrators.codeOnly(account)) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_LOGIN_NOT_ALLOWED,
                    "This account signs in with a verification code, so it has no password to set.");
        }
        // Whoever copies the link could set the password and sign in as the administrator.
        if (administrators.isTenantAdmin(account.getId())) {
            throw new BusinessException("A tenant administrator resets their own password with a verification "
                    + "code, so it cannot be reset here.");
        }
        if (StringUtils.isBlank(account.getUsername())) {
            throw new BusinessException("This account has no Employee ID to sign in with a password.");
        }
        // Only for an account no code reaches. Anyone else resets with a code to their own mobile or
        // email (Forgot password) and needs nobody — and a link in somebody else's hands is a way into
        // their account that the code route never hands out.
        if (!this.joinsByPassword(account)) {
            throw new BusinessException("They can reset it themselves: Forgot password on the login page sends "
                    + "a code to their login " + (StringUtils.isNotBlank(account.getEmail()) ? "email." : "mobile."));
        }
        // Nothing changes until the link is used: the password in use keeps working, and nobody is
        // signed out. Using it is a password reset, told to the account's mobile and email.
        IssuedLink issued = this.newLink(account, InvitationPurpose.ADMIN_PASSWORD_RESET, issuedBy, null, null, false);
        securityLog.record(securityLog.entry(SecurityAction.PASSWORD_RESET_LINK_ISSUED, SecurityLogSource.USER_ACCOUNTS,
                account));
        log.info("Reset link for account {} issued to {} to pass on.", userId, issuedBy);
        return this.linkResult(account, issued, true);
    }

    /**
     * Whether the account joins by setting a password: it has no email, and no mobile a code can be
     * texted to. There is nothing a code could prove, so the link is all there is — and the password
     * the one way such an account signs in.
     */
    private boolean joinsByPassword(UserAccount account) {
        return StringUtils.isBlank(account.getEmail()) && !SmsCodeRoute.reaches(messageService, account.getMobile());
    }

    /** Why an account that would join by password cannot; null when it can. */
    private String passwordJoinRefusal(UserAccount account) {
        if (administrators.codeOnly(account)) {
            return "This account signs in with a verification code. Add a login mobile or email to it first.";
        }
        // The link alone would be the administrator's whole account, in the hands of whoever copied it.
        if (administrators.isTenantAdmin(account.getId())) {
            return "A tenant administrator joins with a verification code. "
                    + "Add a login mobile or email to this account first.";
        }
        if (StringUtils.isBlank(account.getUsername())) {
            return "There's no mobile or email to send a code to, and no Employee ID to sign in with. Add one first.";
        }
        return null;
    }

    /** The purpose of the account's link still out, or null when none is. */
    private InvitationPurpose pendingPurpose(Long userId) {
        return this.searchList(new Filters().eq(UserInvitation::getUserId, userId)).stream()
                .filter(invitation -> invitation.getStatus() == InvitationStatus.PENDING)
                .map(UserInvitation::getPurpose).filter(Objects::nonNull).findFirst().orElse(null);
    }

    private AccountLinkResult linkResult(UserAccount account, IssuedLink issued, boolean setsPassword) {
        Long tenantId = account.getTenantId();
        return new AccountLinkResult(issued.link(), issued.expiresAt(), accountService.noticeNameOf(account),
                StringUtils.trimToNull(this.companyNameOf(tenantId)), StringUtils.trimToNull(this.tenantCodeOf(tenantId)),
                StringUtils.trimToNull(account.getUsername()), setsPassword);
    }

    /** A link just written, and when it stops working. */
    private record IssuedLink(String link, LocalDateTime expiresAt) {
    }

    /**
     * Write a fresh token for the account — every outstanding one revoked — and answer the link that
     * carries it.
     *
     * @param sent whether a message goes out with it; a link copied to pass on has no sent time
     */
    private IssuedLink newLink(UserAccount account, InvitationPurpose purpose, Long invitedBy, String reason,
                               String deliverTo, boolean sent) {
        revokePending(account.getId());

        // Who this invitation BELONGS to: the invitee's own tenant, never the caller's. It is a record
        // of that person's account at that company, so it is that company's row — following whoever
        // happened to click files it under a different company entirely whenever an operator can see
        // across tenants. Provisioning agrees anyway: it creates the account inside
        // inTenantContext(newTenantId) before inviting. Ambient is only the fallback for an account
        // carrying no tenant of its own.
        //
        // Deliberately NOT the same value as the render tier chosen further down. Ownership and tier
        // answer different questions, and on the public forgotPassword path they legitimately part
        // ways: the row still belongs to the account's tenant, while the mail renders platform-tier
        // because there is no context to trust and no cross-tier template fallback to catch a miss.
        Long owningTenant = account.getTenantId() != null
                ? account.getTenantId()
                : ContextHolder.getContext().getTenantId();

        String rawToken = RandomUtils.randomString(TOKEN_BYTES);
        UserInvitation invitation = new UserInvitation();
        invitation.setUserId(account.getId());
        // Both identifiers are recorded, so the row answers "which channels was this addressed
        // to?" — which the email alone could not once delivery fanned out. The delivery OUTCOME
        // (sent / bounced / retried) stays in message-starter's send records; duplicating it here
        // would give two answers that drift. With an explicit address, that address is the only
        // channel — and acceptToken reads it back as the proof the link was mailed to the person.
        // An administrator's reset link is addressed to nobody: it is handed over, not sent.
        boolean pinned = deliverTo != null;
        boolean addressed = purpose != InvitationPurpose.ADMIN_PASSWORD_RESET;
        invitation.setEmail(pinned ? deliverTo : addressed ? account.getEmail() : null);
        invitation.setMobile(pinned || !addressed ? null : account.getMobile());
        invitation.setPurpose(purpose);
        invitation.setTokenHash(HashUtils.sha256Hex(rawToken));
        invitation.setStatus(InvitationStatus.PENDING);
        invitation.setInvitedBy(invitedBy);
        invitation.setReason(reason);
        LocalDateTime expiresAt = LocalDateTime.now().plusDays(EXPIRY_DAYS);
        invitation.setExpiresAt(expiresAt);
        // "sent" here = requested; the actual delivery + status is message-starter's (MailSendRecord).
        invitation.setSentAt(sent ? LocalDateTime.now() : null);
        // Pinned rather than left to the ambient stamp. UserInvitation is multiTenant, and the ORM skips
        // tenant stamping entirely while crossTenant is set — which UserAccountController.invite sets for
        // a platform super-admin so it can reach a roster spanning tenants. The read needed that window;
        // the write inherited it, and every invitation an operator sent landed with a null tenant_id.
        // Those rows are invisible to the tenant whose member they are about: their User Invitations page
        // filters on tenant_id, and null matches nothing — so the one case where someone acts on a
        // tenant's behalf is the one case that left them no record of it.
        //
        // inTenantContext clears crossTenant and pins the id; createdId / createdBy survive because they
        // come from Context.userId / Context.name, which it carries over.
        ContextUtils.inTenantContext(owningTenant, () -> this.createOne(invitation));

        // The two purposes land on DIFFERENT pages, and must. A password reset is exactly one
        // action — set a credential — while an invitation has to check the link, verify identity,
        // set a password if the person is new, and then confirm joining, because that confirmation
        // is what binds them to the company. Sending an invitation to /set-password (as this did)
        // sets a password and leaves the account INVITED forever: the person appears to have
        // completed the flow and still cannot get in.
        String page = purpose.setsPasswordOnly() ? "/set-password" : "/join";
        return new IssuedLink(systemConfig.resolveSiteUrl() + page + "?token=" + rawToken, expiresAt);
    }

    /**
     * Send the link. The send record joins this transaction, so the message only goes out once the
     * invitation has committed.
     *
     * @return whether a channel could take the message; false means the link was issued and nobody
     *         was sent it
     */
    private boolean deliver(UserAccount account, InvitationPurpose purpose, String link, String deliverTo,
                         boolean requireDelivery) {
        boolean pinned = deliverTo != null;
        // Deliver to EVERY channel the account has, not just the email: an employee reachable
        // only by work mobile is a normal case, and one who has both should not depend on which
        // inbox they check first. Both carry the SAME link — it is one invitation, so accepting
        // from either channel consumes the same token.
        //
        // Tier of the render: an invitation in a tenant context is the tenant's mail — its own
        // template and wording, its own server or the platform's relay. A password reset is the
        // platform's whatever the context (an account credential: the platform's template through
        // the platform's servers), and so is anything sent with no tenant context, such as the public
        // forgotPassword path.
        //
        // WHICH tenant, though, is the account's — not the ambient one. They differ exactly when an
        // operator who can see across tenants clicks Invite: the ambient context is then the
        // OPERATOR's company, and sourcing the tier from it renders another company's template and
        // routes through another company's mail server for a mail about this person's account at
        // theirs. On every other path the two already agree, since provisioning creates the account
        // inside inTenantContext(newTenantId) before inviting.
        //
        // The no-context path stays the platform's rather than reaching for the account's tenant:
        // it is the public forgotPassword path, a reset, and the reset template is the platform's.
        Long tenantId = ContextHolder.getContext().getTenantId() != null ? account.getTenantId() : null;
        MessageScope scope = tenantId != null && purpose != InvitationPurpose.PASSWORD_RESET
                ? MessageScope.TENANT : MessageScope.PLATFORM;
        // Whom the send is filed under and counted against — a different question from the tier: always
        // the account's company. A reset sets that one account's password, so the public reset, which
        // has no context, is that company's send too.
        Long sendFor = account.getTenantId();
        // The company is the account's own, named for the reason the tier is taken from it above.
        AccountLinkVariables variables = new AccountLinkVariables(link, EXPIRY_DAYS,
                this.companyNameOf(account.getTenantId()), accountService.noticeNameOf(account),
                this.tenantCodeOf(account.getTenantId()), StringUtils.defaultString(account.getUsername()));
        String mailTo = pinned ? deliverTo : account.getEmail();
        // Whether any channel can carry the message. Delivery is asynchronous, so "can carry" means it
        // passed the checks that can be made now — a server or provider to go out through, an address
        // that parses — not that it arrived. Each channel is sent to whether or not it can: a channel
        // with nothing to go out through still leaves its send record, Failed with the reason, as
        // every other message does, so an invitation that never reached a phone can be traced.
        boolean accepted = false;
        if (StringUtils.isNotBlank(mailTo)) {
            String template = purpose == InvitationPurpose.PASSWORD_RESET ? TEMPLATE_RESET : TEMPLATE_INVITE;
            accepted = sendIn(sendFor, () -> routed(() -> messageService.requireMailRoute(scope)),
                    () -> messageService.sendMail(SendMailDTO.ofTemplate(List.of(mailTo), template, variables, scope)));
        }
        // Invitations only. A password reset is started from the login screen by typing an email,
        // so the address is known and SMS adds nothing but cost. Same tier as the mail above.
        if (!pinned && purpose != InvitationPurpose.PASSWORD_RESET && StringUtils.isNotBlank(account.getMobile())) {
            accepted |= sendIn(sendFor, () -> routed(() -> messageService.requireSmsRoute(account.getMobile())),
                    () -> messageService.sendSms(SendSmsDTO.ofTemplate(account.getMobile(), TEMPLATE_INVITE, variables, scope)));
        }
        if (requireDelivery && !accepted) {
            // Thrown, not returned: the token and the PENDING → INVITED change roll back with it, so
            // the account is not left claiming an invitation nobody can receive.
            throw new BusinessException("Failed to send. Please try again.");
        }
        // Dev aid: surface the set-password / reset link so it can be copied from the logs when SMTP
        // is not wired locally. ⚠️ The link carries a one-time credential token — lower this to debug or
        // remove it before production so the token is not leaked into prod logs.
        log.debug("Invitation link ({}) for {}: {}", purpose, mailTo, link);
        return accepted;
    }

    /**
     * Send in the tenant named — the send is filed under it and counted against its quota — or, with
     * none, in the caller's own context: the public reset of someone in several companies, filed under
     * the platform. Answers whether the channel can carry it, asked in the same tenant before the send.
     * A send message-starter rejects outright (an address on file that does not parse) is logged at
     * ERROR and answered false; whether the invitation then stands is the caller's decision.
     */
    private static boolean sendIn(Long tenantId, BooleanSupplier canCarry, Runnable send) {
        Supplier<Boolean> sendAndAnswer = () -> {
            boolean carried = canCarry.getAsBoolean();
            send.run();
            return carried;
        };
        try {
            return tenantId == null ? sendAndAnswer.get() : ContextUtils.inTenantContext(tenantId, sendAndAnswer);
        } catch (BusinessException e) {
            log.error("Invitation message not sent: {}", e.getMessage());
            return false;
        }
    }

    /** Whether a route check passes; one that fails is logged, as its send is recorded Failed anyway. */
    private static boolean routed(Runnable check) {
        try {
            check.run();
            return true;
        } catch (BusinessException e) {
            log.error("Invitation message has no route: {}", e.getMessage());
            return false;
        }
    }

    /** The company an invitation names: the tenant's display name, empty when it cannot be read. */
    private String tenantCodeOf(Long tenantId) {
        if (tenantId == null || tenantInfoService == null) {
            return "";
        }
        return StringUtils.defaultString(tenantInfoService.getTenantCode(tenantId));
    }

    private String companyNameOf(Long tenantId) {
        if (tenantId == null || tenantInfoService == null) {
            return "";
        }
        return StringUtils.defaultString(tenantInfoService.getTenantName(tenantId));
    }

    @Override
    @SkipPermissionCheck
    @CrossTenant
    public void revokeOutstandingLinks(Long userId) {
        revokePending(userId);
    }

    private void revokePending(Long userId) {
        // A user has at most a handful of invitations; filter PENDING in memory to avoid an
        // enum-valued query filter.
        List<UserInvitation> existing = this.searchList(new Filters().eq(UserInvitation::getUserId, userId));
        for (UserInvitation invitation : existing) {
            if (invitation.getStatus() == InvitationStatus.PENDING) {
                invitation.setStatus(InvitationStatus.REVOKED);
                this.updateOne(invitation);
            }
        }
    }

    @SkipPermissionCheck
    @CrossTenant
    @Override
    @Transactional
    public void acceptToken(String rawToken, String newPassword) {
        Assert.notBlank(rawToken, "This link is invalid.");
        Assert.notBlank(newPassword, "New password cannot be empty.");
        UserInvitation invitation = this.searchOne(
                        new Filters().eq(UserInvitation::getTokenHash, HashUtils.sha256Hex(rawToken)))
                .orElseThrow(() -> new BusinessException("This link is invalid."));
        if (invitation.getPurpose() == null || !invitation.getPurpose().setsPasswordOnly()
                || invitation.getStatus() != InvitationStatus.PENDING) {
            throw new BusinessException("This link has already been used or is no longer valid.");
        }
        if (invitation.getExpiresAt() != null && invitation.getExpiresAt().isBefore(LocalDateTime.now())) {
            invitation.setStatus(InvitationStatus.EXPIRED);
            this.updateOne(invitation);
            throw new BusinessException("This link has expired. Please request a new one.");
        }
        UserAccount account = accountService.getById(invitation.getUserId())
                .orElseThrow(() -> new BusinessException("Account not found."));
        // A forgot-password link proves the mailbox it was sent to, and only while that mailbox is
        // still the account's: an address changed since leaves it worth nothing. An administrator's
        // link was handed over, not sent, and stands for the administrator: it holds while the account
        // could have been given one now. Either is worth nothing once the account is frozen or closed,
        // or signs in with codes only.
        boolean byAdministrator = invitation.getPurpose() == InvitationPurpose.ADMIN_PASSWORD_RESET;
        boolean stillGood = byAdministrator
                ? this.adminResetHolds(account)
                : account.getStatus() == AccountStatus.ACTIVE && this.addressedToIt(invitation, account);
        if (!stillGood || administrators.codeOnly(account)) {
            throw new BusinessException("This link is no longer valid. Please contact your organization administrator.");
        }
        credentialService.setPassword(account, newPassword);
        invitation.setStatus(InvitationStatus.ACCEPTED);
        invitation.setAcceptedAt(LocalDateTime.now());
        this.updateOne(invitation);
        // This account's sessions and devices only: its password is its own, and the same person's
        // accounts in other tenants did not change.
        sessionService.revokeAccount(account.getId(), null, SessionRevokeReason.PASSWORD_RESET);
        if (pushDeviceService != null) {
            Long accountId = account.getId();
            AfterCommit.run("unregister push devices", () -> pushDeviceService.unregisterAccount(accountId));
        }
        // A mailed link: the email took it, so the mobile is told. An administrator's: both are.
        passwordNotices.afterCommit(account, securityLog.entry(SecurityAction.PASSWORD_RESET, SecurityLogSource.WEB,
                account), byAdministrator ? null : Contact.EMAIL);
        log.info("Account {} set its password with a {} link (invitation {}).", invitation.getUserId(),
                byAdministrator ? "administrator's reset" : "mailed reset", invitation.getId());
    }

    /**
     * Whether an administrator's reset link still stands for the account: it could be given one now.
     * Open (Active or Locked), an Employee ID to sign in with, not a tenant administrator's, not one
     * that signs in with codes only — and still no contact a code reaches. A login email or a routed
     * mobile added since means the person resets with a code, and the link is worth nothing.
     */
    private boolean adminResetHolds(UserAccount account) {
        return (account.getStatus() == AccountStatus.ACTIVE || account.getStatus() == AccountStatus.LOCKED)
                && StringUtils.isNotBlank(account.getUsername())
                && !administrators.isTenantAdmin(account.getId())
                && !administrators.codeOnly(account)
                && this.joinsByPassword(account);
    }

    /** Whether the address a reset link was mailed to is still the account's email. */
    private boolean addressedToIt(UserInvitation invitation, UserAccount account) {
        String sentTo = LoginIdentifiers.normalize(invitation.getEmail());
        return sentTo != null && sentTo.equals(LoginIdentifiers.normalize(account.getEmail()));
    }

    @SkipPermissionCheck
    @CrossTenant
    @Override
    @Transactional
    public void confirmJoin(String rawToken, String proof, String newPassword) {
        JoinEntry entry = this.inspectJoinToken(rawToken);
        if (!entry.usable()) {
            // A second press of Join, or a retry after a response that was lost: the work is done.
            if (entry.reason() == JoinEntry.Reason.ALREADY_JOINED || this.accepted(rawToken)) {
                return;
            }
            throw new BusinessException("This link is no longer valid. Please contact your organization administrator.");
        }
        UserInvitation invitation = this.searchOne(new Filters()
                        .eq(UserInvitation::getTokenHash, HashUtils.sha256Hex(rawToken)))
                .orElseThrow(() -> new BusinessException("This link is invalid."));
        UserAccount account = accountService.getById(invitation.getUserId())
                .orElseThrow(() -> new BusinessException("Account not found."));
        if (entry.setsPassword()) {
            // No contact a code could reach: the link, handed over by the administrator, is the whole
            // proof, and the password set here is how the account signs in from now on.
            if (StringUtils.isBlank(newPassword)) {
                throw new BusinessException("Set a password to join.");
            }
            credentialService.setPassword(account, newPassword);
        } else {
            // The link alone is not enough — it lands in a mailbox. The caller must have passed the code
            // sent to the account's mobile or email, for this invitation, and that must still be the
            // account's: HR may have corrected it since the code went to the old one.
            proofGuard.require(proof, rawToken, account);
        }
        account.setStatus(AccountStatus.ACTIVE);
        account.setActivationTime(LocalDateTime.now());
        accountService.updateOne(account);
        invitation.setStatus(InvitationStatus.ACCEPTED);
        invitation.setAcceptedAt(LocalDateTime.now());
        this.updateOne(invitation);
        if (!entry.setsPassword()) {
            proofGuard.consume(proof);
        }
        log.info("Account {} joined tenant {} via invitation {}{}.", account.getId(), account.getTenantId(),
                invitation.getId(), entry.setsPassword() ? ", setting a password" : "");
    }

    @SkipPermissionCheck
    @CrossTenant
    @Override
    public JoinContacts resolveJoinContacts(String rawToken) {
        // Re-runs the full five-check gate rather than trusting the page's earlier call: the
        // invitation may have been revoked or re-sent since the page loaded.
        if (!this.inspectJoinToken(rawToken).usable()) {
            throw new BusinessException("This invitation link is no longer usable.");
        }
        // The ACCOUNT's current contacts, not what the invitation was sent to: HR may have corrected
        // the record since, and the code must go to the number on file now, not to an old one.
        UserAccount account = this.resolveJoinAccount(rawToken)
                .orElseThrow(() -> new BusinessException("This invitation link is no longer usable."));
        return new JoinContacts(account.getEmail(), account.getMobile());
    }

    @SkipPermissionCheck
    @CrossTenant
    @Override
    public Optional<UserAccount> resolveJoinAccount(String rawToken) {
        // The gate runs again for the same reason resolveJoinContacts runs it: the caller is about
        // to act on the invitation, and it may have been revoked or re-sent since the page loaded.
        if (!this.inspectJoinToken(rawToken).usable()) {
            return Optional.empty();
        }
        return this.searchOne(new Filters()
                        .eq(UserInvitation::getTokenHash, HashUtils.sha256Hex(rawToken)))
                .flatMap(invitation -> accountService.getById(invitation.getUserId()));
    }

    /**
     * The /join entry check — five conditions, in this order.
     *
     * <p><b>The order is the requirement, not an implementation detail.</b> A token that was
     * superseded by a re-send is "invalid" even if the account is also already active; reporting
     * the account state first would tell the person to contact HR when the real remedy is "open
     * the newest link". Checking cheapest-and-most-specific first also keeps a stranger holding a
     * leaked token from learning anything about the account behind it.
     *
     * <p>The first four all render as "this link has expired" on screen; the reason travels anyway
     * because it is what support needs to decide between re-send, re-invite, and "you already
     * joined".
     */
    @SkipPermissionCheck
    @CrossTenant
    @Override
    public JoinEntry inspectJoinToken(String rawToken) {
        if (StringUtils.isBlank(rawToken)) {
            return JoinEntry.rejected(JoinEntry.Reason.LINK_INVALID);
        }
        Optional<UserInvitation> found = this.searchOne(new Filters()
                .eq(UserInvitation::getTokenHash, HashUtils.sha256Hex(rawToken)));
        // ① unknown token, or superseded by a re-send / revoke (those set status away from PENDING)
        if (found.isEmpty() || found.get().getStatus() != InvitationStatus.PENDING) {
            return JoinEntry.rejected(JoinEntry.Reason.LINK_INVALID);
        }
        UserInvitation invitation = found.get();
        // Only an invitation is a join link. A set-password link names an account its owner has
        // long joined — treated as one, it lands on "already joined" and walks past the proof
        // check that guards binding. It answers like an unknown token.
        if (invitation.getPurpose() != null && invitation.getPurpose().setsPasswordOnly()) {
            return JoinEntry.rejected(JoinEntry.Reason.LINK_INVALID);
        }
        // ② past its 7-day life
        if (invitation.getExpiresAt() != null && invitation.getExpiresAt().isBefore(LocalDateTime.now())) {
            return JoinEntry.rejected(JoinEntry.Reason.LINK_EXPIRED);
        }
        Optional<UserAccount> account = accountService.getById(invitation.getUserId());
        if (account.isEmpty()) {
            return JoinEntry.rejected(JoinEntry.Reason.LINK_INVALID);
        }
        UserAccount invited = account.get();
        // ③ already completed — they joined, possibly on another device
        if (invited.getActivationTime() != null) {
            return JoinEntry.rejected(JoinEntry.Reason.ALREADY_JOINED);
        }
        // ④ closed or frozen while the invitation was outstanding
        if (invited.getStatus() == AccountStatus.DEACTIVATED
                || invited.getStatus() == AccountStatus.FROZEN) {
            return JoinEntry.rejected(JoinEntry.Reason.MEMBERSHIP_CLOSED);
        }
        boolean rebind = invitation.getPurpose() == InvitationPurpose.REINVITE;
        // ⑤ usable by setting a password, when there is nothing to send a code to — unless the account
        // may not sign in with a password, or has no Employee ID to sign in with one
        if (this.joinsByPassword(invited)) {
            if (this.passwordJoinRefusal(invited) != null) {
                return JoinEntry.rejected(JoinEntry.Reason.NO_SIGN_IN);
            }
            return JoinEntry.byPassword(
                    tenantInfoService == null ? null : tenantInfoService.getTenantName(invited.getTenantId()),
                    invited.getPreferredName(), rebind,
                    StringUtils.trimToNull(this.tenantCodeOf(invited.getTenantId())), invited.getUsername());
        }
        // ⑤ usable — showing the account's CURRENT contacts (see resolveJoinContacts)
        JoinMobileFormat.Formatted mobile = mobileFormat.format(invited.getMobile());
        return JoinEntry.usable(
                tenantInfoService == null ? null : tenantInfoService.getTenantName(invited.getTenantId()),
                invited.getPreferredName(),
                ContactMasking.email(invited.getEmail()),
                mobile.masked(), mobile.dialCode(), mobile.countryName(), rebind,
                SmsCodeRoute.reaches(messageService, invited.getMobile()));
    }

    /** Whether this join link was accepted — the answer for a confirm repeated after it succeeded. */
    private boolean accepted(String rawToken) {
        return StringUtils.isNotBlank(rawToken) && this.searchOne(new Filters()
                        .eq(UserInvitation::getTokenHash, HashUtils.sha256Hex(rawToken)))
                .filter(invitation -> invitation.getStatus() == InvitationStatus.ACCEPTED
                        && (invitation.getPurpose() == null || !invitation.getPurpose().setsPasswordOnly()))
                .isPresent();
    }

    @SkipPermissionCheck
    @CrossTenant
    @Override
    public boolean isRebindLink(String rawToken) {
        return StringUtils.isNotBlank(rawToken) && this.searchOne(new Filters()
                        .eq(UserInvitation::getTokenHash, HashUtils.sha256Hex(rawToken)))
                .map(invitation -> invitation.getPurpose() == InvitationPurpose.REINVITE)
                .orElse(false);
    }

    /**
     * Returns the address stored ON the invitation, never one supplied by the caller. That is the
     * point: the caller only ever saw a masked value, and accepting an address from them would let
     * a link-holder redirect the code to themselves.
     *
     * <p>The send itself lives in {@code LoginService} — it already owns code issuance and rate
     * limiting, and it already depends on this service, so sending from here would close a cycle.
     */
    @SkipPermissionCheck
    @CrossTenant
    @Override
    public String resolveJoinChannel(String rawToken, String channel) {
        JoinContacts contacts = this.resolveJoinContacts(rawToken);
        String address = "mobile".equalsIgnoreCase(channel) ? contacts.mobile()
                : "email".equalsIgnoreCase(channel) ? contacts.email()
                        : null;
        if (address == null) {
            // Covers both "unknown channel" and "this invitation has no such contact" with one
            // message: telling a link-holder WHICH channels an invitation carries is itself a leak.
            throw new BusinessException("That verification channel is not available for this invitation.");
        }
        return address;
    }

    // @CrossTenant: public token-inspection endpoint has no tenant context — see acceptToken.
    @SkipPermissionCheck
    @CrossTenant
    @Override
    public InvitationInfo inspectToken(String rawToken) {
        if (StringUtils.isBlank(rawToken)) {
            return InvitationInfo.invalid();
        }
        Optional<UserInvitation> found = this.searchOne(
                new Filters().eq(UserInvitation::getTokenHash, HashUtils.sha256Hex(rawToken)));
        if (found.isEmpty()) {
            return InvitationInfo.invalid();
        }
        UserInvitation invitation = found.get();
        boolean usable = invitation.getStatus() == InvitationStatus.PENDING
                && (invitation.getExpiresAt() == null || invitation.getExpiresAt().isAfter(LocalDateTime.now()));
        if (!usable) {
            return InvitationInfo.invalid();
        }
        // An administrator's reset link the account could no longer be given — a contact a code reaches
        // was added since, say — is said to be invalid before the person types a password, not after.
        if (invitation.getPurpose() == InvitationPurpose.ADMIN_PASSWORD_RESET
                && !accountService.getById(invitation.getUserId()).map(this::adminResetHolds).orElse(false)) {
            return InvitationInfo.invalid();
        }
        InvitationInfo info = InvitationInfo.valid(invitation.getEmail(), invitation.getPurpose());
        // A set-password link names where the new password signs in: the page shows it, and the
        // sign-in page it leads to is filled in with it. The link holder may set the password, so
        // telling them the Employee ID gives them nothing more.
        if (invitation.getPurpose() != null && invitation.getPurpose().setsPasswordOnly()) {
            accountService.getById(invitation.getUserId()).ifPresent(account -> info.signingIn(
                    StringUtils.trimToNull(this.companyNameOf(account.getTenantId())),
                    StringUtils.trimToNull(this.tenantCodeOf(account.getTenantId())), account.getUsername()));
        }
        return info;
    }
}
