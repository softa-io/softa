package io.softa.starter.user.service.impl;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Stream;
import jakarta.validation.constraints.NotNull;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.softa.framework.base.config.SystemConfig;
import io.softa.framework.base.constant.TimeConstant;
import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.context.ContextUtils;
import io.softa.framework.base.context.UserInfo;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.message.MessageScope;
import io.softa.framework.base.utils.Assert;
import io.softa.framework.base.utils.PhoneUtils;
import io.softa.framework.base.utils.SFunction;
import io.softa.framework.orm.annotation.CrossTenant;
import io.softa.framework.orm.annotation.SkipPermissionCheck;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.meta.ModelManager;
import io.softa.framework.orm.service.CompanyClock;
import io.softa.framework.orm.service.TenantInfoService;
import io.softa.framework.orm.service.impl.EntityServiceImpl;
import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.starter.message.mail.dto.SendMailDTO;
import io.softa.starter.message.service.MessageService;
import io.softa.starter.message.sms.dto.SendSmsDTO;
import io.softa.starter.user.constant.AccountErrorCodes;
import io.softa.starter.user.constant.RoleConstant;
import io.softa.starter.user.dto.InviteContacts;
import io.softa.starter.user.dto.UserAccountDTO;
import io.softa.starter.user.dto.WorkContacts;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserSecurityLog;
import io.softa.starter.user.entity.UserRoleRel;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.LoginEvent;
import io.softa.starter.user.enums.SecurityAction;
import io.softa.starter.user.enums.SecurityLogSource;
import io.softa.starter.user.service.*;
import io.softa.starter.message.push.service.AppPushDeviceService;
import io.softa.starter.user.util.ClientInfo;
import io.softa.starter.user.util.LoginIdentifiers;
import io.softa.starter.user.template.ResetUserVariables;
import io.softa.starter.user.template.EnterpriseEmailChangedVariables;
import io.softa.starter.user.service.UserCredentialService;
import io.softa.starter.user.service.RoleHolders;

/**
 * UserAccount Model Service Implementation
 */
@Slf4j
@Service
public class UserAccountServiceImpl extends EntityServiceImpl<UserAccount, Long> implements UserAccountService {

    /** The employee record, read by model name rather than through a shared contract — same
     *  convention as {@code UserAccessController} and the framework's EmployeeContextEnricher. */
    private static final String ARCHIVE_MODEL = "Employee";
    private static final String ARCHIVE_USER_FIELD = "userId";
    private static final String ARCHIVE_EMAIL_FIELD = "workEmail";
    private static final String ARCHIVE_MOBILE_FIELD = "workPhone";
    private static final String ARCHIVE_NAME_FIELD = "fullName";
    /** The legal entity the employee is contracted with, under the company axis's name. */
    private static final String ARCHIVE_COMPANY_FIELD = "companyId";
    private static final String ARCHIVE_PROFILE_FIELD = "employeeProfileId";
    private static final String ARCHIVE_PROFILE_MODEL = "EmployeeProfile";
    private static final String ARCHIVE_PERSONAL_MOBILE_FIELD = "personalPhone";

    @Autowired
    @Lazy
    private AccountInfoService accountInfoService;

    @Autowired
    private UserCredentialService credentialService;

    @Autowired
    @Lazy
    private AdministratorAccounts administrators;

    /** @Lazy breaks the UserAccount ⇄ Login service cycle: LoginServiceImpl injects this service.
     *  Used only to ask the one question about whether a password is owed, so the rule has a single
     *  definition instead of a copy on each screen that asks. */
    @Autowired
    @Lazy
    private LoginService loginService;

    @Autowired
    private UserSessionService sessionService;

    /** message-starter's push-device registrations; optional so a unit test may leave them out. */
    @Autowired(required = false)
    private AppPushDeviceService pushDeviceService;

    @Autowired
    private UserSecurityLogService securityLog;

    @Autowired
    private LoginHistoryRecorder loginHistory;

    /** Masks the numbers the security log records, in the one form shown everywhere. */
    @Autowired
    private JoinMobileFormat mobileFormat;

    /** @Lazy: the invitation service reads and writes accounts through this one. */
    @Autowired
    @Lazy
    private UserInvitationService invitationService;

    /** Role grants are cleared on off-boarding and on reviving an account. */
    @Autowired
    private UserRoleRelService roleRelService;

    /** Notifies the OLD address when work contacts are reset — see resetWorkContacts. */
    @Autowired
    private MessageService messageService;

    /** Optional: the contact-change notice names the company; absent tenant-starter → blank. */
    @Autowired(required = false)
    private TenantInfoService tenantInfoService;

    @Autowired
    private PasswordChangeNotices passwordNotices;

    /** The legal entity's calendar, for the time a security notice prints. */
    @Autowired(required = false)
    private CompanyClock companyClock;

    /** Tells a tenant's records of an account's new mobile or email — see changeMobile, changeEmail. */
    /** @Lazy: the consultant service reads and writes accounts through this one. */
    @Autowired
    @Lazy
    private ConsultantService consultantService;

    /**
     * Every single-entity account write funnels through here, so this is the one place that has to
     * drop the cached {@code UserInfo} — covering not just this class's own lock / unlock / password
     * paths but external callers too, above all {@code UserInvitationService.acceptToken}, which
     * flips INVITED → ACTIVE when the invitee sets their password. Missing that eviction left the
     * login gate (reads the account row) and {@code ContextBuilder} (reads this cache) disagreeing
     * for the cache's one-month TTL: the invitee authenticated successfully and was then bounced
     * back to the login screen by the next request, which saw {@code active=false}, cleared the
     * session, and reported "Invalid session ID". The reverse case is worse — a freshly frozen
     * account kept working, because the per-request status gate never saw the new status.
     */
    @Override
    public boolean updateOne(UserAccount entity) {
        boolean updated = super.updateOne(entity);
        if (updated && entity != null) {
            accountInfoService.evictUserInfo(entity.getId());
        }
        return updated;
    }

    /**
     * The null-preserving twin — used where a write must clear a column (off-board moving the
     * mobile and email aside, unbind and revive resetting activation). It has to evict the cached
     * UserInfo for the SAME reason the single-arg override does: unbind flips an account to
     * INVITED, but a stale cache would keep the wrong person's session alive and active for the
     * cache's month-long TTL — defeating the whole point of unbinding.
     */
    @Override
    public boolean updateOne(UserAccount entity, boolean ignoreNull) {
        boolean updated = super.updateOne(entity, ignoreNull);
        if (updated && entity != null) {
            accountInfoService.evictUserInfo(entity.getId());
        }
        return updated;
    }

    /**
     * Run a query across every tenant, whoever calls it.
     *
     * <p>{@code @CrossTenant} is an aspect, so it only applies when the call comes through the Spring
     * proxy. This class calls its own account lookups too — a create deciding whether a number is
     * dormant, a release checking the holder — and through {@code this} the annotation is silently
     * skipped: the query is filtered by the caller's tenant, and a person who is still employed in
     * another company reads as having left everywhere. The lookups that must span tenants therefore
     * say so in their body, where no call path can drop it.
     */
    private static <T> T acrossTenants(Supplier<T> query) {
        Context context = ContextHolder.cloneContext();
        context.setCrossTenant(true);
        context.setSkipPermissionCheck(true);
        return ContextHolder.callWith(context, query::get);
    }

    /** The statuses of an account its person has joined — the ones whose email signs them in. */
    static final Set<AccountStatus> JOINED_STATUSES =
            EnumSet.of(AccountStatus.ACTIVE, AccountStatus.FROZEN, AccountStatus.LOCKED);

    /**
     * The accounts among {@code base} whose email is {@code email}, case aside.
     *
     * <p>Email case is not significant and the column keeps the address as HR typed it, so the
     * equality cannot be a plain {@code =} on PostgreSQL. The query is the dialect's case-insensitive
     * prefix match (ILIKE there) with the address's own {@code %} and {@code _} escaped — unescaped, an
     * identifier of {@code %@%} would match every row — and the exact, case-folded comparison here is
     * what decides.
     */
    private List<UserAccount> accountsWithEmail(Filters base, String email) {
        return this.searchList(base.startWith(UserAccount::getEmail, likeLiteral(email))).stream()
                .filter(account -> email.equalsIgnoreCase(StringUtils.trim(account.getEmail())))
                .toList();
    }

    /** A value matched literally inside a LIKE pattern: its wildcards and the escape character escaped. */
    static String likeLiteral(String value) {
        return value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    /**
     * Self-registration (OAuth only, since the email+password route was removed) creates
     * accounts with no tenant
     * context, which under multi-tenancy would land as tenant-less orphans. So it is allowed only
     * in single-tenant mode; multi-tenant deployments create/invite accounts via an administrator.
     */
    private void assertSelfRegistrationAllowed() {
        if (SystemConfig.env.isEnableMultiTenancy()) {
            throw new BusinessException(
                    "Self-registration is disabled in multi-tenant mode; accounts are created or invited by an administrator.");
        }
    }

    /**
     * A work contact as it is written to {@code UserAccount.email} / {@code mobile}: trimmed, case
     * kept. Every write path goes through here.
     *
     * <p>Trimmed because the columns are queried by equality ({@link #findContactHolderInTenant},
     * the sign-in lookups) with a value that has been trimmed, and a stored stray space would make
     * the match miss — two accounts of a tenant holding one address, each read as the only one.
     * Case is kept because the value is displayed as HR typed it; an email is matched case aside
     * ({@link #accountsWithEmail}).
     */
    private static String workContact(String contact) {
        return LoginIdentifiers.workContact(contact);
    }

    private UserAccount buildUserAccount(UserAccountDTO accountInfo) {
        UserAccount userAccount = new UserAccount();
        userAccount.setEmail(workContact(accountInfo.getEmail()));
        userAccount.setMobile(workContact(accountInfo.getMobile()));
        userAccount.setUsername(accountInfo.getUsername());
        userAccount.setPreferredName(accountInfo.getPreferredName());
        userAccount.setPhotoId(accountInfo.getPhotoId());
        userAccount.setStatus(AccountStatus.ACTIVE);
        // tenant_id is stamped by the framework on insert (UserAccount is multiTenant); a manual
        // set here would write null under the anonymous/cross-tenant context of self-registration.
        return userAccount;
    }

    // @SkipPermissionCheck: provisioning writes a row this call makes. Row scope has no answer for
    // an id that does not exist yet, and fails closed on the anchorless ones; the waiver covers
    // provisioning only, never the business entity that asked for it.
    @SkipPermissionCheck
    @Override
    @Transactional
    public UserInfo registerNewUser(@NotNull UserAccountDTO accountInfo) {
        assertSelfRegistrationAllowed();
        Assert.notBlank(accountInfo.getUsername(), "Username cannot be blank");
        Long userId = this.createOne(this.buildUserAccount(accountInfo));
        return accountInfoService.getUserInfo(userId);
    }

    /**
     * Create an account for somebody the tenant is taking on.
     */
    // @SkipPermissionCheck: the path that pairs an employee with a login. Without it, a role granted
    // "create employee" — and nothing on the user models, which the role wizard does not require it
    // to hold — creates the Employee row and then fails on the account behind it, leaving the caller
    // with a rolled-back create and an error naming a model they never asked to touch.
    @SkipPermissionCheck
    @Override
    @Transactional
    public UserAccount registerInvitedUser(String username, String email, String mobile, String fullName) {
        // Always a new account. A closed one is reopened only by a re-hire, which names it through the
        // employee it belonged to: matched by number, it would go to whoever has that number now — a
        // recycled or shared one — with the leaver's documents, notifications and requests behind it.
        String refusal = this.accountRefusal(currentTenantId(), null, username, email, mobile);
        if (refusal != null) {
            throw new BusinessException(refusal);
        }

        UserAccount account = new UserAccount();
        account.setUsername(StringUtils.trimToNull(username));
        account.setEmail(workContact(email));
        account.setMobile(workContact(mobile));
        account.setPreferredName(displayName(fullName, username, email, mobile));
        // PENDING, no password. Creating an account does NOT contact anyone — the explicit
        // Invite action does, and that is what flips PENDING -> INVITED. Landing on INVITED
        // here would claim an invitation was sent when none was, which is exactly the
        // distinction the account list needs to show ("created" vs "contacted").
        account.setStatus(AccountStatus.PENDING);
        // tenant_id is stamped by the framework on insert (UserAccount is multiTenant).
        account.setId(this.createOne(account));
        // The context's: the insert stamps the row's tenant, not this in-memory copy.
        account.setTenantId(currentTenantId());
        return account;
    }

    private static Long currentTenantId() {
        return ContextHolder.getContext() == null ? null : ContextHolder.getContext().getTenantId();
    }

    /** The name shown for an account: the one given, else whatever identifies it. */
    private static String displayName(String fullName, String username, String email, String mobile) {
        return Stream.of(fullName, username, email, mobile).map(StringUtils::trimToNull)
                .filter(Objects::nonNull).findFirst().orElse(null);
    }

    /**
     * The one place that decides whether an account with these names may be created here.
     *
     * <p>Within one tenant a user name, an email and a mobile each name one account — that is what
     * the three unique indexes enforce, and this says so before the write, in words. Another
     * tenant's use of the same email or number is another account and no obstacle: that is the same
     * person's second tenant, or somebody else entirely, and nothing here needs to know which.
     *
     * <p>None of the three is required by itself, but an account needs a way in: a mobile or an
     * email to take a code, or a user name for a password an administrator sets.
     *
     * <p>A closed account does not hold the contacts it closed with: they were moved aside when it
     * closed, so the tenant can give the mailbox or the number to the next hire.
     */
    // @SkipPermissionCheck: the pre-check half of registerInvitedUser, asked by the same callers
    // (an import validating rows before it creates anything) with the same grants.
    @SkipPermissionCheck
    @CrossTenant
    @Override
    public String newAccountRefusal(String username, String email, String mobile) {
        return this.accountRefusal(currentTenantId(), null, username, email, mobile);
    }

    /**
     * Why these names cannot go on an account of this tenant — a new one, or {@code exceptAccountId}
     * being reopened — or null when they can.
     */
    private String accountRefusal(Long tenantId, Long exceptAccountId, String username, String email, String mobile) {
        if (StringUtils.isAllBlank(username, email, mobile)) {
            return "An account needs a user name, an email or a mobile number.";
        }
        String name = StringUtils.trimToNull(username);
        if (name != null && this.usernameHolder(tenantId, name, exceptAccountId).isPresent()) {
            return "User name already exists: " + name;
        }
        String emailRefusal = this.contactRefusal(tenantId, exceptAccountId, email, "Email");
        return emailRefusal != null ? emailRefusal : this.contactRefusal(tenantId, exceptAccountId, mobile, "Mobile");
    }

    /** Another account of the tenant with this user name — closed ones too: the index covers them. */
    private Optional<UserAccount> usernameHolder(Long tenantId, String username, Long exceptAccountId) {
        if (StringUtils.isBlank(username)) {
            return Optional.empty();
        }
        return acrossTenants(() -> this.searchList(
                        inTenant(new Filters().eq(UserAccount::getUsername, username.trim()), tenantId))).stream()
                .filter(other -> !Objects.equals(other.getId(), exceptAccountId))
                .findFirst();
    }

    /**
     * Why a consultant's account blocks the create, said as what it is.
     *
     * <p>A consultant's account is minted by the platform and hidden from every roster read
     * ({@code UserRosterScope} filters it out before anything else narrows), so the generic wording
     * sent an operator to look for a row they are structurally unable to see. Saying "consultant"
     * turns that dead end into something actionable — not by this operator, who cannot administer
     * these accounts by design, but by pointing at the side that can.
     */
    static final String CONSULTANT_HERE = "A consultant for this organization already uses this contact, so it "
            + "cannot be given to an employee's account here. Ask the platform administrator.";

    static final String CONSULTANT_REOPENS_BY_GRANT = "This is a consultant's account, managed by the platform. "
            + "It is reopened by authorizing the consultant again.";

    /** What HR is told wherever an enterprise email is refused because somebody else uses it. */
    public static final String EMAIL_USED = "This work email is already used by another user.";

    /** Why {@code contact} cannot be given to a new account of this tenant, or null when it can. */
    private String contactRefusal(Long tenantId, Long exceptAccountId, String contact, String label) {
        if (StringUtils.isBlank(contact)) {
            return null;
        }
        return this.contactHolderInTenant(tenantId, contact, exceptAccountId)
                .map(holder -> holder.getConsultantId() != null ? CONSULTANT_HERE
                        : "Email".equals(label) ? EMAIL_USED : label + " already exists: " + contact)
                .orElse(null);
    }

    // @SkipPermissionCheck / @CrossTenant for the same reasons offBoard carries them: re-hire is the
    // mirror of off-boarding, reached from HR's roster with whatever grants that role holds, and the
    // row is named by id from a roster that may span tenants.
    @SkipPermissionCheck
    @Override
    @CrossTenant
    @Transactional
    public void rehire(Long accountId) {
        UserAccount account = this.getById(accountId)
                .orElseThrow(() -> new BusinessException("Account not found."));
        if (account.getStatus() != AccountStatus.DEACTIVATED) {
            throw new BusinessException("Only a closed account can be re-hired.");
        }
        // The contacts come from the employee record: closing the account moved its own aside, and
        // the invitation goes to the personal mobile. What the account closed with is the fallback
        // for a deployment without employee records. HR sends the invitation as a separate, visible
        // step — reopening contacts nobody.
        String email = StringUtils.defaultIfBlank(this.archiveWorkContacts(accountId).email(), account.getPreviousEmail());
        String mobile = StringUtils.defaultIfBlank(this.archivePersonalMobile(accountId), account.getPreviousMobile());
        // The user name and the name stay: they are the employee record's, which is still the one
        // this account belongs to.
        this.revive(account, null, email, mobile, null);
    }

    @SkipPermissionCheck
    @Override
    @CrossTenant
    @Transactional
    public Optional<UserAccount> reviveAccount(Long accountId, String username, String email, String mobile,
                                               String fullName) {
        return this.getById(accountId)
                .filter(account -> account.getStatus() == AccountStatus.DEACTIVATED)
                .map(account -> this.revive(account, username, email, mobile, fullName));
    }

    // @SkipPermissionCheck for the mirror of registerInvitedUser's reason. That one pairs an
    // employee with a login; this one unpairs them, and it is reached from HR approving a
    // resignation — a role granted "approve resignation", and nothing on the user models, which the
    // role wizard does not require it to hold. Left checked, the resignation would write the
    // employee's exit and then fail closed on the account behind it, leaving it Active: exactly the
    // hole off-boarding exists to close. What authorized this is the resignation approval, checked
    // where it happened.
    @SkipPermissionCheck
    @Override
    @CrossTenant
    @Transactional
    public void offBoard(Long accountId) {
        UserAccount account = this.getById(accountId)
                .orElseThrow(() -> new BusinessException("Account not found."));
        if (offBoardWith(account)) {
            // updateOne(entity, false): closing clears the email and the mobile, nulls the default
            // overload drops.
            this.updateOne(account, false);
            this.warnIfNobodyAdministers(account);
        }
    }

    /**
     * Say so when the account just closed was the last to hold an administrator role. Not refused: the person
     * has left, and leaving their access open is worse. Whoever ends the employment is the one to ask for a
     * successor first; until there is one, only the platform can appoint an administrator.
     */
    private void warnIfNobodyAdministers(UserAccount closed) {
        roleRelService.searchList(new Filters().eq(UserRoleRel::getUserId, closed.getId())
                        .in("roleId.code", ADMIN_ROLE_CODES)).stream()
                .map(UserRoleRel::getRoleId).distinct()
                .filter(roleId -> !roleRelService.exist(
                        RoleHolders.inForce(new Filters().eq(UserRoleRel::getRoleId, roleId))))
                .forEach(roleId -> log.warn("Account {} of tenant {} was off-boarded as the last holder of administrator"
                        + " role {}: nobody there can administer until another is appointed",
                        closed.getId(), closed.getTenantId(), roleId));
    }

    /** The roles somebody must always hold — see {@link RoleConstant#requiresAtLeastOneHolder}. */
    private static final List<String> ADMIN_ROLE_CODES =
            List.of(RoleConstant.CODE_SUPER_ADMIN, RoleConstant.CODE_TENANT_ADMIN);

    /**
     * What off-boarding must do, on an already-loaded account.
     *
     * <p>Separated from the lookup so the rules are testable without the ORM, and because their
     * ORDER is deliberate — see the comments inline.
     *
     * @return whether the account changed (false when it was already closed)
     */
    boolean offBoardWith(UserAccount account) {
        if (account.getStatus() == AccountStatus.DEACTIVATED) {
            return false;   // idempotent: an HR workflow may legitimately fire twice
        }
        AccountStatus previous = account.getStatus();
        if (account.getConsultantId() != null) {
            // ① A consultant's account closes with neither password nor roles: authorizing the
            // consultant again reopens the row as it stands, with no step that would clear them.
            credentialService.clearPassword(account.getId());
            clearRoleGrants(account);
        } else {
            // ① The password and the roles stay, as on a frozen account: nobody signs in to a closed
            // one and it grants nothing, and undoing the termination gives them back (reinstate). A
            // re-hire REVIVES the row for an invitation to be accepted, and clears both there. The
            // lock and the failure count go: left standing, they would greet whoever comes back as a
            // refused sign-in with nothing in the UI to explain it.
            credentialService.clearPasswordLock(account.getId());
            credentialService.clearPasswordFailures(account.getId());
        }
        // ② What undoing it returns the account to, written with the close: the security log also says
        // it, but is allowed to fail without failing the close.
        account.setClosedStatus(previous);
        // ③ Links not yet used die with the account.
        invitationService.revokeOutstandingLinks(account.getId());
        // ④ The email and the mobile are moved aside. Each names one account of the tenant, by a
        // unique index: left in place they would keep blocking the next hire given the mailbox or
        // the number — and would keep finding this account when a code is asked for. The copies say
        // who a closed account was, and are what a re-hire falls back on.
        if (StringUtils.isNotBlank(account.getEmail())) {
            UserSecurityLog cleared = securityLog.entry(SecurityAction.ENTERPRISE_EMAIL_CHANGED,
                    SecurityLogSource.SYSTEM, account);
            cleared.setOldValue(ContactMasking.email(account.getEmail()));
            cleared.setReason("Deactivated");
            securityLog.record(cleared);
            account.setPreviousEmail(account.getEmail());
            account.setEmail(null);
        }
        if (StringUtils.isNotBlank(account.getMobile())) {
            account.setPreviousMobile(account.getMobile());
            account.setMobile(null);
        }
        // ⑤ Close the account, stop its devices receiving the tenant's notifications, and end
        // every session signed into it: a closed account may be reopened by a re-hire, and a
        // session left alive would be theirs the moment they join.
        account.setStatus(AccountStatus.DEACTIVATED);
        this.unregisterDevices(account.getId());
        this.logStatusChange(account, previous, AccountStatus.DEACTIVATED, SecurityLogSource.SYSTEM, null);
        sessionService.revokeAccount(account.getId(), SessionRevokeReason.ORG_UNAVAILABLE);
        return true;
    }

    /** Why the security log says an account came back. */
    static final String REINSTATED = "Reinstated";

    // @SkipPermissionCheck for offBoard's reason: it is reached from HR undoing a termination, by
    // whoever may edit or cancel it, and nothing on the user models.
    @SkipPermissionCheck
    @Override
    @CrossTenant
    @Transactional
    public boolean reinstate(Long accountId) {
        UserAccount account = accountId == null ? null : this.getById(accountId).orElse(null);
        if (account == null || account.getStatus() != AccountStatus.DEACTIVATED) {
            return false;
        }
        if (account.getConsultantId() != null) {
            throw new BusinessException(CONSULTANT_REOPENS_BY_GRANT);
        }
        AccountStatus closedWith = account.getClosedStatus();
        boolean toInvite = closedWith == null || CONTACTS_EDITABLE.contains(closedWith);
        // Awaiting an invitation, the contacts are the employee record's, as for a re-hire: HR may have
        // corrected it since. A joined account's are its holder's, and come back as they left.
        String email = this.takenBack(account, toInvite
                ? StringUtils.defaultIfBlank(this.archiveWorkContacts(accountId).email(), account.getPreviousEmail())
                : account.getPreviousEmail(), "email");
        String mobile = this.takenBack(account, toInvite
                ? StringUtils.defaultIfBlank(this.archivePersonalMobile(accountId), account.getPreviousMobile())
                : account.getPreviousMobile(), "mobile");
        if (!toInvite && email == null && mobile == null && !this.signsInWithPassword(account)) {
            // Nothing a code could go to and no password: Active, it would be an account nobody can enter and
            // nothing says so. Pending, HR sees it wants a contact and an invitation.
            log.warn("Account {} comes back awaiting an invitation: neither its email nor its mobile could be"
                    + " given back, and it has no password", account.getId());
            toInvite = true;
        }
        AccountStatus reopened = toInvite ? AccountStatus.PENDING : closedWith;
        if (toInvite) {
            // Joined or not, they accept an invitation to come in: nothing signs them in before it.
            account.setActivationTime(null);
            credentialService.clearPassword(account.getId());
        }
        account.setEmail(email);
        account.setMobile(mobile);
        // Given back or not, what it closed with is done with: left on an open account, a later close
        // that had no email of its own would keep this one, and a later undoing would restore it.
        account.setPreviousEmail(null);
        account.setPreviousMobile(null);
        account.setClosedStatus(null);
        account.setStatus(reopened);
        this.updateOne(account, false);
        // Logged once the caller's transaction commits: the log keeps its own transaction, and would go on
        // saying the account came back after the undoing it is part of was rolled back.
        String restoredEmail = email;
        boolean passwordGone = toInvite;
        AfterCommit.run("security log of a reinstated account", () -> {
            if (restoredEmail != null) {
                UserSecurityLog restored = securityLog.entry(SecurityAction.ENTERPRISE_EMAIL_CHANGED,
                        SecurityLogSource.SYSTEM, account);
                restored.setNewValue(ContactMasking.email(restoredEmail));
                restored.setReason(REINSTATED);
                securityLog.record(restored);
            }
            // A status change, whatever it returns to: back to Frozen is the freeze standing, not a new one.
            UserSecurityLog back = securityLog.entry(SecurityAction.STATUS_CHANGED, SecurityLogSource.SYSTEM, account);
            back.setOldValue(AccountStatus.DEACTIVATED.name());
            back.setNewValue(reopened.name());
            back.setReason(passwordGone ? REINSTATED_TO_INVITE : REINSTATED);
            securityLog.record(back);
        });
        log.info("Account {} reinstated as {}.", account.getId(), reopened);
        return true;
    }

    /** Why the security log says an account came back with no password, to be invited. */
    static final String REINSTATED_TO_INVITE = "Reinstated, to be invited";

    /** Whether the account can be entered with a password: it has a user name and one is set. */
    private boolean signsInWithPassword(UserAccount account) {
        return StringUtils.isNotBlank(account.getUsername()) && credentialService.hasPassword(account.getId());
    }

    /**
     * The contact to give back, or null: when there is none, when another account of the tenant has it now,
     * or when it is a mobile the account could not be saved with — one stored before numbers were held to
     * E.164, which the write would refuse, and the whole undoing with it.
     */
    private String takenBack(UserAccount account, String contact, String kind) {
        String wanted = workContact(contact);
        if (wanted == null) {
            return null;
        }
        if ("mobile".equals(kind)) {
            String canonical = PhoneUtils.canonical(wanted);
            if (!PhoneUtils.isE164(canonical) || !PhoneUtils.hasDigitsOfItsCountry(canonical)) {
                log.warn("Account {} reopened without its mobile: it is not a number a code can be sent to",
                        account.getId());
                return null;
            }
            wanted = canonical;
        }
        if (this.contactHolderInTenant(account.getTenantId(), wanted, account.getId()).isPresent()) {
            log.warn("Account {} reopened without its {}: another account took it", account.getId(), kind);
            return null;
        }
        return wanted;
    }

    @Override
    @CrossTenant
    @SkipPermissionCheck
    @Transactional
    public void changeMobile(Long accountId, String mobile) {
        String wanted = LoginIdentifiers.normalize(mobile);
        Assert.notNull(wanted, "A mobile number is required.");
        UserAccount account = this.getById(accountId).orElseThrow(() -> new BusinessException("User not found."));
        account.setMobile(wanted);
        // The whole loaded row, written null-preserving.
        acrossTenants(() -> this.updateOne(account, false));
        // A consultant's accounts are one identity: the profile and the others follow. Nothing
        // else does — an employee record keeps the contacts HR entered on it.
        consultantService.adoptMobile(accountId, wanted);
    }

    @Override
    @CrossTenant
    @SkipPermissionCheck
    @Transactional
    public void changeEmail(Long accountId, String email) {
        String wanted = workContact(email);
        Assert.notNull(wanted, "An email is required.");
        UserAccount account = this.getById(accountId).orElseThrow(() -> new BusinessException("User not found."));
        account.setEmail(wanted);
        acrossTenants(() -> this.updateOne(account, false));
        consultantService.adoptEmail(accountId, wanted);
    }

    @Override
    @CrossTenant
    @SkipPermissionCheck
    public List<UserAccount> listJoinedElsewhere(UserAccount account, String identifier) {
        return this.listRegisteredWith(identifier).stream()
                .filter(other -> !Objects.equals(other.getId(), account.getId())
                        && !Objects.equals(other.getTenantId(), account.getTenantId()))
                .filter(other -> JOINED_STATUSES.contains(other.getStatus()))
                // A consultant's other consultant accounts are not asked about: they are one
                // identity and always change together (ConsultantService.adoptMobile / adoptEmail).
                .filter(other -> account.getConsultantId() == null
                        || !Objects.equals(other.getConsultantId(), account.getConsultantId()))
                .toList();
    }

    /** A joined account's mobile was reset. */
    static final String TEMPLATE_RESET_USER = "user.reset-user";
    /** A joined account's email was reset. */
    static final String TEMPLATE_EMAIL_CHANGED = "user.enterprise-email-changed";

    /**
     * Update Login Contacts: replace a joined account's mobile and email with the personal mobile and the Work
     * Email on the employee record, for a holder who can no longer get a code at what the account
     * has.
     *
     * <p>This account alone. It stays joined: the password and the status are untouched. The
     * employee record is not written: it already holds the values, it is where they came from. A
     * value the record does not have leaves the account's as it is.
     */
    @SkipPermissionCheck
    @CrossTenant
    @Override
    @Transactional
    public void resetWorkContacts(Long userId, String reason) {
        Assert.notNull(userId, "userId is required");
        Assert.notBlank(reason, "A reason is required: record how the employee's identity was verified.");
        UserAccount account = this.getById(userId)
                .orElseThrow(() -> new BusinessException("User not found."));
        if (!JOINED_STATUSES.contains(account.getStatus())) {
            throw new BusinessException("Only an account the employee has joined can be reset.");
        }
        administrators.requireAdministratorFor(account, "reset");
        // Read from the employee record, never from the caller: the values cannot be whatever a
        // client chose to post, and it is the record HR has just corrected.
        String newMobile = LoginIdentifiers.normalize(this.archivePersonalMobile(userId));
        String newEmail = StringUtils.lowerCase(workContact(this.archiveWorkContacts(userId).email()));
        if (newMobile == null && newEmail == null) {
            throw new BusinessException("This employee's record has no personal mobile and no Work Email "
                    + "— add them there first, then reset.");
        }
        String oldMobile = account.getMobile();
        String oldEmail = account.getEmail();
        boolean mobileChanges = newMobile != null && !newMobile.equals(LoginIdentifiers.normalize(oldMobile));
        boolean emailChanges = newEmail != null && !newEmail.equalsIgnoreCase(StringUtils.trimToEmpty(oldEmail));
        if (!mobileChanges && !emailChanges) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.CONTACTS_UNCHANGED,
                    "No change to the login mobile or email. Update the employee profile first.");
        }
        // Another account of this tenant signs in with it. The same value in another tenant is
        // another account, and no obstacle. Whose it is is said: the caller administers this tenant's
        // accounts and can look the holder up anyway, and without the name has to.
        if (mobileChanges) {
            this.contactHolderInTenant(account.getTenantId(), newMobile, userId).ifPresent(holder -> {
                throw AccountErrorCodes.refusal(AccountErrorCodes.MOBILE_TAKEN,
                        "This mobile number is already linked to " + this.holderLabel(holder) + ".");
            });
        }
        if (emailChanges) {
            this.contactHolderInTenant(account.getTenantId(), newEmail, userId).ifPresent(holder -> {
                throw AccountErrorCodes.refusal(AccountErrorCodes.EMAIL_TAKEN,
                        "This email is already linked to " + this.holderLabel(holder) + ".");
            });
        }
        if (mobileChanges) {
            this.changeMobile(userId, newMobile);
        }
        if (emailChanges) {
            this.changeEmail(userId, newEmail);
        }
        // Every device signed into this account: whoever holds the old mobile or email may be among
        // them. And no device keeps receiving its notifications.
        sessionService.revokeAccount(userId, null, SessionRevokeReason.RESET_USER);
        if (pushDeviceService != null) {
            pushDeviceService.unregisterAccount(account.getId());
        }

        // Each OLD address is told (it may be lost, but if not, the person learns of it), never a
        // new one: if this reset was not the holder's own doing, the message reaches where they can
        // still read it. One notice per address — the one about that address when it changed,
        // otherwise the one about the other — and a failed send does not undo the reset, it is
        // recorded with it. A platform notice: the platform's template through the platform's
        // servers, so a company can neither rewrite nor swallow the warning that its HR changed
        // someone's login. Sent in the account's company all the same: filed under it and counted
        // against its quota. The new values are masked, for the same reason.
        Long tenantId = account.getTenantId();
        ResetUserVariables mobileNotice = mobileChanges ? new ResetUserVariables(this.noticeNameOf(account),
                this.companyNameOf(tenantId), StringUtils.defaultString(mobileFormat.mask(newMobile)),
                this.noticeTimeOf(account)) : null;
        EnterpriseEmailChangedVariables emailNotice = emailChanges ? new EnterpriseEmailChangedVariables(
                this.noticeNameOf(account), this.companyNameOf(tenantId),
                StringUtils.defaultString(ContactMasking.email(newEmail)), this.noticeTimeOf(account)) : null;
        String smsResult = null;
        if (StringUtils.isNotBlank(oldMobile)) {
            smsResult = this.remind(tenantId, () -> messageService.sendSms(mobileNotice != null
                    ? SendSmsDTO.ofTemplate(oldMobile, TEMPLATE_RESET_USER, mobileNotice, MessageScope.PLATFORM)
                    : SendSmsDTO.ofTemplate(oldMobile, TEMPLATE_EMAIL_CHANGED, emailNotice, MessageScope.PLATFORM)));
        }
        String mailResult = null;
        if (StringUtils.isNotBlank(oldEmail)) {
            mailResult = this.remind(tenantId, () -> messageService.sendMail(emailNotice != null
                    ? SendMailDTO.ofTemplate(List.of(oldEmail), TEMPLATE_EMAIL_CHANGED, emailNotice, MessageScope.PLATFORM)
                    : SendMailDTO.ofTemplate(List.of(oldEmail), TEMPLATE_RESET_USER, mobileNotice, MessageScope.PLATFORM)));
        }
        // One row per value reset, each with its own old and new value and the reminders sent.
        if (mobileChanges) {
            this.logReset(account, reason, mobileFormat.mask(oldMobile), mobileFormat.mask(newMobile), smsResult,
                    emailChanges ? null : mailResult);
        }
        if (emailChanges) {
            this.logReset(account, reason, ContactMasking.email(oldEmail), ContactMasking.email(newEmail),
                    mobileChanges ? null : smsResult, mailResult);
        }
        log.info("Contacts of account {} reset (mobile: {}, email: {}). Reason: {}", userId, mobileChanges,
                emailChanges, reason);
    }

    /**
     * How an administrator is told whose account already has a contact: the name and the Employee ID
     * ({@code Grace Hopper (E0042)}), whichever of the two there is, else "another account". A
     * consultant's account is not an employee of the tenant and is not named.
     */
    private String holderLabel(UserAccount holder) {
        if (holder.getConsultantId() != null) {
            return "another account";
        }
        String name = StringUtils.trimToNull(this.noticeNameOf(holder));
        String code = StringUtils.trimToNull(holder.getUsername());
        if (name == null) {
            return code == null ? "another account" : "the account " + code;
        }
        return code == null ? name : name + " (" + code + ")";
    }

    private void logReset(UserAccount account, String reason, String oldValue, String newValue, String smsResult,
                          String mailResult) {
        List<String> channels = new ArrayList<>();
        List<String> results = new ArrayList<>();
        if (smsResult != null) {
            channels.add("sms");
            results.add("sms:" + smsResult);
        }
        if (mailResult != null) {
            channels.add("email");
            results.add("email:" + mailResult);
        }
        UserSecurityLog row = securityLog.entry(SecurityAction.RESET_USER, SecurityLogSource.USER_ACCOUNTS, account);
        row.setReason(reason.trim());
        row.setOldValue(oldValue);
        row.setNewValue(newValue);
        row.setReminderChannels(String.join(",", channels));
        row.setReminderResult(String.join(",", results));
        securityLog.record(row);
    }

    @SkipPermissionCheck
    @CrossTenant
    @Override
    public String inviteContactsRefusal(Long accountId, InviteContacts contacts) {
        UserAccount account = accountId == null ? null : this.getById(accountId).orElse(null);
        InviteContactChange change = InviteContactChange.of(account, contacts);
        if (!change.any()) {
            return null;
        }
        String refusal = administrators.administratorRefusal(account, CHANGE_CONTACTS);
        if (refusal != null) {
            return refusal;
        }
        // This tenant only: the same address in another tenant is another account.
        return change.emailChanges() && change.email() != null
                && this.contactHolderInTenant(account.getTenantId(), change.email(), accountId).isPresent()
                ? EMAIL_USED : null;
    }

    @SkipPermissionCheck
    @CrossTenant
    @Override
    @Transactional
    public void syncInviteContacts(Long accountId, InviteContacts contacts) {
        UserAccount account = accountId == null ? null : this.getById(accountId).orElse(null);
        InviteContactChange change = InviteContactChange.of(account, contacts);
        if (!change.any()) {
            return;
        }
        String refusal = this.inviteContactsRefusal(accountId, contacts);
        if (refusal != null) {
            throw EMAIL_USED.equals(refusal)
                    ? AccountErrorCodes.refusal(AccountErrorCodes.EMAIL_TAKEN, refusal)
                    : new BusinessException(refusal);
        }
        if (change.emailChanges()) {
            account.setEmail(change.email());
        }
        if (change.mobileChanges()) {
            account.setMobile(change.mobile());
        }
        // One write for both: an administrator's account must keep a contact (TenantAdminContactValidator),
        // and a save that clears the email and fills in the mobile has one throughout.
        this.updateOne(account, false);
        this.revokeLinksAfterContactChange(account.getId());
    }

    /**
     * The links still out for a not-joined account die when its mobile or email moves: each was sent
     * to, or copied for, what the account had then. Left alive, a link mailed to an address since
     * cleared would turn into "set a password and you are in" once the account has nothing a code
     * can reach. The account stays as it was (Invited stays Invited): Resend, or Copy Invitation
     * Link, issues the next one, to where the account points now.
     */
    private void revokeLinksAfterContactChange(Long accountId) {
        invitationService.revokeOutstandingLinks(accountId);
    }

    /** Finishes "Only a tenant administrator can …" for a move of where the invitation goes. */
    private static final String CHANGE_CONTACTS = "change the mobile or email of";

    /**
     * What an employee record's save would change on the account that follows it: nothing on an
     * account somebody has joined, and nothing for a value the account already has.
     */
    private record InviteContactChange(boolean emailChanges, String email, boolean mobileChanges, String mobile) {

        static InviteContactChange of(UserAccount account, InviteContacts contacts) {
            if (account == null || contacts == null || !CONTACTS_EDITABLE.contains(account.getStatus())) {
                return new InviteContactChange(false, null, false, null);
            }
            String email = workContact(contacts.email());
            String mobile = workContact(contacts.mobile());
            return new InviteContactChange(
                    contacts.emailSent() && !Objects.equals(StringUtils.lowerCase(email),
                            StringUtils.lowerCase(account.getEmail())),
                    email,
                    contacts.mobileSent() && !Objects.equals(LoginIdentifiers.normalize(mobile),
                            LoginIdentifiers.normalize(account.getMobile())),
                    mobile);
        }

        boolean any() {
            return emailChanges || mobileChanges;
        }
    }

    @SkipPermissionCheck
    @CrossTenant
    @Override
    @Transactional
    public void syncNames(Long accountId, String username, String fullName) {
        UserAccount account = accountId == null ? null : this.getById(accountId).orElse(null);
        if (account == null || account.getConsultantId() != null) {
            return;
        }
        String name = StringUtils.trimToNull(username);
        String shown = StringUtils.trimToNull(fullName);
        boolean renamed = name != null && !name.equals(account.getUsername());
        boolean reshown = shown != null && !shown.equals(account.getPreferredName());
        if (!renamed && !reshown) {
            return;
        }
        if (renamed) {
            if (this.usernameHolder(account.getTenantId(), name, accountId).isPresent()) {
                throw new BusinessException("User name already exists: " + name);
            }
            log.info("Account {}: user name {} becomes {}.", accountId, account.getUsername(), name);
            account.setUsername(name);
        }
        if (reshown) {
            account.setPreferredName(shown);
        }
        this.updateOne(account, false);
    }

    /**
     * Drop the push registrations of an account that can no longer be entered: a device that never
     * asks again would otherwise go on receiving the company's notifications. Once the freeze or
     * closure commits, and never at its expense — a registry that fails leaves a device notified a
     * while longer, not an account left open.
     */
    private void unregisterDevices(Long accountId) {
        if (pushDeviceService != null && accountId != null) {
            AfterCommit.run("Dropping the push devices of account " + accountId,
                    () -> pushDeviceService.unregisterAccount(accountId));
        }
    }

    /** A status change, in the security log. */
    private void logStatusChange(UserAccount account, AccountStatus from, AccountStatus to,
                                 SecurityLogSource source, String reason) {
        SecurityAction action = to == AccountStatus.FROZEN ? SecurityAction.FROZEN
                : from == AccountStatus.FROZEN && to == AccountStatus.ACTIVE ? SecurityAction.UNFROZEN
                : SecurityAction.STATUS_CHANGED;
        UserSecurityLog row = securityLog.entry(action, source, account);
        row.setOldValue(from == null ? null : from.name());
        row.setNewValue(to.name());
        row.setReason(reason);
        securityLog.record(row);
    }

    /** The company a notice names: the tenant's display name, empty when it cannot be read. */
    private String companyNameOf(Long tenantId) {
        if (tenantId == null || tenantInfoService == null) {
            return "";
        }
        return StringUtils.defaultString(tenantInfoService.getTenantName(tenantId));
    }

    /**
     * How a security notice prints when the change was made: {@code 2026-11-12 13:00 (GMT+8)}. The
     * offset goes with it — the reader may be elsewhere than the clock it was read from — and as an
     * offset rather than a zone's abbreviation, which names more than one zone.
     */
    private static final DateTimeFormatter NOTICE_TIME = DateTimeFormatter.ofPattern(
            TimeConstant.DATE_FORMAT + " " + TimeConstant.SIMPLE_TIME_FORMAT + " '('O')'", Locale.ENGLISH);

    /**
     * Now, as a security notice about this account prints it — to the minute, in the time zone of the
     * legal entity on the employee record, with that zone's offset: the notice tells the person when
     * to look back to, on the clock they work by, and seconds only make it read like a log line.
     */
    @Override
    public String noticeTimeOf(UserAccount account) {
        return ZonedDateTime.now(this.noticeZoneOf(account)).format(NOTICE_TIME);
    }

    /**
     * The legal entity's zone ({@link CompanyClock}: the company's own, else the tenant's default); the
     * server's when the account has no employee record, its record names no legal entity, or the zone
     * cannot be read.
     */
    private ZoneId noticeZoneOf(UserAccount account) {
        Long companyId = companyClock == null ? null : this.archiveCompanyId(account.getId());
        if (companyId == null) {
            return ZoneId.systemDefault();
        }
        try {
            // In the account's own tenant: the tenant default the clock falls back to is that company's
            // tenant's, not the caller's.
            return account.getTenantId() == null ? companyClock.zoneOf(companyId)
                    : ContextUtils.inTenantContext(account.getTenantId(), () -> companyClock.zoneOf(companyId));
        } catch (RuntimeException e) {
            log.warn("Time zone of company {} unreadable for a notice to account {}", companyId, account.getId(), e);
            return ZoneId.systemDefault();
        }
    }

    /**
     * Send a reminder in the account's tenant — its template, its send records — whoever makes the
     * change; "sent" or "failed". Never fails the change it reports on.
     */
    private String remind(Long tenantId, Runnable send) {
        try {
            ContextUtils.inTenantContext(tenantId, send);
            return "sent";
        } catch (RuntimeException e) {
            log.error("Reminder could not be sent: {}", e.getMessage());
            return "failed";
        }
    }

    /**
     * <p>The tenant is filtered EXPLICITLY rather than left to the ORM's ambient stamp. This class
     * carries {@code @CrossTenant} on the credential lookups, and {@code UserAccountController}
     * sets the flag for a platform super-admin working a roster that spans tenants — while it is
     * set the ORM skips tenant filtering entirely, so an ambient-scoped query here would quietly
     * widen back into the cross-tenant check this narrows.
     *
     * <p>A contact is looked for under BOTH columns: HR moving an address between the email and
     * mobile fields of two accounts is the same collision, and checking only the matching column
     * would let the write reach the index instead.
     */
    @SkipPermissionCheck
    @CrossTenant
    @Override
    public Optional<UserAccount> findContactHolderInTenant(String contact, Long exceptAccountId) {
        Long tenantId = ContextHolder.getContext() == null ? null : ContextHolder.getContext().getTenantId();
        return this.contactHolderInTenant(tenantId, contact, exceptAccountId);
    }

    /**
     * The tenant-explicit form of {@link #findContactHolderInTenant}, for a caller holding a row
     * whose tenant is not the ambient one (re-hire from a roster spanning tenants). Same question,
     * asked of the company the ROW belongs to rather than the company the operator is working in.
     */
    @SkipPermissionCheck
    @CrossTenant
    @Override
    public Optional<UserAccount> findContactHolderInTenant(Long tenantId, String contact, Long exceptAccountId) {
        return this.contactHolderInTenant(tenantId, contact, exceptAccountId);
    }

    private Optional<UserAccount> contactHolderInTenant(Long tenantId, String contact, Long exceptAccountId) {
        // Trimmed to the form the columns hold (workContact); an email is matched case aside in
        // contactHolder.
        List<String> spellings = LoginIdentifiers.workContactSpellings(contact);
        if (spellings.isEmpty()) {
            return Optional.empty();
        }
        return Stream.of(
                        this.contactHolder(tenantId, UserAccount::getEmail, spellings),
                        this.contactHolder(tenantId, UserAccount::getMobile, spellings))
                .flatMap(Optional::stream)
                .filter(other -> exceptAccountId == null || !other.getId().equals(exceptAccountId))
                .findFirst();
    }

    @SkipPermissionCheck
    @Override
    public WorkContacts archiveWorkContacts(Long userId) {
        // No Employee model at all (a deployment that is not an HR one) → nothing to follow.
        if (userId == null || !ModelManager.existModel(ARCHIVE_MODEL)) {
            return WorkContacts.none();
        }
        // Read past row scope on purpose: what is being read is the contact detail of the very
        // account the caller is already operating on, resolved from its id — not a search. A role
        // that may reset an account but holds nothing on Employee would otherwise see two blanks
        // and be told the record has no contacts.
        Context ctx = ContextHolder.existContext() ? ContextHolder.getContext() : null;
        boolean previous = ctx != null && ctx.isSkipPermissionCheck();
        if (ctx != null) {
            ctx.setSkipPermissionCheck(true);
        }
        try {
            Map<String, Object> row = modelService.searchOne(ARCHIVE_MODEL,
                    new FlexQuery(new Filters().eq(ARCHIVE_USER_FIELD, userId))).orElse(null);
            if (row == null) {
                return WorkContacts.none();
            }
            return new WorkContacts(
                    StringUtils.trimToNull(asString(row.get(ARCHIVE_EMAIL_FIELD))),
                    StringUtils.trimToNull(asString(row.get(ARCHIVE_MOBILE_FIELD))));
        } catch (Throwable t) {
            // Degrade to "no record" rather than failing the operation that asked: the caller
            // refuses on its own when there is nothing to reach the person on, with a message that
            // says so, which is a better answer than a stack trace about a model they never named.
            log.warn("Employee read failed while resolving work contacts for account {}; "
                    + "treating as no employee record", userId, t);
            return WorkContacts.none();
        } finally {
            if (ctx != null) {
                ctx.setSkipPermissionCheck(previous);
            }
        }
    }

    @SkipPermissionCheck
    @Override
    public WorkContacts archiveContactsForAccount(Long userId) {
        UserAccount account = userId == null ? null : this.getById(userId).orElse(null);
        return this.archiveWorkContacts(userId).withAccount(this.archivePersonalMobile(userId),
                account == null ? null : account.getMobile(), account == null ? null : account.getEmail());
    }

    @SkipPermissionCheck
    @Override
    public String archivePersonalMobile(Long userId) {
        if (userId == null || !ModelManager.existModel(ARCHIVE_MODEL) || !ModelManager.existModel(ARCHIVE_PROFILE_MODEL)) {
            return null;
        }
        // Past row scope for the reason archiveWorkContacts gives: the caller is already operating on
        // this account, and this resolves its own record rather than searching.
        Context ctx = ContextHolder.existContext() ? ContextHolder.getContext() : null;
        boolean previous = ctx != null && ctx.isSkipPermissionCheck();
        if (ctx != null) {
            ctx.setSkipPermissionCheck(true);
        }
        try {
            Object profileId = modelService.searchOne(ARCHIVE_MODEL, new FlexQuery(
                            List.of("id", ARCHIVE_PROFILE_FIELD), new Filters().eq(ARCHIVE_USER_FIELD, userId)))
                    .map(row -> row.get(ARCHIVE_PROFILE_FIELD)).orElse(null);
            if (profileId == null) {
                return null;
            }
            Object id = profileId instanceof Map<?, ?> ref ? ref.get("id") : profileId;
            return modelService.searchOne(ARCHIVE_PROFILE_MODEL, new FlexQuery(
                            List.of("id", ARCHIVE_PERSONAL_MOBILE_FIELD), new Filters().eq("id", id)))
                    .map(row -> StringUtils.trimToNull(asString(row.get(ARCHIVE_PERSONAL_MOBILE_FIELD))))
                    .orElse(null);
        } catch (RuntimeException e) {
            log.warn("Employee profile read failed while resolving the personal mobile of account {}", userId, e);
            return null;
        } finally {
            if (ctx != null) {
                ctx.setSkipPermissionCheck(previous);
            }
        }
    }

    @SkipPermissionCheck
    @Override
    public String noticeNameOf(UserAccount account) {
        if (account == null) {
            return "";
        }
        String name = this.archiveFullName(account.getId());
        if (StringUtils.isBlank(name)) {
            name = account.getPreferredName();
        }
        return StringUtils.defaultString(StringUtils.trimToNull(name));
    }

    /** The full name on the employee record behind this account, or null when there is no record. */
    private String archiveFullName(Long userId) {
        return StringUtils.trimToNull(asString(this.archiveField(userId, ARCHIVE_NAME_FIELD)));
    }

    /** The legal entity on the employee record behind this account, or null when there is no record. */
    private Long archiveCompanyId(Long userId) {
        Object value = this.archiveField(userId, ARCHIVE_COMPANY_FIELD);
        Object id = value instanceof Map<?, ?> ref ? ref.get("id") : value;
        if (id instanceof Number number) {
            return number.longValue();
        }
        try {
            return id == null ? null : Long.valueOf(id.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * One field of the employee record behind this account, or null when there is no record or it cannot
     * be read: what asks for it is a notice, which still goes out with the next value in line.
     */
    private Object archiveField(Long userId, String field) {
        if (userId == null || !ModelManager.existModel(ARCHIVE_MODEL)) {
            return null;
        }
        // Past row scope for the reason archiveWorkContacts gives: this resolves the record of the
        // account being acted on, not a search.
        Context ctx = ContextHolder.existContext() ? ContextHolder.getContext() : null;
        boolean previous = ctx != null && ctx.isSkipPermissionCheck();
        if (ctx != null) {
            ctx.setSkipPermissionCheck(true);
        }
        try {
            return modelService.searchOne(ARCHIVE_MODEL, new FlexQuery(
                            List.of("id", field), new Filters().eq(ARCHIVE_USER_FIELD, userId)))
                    .map(row -> row.get(field))
                    .orElse(null);
        } catch (RuntimeException e) {
            log.warn("Employee read failed while resolving {} of account {}", field, userId, e);
            return null;
        } finally {
            if (ctx != null) {
                ctx.setSkipPermissionCheck(previous);
            }
        }
    }

    private static String asString(Object value) {
        return value == null ? null : value.toString();
    }

    private Optional<UserAccount> contactHolder(Long tenantId, SFunction<UserAccount, String> field, List<String> spellings) {
        if (spellings.size() == 1 && spellings.getFirst().contains("@")) {
            // An email, compared case aside: a plain equality is case-sensitive on PostgreSQL, and
            // "Ada@acme.com" and "ada@acme.com" are one mailbox.
            String email = spellings.getFirst();
            return this.searchList(inTenant(new Filters().startWith(field, likeLiteral(email)), tenantId)).stream()
                    .filter(account -> email.equalsIgnoreCase(StringUtils.trim(field.apply(account))))
                    .findFirst();
        }
        return this.searchList(inTenant(contactFilter(field, spellings), tenantId)).stream().findFirst();
    }

    /**
     * The filter narrowed to one tenant's accounts. A deployment without tenants is one scope and its
     * accounts carry no tenant, so there it is left as it is — as the model layer leaves every query.
     */
    private static Filters inTenant(Filters filters, Long tenantId) {
        return tenantId == null ? filters : filters.and(new Filters().eq(UserAccount::getTenantId, tenantId));
    }

    /**
     * The equality on a work-contact column, asked under every spelling the value may be stored in.
     *
     * <p>Rows written before the separator fold hold a mobile as HR typed it ("+65 9123-4567"), and
     * no migration rewrites them. One collapsed spelling would miss those rows on exactly the
     * questions these columns answer — is this number shared, does this tenant already hold it —
     * so a mobile is asked for as a set (LoginIdentifiers.workContactSpellings); an email has one
     * spelling and stays an exact match.
     */
    private static Filters contactFilter(SFunction<UserAccount, ?> field, List<String> spellings) {
        return spellings.size() == 1
                ? new Filters().eq(field, spellings.getFirst())
                : new Filters().in(field, spellings);
    }

    /** The two account fields a verification code is sent to. */
    private static final String EMAIL_FIELD = "email";
    private static final String MOBILE_FIELD = "mobile";

    /** Contacts an account form may still edit: nobody has accepted the account yet. */
    private static final Set<AccountStatus> CONTACTS_EDITABLE = EnumSet.of(AccountStatus.PENDING, AccountStatus.INVITED);

    static final String RESET_INSTEAD = "This account is already in use. Its mobile and email are its "
            + "holder's to change — or use Update Login Contacts.";

    @Override
    @Transactional
    public <T> T updateKeepingJoinedContacts(List<Map<String, Object>> rows, Supplier<T> write) {
        List<Long> moved = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            if (row.containsKey(EMAIL_FIELD) || row.containsKey(MOBILE_FIELD)) {
                Long changed = this.refuseJoinedContactEdit(row);
                if (changed != null) {
                    moved.add(changed);
                }
            }
            // Stored as every other write stores it, so the unique index catches the same mailbox in
            // another case.
            if (row.get(EMAIL_FIELD) instanceof String email) {
                row.put(EMAIL_FIELD, workContact(email));
            }
        }
        T result = write.get();
        // After the write, and in its transaction: a write that is refused revokes nothing.
        moved.forEach(this::revokeLinksAfterContactChange);
        return result;
    }

    /**
     * One row's share of {@link #updateKeepingJoinedContacts}: a joined account's email and mobile
     * are what its holder signs in with, and an account form must not move them, silently, to
     * whatever was typed — a code would then open the account wherever it lands.
     *
     * @return the id of a not-joined account whose mobile or email this row moves; null when it moves neither
     */
    private Long refuseJoinedContactEdit(Map<String, Object> row) {
        Long id = row.get("id") instanceof Number number ? number.longValue() : null;
        UserAccount account = id == null ? null : this.getById(id).orElse(null);
        if (account == null) {
            return null;     // the write itself rejects a row without an id, or with an unknown one
        }
        boolean changed = row.containsKey(EMAIL_FIELD) && !sameContact(account.getEmail(), (String) row.get(EMAIL_FIELD))
                || row.containsKey(MOBILE_FIELD) && !sameContact(account.getMobile(), (String) row.get(MOBILE_FIELD));
        if (changed && !CONTACTS_EDITABLE.contains(account.getStatus())) {
            throw new BusinessException(RESET_INSTEAD);
        }
        // Not joined yet: the invitation goes wherever these point, so on an administrator's account
        // they are an administrator's to move.
        if (changed) {
            administrators.requireAdministratorFor(account, CHANGE_CONTACTS);
        }
        return changed ? id : null;
    }

    private static boolean sameContact(String stored, String incoming) {
        return Objects.equals(LoginIdentifiers.normalize(stored), LoginIdentifiers.normalize(incoming));
    }

    /**
     * Reopen an already-loaded closed account, checked and written within ITS tenant — the row's,
     * not the operator's: {@link #rehire} holds a row that may belong to another tenant than the
     * ambient one.
     *
     * <p>The one path every re-hire shares, so the rules cannot drift between them: the names it is
     * given must be free in that tenant, exactly as for a new account.
     *
     * @param username the user name to sign in with; blank keeps the one the account has
     * @param fullName the name to show; blank keeps the one the account has
     */
    private UserAccount revive(UserAccount account, String username, String email, String mobile, String fullName) {
        Long tenantId = account.getTenantId();
        Assert.notNull(tenantId, "An account must belong to a tenant to be reopened.");
        if (account.getConsultantId() != null) {
            throw new BusinessException(CONSULTANT_REOPENS_BY_GRANT);
        }
        String name = StringUtils.defaultIfBlank(StringUtils.trimToNull(username), account.getUsername());
        String refusal = this.accountRefusal(tenantId, account.getId(), name, email, mobile);
        if (refusal != null) {
            throw new BusinessException(refusal);
        }
        reviveWith(account, name, email, mobile, fullName);
        // Nothing of the previous stint signs anyone in: closing kept the password, for a termination
        // undone.
        credentialService.clearPassword(account.getId());
        // Whatever session still names the account is ended: nobody is in it until they join.
        sessionService.revokeAccount(account.getId(), SessionRevokeReason.ORG_UNAVAILABLE);
        this.logStatusChange(account, AccountStatus.DEACTIVATED, AccountStatus.PENDING,
                SecurityLogSource.EMPLOYEE_PROFILE, null);
        // updateOne(entity, false): reviveWith clears activationTime to null, which the default
        // overload drops — the reopened PENDING row would otherwise keep the previous stint's
        // activation timestamp.
        this.updateOne(account, false);
        log.info("Account {} reopened — reset to PENDING, awaiting a new invitation.", account.getId());
        return account;
    }

    /**
     * Reset a closed account for someone joining again, on an already-loaded row.
     *
     * <p>Nothing from the previous stint may leak into the new one: new contacts, no activation
     * (they must accept a fresh invitation), no roles. The employment history that DOES carry over
     * lives on the employee record.
     */
    void reviveWith(UserAccount account, String username, String email, String mobile, String fullName) {
        account.setEmail(workContact(email));
        account.setPreviousEmail(null);
        account.setMobile(workContact(mobile));
        account.setPreviousMobile(null);
        account.setClosedStatus(null);
        account.setStatus(AccountStatus.PENDING);
        account.setActivationTime(null);
        // Where this stint starts: what was sent before it, the earlier one's invitations, says nothing
        // about whether this one has been invited.
        account.setReopenedTime(LocalDateTime.now());
        account.setUsername(StringUtils.trimToNull(username));
        account.setPreferredName(displayName(StringUtils.defaultIfBlank(fullName, account.getPreferredName()),
                username, email, mobile));
        clearRoleGrants(account);
    }

    /**
     * Drop every role grant held by an account.
     *
     * <p>Both the {@code roles} field and the {@code UserRoleRel} rows: the former is what the UI
     * edits, the latter is what the permission snapshot reads, and leaving either behind means
     * "no roles" in one place and live grants in the other.
     */
    private void clearRoleGrants(UserAccount account) {
        roleRelService.deleteByFilters(new Filters().eq("userId", account.getId()));
        if (account.getRoles() != null && !account.getRoles().isEmpty()) {
            account.setRoles(List.of());
        }
    }

    @Override
    @Transactional
    public void changeMyPassword(String currentPassword, String newPassword) {
        Assert.notBlank(currentPassword, "Old password cannot be empty.");
        Assert.notBlank(newPassword, "New password cannot be empty.");
        // Strength is enforced inside credentialService.setPassword, the choke point every
        // password write passes through — not repeated here.

        Long userId = ContextHolder.getContext().getUserId();
        Assert.notNull(userId, "Cannot change password without logged-in user context.");

        UserAccount user = this.getMyOwnAccount(userId).orElseThrow(() -> new BusinessException("Current user not found."));
        this.requireOwnPasswordAllowed(user);
        // The same lock and counter as signing in: a signed-in session is not a place to guess the
        // password without limit.
        CurrentPasswordCheck.require(credentialService, loginHistory, user, currentPassword,
                "Incorrect old password.");
        if (credentialService.findByAccount(userId)
                .filter(credential -> credentialService.matchesPassword(credential, newPassword)).isPresent()) {
            throw new BusinessException("New password cannot be the same as the old password.");
        }
        credentialService.setPassword(user, newPassword);
        // Every other device signed into this account is signed out; this one stays.
        sessionService.revokeAccount(userId, sessionService.currentSessionId(),
                SessionRevokeReason.KICKED_BY_OTHER_DEVICE);
        // Proved with the current password, not a code: both the mobile and the email are told.
        passwordNotices.afterCommit(user, securityLog.entry(SecurityAction.PASSWORD_CHANGED,
                ClientInfo.current().isApp() ? SecurityLogSource.APP : SecurityLogSource.WEB, user), null);
        log.info("User ID {} changed their password successfully.", userId);
    }

    /** Refuses the accounts whose holders do not set or change a password themselves. */
    private void requireOwnPasswordAllowed(UserAccount account) {
        if (!administrators.ownPasswordAllowed(account, credentialService.hasPassword(account.getId()))) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_LOGIN_NOT_ALLOWED,
                    "This account signs in with a verification code and has no password to change.");
        }
    }

    @Override
    public Optional<UserAccount> getMyOwnAccount(Long userId) {
        if (userId == null) {
            return Optional.empty();
        }
        Context context = ContextHolder.cloneContext();
        context.setSkipPermissionCheck(true);
        return ContextHolder.callWith(context, () -> this.getById(userId));
    }

    @Override
    @Transactional
    public void freezeAccount(Long userId, String reason) {
        UserAccount user = this.getById(userId).orElseThrow(() -> new BusinessException("User not found."));
        if (user.getStatus() == AccountStatus.FROZEN) {
            return;   // idempotent: an HR workflow may legitimately fire twice
        }
        if (user.getStatus() != AccountStatus.ACTIVE && user.getStatus() != AccountStatus.LOCKED) {
            throw new BusinessException("Only an active account can be frozen.");
        }
        // Clear the password lock on the way through. Leaving it would mean that lifting the freeze hands back an account the lockout
        // still refuses, and the administrator who lifted it cannot see why.
        credentialService.findByAccount(user.getId()).ifPresent(credential -> {
            if (credential.getPasswordLockedUntil() != null) {
                credentialService.clearPasswordLock(user.getId());
                loginHistory.record(LoginEvent.UNLOCKED, user.getId(), user.getTenantId(), null, null, null);
            }
        });
        credentialService.clearPasswordFailures(user.getId());
        AccountStatus previous = user.getStatus();
        user.setStatus(AccountStatus.FROZEN);
        this.updateOne(user);
        // Links not yet used die with the freeze, as they do when an account closes. A frozen account
        // refuses them anyway, but left standing they worked again once the freeze was lifted: a
        // Reset Password link handed on before it set a new password after it, with nobody asked.
        invitationService.revokeOutstandingLinks(user.getId());
        this.unregisterDevices(user.getId());
        this.logStatusChange(user, previous, AccountStatus.FROZEN, SecurityLogSource.USER_ACCOUNTS, reason);
        log.info("Account {} frozen. Reason: {}", userId, reason);
    }

    @Override
    @Transactional
    public void unfreezeAccount(Long userId, String reason) {
        UserAccount user = this.getById(userId).orElseThrow(() -> new BusinessException("User not found."));
        if (user.getStatus() != AccountStatus.FROZEN) {
            // Not idempotent-by-silence on purpose: an INVITED or DEACTIVATED account flipped to
            // ACTIVE here would land in a state its own flow never reaches — invited-but-active,
            // or off-boarded-but-active.
            throw new BusinessException("Only a frozen account can be unfrozen.");
        }
        user.setStatus(AccountStatus.ACTIVE);
        this.updateOne(user);
        this.logStatusChange(user, AccountStatus.FROZEN, AccountStatus.ACTIVE, SecurityLogSource.USER_ACCOUNTS, reason);
        log.info("Account {} unfrozen. Reason: {}", userId, reason);
    }

    @Override
    @Transactional
    public void unfreezeAccounts(List<Long> userIds, String reason) {
        Filters filters = new Filters().in(UserAccount::getId, userIds)
                // Bulk path, so the per-row guard above cannot run — the filter carries it instead.
                // Without this a bulk "unfreeze everything selected" would activate invited and
                // off-boarded rows caught in the selection.
                .eq(UserAccount::getStatus, AccountStatus.FROZEN);
        UserAccount updateEntity = new UserAccount();
        updateEntity.setStatus(AccountStatus.ACTIVE);
        this.updateByFilter(filters, updateEntity);
        // updateByFilter bypasses updateOne, so evict here as well — otherwise a bulk-unlocked
        // account stays `active=false` in the cache and every request terminates its session.
        if (userIds != null) {
            userIds.forEach(accountInfoService::evictUserInfo);
        }
    }

    // ── finding the account a sign-in names ──────────────────────────

    @Override
    public Optional<UserAccount> findByUsername(Long tenantId, String username) {
        String name = StringUtils.trimToNull(username);
        if (name == null) {
            return Optional.empty();
        }
        Filters named = new Filters().eq(UserAccount::getUsername, name);
        return acrossTenants(() -> this.searchList(
                        tenantId == null ? named : named.eq(UserAccount::getTenantId, tenantId))).stream()
                .filter(account -> account.getStatus() != AccountStatus.DEACTIVATED)
                .findFirst();
    }

    @Override
    public List<UserAccount> listRegisteredWith(String identifier) {
        return this.registeredWith(null, identifier);
    }

    @Override
    public Optional<UserAccount> findRegisteredInTenant(Long tenantId, String identifier) {
        return this.registeredWith(tenantId, identifier).stream().findFirst();
    }

    /**
     * Accounts whose mobile, or whose email, is this identifier — in one tenant, or in all of them.
     * A number is asked for in every spelling a row may still hold it in.
     */
    private List<UserAccount> registeredWith(Long tenantId, String identifier) {
        String typed = StringUtils.trimToNull(identifier);
        if (typed == null) {
            return List.of();
        }
        Filters base = tenantId == null ? new Filters() : new Filters().eq(UserAccount::getTenantId, tenantId);
        List<UserAccount> found = acrossTenants(() -> typed.contains("@")
                // Case aside: rows written before emails were stored in lowercase keep the case they
                // were typed in, and "Ada@acme.com" and "ada@acme.com" are one mailbox.
                ? this.accountsWithEmail(base, typed)
                : this.searchList(base.in(UserAccount::getMobile, LoginIdentifiers.loginSpellings(typed))));
        // A closed account holds no email or mobile; the filter is for the status alone.
        return found.stream().filter(account -> account.getStatus() != AccountStatus.DEACTIVATED).toList();
    }

    @Override
    public void markEntered(Long accountId) {
        if (accountId == null) {
            return;
        }
        // The one column, straight to the row: nothing a person sees of the account changes, so the
        // cached UserInfo stays.
        UserAccount patch = new UserAccount();
        patch.setId(accountId);
        patch.setLastEnteredTime(LocalDateTime.now());
        try {
            acrossTenants(() -> super.updateOne(patch));
        } catch (RuntimeException e) {
            log.warn("Last-entered time not recorded for account {}: {}", accountId, e.getMessage());
        }
    }
}
