package io.softa.starter.user.service.impl;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.context.ContextUtils;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.message.MessageScope;
import io.softa.framework.base.security.HashUtils;
import io.softa.framework.base.utils.PhoneUtils;
import io.softa.framework.base.utils.RandomUtils;
import io.softa.framework.orm.service.CacheService;
import io.softa.framework.orm.service.TenantInfoService;
import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.starter.message.mail.dto.SendMailDTO;
import io.softa.starter.message.service.MessageService;
import io.softa.starter.message.sms.dto.SendSmsDTO;
import io.softa.starter.user.constant.AccountErrorCodes;
import io.softa.starter.user.dto.MeCredentialRequests.ChangeResult;
import io.softa.starter.user.dto.MeCredentialRequests.NewValueCheck;
import io.softa.starter.user.dto.MeCredentialRequests.OtherTenants;
import io.softa.starter.user.dto.MeCredentialRequests.SkippedTenant;
import io.softa.starter.user.dto.MyAccountSummary;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserSecurityLog;
import io.softa.starter.user.enums.LoginEvent;
import io.softa.starter.user.enums.SecurityAction;
import io.softa.starter.user.enums.SecurityLogSource;
import io.softa.starter.user.service.LoginService;
import io.softa.starter.user.service.MyCredentialService;
import io.softa.starter.user.service.UserAccountService;
import io.softa.starter.user.service.UserCredentialService;
import io.softa.starter.user.service.UserSecurityLogService;
import io.softa.starter.user.service.UserSessionService;
import io.softa.starter.user.template.LoginEmailChangedVariables;
import io.softa.starter.user.template.LoginMobileChangedVariables;
import io.softa.starter.user.template.VerificationCodeVariables;
import io.softa.starter.user.util.ClientInfo;
import io.softa.starter.user.util.LoginIdentifiers;

@Slf4j
@Service
public class MyCredentialServiceImpl implements MyCredentialService {

    /** How long one step's ticket lasts: the time from proving it is the holder to finishing the step. */
    static final int TICKET_TTL_SECONDS = 900;
    private static final int TICKET_BYTES = 32;
    /** Same template and copy as the login code: one code, one message, whichever screen asked. */
    private static final String TEMPLATE_CODE = "user.verification-code";
    /**
     * The mobile was changed by the account's holder on the password alone: told to the old number
     * and to the account's email. Variables {@code oldMobile} and {@code newMobile}, both in full
     * ("+86 13312345678").
     */
    static final String TEMPLATE_LOGIN_MOBILE_CHANGED = "user.login-mobile-changed";
    /** The email was changed by the account's holder on the password alone: told to the old address. */
    static final String TEMPLATE_LOGIN_EMAIL_CHANGED = "user.login-email-changed";
    private static final int DAY_SECONDS = 86400;
    /**
     * Times a day one account's holder may prove themselves to change a mobile or an email. Each
     * pass opens a ticket that can send a code to a value of their choosing, so a password that
     * never runs out of passes would never run out of messages either.
     */
    static final int DAILY_VERIFY_LIMIT = 10;
    /**
     * Different new values one account may name in a day, mobiles and emails counted apart. Naming
     * one also says whether another account of the tenant holds it, so this bounds the probing as
     * well as the messages; trying the same value again is free.
     */
    static final int DAILY_NEW_VALUE_LIMIT = 5;

    private static final int EMAIL_MAX_LENGTH = 256;
    private static final Pattern EMAIL_SHAPE = Pattern.compile("[^\\s@]+@[^\\s@]+\\.[^\\s@]+");

    /** Answers of {@link NewValueCheck#sync()}. */
    static final String SYNC_NONE = "None";
    static final String SYNC_READY = "Ready";
    static final String SYNC_NEEDS_OLD_CODE = "NeedsOldCode";
    static final String SYNC_UNAVAILABLE = "Unavailable";

    static final String SKIPPED_TAKEN = "Taken";
    static final String SKIPPED_FAILED = "Failed";

    /** The step a ticket opens. */
    enum Step {
        CHANGE_PASSWORD, NAME_NEW, CONFIRM_NEW
    }

    /**
     * What a ticket stands for: this step, on this contact, for this account, until
     * {@code expiresAt} (epoch seconds) — kept so a ticket put back after a failed step keeps the
     * lifetime it had, rather than starting a new one.
     *
     * @param contact     the mobile or the email being changed; on a password ticket, the one whose code
     *                    proved it — the notice that the password changed goes to the other — or null for
     *                    the first password of an account just joined, which is told to neither
     * @param oldDigest   the digest of the value the change set out from — the one {@code oldVerified}
     *                    vouches for; null when the account had none, and on a password ticket
     * @param newValue    the value named, from the confirm step on
     * @param oldVerified whether the OLD value was verified with a code in this change — what allows
     *                    carrying the change to other tenants, and what spares the notice to the old value
     */
    record Ticket(Step step, Contact contact, Long accountId, String oldDigest, String newValue, boolean oldVerified,
                  long expiresAt) {

        Ticket withOldVerified() {
            return new Ticket(step, contact, accountId, oldDigest, newValue, true, expiresAt);
        }
    }

    @Autowired
    private UserAccountService accountService;

    @Autowired
    private UserCredentialService credentialService;

    @Autowired
    private AdministratorAccounts administrators;

    @Autowired
    private LoginService loginService;

    @Autowired
    private VerificationCodeGuard codeGuard;

    @Autowired
    private CacheService cacheService;

    @Autowired
    private MessageService messageService;

    @Autowired
    private UserSessionService sessionService;

    @Autowired
    private UserSecurityLogService securityLog;

    @Autowired
    private LoginHistoryRecorder history;

    @Autowired
    private PasswordChangeNotices passwordNotices;

    @Autowired
    private JoinMobileFormat mobileFormat;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired(required = false)
    private TenantInfoService tenantInfoService;

    // Every entry point acts on the caller alone — the account the session signed in and the records
    // behind it — so none of it depends on the caller's roles or data scope: an employee who joined
    // a minute ago holds no role and must still be able to use "Me". The reads and writes run in a
    // context with the permission check off, set explicitly (an annotation on a method this class
    // calls on itself would never reach the proxy); what keeps them to the caller is that every
    // record is found from the account id the session carries, never from the request.
    @Override
    public MyAccountSummary summary() {
        return asSelf(this::summaryAsSelf);
    }

    @Override
    public void sendCurrentCode(Contact contact) {
        asSelf(() -> {
            UserAccount account = this.currentAccount();
            this.sendCode(contact, this.requireCurrent(account, contact), account);
            return null;
        });
    }

    @Override
    public String verifyCodeForPassword(Contact contact, String code) {
        return asSelf(() -> this.verifyCodeForPasswordAsSelf(contact, code));
    }

    @Override
    public String passwordTicketAfterJoin(Long accountId) {
        if (accountId == null) {
            return null;
        }
        // The join that asks is signed in to nothing yet: the account is read wherever it is.
        Context context = ContextHolder.cloneContext();
        context.setSkipPermissionCheck(true);
        context.setCrossTenant(true);
        return ContextHolder.callWith(context, () -> {
            UserAccount account = accountService.getById(accountId).orElse(null);
            // Only a first password: an account that has one changes it the usual way, with a code.
            if (account == null || credentialService.hasPassword(accountId)
                    || !administrators.ownPasswordAllowed(account, false)) {
                return null;
            }
            return this.issue(new Ticket(Step.CHANGE_PASSWORD, null, accountId, null, null, false, expiry()));
        });
    }

    // Not @Transactional: the one write is the credential's own, and the sign-outs follow it.
    @Override
    public void changePassword(String ticket, String newPassword) {
        asSelf(() -> {
            this.changePasswordAsSelf(ticket, newPassword);
            return null;
        });
    }

    @Override
    public String verifyCurrent(Contact contact, String method, String code, String password, Contact channel) {
        return asSelf(() -> this.verifyCurrentAsSelf(contact, method, code, password, channel));
    }

    @Override
    public NewValueCheck checkNew(Contact contact, String ticket, String newValue) {
        return asSelf(() -> this.checkNewAsSelf(contact, ticket, newValue));
    }

    @Override
    public void resendNewCode(Contact contact, String ticket) {
        asSelf(() -> {
            UserAccount account = this.currentAccount();
            Ticket held = this.require(ticket, Step.CONFIRM_NEW, contact, account);
            this.sendCode(contact, held.newValue(), account);
            return null;
        });
    }

    @Override
    public void sendOldCode(Contact contact, String ticket) {
        asSelf(() -> {
            UserAccount account = this.currentAccount();
            this.require(ticket, Step.CONFIRM_NEW, contact, account);
            this.sendCode(contact, this.requireCurrent(account, contact), account);
            return null;
        });
    }

    @Override
    public OtherTenants verifyOld(Contact contact, String ticket, String code) {
        return asSelf(() -> this.verifyOldAsSelf(contact, ticket, code));
    }

    // Not @Transactional, deliberately: the signed-in account is changed in one transaction and each
    // other tenant in one of its own, so that a tenant that cannot take the new value does not undo
    // the others. A transaction around all of it would make them one again.
    @Override
    public ChangeResult confirm(Contact contact, String ticket, String code, boolean sync) {
        return asSelf(() -> this.confirmAsSelf(contact, ticket, code, sync));
    }

    private static <T> T asSelf(Supplier<T> action) {
        Context context = ContextHolder.cloneContext();
        context.setSkipPermissionCheck(true);
        return ContextHolder.callWith(context, action::get);
    }

    private MyAccountSummary summaryAsSelf() {
        UserAccount account = this.currentAccount();
        boolean hasPassword = credentialService.hasPassword(account.getId());
        Long tenantId = account.getTenantId();
        String mobile = current(account, Contact.MOBILE);
        String email = StringUtils.trimToNull(account.getEmail());
        return new MyAccountSummary(
                mobile,
                email,
                this.masked(Contact.MOBILE, mobile),
                this.masked(Contact.EMAIL, email),
                StringUtils.trimToNull(account.getUsername()),
                tenantInfoService == null ? null : tenantInfoService.getTenantName(tenantId),
                tenantInfoService == null ? null : tenantInfoService.getTenantCode(tenantId),
                account.getStatus(),
                administrators.ownPasswordAllowed(account, hasPassword),
                hasPassword,
                sessionService.currentSession().map(loginService::canSwitchTenant).orElse(false));
    }

    // ── password ────────────────────────────────────────────────────

    private void requirePasswordAllowed(UserAccount account) {
        if (!administrators.ownPasswordAllowed(account, credentialService.hasPassword(account.getId()))) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_LOGIN_NOT_ALLOWED,
                    "This account signs in with a verification code and has no password to change.");
        }
    }

    private String verifyCodeForPasswordAsSelf(Contact contact, String code) {
        UserAccount account = this.currentAccount();
        this.requirePasswordAllowed(account);
        codeGuard.verify(this.requireCurrent(account, contact), code);
        return this.issue(new Ticket(Step.CHANGE_PASSWORD, contact, account.getId(), null, null, false, expiry()));
    }

    private void changePasswordAsSelf(String ticket, String newPassword) {
        UserAccount account = this.currentAccount();
        this.spending(ticket, Step.CHANGE_PASSWORD, null, account, held -> {
            this.requirePasswordAllowed(account);
            boolean wasLocked = credentialService.findByAccount(account.getId())
                    .map(credentialService::isPasswordLocked).orElse(false);
            // Strength rules, the lock and the failure count all live in setPassword: a new password
            // lifts the lock exactly as a forgot-password reset does.
            credentialService.setPassword(account, newPassword);
            if (wasLocked) {
                history.record(LoginEvent.UNLOCKED, account.getId(), account.getTenantId(), null, null, null);
            }
            UserSecurityLog row = securityLog.entry(SecurityAction.PASSWORD_CHANGED, source(), account);
            if (held.contact() == null) {
                // Set on the last screen of the join, as part of joining: on the log, and told to nobody.
                securityLog.record(row);
            } else {
                // Told to the contact the code did not go to: the one that took it is the holder's, just shown.
                passwordNotices.afterCommit(account, row, held.contact());
            }
            this.signOutOtherDevices(account);
            return null;
        });
    }

    // ── mobile and email ────────────────────────────────────────────

    private String verifyCurrentAsSelf(Contact contact, String method, String code, String password,
                                       Contact channel) {
        UserAccount account = this.currentAccount();
        String current = current(account, contact);
        boolean hasPassword = credentialService.hasPassword(account.getId());
        if (current == null && !hasPassword && current(account, other(contact)) == null) {
            // Adding, with nothing the holder could prove it is them with: an administrator adds it.
            throw new BusinessException(contact == Contact.MOBILE
                    ? "Ask your organization administrator to add your login mobile."
                    : "Ask your organization administrator to add your login email.");
        }
        // Counted before the proof is checked: a failed try is a try too.
        this.withinDailyLimit(dailyKey("verify", account.getId()), DAILY_VERIFY_LIMIT);
        boolean byCode;
        if ("password".equalsIgnoreCase(method)) {
            // Same lock and count as signing in. An account with no password is told to use the code.
            if (!hasPassword) {
                throw new BusinessException("This account has no password. Verify with a code.");
            }
            CurrentPasswordCheck.require(credentialService, history, account, password, "Incorrect password.");
            byCode = false;
        } else if ("code".equalsIgnoreCase(method)) {
            // Replacing: the code went to the value being replaced. Adding: to the other contact, since
            // this one has no value to take it.
            Contact codeTo = current != null ? contact : other(contact);
            String sentTo = current(account, codeTo);
            if ((channel != null && channel != codeTo) || sentTo == null) {
                throw new BusinessException(current != null
                        ? "Verify with the code sent to your current login " + label(contact) + ", or with your password."
                        : sentTo != null
                                ? "Verify with the code sent to your login " + label(codeTo) + ", or with your password."
                                : "Verify with your password.");
            }
            codeGuard.verify(sentTo, code);
            // Only a code to the value being replaced vouches for it, for the other tenants and the notice.
            byCode = current != null;
        } else {
            throw new BusinessException("Verify with a code or with your password.");
        }
        return this.issue(new Ticket(Step.NAME_NEW, contact, account.getId(), digestOf(current), null, byCode,
                expiry()));
    }

    private static String label(Contact contact) {
        return contact == Contact.MOBILE ? "mobile" : "email";
    }

    private static Contact other(Contact contact) {
        return contact == Contact.MOBILE ? Contact.EMAIL : Contact.MOBILE;
    }

    private NewValueCheck checkNewAsSelf(Contact contact, String ticket, String newValue) {
        UserAccount account = this.currentAccount();
        String current = current(account, contact);
        if (current == null && StringUtils.isBlank(ticket)) {
            // Adding: there is no value to take over, so the code sent to the new one is all it takes.
            // The account's other contact, when it has one, is told once the change is made.
            return this.nameNew(contact, account, null, newValue, false);
        }
        // A refused step — a malformed or taken value, a send refused as too soon — puts the ticket
        // back, so the holder stays on this step and can try another value.
        return this.spending(ticket, Step.NAME_NEW, contact, account,
                held -> this.nameNew(contact, account, current, newValue, held.oldVerified()));
    }

    private NewValueCheck nameNew(Contact contact, UserAccount account, String current, String newValue,
                                  boolean oldVerified) {
        String value = wellFormed(contact, newValue);
        if (contact == Contact.MOBILE) {
            // Said before the code is sent, and before the number counts toward the day's probes: a
            // number this platform cannot text would leave the holder waiting for a code that never
            // comes. Nothing about any account is in the answer — only the routing.
            SmsCodeRoute.require(messageService, value);
        }
        // Counted before anything is said about the value, so a probe that ends in "taken" is
        // counted like any other. One atomic step, so two requests at once cannot both slip in as
        // the last one allowed.
        if (!cacheService.addToBoundedSet(dailyKey(contact == Contact.MOBILE ? "new-mobile" : "new-email",
                account.getId()), value, DAILY_NEW_VALUE_LIMIT, DAY_SECONDS)) {
            throw tooMany();
        }
        this.refuseUnusable(contact, account, value);
        this.sendCode(contact, value, account);
        String next = this.issue(new Ticket(Step.CONFIRM_NEW, contact, account.getId(), digestOf(current), value,
                oldVerified, expiry()));
        List<UserAccount> elsewhere = current == null ? List.of() : accountService.listJoinedElsewhere(account, current);
        String sync = elsewhere.isEmpty() ? SYNC_NONE
                : oldVerified ? SYNC_READY
                // The old number would have to take a code, and its country has no route for one:
                // said here, so the screen states that only this tenant changes instead of offering
                // a box that cannot be ticked through.
                : contact == Contact.MOBILE && !SmsCodeRoute.reaches(messageService, current) ? SYNC_UNAVAILABLE
                : SYNC_NEEDS_OLD_CODE;
        // Which tenants, only to someone who has shown they hold the old value. The password proves
        // this account; that others exist is all it is told.
        return new NewValueCheck(next, sync, oldVerified ? this.tenantNamesOf(elsewhere) : List.of());
    }

    private OtherTenants verifyOldAsSelf(Contact contact, String token, String code) {
        UserAccount account = this.currentAccount();
        String current = this.requireCurrent(account, contact);
        // Taken out and put back — verified now when the code is right, as it was when it is not.
        Ticket held = this.held(token, Step.CONFIRM_NEW, contact, account, true);
        try {
            if (!held.oldVerified()) {
                codeGuard.verify(current, code);
            }
        } catch (RuntimeException e) {
            this.store(token, held);
            throw e;
        }
        this.store(token, held.withOldVerified());
        return new OtherTenants(this.tenantNamesOf(accountService.listJoinedElsewhere(account, current)));
    }

    private ChangeResult confirmAsSelf(Contact contact, String token, String code, boolean sync) {
        UserAccount account = this.currentAccount();
        return this.spending(token, Step.CONFIRM_NEW, contact, account, held -> {
            String previous = current(account, contact);
            boolean carry = sync && previous != null;
            // Before the code is spent: a holder who ticked the box without verifying the old value
            // is sent back to do that, with the code for the new value still good.
            if (carry && !held.oldVerified()) {
                throw AccountErrorCodes.refusal(AccountErrorCodes.SYNC_NEEDS_VERIFICATION, contact == Contact.MOBILE
                        ? "Verify your current mobile number to update it in your other organizations."
                        : "Verify your current email to update it in your other organizations.");
            }
            codeGuard.verify(held.newValue(), code);
            // Read now, by the value they still hold: after the changes below it is no longer theirs.
            List<UserAccount> elsewhere = carry ? accountService.listJoinedElsewhere(account, previous) : List.of();

            // The account signed in, first and alone. If it cannot take the value, nothing changes.
            this.inNewTransaction(() -> this.change(contact, account, previous, held.newValue(), held.oldVerified(),
                    sessionService.currentSessionId()));
            // The session has just shown it holds the new value: what it lists and switches by from now on.
            sessionService.proveCurrent(held.newValue());

            List<String> synced = new ArrayList<>();
            List<SkippedTenant> skipped = new ArrayList<>();
            for (UserAccount other : elsewhere) {
                String tenantName = this.tenantNameOf(other.getTenantId());
                try {
                    // In that tenant, in a transaction of its own: a failure there undoes that
                    // tenant alone.
                    ContextUtils.inTenantContext(other.getTenantId(), () -> this.inNewTransaction(
                            () -> this.change(contact, other, previous, held.newValue(), true, null)));
                    synced.add(tenantName);
                } catch (RuntimeException e) {
                    boolean taken = e instanceof BusinessException refusal
                            && (AccountErrorCodes.MOBILE_TAKEN.equals(refusal.getErrorCode())
                            || AccountErrorCodes.EMAIL_TAKEN.equals(refusal.getErrorCode()));
                    log.warn("Account {} in tenant {} did not follow account {}'s new {}: {}", other.getId(),
                            other.getTenantId(), account.getId(), contact.name().toLowerCase(), e.getMessage());
                    skipped.add(new SkippedTenant(tenantName, taken ? SKIPPED_TAKEN : SKIPPED_FAILED));
                }
            }
            return new ChangeResult(synced, skipped);
        });
    }

    /**
     * Put the new value on one account, inside the transaction the caller opened for it: asked once
     * more whether another account of that tenant took it meanwhile, written, and the tenant's
     * records told. Once it commits, the account's other sessions end, the log row is written, and
     * the change is told ({@link #noticesOfChange}).
     *
     * @param keepSessionId the session the change is made from; null for an account in another tenant
     */
    private void change(Contact contact, UserAccount account, String previous, String value, boolean oldVerified,
                        String keepSessionId) {
        this.refuseUnusable(contact, account, value);
        try {
            if (contact == Contact.MOBILE) {
                accountService.changeMobile(account.getId(), value);
            } else {
                accountService.changeEmail(account.getId(), value);
            }
        } catch (DuplicateKeyException e) {
            // Another account of the tenant confirmed the same value a moment earlier: theirs now.
            throw taken(contact);
        }
        UserSecurityLog row = securityLog.entry(contact == Contact.MOBILE ? SecurityAction.LOGIN_MOBILE_CHANGED
                : SecurityAction.LOGIN_EMAIL_CHANGED, source(), account);
        row.setOldValue(this.masked(contact, previous));
        row.setNewValue(this.masked(contact, value));
        // What to send and to whom is settled now; it goes out only once the change has committed,
        // and the log row with it, so that the row can say how the telling went. A change that
        // rolls back is told to nobody.
        // The account signed in is the one told at its other contact; an account in another tenant
        // that follows it is the same person, already told once. A first value replaces nothing, so
        // there is no old value to tell — but its other contact still hears that a way in was added.
        List<Runnable> notices = this.noticesOfChange(contact, account, previous, value,
                previous == null || oldVerified, keepSessionId != null, row);
        UserSessionServiceImpl.afterCommit(() -> {
            send(notices, row);
            securityLog.record(row);
            return 0;
        });
        sessionService.revokeAccount(account.getId(), keepSessionId, keepSessionId == null
                ? SessionRevokeReason.LOGIN_IDENTIFIER_CHANGED : SessionRevokeReason.KICKED_BY_OTHER_DEVICE);
    }

    /**
     * The notices of a change, to whoever did not take part in proving it — as a password change is
     * told ({@link PasswordChangeNotices}):
     * <ul>
     *   <li>the old value, unless it was verified with a code: its holder then made the change. A
     *       mobile change is texted to the old number, an email change mailed to the old address;</li>
     *   <li>the account's other contact, when {@code tellOther}: a mobile change is mailed to the
     *       account's email, an email change texted to the account's mobile (when texts reach it).
     *       That one hears either way — a code to the old number says nothing to the mailbox.</li>
     * </ul>
     * A first value added (no {@code previous}) is told the same way, at the other contact alone, with
     * the old value left empty. The values go in full — it is the owner being told their own. The
     * channels are put on the log row now; {@link #send} adds how each went.
     *
     * @param oldVerified true when nothing is to be told at the old value: a code from it proved the
     *                    change, or there was none
     */
    private List<Runnable> noticesOfChange(Contact contact, UserAccount account, String previous, String value,
                                           boolean oldVerified, boolean tellOther, UserSecurityLog row) {
        Long tenantId = account.getTenantId();
        List<String> channels = new ArrayList<>();
        List<Runnable> notices = new ArrayList<>();
        // Platform notices: the platform's template through the platform's servers, so no tenant can
        // rewrite or swallow them — sent in the account's tenant all the same, filed under it.
        if (contact == Contact.MOBILE) {
            LoginMobileChangedVariables vars = new LoginMobileChangedVariables(
                    StringUtils.defaultString(mobileFormat.spaced(previous)),
                    StringUtils.defaultString(mobileFormat.spaced(value)));
            if (!oldVerified) {
                channels.add("sms");
                notices.add(() -> ContextUtils.inTenantContext(tenantId, () -> messageService.sendSms(
                        SendSmsDTO.ofTemplate(previous, TEMPLATE_LOGIN_MOBILE_CHANGED, vars, MessageScope.PLATFORM))));
            }
            String email = tellOther ? StringUtils.trimToNull(account.getEmail()) : null;
            if (email != null) {
                channels.add("email");
                notices.add(() -> ContextUtils.inTenantContext(tenantId, () -> messageService.sendMail(
                        SendMailDTO.ofTemplate(List.of(email), TEMPLATE_LOGIN_MOBILE_CHANGED, vars, MessageScope.PLATFORM))));
            }
        } else {
            LoginEmailChangedVariables vars = new LoginEmailChangedVariables(
                    StringUtils.defaultString(previous), value);
            if (!oldVerified) {
                channels.add("email");
                notices.add(() -> ContextUtils.inTenantContext(tenantId, () -> messageService.sendMail(
                        SendMailDTO.ofTemplate(List.of(previous), TEMPLATE_LOGIN_EMAIL_CHANGED, vars, MessageScope.PLATFORM))));
            }
            String mobile = tellOther ? StringUtils.trimToNull(account.getMobile()) : null;
            if (mobile != null && messageService.canSendSms(mobile, TEMPLATE_LOGIN_EMAIL_CHANGED)) {
                channels.add("sms");
                notices.add(() -> ContextUtils.inTenantContext(tenantId, () -> messageService.sendSms(
                        SendSmsDTO.ofTemplate(mobile, TEMPLATE_LOGIN_EMAIL_CHANGED, vars, MessageScope.PLATFORM))));
            }
        }
        if (!channels.isEmpty()) {
            row.setReminderChannels(String.join(",", channels));
        }
        return notices;
    }

    /** Sends each notice; one that fails is logged and recorded, and never undoes the change. */
    private static void send(List<Runnable> notices, UserSecurityLog row) {
        if (notices.isEmpty()) {
            return;
        }
        String[] channels = StringUtils.split(StringUtils.defaultString(row.getReminderChannels()), ',');
        List<String> results = new ArrayList<>();
        for (int i = 0; i < notices.size(); i++) {
            results.add(channels[i] + ":" + remind(notices.get(i)));
        }
        row.setReminderResult(String.join(",", results));
    }

    private static String remind(Runnable send) {
        try {
            send.run();
            return "sent";
        } catch (RuntimeException e) {
            log.error("Change notice could not be sent: {}", e.getMessage());
            return "failed";
        }
    }

    /**
     * Refuses a value the account cannot take: it holds it already, or another account of its
     * tenant does. Asked of that tenant alone — the same number in another tenant is another
     * account, and none of this one's business.
     */
    private void refuseUnusable(Contact contact, UserAccount account, String value) {
        if (value.equals(current(account, contact))) {
            throw contact == Contact.MOBILE
                    ? AccountErrorCodes.refusal(AccountErrorCodes.MOBILE_UNCHANGED,
                            "This is already your mobile number. Enter a different number.")
                    : AccountErrorCodes.refusal(AccountErrorCodes.EMAIL_UNCHANGED,
                            "This is already your email. Enter a different address.");
        }
        if (accountService.findContactHolderInTenant(account.getTenantId(), value, account.getId()).isPresent()) {
            throw taken(contact);
        }
    }

    private static BusinessException taken(Contact contact) {
        return contact == Contact.MOBILE
                ? AccountErrorCodes.refusal(AccountErrorCodes.MOBILE_TAKEN,
                        "This mobile number is already linked to another account.")
                : AccountErrorCodes.refusal(AccountErrorCodes.EMAIL_TAKEN,
                        "This email is already linked to another account.");
    }

    /**
     * The value as it is stored: a mobile in E.164 with the right number of digits for its country,
     * whatever separators it was typed with; an email trimmed and lowercased.
     */
    private static String wellFormed(Contact contact, String typed) {
        if (contact == Contact.MOBILE) {
            return PhoneUtils.toE164(typed);
        }
        String email = LoginIdentifiers.normalize(typed);
        if (email == null || email.length() > EMAIL_MAX_LENGTH || !EMAIL_SHAPE.matcher(email).matches()) {
            throw new BusinessException("Enter a valid email address.");
        }
        return email;
    }

    private String masked(Contact contact, String value) {
        return value == null ? null : contact == Contact.MOBILE ? mobileFormat.mask(value) : ContactMasking.email(value);
    }

    private List<String> tenantNamesOf(List<UserAccount> accounts) {
        return accounts.stream().map(account -> this.tenantNameOf(account.getTenantId())).toList();
    }

    private String tenantNameOf(Long tenantId) {
        return tenantInfoService == null ? "" : StringUtils.defaultString(tenantInfoService.getTenantName(tenantId));
    }

    /** Every other device signed into the account; the one making the change stays. */
    private void signOutOtherDevices(UserAccount account) {
        sessionService.revokeAccount(account.getId(), sessionService.currentSessionId(),
                SessionRevokeReason.KICKED_BY_OTHER_DEVICE);
    }

    private static SecurityLogSource source() {
        return ClientInfo.current().isApp() ? SecurityLogSource.APP : SecurityLogSource.WEB;
    }

    private void inNewTransaction(Runnable work) {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        transaction.executeWithoutResult(status -> work.run());
    }

    // ── codes and limits ────────────────────────────────────────────

    /** Send a code the shared limits allow, keyed by the value as login keys it. */
    private void sendCode(Contact contact, String value, UserAccount account) {
        String address = LoginIdentifiers.normalize(value);
        if (contact == Contact.MOBILE) {
            // Said instead of sending into a country nothing routes to.
            SmsCodeRoute.require(messageService, address);
        }
        codeGuard.beforeSend(address);
        String code = RandomStringUtils.secure().nextNumeric(VerificationCodeGuard.CODE_LENGTH);
        codeGuard.store(address, code);
        int minutes = VerificationCodeGuard.CODE_TTL_SECONDS / 60;
        // A value message-starter rejects refuses the step, like any other refusal here.
        if (contact == Contact.MOBILE) {
            messageService.sendSms(SendSmsDTO.ofTemplate(address, TEMPLATE_CODE,
                    new VerificationCodeVariables(code, minutes), MessageScope.TENANT));
        } else {
            // The platform's template and servers, as the sign-in code is mailed: a tenant may have
            // no mail server of its own, and the code must arrive all the same.
            messageService.sendMail(SendMailDTO.ofTemplate(List.of(address), TEMPLATE_CODE,
                    new VerificationCodeVariables(code, minutes, accountService.noticeNameOf(account)),
                    MessageScope.PLATFORM));
        }
    }

    private void withinDailyLimit(String key, int limit) {
        Long count = cacheService.increment(key, DAY_SECONDS);
        if (count != null && count > limit) {
            throw tooMany();
        }
    }

    private static String dailyKey(String what, Long accountId) {
        return "me:" + what + ":account:" + accountId;
    }

    private static BusinessException tooMany() {
        return AccountErrorCodes.refusal(AccountErrorCodes.TOO_MANY_REQUESTS, "Too many requests. Try again later.");
    }

    // ── the account ─────────────────────────────────────────────────

    private UserAccount currentAccount() {
        Long accountId = ContextHolder.getContext().getUserId();
        return (accountId == null ? java.util.Optional.<UserAccount>empty() : accountService.getById(accountId))
                .orElseThrow(() -> new BusinessException("Current user not found."));
    }

    /** The account's mobile or email in its canonical form; null when it has none. */
    private static String current(UserAccount account, Contact contact) {
        return LoginIdentifiers.normalize(contact == Contact.MOBILE ? account.getMobile() : account.getEmail());
    }

    /**
     * The account's current mobile or email, for a step that changes it. Missing, the person came
     * through a change screen opened while there was one (or one HR has since cleared); the way on is
     * the add screen, so the refusal says so.
     */
    private String requireCurrent(UserAccount account, Contact contact) {
        String value = current(account, contact);
        if (value == null) {
            throw contact == Contact.MOBILE
                    ? AccountErrorCodes.refusal(AccountErrorCodes.MOBILE_NOT_SET,
                            "Your account has no login mobile yet. Go back and add one instead.")
                    : AccountErrorCodes.refusal(AccountErrorCodes.EMAIL_NOT_SET,
                            "Your account has no login email yet. Go back and add one instead.");
        }
        return value;
    }

    // ── tickets ─────────────────────────────────────────────────────

    private static String ticketKey(String ticket) {
        // Stored under its digest: a cache dump yields nothing a caller could present.
        return "me:ticket:" + HashUtils.sha256Hex(ticket);
    }

    private static long expiry() {
        return nowSeconds() + TICKET_TTL_SECONDS;
    }

    private String issue(Ticket ticket) {
        return this.store(RandomUtils.randomString(TICKET_BYTES), ticket);
    }

    private String store(String token, Ticket ticket) {
        long left = ticket.expiresAt() - nowSeconds();
        if (left > 0) {
            cacheService.save(ticketKey(token), String.join("|", ticket.step().name(),
                    ticket.contact() == null ? "" : ticket.contact().name(), ticket.accountId().toString(),
                    StringUtils.defaultString(ticket.oldDigest()),
                    // An address may hold any character, the separator included.
                    ticket.newValue() == null ? "" : Base64.getUrlEncoder().withoutPadding()
                            .encodeToString(ticket.newValue().getBytes(StandardCharsets.UTF_8)),
                    ticket.oldVerified() ? "1" : "0", Long.toString(ticket.expiresAt())), (int) left);
        }
        return token;
    }

    /**
     * Spends the ticket on one step. It is taken out of the cache in one atomic read-and-delete, so
     * two requests presenting it at once cannot both get through; if the step then fails, it is put
     * back with the lifetime it had left, and the holder can try again on the same screen.
     */
    private <T> T spending(String token, Step step, Contact contact, UserAccount account, Function<Ticket, T> work) {
        Ticket ticket = this.held(token, step, contact, account, true);
        try {
            return work.apply(ticket);
        } catch (RuntimeException e) {
            this.store(token, ticket);
            throw e;
        }
    }

    /**
     * The live ticket for this step, issued to this very account; refused otherwise. Read only, for
     * a step that does not move the holder on (sending a code again).
     */
    private Ticket require(String token, Step step, Contact contact, UserAccount account) {
        return this.held(token, step, contact, account, false);
    }

    /**
     * The ticket for this step on this contact, issued to this very account — read, or taken out of
     * the cache when {@code take}. Refused otherwise; one taken by an account it was not issued to,
     * or at the wrong step, is put back for its owner.
     */
    private Ticket held(String token, Step step, Contact contact, UserAccount account, boolean take) {
        String key = StringUtils.isBlank(token) ? null : ticketKey(token);
        String value = key == null ? null : take ? cacheService.getAndClear(key) : cacheService.get(key);
        Ticket ticket = value == null ? null : parse(value);
        if (ticket == null) {
            throw ticketExpired();
        }
        // A password ticket names the contact whose code proved it, if one did; it is asked for by its step alone.
        boolean theirs = ticket.step() == step && (step == Step.CHANGE_PASSWORD || ticket.contact() == contact)
                && Objects.equals(ticket.accountId(), account.getId());
        if (!theirs) {
            if (take) {
                this.store(token, ticket);
            }
            throw ticketExpired();
        }
        // The value the change set out from must still be the account's. HR can replace it in the
        // middle (Update Login Contacts takes the mobile and the email from the employee record): the old value
        // verified at the start would then vouch for a value nobody here has proven, and the
        // other tenants found by it — another person's accounts — would follow the change unasked
        // and untold. A step that takes the ticket spends it; the change starts again from the value
        // the account has now.
        if (contact != null && !Objects.equals(ticket.oldDigest(), digestOf(current(account, contact)))) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.TICKET_EXPIRED, contact == Contact.MOBILE
                    ? "Your login mobile has changed since you started. Please start again."
                    : "Your login email has changed since you started. Please start again.");
        }
        return ticket;
    }

    /** A value as a ticket keeps it: hashed, so that the cache holds no address. Null for none. */
    private static String digestOf(String value) {
        return value == null ? null : HashUtils.sha256Hex(value);
    }

    private static BusinessException ticketExpired() {
        return AccountErrorCodes.refusal(AccountErrorCodes.TICKET_EXPIRED, "This step has expired. Please start again.");
    }

    private static long nowSeconds() {
        return System.currentTimeMillis() / 1000;
    }

    private static Ticket parse(String value) {
        String[] parts = value.split("\\|", -1);
        // A ticket issued before the change of format — by an earlier release, minutes ago — is
        // simply expired: its holder starts the step again.
        if (parts.length != 7) {
            return null;
        }
        try {
            return new Ticket(Step.valueOf(parts[0]), parts[1].isEmpty() ? null : Contact.valueOf(parts[1]),
                    Long.valueOf(parts[2]), parts[3].isEmpty() ? null : parts[3],
                    parts[4].isEmpty() ? null : new String(Base64.getUrlDecoder().decode(parts[4]), StandardCharsets.UTF_8),
                    "1".equals(parts[5]), Long.parseLong(parts[6]));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
