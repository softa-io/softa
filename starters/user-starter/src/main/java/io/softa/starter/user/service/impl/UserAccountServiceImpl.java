package io.softa.starter.user.service.impl;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Stream;
import jakarta.validation.constraints.NotNull;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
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
import io.softa.starter.user.dto.UserAccountDTO;
import io.softa.starter.user.dto.UserProfileDTO;
import io.softa.starter.user.dto.WorkContacts;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserProfile;
import io.softa.starter.user.entity.UserSecurityLog;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.LoginEvent;
import io.softa.starter.user.enums.SecurityAction;
import io.softa.starter.user.enums.SecurityLogSource;
import io.softa.starter.user.event.LoginMobileChangedEvent;
import io.softa.starter.user.service.*;
import io.softa.starter.message.push.service.AppPushDeviceService;
import io.softa.starter.user.util.ClientInfo;
import io.softa.starter.user.util.LoginIdentifiers;
import io.softa.starter.user.template.ResetUserVariables;
import io.softa.starter.user.template.EnterpriseEmailChangedVariables;
import io.softa.starter.user.service.UserCredentialService;
import io.softa.starter.user.dto.InitialPasswordResult;
import io.softa.starter.user.template.InitialPasswordSetVariables;
import io.softa.starter.user.event.LoginEmailChangedEvent;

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
    private UserProfileService profileService;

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

    /** Role grants are cleared on off-boarding and on reviving a membership. */
    @Autowired
    private UserRoleRelService roleRelService;

    /** Notifies the OLD address when work contacts are reset — see resetWorkContacts. */
    @Autowired
    private MessageService messageService;

    /** Optional: the contact-change notice names the company; absent tenant-starter → blank. */
    @Autowired(required = false)
    private TenantInfoService tenantInfoService;

    /** The legal entity's calendar, for the time a security notice prints. */
    @Autowired(required = false)
    private CompanyClock companyClock;

    /** Tells a tenant's records of an account's new mobile or email — see changeMobile, changeEmail. */
    @Autowired
    private ApplicationEventPublisher events;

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
     * The null-preserving twin — used where a write must clear a column (off-board releasing a
     * login identifier, unbind detaching a person, revive resetting activation). It has to evict
     * the cached UserInfo for the SAME reason the single-arg override does: unbind flips an account
     * to INVITED and detaches its person, but a stale cache would keep the mis-bound session alive
     * and active for the cache's month-long TTL — defeating the whole point of unbinding.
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
     * proxy. This class calls its own membership lookups too — a create deciding whether a number is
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

    // Across tenants: the company step runs BEFORE a tenant context exists — the whole point is to
    // list memberships ACROSS tenants so the person can pick one.
    @Override
    @CrossTenant
    public List<UserAccount> listMembershipsOf(Long profileId) {
        if (profileId == null) {
            return List.of();
        }
        return acrossTenants(() -> this.searchList(new Filters().eq(UserAccount::getProfileId, profileId))).stream()
                .filter(account -> account.getStatus() != AccountStatus.DEACTIVATED)
                .toList();
    }

    @Override
    @CrossTenant
    @SkipPermissionCheck
    public List<Long> listAccountIdsOf(Long profileId) {
        if (profileId == null) {
            return List.of();
        }
        return acrossTenants(() -> this.searchList(new Filters().eq(UserAccount::getProfileId, profileId))).stream()
                .map(UserAccount::getId)
                .toList();
    }

    /** The statuses of an account its person has joined — the ones whose email signs them in. */
    static final Set<AccountStatus> JOINED_STATUSES =
            EnumSet.of(AccountStatus.ACTIVE, AccountStatus.FROZEN, AccountStatus.LOCKED);

    @Override
    @CrossTenant
    @SkipPermissionCheck
    public Optional<Long> soleJoinedTenantOf(Long profileId) {
        List<Long> tenants = this.listMembershipsOf(profileId).stream()
                .filter(account -> JOINED_STATUSES.contains(account.getStatus()))
                .map(UserAccount::getTenantId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        return tenants.size() == 1 ? Optional.of(tenants.getFirst()) : Optional.empty();
    }

    /** One address: something before and after a single {@code @}, a dot in the domain, no spaces. */
    private static final java.util.regex.Pattern EMAIL_SHAPE =
            java.util.regex.Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    @Override
    @CrossTenant
    @SkipPermissionCheck
    public Set<Long> findJoinedProfilesByEmail(String email) {
        String wanted = StringUtils.trimToNull(email);
        // Reached from anonymous login screens: anything that is not one address is answered with
        // nobody rather than turned into a query.
        if (wanted == null || !EMAIL_SHAPE.matcher(wanted).matches()) {
            return Set.of();
        }
        return acrossTenants(() -> this.accountsWithEmail(new Filters()
                        .in(UserAccount::getStatus, List.copyOf(JOINED_STATUSES)), wanted)).stream()
                .filter(account -> account.getProfileId() != null)
                .map(UserAccount::getProfileId)
                .collect(java.util.stream.Collectors.toSet());
    }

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

    // @CrossTenant: login / forgot-password resolve an account by credential BEFORE a tenant
    // context exists (UserAccount is multiTenant); without it the ORM would filter by the absent
    // tenant and never find the account. Called only by other beans → the AOP proxy applies (no self).
    @Override
    @CrossTenant
    public Optional<UserAccount> getUserByEmail(String email) {
        Filters filters = new Filters().eq(UserAccount::getEmail, email);
        return this.searchOne(filters);
    }

    @Override
    @CrossTenant
    public Optional<UserAccount> getUserByMobile(String mobile) {
        Filters filters = new Filters().eq(UserAccount::getMobile, mobile);
        return this.searchOne(filters);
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
        // Trimmed, case kept; a mobile also loses its typed separators, so the equality queries on
        // these columns see "+65 9123-4567" and "+6591234567" as the one number they are.
        return LoginIdentifiers.collapseMobile(StringUtils.trimToNull(contact));
    }

    private UserAccount buildUserAccount(UserAccountDTO accountInfo) {
        UserAccount userAccount = new UserAccount();
        userAccount.setEmail(workContact(accountInfo.getEmail()));
        userAccount.setMobile(workContact(accountInfo.getMobile()));
        userAccount.setUsername(accountInfo.getUsername());
        userAccount.setNickname(accountInfo.getNickname());
        userAccount.setStatus(AccountStatus.ACTIVE);
        // tenant_id is stamped by the framework on insert (UserAccount is multiTenant); a manual
        // set here would write null under the anonymous/cross-tenant context of self-registration.
        return userAccount;
    }

    /**
     * Register new user
     * Create user account and user profile, return UserInfo
     *
     * @param accountInfo User account information
     * @param profileInfo User profile information
     * @return UserInfo
     */
    // @SkipPermissionCheck: provisioning writes rows this call mints — the account, and through
    // registerUserProfile the person and their credentials. Row scope has no answer for ids that do
    // not exist yet, and fails closed on the anchorless ones. See registerUserProfile for the full
    // argument; the waiver covers provisioning only, never the business entity that asked for it.
    @SkipPermissionCheck
    @Override
    @Transactional
    public UserInfo registerNewUser(@NotNull UserAccountDTO accountInfo, @NotNull UserProfileDTO profileInfo) {
        assertSelfRegistrationAllowed();
        Assert.notBlank(accountInfo.getUsername(), "Username cannot be blank");
        try {
            // Create user account
            UserAccount userAccount = this.buildUserAccount(accountInfo);
            Long userId = this.createOne(userAccount);

            // Create user profile and return UserInfo
            return profileService.registerUserProfile(userId, profileInfo);
        } catch (Exception e) {
            throw new BusinessException("User registration failed: {0}", e.getMessage(), e);
        }
    }

    /**
     * Create an account for somebody the tenant is taking on, or reopen the closed one they left.
     */
    // @SkipPermissionCheck: the path that pairs an employee with a login. Without it, a role granted
    // "create employee" — and nothing on the user models, which the role wizard does not require it
    // to hold — creates the Employee row and then fails on the account behind it, leaving the caller
    // with a rolled-back create and an error naming a model they never asked to touch.
    @SkipPermissionCheck
    @Override
    @Transactional
    public UserAccount registerInvitedUser(String username, String email, String mobile, String fullName) {
        // A leaver coming back with the number they left with: their closed account is reopened
        // rather than a second one made beside it. Reset to PENDING with the new contacts, so from
        // here it is treated exactly like a fresh create: invite, /join.
        UserAccount closed = this.closedAccountHolding(currentTenantId(), mobile).orElse(null);
        if (closed != null) {
            return this.revive(closed, username, email, mobile, fullName);
        }
        String refusal = this.accountRefusal(currentTenantId(), null, username, email, mobile);
        if (refusal != null) {
            throw new BusinessException(refusal);
        }

        UserAccount account = new UserAccount();
        account.setUsername(StringUtils.trimToNull(username));
        account.setEmail(workContact(email));
        account.setMobile(workContact(mobile));
        account.setNickname(displayName(fullName, username, email, mobile));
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
     * The closed account of this tenant that had this number when it closed — the one a create with
     * the same number reopens. The most recently closed when several had it: a number the tenant
     * gave to one leaver after another belongs, if to any of them, to the last.
     */
    private Optional<UserAccount> closedAccountHolding(Long tenantId, String mobile) {
        List<String> spellings = LoginIdentifiers.workContactSpellings(mobile);
        if (tenantId == null || spellings.isEmpty()) {
            return Optional.empty();
        }
        return acrossTenants(() -> this.searchList(contactFilter(UserAccount::getClosedMobile, spellings)
                        .eq(UserAccount::getTenantId, tenantId)
                        .eq(UserAccount::getStatus, AccountStatus.DEACTIVATED))).stream()
                // Never a consultant's: that row is the platform's, reopened by authorizing the
                // consultant again — and an employee is not hired into it.
                .filter(closed -> !Boolean.TRUE.equals(closed.getConsultant()))
                .max(Comparator.comparing(UserAccount::getUpdatedTime,
                        Comparator.nullsFirst(Comparator.naturalOrder())));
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
        Long tenantId = currentTenantId();
        // The closed account a create with this number would reopen never counts against it.
        Long reopened = this.closedAccountHolding(tenantId, mobile).map(UserAccount::getId).orElse(null);
        return this.accountRefusal(tenantId, reopened, username, email, mobile);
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
        if (tenantId == null || StringUtils.isBlank(username)) {
            return Optional.empty();
        }
        return acrossTenants(() -> this.searchList(new Filters()
                        .eq(UserAccount::getTenantId, tenantId)
                        .eq(UserAccount::getUsername, username.trim()))).stream()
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
    static final String CONSULTANT_HERE = "A consultant for this company already uses this contact, so it "
            + "cannot be given to an employee's account here. Ask the platform administrator.";

    /** What HR is told wherever an enterprise email is refused because somebody else uses it. */
    public static final String EMAIL_USED = "This work email is already used by another user.";

    /** Why {@code contact} cannot be given to a new account of this tenant, or null when it can. */
    private String contactRefusal(Long tenantId, Long exceptAccountId, String contact, String label) {
        if (StringUtils.isBlank(contact)) {
            return null;
        }
        return this.contactHolderInTenant(tenantId, contact, exceptAccountId)
                .map(holder -> Boolean.TRUE.equals(holder.getConsultant()) ? CONSULTANT_HERE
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
        String email = StringUtils.defaultIfBlank(this.archiveWorkContacts(accountId).email(), account.getClosedEmail());
        String mobile = StringUtils.defaultIfBlank(this.archivePersonalMobile(accountId), account.getClosedMobile());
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
        }
    }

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
        // ① The password goes, and its lock and failure count with it. Nobody signs in to a closed
        // account, and a re-hire REVIVES the row: a password left here would be the leaver's old
        // one waiting for whoever is taken back on, and a lock left standing would greet them as a
        // refused sign-in with nothing in the UI to explain it.
        credentialService.clearPassword(account.getId());
        // ② Clear role grants. A closed account holding live grants is a standing hole by
        // itself, and since a re-hire REVIVES this row, anything left here is silently inherited.
        clearRoleGrants(account);
        // ③ Links not yet used die with the account.
        invitationService.revokeOutstandingLinks(account.getId());
        // ④ The email and the mobile are moved aside. Each names one account of the tenant, by a
        // unique index: left in place they would keep blocking the next hire given the mailbox or
        // the number — and would keep finding this account when a code is asked for. The copies are
        // what the account list shows for a closed account, and what a re-hire falls back on.
        if (StringUtils.isNotBlank(account.getEmail())) {
            UserSecurityLog cleared = securityLog.entry(SecurityAction.ENTERPRISE_EMAIL_CHANGED,
                    SecurityLogSource.SYSTEM, account, null);
            cleared.setOldValue(ContactMasking.email(account.getEmail()));
            cleared.setReason("Deactivated");
            securityLog.record(cleared);
            account.setClosedEmail(account.getEmail());
            account.setEmail(null);
        }
        if (StringUtils.isNotBlank(account.getMobile())) {
            account.setClosedMobile(account.getMobile());
            account.setMobile(null);
        }
        // ⑤ Close the account, stop its devices receiving the tenant's notifications, and end
        // every session signed into it: a closed account may be reopened for someone else, and a
        // session left alive would be theirs the moment they join.
        account.setStatus(AccountStatus.DEACTIVATED);
        this.unregisterDevices(account.getId());
        this.logStatusChange(account, previous, AccountStatus.DEACTIVATED, SecurityLogSource.SYSTEM, null);
        sessionService.revokeAccount(account.getId(), SessionRevokeReason.ORG_UNAVAILABLE);
        return true;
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
        // The application's records in that tenant follow. Told in the account's own tenant, where
        // a listener's reads and writes belong, and inside this transaction: a listener that fails
        // undoes the change.
        ContextUtils.inTenantContext(account.getTenantId(), () -> events.publishEvent(
                new LoginMobileChangedEvent(account.getTenantId(), accountId, wanted)));
    }

    @Override
    @CrossTenant
    @SkipPermissionCheck
    @Transactional
    public void changeEmail(Long accountId, String email) {
        String wanted = StringUtils.lowerCase(workContact(email));
        Assert.notNull(wanted, "An email is required.");
        UserAccount account = this.getById(accountId).orElseThrow(() -> new BusinessException("User not found."));
        account.setEmail(wanted);
        acrossTenants(() -> this.updateOne(account, false));
        ContextUtils.inTenantContext(account.getTenantId(), () -> events.publishEvent(
                new LoginEmailChangedEvent(account.getTenantId(), accountId, wanted)));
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

    static final String TEMPLATE_RESET_USER = "user.reset-user";
    /** The enterprise email of a joined account changed. */
    static final String TEMPLATE_EMAIL_CHANGED = "user.enterprise-email-changed";

    /**
     * Reset User: replace a joined account's mobile with the personal mobile on the employee
     * record, for a holder whose number changed and who can no longer get a code.
     *
     * <p>This account alone. It stays joined: the enterprise email, the password and the status are
     * untouched. Its tenant's records are told ({@link LoginMobileChangedEvent}, through
     * changeMobile) — the employee record already holds the number, it is where it came from.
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
        // Read from the employee record, never from the caller: the value cannot be whatever a
        // client chose to post, and it is the record HR has just corrected.
        String newMobile = LoginIdentifiers.normalize(this.archivePersonalMobile(userId));
        if (newMobile == null) {
            throw new BusinessException("This employee's record has no personal mobile — add it there first, then reset.");
        }
        String oldMobile = account.getMobile();
        if (newMobile.equals(LoginIdentifiers.normalize(oldMobile))) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.MOBILE_UNCHANGED,
                    "No change to the mobile number. Update the employee profile first.");
        }
        // Another account of this tenant signs in with it. The same number in another tenant is
        // another account, and no obstacle.
        if (this.contactHolderInTenant(account.getTenantId(), newMobile, userId).isPresent()) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.MOBILE_TAKEN,
                    "This mobile number is already linked to another account.");
        }
        this.changeMobile(userId, newMobile);
        // Every device signed into this account: whoever holds the old number may be among them.
        // And no device keeps receiving its notifications.
        sessionService.revokeAccount(userId, null, SessionRevokeReason.RESET_USER);
        if (pushDeviceService != null) {
            pushDeviceService.unregisterAccount(account.getId());
        }

        // Tell the OLD number (it may be lost, but if not, the person learns of it) and the
        // enterprise email; a failed send does not undo the reset, it is recorded with it. A
        // platform notice: the platform's template through the platform's servers, so a company
        // can neither rewrite nor swallow the warning that its HR changed someone's login. Sent in
        // the account's company all the same: filed under it and counted against its quota.
        Long tenantId = account.getTenantId();
        // The new number masked: the old one may be in a stranger's hands, and a notice sent there
        // must not hand them the number that now signs the person in.
        ResetUserVariables vars = new ResetUserVariables(this.noticeNameOf(account),
                this.companyNameOf(tenantId), StringUtils.defaultString(mobileFormat.mask(newMobile)), this.noticeTimeOf(account));
        List<String> channels = new ArrayList<>();
        List<String> results = new ArrayList<>();
        if (StringUtils.isNotBlank(oldMobile)) {
            channels.add("sms");
            results.add("sms:" + this.remind(tenantId, () -> messageService.sendSms(SendSmsDTO.ofTemplate(
                    oldMobile, TEMPLATE_RESET_USER, vars, MessageScope.PLATFORM))));
        }
        if (StringUtils.isNotBlank(account.getEmail())) {
            channels.add("email");
            results.add("email:" + this.remind(tenantId, () -> messageService.sendMail(SendMailDTO.ofTemplate(
                    List.of(account.getEmail()), TEMPLATE_RESET_USER, vars, MessageScope.PLATFORM))));
        }
        UserSecurityLog row = securityLog.entry(SecurityAction.RESET_USER, SecurityLogSource.USER_ACCOUNTS, account, null);
        row.setReason(reason.trim());
        row.setOldValue(mobileFormat.mask(oldMobile));
        row.setNewValue(mobileFormat.mask(newMobile));
        row.setReminderChannels(String.join(",", channels));
        row.setReminderResult(String.join(",", results));
        securityLog.record(row);
        log.info("Mobile of account {} reset. Reason: {}", userId, reason);
    }

    @SkipPermissionCheck
    @CrossTenant
    @Override
    public String enterpriseEmailRefusal(Long accountId, String email) {
        String wanted = workContact(email);
        UserAccount account = accountId == null ? null : this.getById(accountId).orElse(null);
        // A closed account takes no enterprise email (syncEnterpriseEmail leaves it alone), so there
        // is nothing to refuse until a re-hire reopens it — and that is checked then.
        if (wanted == null || account == null || account.getStatus() == AccountStatus.DEACTIVATED) {
            return null;
        }
        // This tenant only: the same address in another tenant is another account.
        return this.contactHolderInTenant(account.getTenantId(), wanted, accountId).isPresent() ? EMAIL_USED : null;
    }

    @SkipPermissionCheck
    @CrossTenant
    @Override
    @Transactional
    public void syncEnterpriseEmail(Long accountId, String email) {
        UserAccount account = this.getById(accountId).orElse(null);
        String wanted = workContact(email);
        // A closed account carries no enterprise email: closing released the address for the next
        // hire, and writing it back would block them. A re-hire takes it again when the row reopens.
        if (account == null || account.getStatus() == AccountStatus.DEACTIVATED
                || Objects.equals(StringUtils.lowerCase(wanted), StringUtils.lowerCase(account.getEmail()))) {
            return;
        }
        String refusal = this.enterpriseEmailRefusal(accountId, wanted);
        if (refusal != null) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.EMAIL_TAKEN, refusal);
        }
        String previous = account.getEmail();
        account.setEmail(wanted);
        this.updateOne(account, false);
        // Before the person has joined nobody signs in with it yet: nothing to warn about.
        if (!JOINED_STATUSES.contains(account.getStatus())) {
            return;
        }
        // The old address (whoever holds it should know it no longer signs in) and the account's
        // mobile; a failed send is recorded, it does not undo the change. A platform notice,
        // like the reset-user one: the company cannot rewrite or swallow it.
        // The new address masked, for the reason Reset User masks the new number: the old address
        // may no longer be the person's.
        EnterpriseEmailChangedVariables vars = new EnterpriseEmailChangedVariables(this.noticeNameOf(account),
                this.companyNameOf(account.getTenantId()), StringUtils.defaultString(ContactMasking.email(wanted)),
                this.noticeTimeOf(account));
        List<String> channels = new ArrayList<>();
        List<String> results = new ArrayList<>();
        if (StringUtils.isNotBlank(previous)) {
            channels.add("email");
            results.add("email:" + this.remind(account.getTenantId(), () -> messageService.sendMail(SendMailDTO.ofTemplate(
                    List.of(previous), TEMPLATE_EMAIL_CHANGED, vars, MessageScope.PLATFORM))));
        }
        String loginMobile = account.getMobile();
        if (StringUtils.isNotBlank(loginMobile)) {
            channels.add("sms");
            results.add("sms:" + this.remind(account.getTenantId(), () -> messageService.sendSms(SendSmsDTO.ofTemplate(
                    loginMobile, TEMPLATE_EMAIL_CHANGED, vars, MessageScope.PLATFORM))));
        }
        UserSecurityLog row = securityLog.entry(SecurityAction.ENTERPRISE_EMAIL_CHANGED,
                SecurityLogSource.EMPLOYEE_PROFILE, account, null);
        row.setOldValue(ContactMasking.email(previous));
        row.setNewValue(ContactMasking.email(wanted));
        row.setReminderChannels(String.join(",", channels));
        row.setReminderResult(String.join(",", results));
        securityLog.record(row);
    }

    @SkipPermissionCheck
    @CrossTenant
    @Override
    @Transactional
    public void syncInviteMobile(Long accountId, String mobile) {
        UserAccount account = accountId == null ? null : this.getById(accountId).orElse(null);
        String wanted = workContact(mobile);
        if (account == null || !CONTACTS_EDITABLE.contains(account.getStatus())
                || Objects.equals(LoginIdentifiers.normalize(wanted), LoginIdentifiers.normalize(account.getMobile()))) {
            return;
        }
        account.setMobile(wanted);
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
        UserSecurityLog row = securityLog.entry(action, source, account, null);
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

    /** How a security notice prints when the change was made: {@code 2026-11-12 13:00}. */
    private static final DateTimeFormatter NOTICE_TIME =
            DateTimeFormatter.ofPattern(TimeConstant.DATE_FORMAT + " " + TimeConstant.SIMPLE_TIME_FORMAT);

    /**
     * Now, as a security notice about this account prints it — to the minute, in the time zone of the
     * legal entity on the employee record: the notice tells the person when to look back to, on the
     * clock they work by, and seconds only make it read like a log line.
     */
    String noticeTimeOf(UserAccount account) {
        return LocalDateTime.now(this.noticeZoneOf(account)).format(NOTICE_TIME);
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

    @SkipPermissionCheck
    @CrossTenant
    @Override
    public Optional<UserAccount> findMembershipInTenant(Long tenantId, Long profileId) {
        if (tenantId == null || profileId == null) {
            return Optional.empty();
        }
        return this.searchList(new Filters()
                        .eq(UserAccount::getTenantId, tenantId)
                        .eq(UserAccount::getProfileId, profileId)).stream()
                .findFirst();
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
        if (spellings.isEmpty() || tenantId == null) {
            // No tenant means no scope to be unique within, so nothing is taken.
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
        String loginMobile = userId == null ? null : this.getById(userId)
                .map(UserAccount::getMobile)
                .orElse(null);
        return this.archiveWorkContacts(userId).withMobiles(this.archivePersonalMobile(userId), loginMobile);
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
            name = account.getNickname();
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
        Filters inTenant = new Filters().eq(UserAccount::getTenantId, tenantId);
        if (spellings.size() == 1 && spellings.getFirst().contains("@")) {
            // An email, compared case aside: a plain equality is case-sensitive on PostgreSQL, and
            // "Ada@acme.com" and "ada@acme.com" are one mailbox.
            String email = spellings.getFirst();
            return this.searchList(inTenant.startWith(field, likeLiteral(email))).stream()
                    .filter(account -> email.equalsIgnoreCase(StringUtils.trim(field.apply(account))))
                    .findFirst();
        }
        return this.searchList(contactFilter(field, spellings).and(inTenant)).stream().findFirst();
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

    /**
     * Whether a work contact and a login identifier name the same address.
     *
     * <p>Compared in LoginIdentifiers' canonical form on BOTH sides: the contact is stored as HR
     * typed it, the identifier as the seeding wrote it, and a comparison that trusted either
     * spelling would leave an identifier this company issued in place when the contact moves or the
     * membership closes — a live login route into an address about to be handed to someone else.
     */
    /** The account fields that are also login identifiers when they are the company's to issue. */
    private static final String EMAIL_FIELD = "email";
    private static final String MOBILE_FIELD = "mobile";

    /** Contacts an account form may still edit: nobody has accepted the membership yet. */
    private static final Set<AccountStatus> CONTACTS_EDITABLE = EnumSet.of(AccountStatus.PENDING, AccountStatus.INVITED);

    static final String RESET_INSTEAD = "This account is already in use. Its email follows the employee "
            + "profile, and its mobile is its holder's to change — or use Reset User.";

    @Override
    @Transactional
    public <T> T updateKeepingJoinedContacts(List<Map<String, Object>> rows, Supplier<T> write) {
        for (Map<String, Object> row : rows) {
            if (row.containsKey(EMAIL_FIELD) || row.containsKey(MOBILE_FIELD)) {
                this.refuseJoinedContactEdit(row);
            }
        }
        return write.get();
    }

    /**
     * One row's share of {@link #updateKeepingJoinedContacts}: a joined account's email and mobile
     * are what its holder signs in with, and an account form must not move them, silently, to
     * whatever was typed — a code would then open the account wherever it lands.
     */
    private void refuseJoinedContactEdit(Map<String, Object> row) {
        Long id = row.get("id") instanceof Number number ? number.longValue() : null;
        UserAccount account = id == null ? null : this.getById(id).orElse(null);
        if (account == null) {
            return;     // the write itself rejects a row without an id, or with an unknown one
        }
        boolean changed = row.containsKey(EMAIL_FIELD) && !sameContact(account.getEmail(), (String) row.get(EMAIL_FIELD))
                || row.containsKey(MOBILE_FIELD) && !sameContact(account.getMobile(), (String) row.get(MOBILE_FIELD));
        if (changed && !CONTACTS_EDITABLE.contains(account.getStatus())) {
            throw new BusinessException(RESET_INSTEAD);
        }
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
        if (Boolean.TRUE.equals(account.getConsultant())) {
            throw new BusinessException("This is a consultant's account, managed by the platform. "
                    + "It is reopened by authorizing the consultant again.");
        }
        String name = StringUtils.defaultIfBlank(StringUtils.trimToNull(username), account.getUsername());
        String refusal = this.accountRefusal(tenantId, account.getId(), name, email, mobile);
        if (refusal != null) {
            throw new BusinessException(refusal);
        }
        reviveWith(account, name, email, mobile, fullName);
        // Nothing of the previous stint signs anyone in: the password was cleared when the account
        // closed, and is cleared again here for an account closed before that was so.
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
        account.setClosedEmail(null);
        account.setMobile(workContact(mobile));
        account.setClosedMobile(null);
        account.setStatus(AccountStatus.PENDING);
        account.setActivationTime(null);
        account.setUsername(StringUtils.trimToNull(username));
        account.setNickname(displayName(StringUtils.defaultIfBlank(fullName, account.getNickname()),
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
        securityLog.record(securityLog.entry(SecurityAction.PASSWORD_CHANGED,
                ClientInfo.current().isApp() ? SecurityLogSource.APP : SecurityLogSource.WEB, user, null));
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
    public boolean mustSetMyPassword() {
        Long userId = ContextHolder.getContext().getUserId();
        if (userId == null) {
            // No session, nothing owed — the caller is not the person this could apply to.
            return false;
        }
        // Delegated rather than decided here. This used to be its own blank-password test, which is
        // how a consultant still met the set-password wall after logging in: the login response said
        // no and this said yes, and the login page ORs the two. Whether somebody must set a password
        // has one answer, and LoginService owns it — a consultant is exempt, a person with
        // no credentials row at all is not forced into a screen the set-password call would refuse.
        return credentialService.findByAccount(userId)
                .map(credential -> Boolean.TRUE.equals(credential.getInitialPassword()))
                .orElse(false);
    }

    @Override
    public boolean canSetMyFirstPassword() {
        Long userId = ContextHolder.getContext().getUserId();
        if (userId == null) {
            return false;
        }
        // The precondition setMyFirstPassword enforces, asked ahead of time so a screen can offer
        // the right form. Nothing is being done, only answered: an account that cannot be read is
        // a false, not an error.
        return this.getMyOwnAccount(userId)
                .filter(account -> !credentialService.hasPassword(userId)
                        && administrators.ownPasswordAllowed(account, false))
                .isPresent();
    }

    @Override
    @Transactional
    public void setMyFirstPassword(String newPassword) {
        Assert.notBlank(newPassword, "New password cannot be empty.");
        Long userId = ContextHolder.getContext().getUserId();
        Assert.notNull(userId, "Cannot set a password without logged-in user context.");

        UserAccount user = this.getMyOwnAccount(userId)
                .orElseThrow(() -> new BusinessException("Current user not found."));
        if (credentialService.hasPassword(userId)) {
            // Whoever holds this session already had a way in that they must prove again. Letting
            // the call through here would turn "I forgot my password" into "I am already inside",
            // which is the one thing the change-password flow exists to prevent.
            throw new BusinessException(
                    "A password is already set — use change password instead.");
        }
        this.requireOwnPasswordAllowed(user);
        // Strength is enforced inside setPassword.
        credentialService.setPassword(user, newPassword);

        log.info("User ID {} set their first password.", userId);
    }

    /** The notice to an account's holder that an administrator set an initial password for it. */
    static final String TEMPLATE_INITIAL_PASSWORD = "user.initial-password-set";

    @Override
    @Transactional
    public InitialPasswordResult setInitialPassword(Long accountId) {
        Assert.notNull(accountId, "accountId is required");
        UserAccount account = this.getById(accountId).orElseThrow(() -> new BusinessException("User not found."));
        if (accountId.equals(ContextHolder.getContext().getUserId())) {
            throw new BusinessException("You cannot set an initial password for your own account.");
        }
        AccountStatus status = account.getStatus();
        if (status == AccountStatus.INVITED) {
            throw new BusinessException("This account has an invitation out. Revoke the invitation first.");
        }
        if (status == AccountStatus.FROZEN) {
            throw new BusinessException("This account is frozen. Unfreeze it first.");
        }
        if (status != AccountStatus.PENDING && status != AccountStatus.ACTIVE && status != AccountStatus.LOCKED) {
            throw new BusinessException("An initial password cannot be set for a closed account.");
        }
        if (administrators.codeOnly(account)) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_LOGIN_NOT_ALLOWED,
                    "This account signs in with a verification code, so it has no password to set.");
        }
        if (StringUtils.isBlank(account.getUsername())) {
            throw new BusinessException("This account has no user name to sign in with a password.");
        }

        boolean wasLocked = credentialService.findByAccount(accountId)
                .map(credentialService::isPasswordLocked).orElse(false);
        String password = InitialPasswords.generate();
        // Replaces whatever password there was, and with it the lock and the failure count.
        credentialService.setInitialPassword(account, password);
        if (wasLocked) {
            loginHistory.record(LoginEvent.UNLOCKED, accountId, account.getTenantId(), null, null, null);
        }
        if (status == AccountStatus.PENDING) {
            // Its holder can sign in from now on: that is what Active means. No invitation is sent.
            account.setStatus(AccountStatus.ACTIVE);
            account.setActivationTime(LocalDateTime.now());
            this.updateOne(account);
            this.logStatusChange(account, AccountStatus.PENDING, AccountStatus.ACTIVE,
                    SecurityLogSource.USER_ACCOUNTS, "Initial password set");
        }
        // A reset link mailed before this would set yet another password behind the administrator's back.
        invitationService.revokeOutstandingLinks(accountId);
        // Whoever knew the old password may be signed in; this account only — its password is its own.
        sessionService.revokeAccount(accountId, null, SessionRevokeReason.PASSWORD_RESET);
        this.unregisterDevices(accountId);

        // The holder is told, at their own mobile and email: an administrator who set a password for
        // an account can sign in to it, and the person it belongs to should know that it happened.
        // The password is not in the notice. A failed send does not undo the change; it is recorded.
        Long tenantId = account.getTenantId();
        InitialPasswordSetVariables vars = new InitialPasswordSetVariables(this.noticeNameOf(account),
                this.companyNameOf(tenantId), this.noticeTimeOf(account));
        List<String> channels = new ArrayList<>();
        List<String> results = new ArrayList<>();
        if (StringUtils.isNotBlank(account.getMobile()) && messageService.canSendSms(account.getMobile())) {
            channels.add("sms");
            results.add("sms:" + this.remind(tenantId, () -> messageService.sendSms(SendSmsDTO.ofTemplate(
                    account.getMobile(), TEMPLATE_INITIAL_PASSWORD, vars, MessageScope.PLATFORM))));
        }
        if (StringUtils.isNotBlank(account.getEmail())) {
            channels.add("email");
            results.add("email:" + this.remind(tenantId, () -> messageService.sendMail(SendMailDTO.ofTemplate(
                    List.of(account.getEmail()), TEMPLATE_INITIAL_PASSWORD, vars, MessageScope.PLATFORM))));
        }
        UserSecurityLog row = securityLog.entry(SecurityAction.INITIAL_PASSWORD_SET,
                SecurityLogSource.USER_ACCOUNTS, account, null);
        row.setReminderChannels(String.join(",", channels));
        row.setReminderResult(String.join(",", results));
        securityLog.record(row);
        log.info("Initial password set for account {} by {}.", accountId, ContextHolder.getContext().getUserId());
        return new InitialPasswordResult(this.noticeNameOf(account),
                tenantInfoService == null ? null : tenantInfoService.getTenantCode(tenantId),
                account.getUsername(), password);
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
                // Case aside: the column keeps an address as it was typed, and "Ada@acme.com" and
                // "ada@acme.com" are one mailbox.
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
