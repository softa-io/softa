package io.softa.starter.user.service.impl;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.RandomStringUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.softa.framework.base.config.SystemConfig;
import io.softa.framework.base.constant.BaseConstant;
import io.softa.framework.base.constant.RedisConstant;
import io.softa.framework.base.context.ContextUtils;
import io.softa.framework.base.context.UserInfo;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.exception.UserNotFoundException;
import io.softa.framework.base.message.MessageScope;
import io.softa.framework.base.utils.Assert;
import io.softa.framework.base.utils.RandomUtils;
import io.softa.framework.orm.service.CacheService;
import io.softa.framework.orm.service.TenantInfoService;
import io.softa.framework.web.session.ReentryTokenIssuer;
import io.softa.framework.web.session.SessionErrorCodes;
import io.softa.framework.web.session.SessionRecord;
import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.framework.web.session.SessionStore;
import io.softa.starter.message.mail.dto.SendMailDTO;
import io.softa.starter.message.push.service.AppPushDeviceService;
import io.softa.starter.message.service.MessageService;
import io.softa.starter.message.sms.dto.SendSmsDTO;
import io.softa.starter.user.constant.AccountErrorCodes;
import io.softa.starter.user.dto.AuthenticationResult;
import io.softa.starter.user.dto.AuthenticationResult.Proof;
import io.softa.starter.user.dto.InvitationInfo;
import io.softa.starter.user.dto.JoinVerification;
import io.softa.starter.user.dto.AccountOption;
import io.softa.starter.user.dto.ResettableAccount;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserCredential;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.LoginChannel;
import io.softa.starter.user.enums.LoginEvent;
import io.softa.starter.user.enums.LoginMethod;
import io.softa.starter.user.enums.SecurityAction;
import io.softa.starter.user.enums.SecurityLogSource;
import io.softa.starter.user.service.AccountInfoService;
import io.softa.starter.user.service.ConsultantService;
import io.softa.starter.user.service.LoginService;
import io.softa.starter.user.service.UserAccountService;
import io.softa.starter.user.service.UserCredentialService;
import io.softa.starter.user.service.UserInvitationService;
import io.softa.starter.user.service.UserSecurityLogService;
import io.softa.starter.user.service.UserSessionService;
import io.softa.starter.user.template.VerificationCodeVariables;
import io.softa.starter.user.util.ClientInfo;
import io.softa.starter.user.util.LoginIdentifiers;

/**
 * Signing in. See {@link LoginService} for what each way in proves; this class is where the rules
 * that follow from it are kept:
 *
 * <ul>
 *   <li>A verification code proves an identifier, and the identifier is all that is carried
 *       forward — in the single-use token between the code and the choice of tenant, and on the
 *       session. The accounts it opens are looked up again each time they are needed, so an
 *       account whose mobile or email has since changed drops out by itself.</li>
 *   <li>A password proves one account. Nothing it opens reaches another tenant.</li>
 *   <li>Nothing an anonymous caller is told depends on whether the tenant code, the user name, the
 *       mobile or the email they typed exists.</li>
 * </ul>
 */
@Slf4j
@Service
public class LoginServiceImpl implements LoginService, ReentryTokenIssuer {

    private static final int LOCK_MINUTES = UserCredentialService.LOCK_MINUTES;

    /** The statuses an account a code opens is listed in: joined, whether or not it can be entered now. */
    private static final Set<AccountStatus> LISTED_STATUSES =
            Set.of(AccountStatus.ACTIVE, AccountStatus.FROZEN, AccountStatus.LOCKED);

    /** The statuses whose password can be reset: frozen accounts wait for their administrator. */
    private static final Set<AccountStatus> RESETTABLE_STATUSES = Set.of(AccountStatus.ACTIVE, AccountStatus.LOCKED);

    private static final String INVITATION_PENDING_MESSAGE =
            "Your invitation has not been accepted yet. Open the link we sent you.";
    private static final String NO_COMPANY_MESSAGE =
            "Your account is not linked to any organization. Please contact your organization administrator.";
    private static final String CONSULTANT_NO_ACCESS_MESSAGE =
            "No accessible organization. Please contact the platform administrator.";
    private static final String CODE_ONLY_MESSAGE =
            "This account signs in with a verification code, not a password.";
    private static final String ADMIN_INITIAL_PASSWORD_MESSAGE =
            "This initial password no longer works for your account. Sign in with a verification "
                    + "code, then set your own password.";
    static final String INITIAL_PASSWORD_EXPIRED_MESSAGE =
            "Your initial password has expired. Ask your organization administrator to set a new one.";
    private static final String INITIAL_PASSWORD_FIRST_MESSAGE =
            "Set your own password to replace the initial one before entering.";

    /** From this failure on, the refusal says how many tries are left before the lock. */
    private static final int WARN_FROM_FAILURE = 7;

    private static final String TEMPLATE_CODE = "user.verification-code";
    private static final int CODE_EXPIRY_MINUTES = VerificationCodeGuard.CODE_TTL_SECONDS / 60;

    private static final int PREAUTH_TOKEN_BYTES = 32;
    private static final int PREAUTH_TTL_SECONDS = 600;

    @Autowired
    private CacheService cacheService;

    @Autowired
    private UserAccountService accountService;

    @Autowired
    private AccountInfoService accountInfoService;

    @Autowired
    private UserCredentialService credentialService;

    @Autowired
    private AdministratorAccounts administrators;

    @Autowired(required = false)
    private TenantInfoService tenantInfoService;

    @Autowired(required = false)
    private AddressAttemptLimiter addressLimiter;

    @Autowired
    private UserInvitationService invitationService;

    @Autowired
    private VerificationCodeGuard codeGuard;

    @Autowired
    private ConsultantService consultantService;

    @Autowired
    private JoinProofGuard proofGuard;

    @Autowired
    private MessageService messageService;

    @Autowired
    private SessionStore sessionStore;

    @Autowired
    private UserSessionService sessionService;

    @Autowired
    private LoginHistoryRecorder history;

    @Autowired
    private UserSecurityLogService securityLog;

    @Autowired(required = false)
    private AppPushDeviceService pushDeviceService;

    // ── refusals ─────────────────────────────────────────────────────

    /**
     * The APP serves employees. A consultant's account and a platform account are worked from the
     * web console, so neither is offered nor entered there.
     */
    static BusinessException webOnlyRefusal(UserAccount account) {
        if (AdministratorAccounts.isPlatform(account)) {
            return platformOnApp();
        }
        if (account.getConsultantId() != null) {
            return consultantOnApp();
        }
        return null;
    }

    static BusinessException platformOnApp() {
        return AccountErrorCodes.refusal(AccountErrorCodes.PLATFORM_APP_UNSUPPORTED,
                "Platform accounts can only sign in on the web.");
    }

    static BusinessException consultantOnApp() {
        return AccountErrorCodes.refusal(AccountErrorCodes.CONSULTANT_APP_UNSUPPORTED,
                "Consultant accounts can only sign in on the web.");
    }

    /**
     * The account or its tenant cannot be entered. Carries the same code a live session gets when
     * that happens under it, so a client handles both the same way.
     */
    private static BusinessException orgUnavailable(String message) {
        BusinessException e = new BusinessException(message);
        e.withErrorCode(SessionErrorCodes.ORG_UNAVAILABLE);
        return e;
    }

    private static String deniedMessage(AccountOption chosen) {
        return chosen.unavailableReason() != null ? "Login denied: this organization is not active."
                : accountDeniedMessage(chosen.status());
    }

    private static String accountDeniedMessage(AccountStatus status) {
        String reason = switch (status == null ? AccountStatus.FROZEN : status) {
            case FROZEN -> "your account has been deactivated";
            case DEACTIVATED -> "your membership of this organization has ended";
            case LOCKED -> "your account is locked";
            case PENDING -> "your account has not been invited yet — ask your organization administrator to send the invitation";
            case INVITED -> "your account invitation has not been accepted yet";
            case ACTIVE -> "your account is not active";
        };
        return "Login denied: " + reason + ".";
    }

    private static BusinessException incorrectCode() {
        return AccountErrorCodes.refusal(AccountErrorCodes.CODE_INCORRECT, "Incorrect code. Please try again.");
    }

    /** Whether a password set for this account could be used: it signs in with its user name, the Employee ID. */
    private static boolean hasUserName(UserAccount account) {
        return StringUtils.isNotBlank(account.getUsername());
    }

    /**
     * The lock as the login screen says it. One sentence for every account, with or without a mobile
     * or email: a sentence that depended on it would tell anyone who typed an Employee ID ten times
     * whether that person has one. Both ways out are named; each reader takes the one that is theirs.
     */
    static String lockedMessage() {
        return "Too many failed attempts. Password login is locked for " + LOCK_MINUTES
                + " minutes. To log in now, use a verification code, or ask your organization administrator"
                + " to set a new password.";
    }

    /** The lock as a signed-in holder meets it, asked for their current password: no login to offer. */
    static String lockedWhileSignedInMessage() {
        return "Too many failed attempts. Your password is locked for " + LOCK_MINUTES + " minutes.";
    }

    static BusinessException wrongPassword(long failures) {
        return wrongPassword("Incorrect account or password.", failures);
    }

    /**
     * The refusal for a wrong password. The last few tries before the lock say how many are left,
     * in the message and in {@code errorDetails.remainingAttempts}.
     */
    static BusinessException wrongPassword(String refusal, long failures) {
        if (failures < WARN_FROM_FAILURE) {
            return AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_INCORRECT, refusal);
        }
        int left = (int) (UserCredentialService.FAILURES_BEFORE_LOCK - failures);
        BusinessException e = AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_INCORRECT,
                refusal + " " + left + (left == 1 ? " attempt" : " attempts")
                        + " left before password login locks for " + LOCK_MINUTES + " minutes.");
        e.withErrorDetail("remainingAttempts", left);
        return e;
    }

    // ── verification codes ───────────────────────────────────────────

    public static String buildLoginCodeKey(String identifier) {
        return RedisConstant.VERIFICATION_CODE + "login:" + identifier;
    }

    /** Count the send, then make and store a code for the identifier. */
    private String issueCode(String identifier) {
        codeGuard.beforeSend(identifier);
        String code = RandomStringUtils.secure().nextNumeric(VerificationCodeGuard.CODE_LENGTH);
        codeGuard.store(identifier, code);
        return code;
    }

    public void verifyCode(String identifier, String inputCode) {
        codeGuard.verify(identifier, inputCode);
    }

    /**
     * {@inheritDoc}
     *
     * <p>The send is counted and the code stored first, for any address; only then is it looked up,
     * and mailed only when some account is registered with it. A caller cannot tell the two apart.
     */
    @Override
    public void sendEmailCode(String email) {
        String address = LoginIdentifiers.normalize(email);
        String code = this.issueCode(address);
        withoutSayingWhy(() -> {
            List<UserAccount> registered = accountService.listRegisteredWith(address);
            if (!registered.isEmpty()) {
                this.mailCode(address, code, soleTenantOf(registered), this.sharedNameOf(registered));
            }
        });
    }

    @Override
    public void sendMobileCode(String mobile) {
        String number = LoginIdentifiers.normalize(mobile);
        // Decided from the number's country alone, before anyone is looked up.
        SmsCodeRoute.require(messageService, number);
        String code = this.issueCode(number);
        withoutSayingWhy(() -> {
            List<UserAccount> registered = accountService.listRegisteredWith(number);
            if (!registered.isEmpty()) {
                this.textCode(number, code, soleTenantOf(registered));
            }
        });
    }

    /**
     * The tenant a sign-in code is sent for: the one tenant every account registered with the
     * identifier belongs to, and the platform (null) when they are spread over several — the code
     * opens all of them, so it is no single tenant's message.
     */
    private static Long soleTenantOf(List<UserAccount> registered) {
        List<Long> tenants = registered.stream().map(UserAccount::getTenantId)
                .filter(Objects::nonNull).distinct().toList();
        return tenants.size() == 1 ? tenants.getFirst() : null;
    }

    /** The name to greet with: used only when every account registered with the address agrees on it. */
    private String sharedNameOf(List<UserAccount> registered) {
        List<String> names = registered.stream().map(accountService::noticeNameOf)
                .filter(StringUtils::isNotBlank).distinct().toList();
        return names.size() == 1 ? names.getFirst() : "";
    }

    private static void withoutSayingWhy(Runnable attempt) {
        try {
            attempt.run();
        } catch (BusinessException e) {
            log.debug("Verification code request refused; answered uniformly anyway: {}", e.getMessage());
        } catch (RuntimeException e) {
            log.error("Verification code request failed; answered uniformly anyway.", e);
        }
    }

    private void deliverEmailCode(String email, Long tenantId, String name) {
        email = LoginIdentifiers.normalize(email);
        this.mailCode(email, this.issueCode(email), tenantId, name);
    }

    private void deliverMobileCode(String mobile, Long tenantId) {
        mobile = LoginIdentifiers.normalize(mobile);
        this.textCode(mobile, this.issueCode(mobile), tenantId);
    }

    private void mailCode(String email, String code, Long tenantId, String name) {
        SendMailDTO mail = SendMailDTO.ofTemplate(List.of(email), TEMPLATE_CODE,
                new VerificationCodeVariables(code, CODE_EXPIRY_MINUTES, name), MessageScope.PLATFORM);
        sendCode(tenantId, () -> messageService.sendMail(mail));
    }

    private void textCode(String mobile, String code, Long tenantId) {
        SendSmsDTO sms = SendSmsDTO.ofTemplate(mobile, TEMPLATE_CODE,
                new VerificationCodeVariables(code, CODE_EXPIRY_MINUTES), MessageScope.PLATFORM);
        sendCode(tenantId, () -> messageService.sendSms(sms));
    }

    /** Send in the tenant the code is for, so the send is filed under it; a refused send is logged, not thrown. */
    private static void sendCode(Long tenantId, Runnable send) {
        try {
            if (tenantId == null) {
                send.run();
            } else {
                ContextUtils.inTenantContext(tenantId, send);
            }
        } catch (BusinessException e) {
            log.error("Verification code send rejected: {}", e.getMessage());
        }
    }

    @Override
    public AuthenticationResult authenticateByCode(String identifier, String code) {
        LoginChannel channel = LoginChannel.of(identifier);
        LoginMethod method = channel == LoginChannel.EMAIL ? LoginMethod.EMAIL_CODE : LoginMethod.SMS_CODE;
        String proven = LoginIdentifiers.normalize(identifier);
        List<UserAccount> registered;
        try {
            this.verifyCode(proven, code);
            registered = accountService.listRegisteredWith(proven);
            // No account has it: no code was ever sent, so this one was a guess. Answered as a wrong code.
            if (registered.isEmpty()) {
                throw incorrectCode();
            }
        } catch (BusinessException e) {
            // Before any tenant is chosen: one row, no account, read by the platform only.
            history.record(LoginEvent.LOGIN_FAILED, null, null, channel, method,
                    StringUtils.defaultString(e.getErrorCode(), e.getMessage()));
            throw e;
        }
        AuthenticationResult result;
        try {
            result = this.afterProof(new Proof(method, proven), registered);
        } catch (BusinessException e) {
            history.record(LoginEvent.LOGIN_FAILED, null, null, channel, method,
                    StringUtils.defaultString(e.getErrorCode(), e.getMessage()));
            throw e;
        }
        UserInfo entered = result.userInfo();
        history.record(LoginEvent.LOGIN_SUCCESS, entered == null ? null : entered.getUserId(),
                entered == null ? null : entered.getTenantId(), channel, method, null);
        return result;
    }

    /**
     * An identifier was proven: enter the one account it opens, or hand back the accounts to choose
     * from with the token the choice is made with.
     */
    private AuthenticationResult afterProof(Proof proof, List<UserAccount> registered) {
        List<AccountOption> options = this.optionsOf(registered);
        if (options.isEmpty() && ClientInfo.current().isApp()) {
            if (registered.stream().anyMatch(AdministratorAccounts::isPlatform)) {
                throw platformOnApp();
            }
            if (registered.stream().anyMatch(account -> account.getConsultantId() != null)) {
                throw consultantOnApp();
            }
        }
        if (options.isEmpty() && onlyConsultantAccounts(registered)) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.CONSULTANT_NO_ACCESS, CONSULTANT_NO_ACCESS_MESSAGE);
        }
        Long autoEnter = autoEnterAccount(options);
        if (autoEnter != null) {
            return this.entering(autoEnter, proof);
        }
        AuthenticationResult.NoEnterableReason reason = noEnterableReason(registered, options);
        // Nothing to choose from: no token, since there is nothing to spend it on.
        String token = reason == null ? this.issueIdentifierToken(proof) : null;
        return AuthenticationResult.choicePending(options, token, reason, proof);
    }

    private static boolean onlyConsultantAccounts(List<UserAccount> registered) {
        return !registered.isEmpty()
                && registered.stream().allMatch(account -> account.getConsultantId() != null);
    }

    // ── password ─────────────────────────────────────────────────────

    @Override
    public AuthenticationResult authenticateByPassword(String tenantCode, String username, String password) {
        if (addressLimiter != null) {
            addressLimiter.count();
        }
        UserAccount account = this.accountNamed(tenantCode, username).orElse(null);
        UserCredential credential = account == null ? null
                : credentialService.findByAccount(account.getId())
                        .filter(held -> StringUtils.isNotBlank(held.getPassword())).orElse(null);
        if (credential == null) {
            // Unknown tenant code, unknown user name, or an account that never set a password.
            throw this.refuseLikeAWrongPassword(loginKey(tenantCode, username), account, password);
        }
        Long accountId = account.getId();
        Long tenantId = account.getTenantId();
        if (credentialService.isPasswordLocked(credential)) {
            history.record(LoginEvent.LOGIN_FAILED, accountId, tenantId, null, LoginMethod.PASSWORD,
                    AccountErrorCodes.PASSWORD_LOCKED);
            throw AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_LOCKED, lockedMessage());
        }
        if (credential.getPasswordLockedUntil() != null) {
            // The lock ran out; this attempt is the first to notice.
            history.record(LoginEvent.UNLOCKED, accountId, tenantId, null, null, null);
            credential.setPasswordLockedUntil(null);
            credentialService.clearPasswordLock(accountId);
        }
        if (!credentialService.matchesPassword(credential, password)) {
            long failures = credentialService.recordPasswordFailure(credential);
            history.record(LoginEvent.LOGIN_FAILED, accountId, tenantId, null, LoginMethod.PASSWORD,
                    AccountErrorCodes.PASSWORD_INCORRECT);
            if (failures >= UserCredentialService.FAILURES_BEFORE_LOCK) {
                history.record(LoginEvent.LOCKED, accountId, tenantId, null, LoginMethod.PASSWORD, null);
                throw AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_LOCKED, lockedMessage());
            }
            throw wrongPassword(failures);
        }
        credentialService.clearPasswordFailures(accountId);
        AuthenticationResult result;
        try {
            result = this.afterPassword(account, credential);
        } catch (BusinessException e) {
            history.record(LoginEvent.LOGIN_FAILED, accountId, tenantId, null, LoginMethod.PASSWORD,
                    StringUtils.defaultString(e.getErrorCode(), e.getMessage()));
            throw e;
        }
        history.record(LoginEvent.LOGIN_SUCCESS, accountId, tenantId, null, LoginMethod.PASSWORD, null);
        return result;
    }

    /**
     * The account a tenant code and a user name name. A deployment without tenants has no codes:
     * the user name is looked up on its own there.
     */
    private Optional<UserAccount> accountNamed(String tenantCode, String username) {
        if (!multiTenant()) {
            return accountService.findByUsername(null, username);
        }
        Long tenantId = tenantInfoService == null ? null : tenantInfoService.findTenantIdByCode(tenantCode);
        return tenantId == null ? Optional.empty() : accountService.findByUsername(tenantId, username);
    }

    private static boolean multiTenant() {
        return SystemConfig.env != null && SystemConfig.env.isEnableMultiTenancy();
    }

    /** What failures are counted under when the sign-in names no password to check: the two names, as typed. */
    private static String loginKey(String tenantCode, String username) {
        return StringUtils.trimToEmpty(tenantCode).toUpperCase(Locale.ROOT) + "\n" + StringUtils.trimToEmpty(username);
    }

    /**
     * Refuse a password sign-in that names no password to check exactly as a wrong password is
     * refused: the same message, the same count-down, the same lock, and the time of one hash.
     * Otherwise the difference would say which tenant codes and user names exist.
     *
     * @param account the account when the names are real and only the password is missing; else null
     */
    private BusinessException refuseLikeAWrongPassword(String loginKey, UserAccount account, String password) {
        history.record(LoginEvent.LOGIN_FAILED, account == null ? null : account.getId(),
                account == null ? null : account.getTenantId(), null, LoginMethod.PASSWORD,
                AccountErrorCodes.ACCOUNT_NOT_FOUND);
        if (credentialService.isUnknownLocked(loginKey)) {
            return AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_LOCKED, lockedMessage());
        }
        credentialService.matchesPassword(null, password);
        long failures = credentialService.recordUnknownFailure(loginKey);
        if (failures >= UserCredentialService.FAILURES_BEFORE_LOCK) {
            return AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_LOCKED, lockedMessage());
        }
        return wrongPassword(failures);
    }

    /**
     * The password was right. What it opens is this account, if the account may use a password and
     * may be entered; an administrator-set password is replaced first.
     */
    private AuthenticationResult afterPassword(UserAccount account, UserCredential credential) {
        // An initial password is one somebody else has seen. On an account that has since been made
        // a tenant administrator's it opens nothing: its holder signs in with a code and sets their
        // own. Said only to someone who has the password, so it tells an outsider nothing.
        if (Boolean.TRUE.equals(credential.getInitialPassword()) && administrators.isTenantAdmin(account.getId())) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_LOGIN_NOT_ALLOWED,
                    ADMIN_INITIAL_PASSWORD_MESSAGE);
        }
        // Past its time an initial password opens nothing: one handed over and never used should not
        // stay a way in. Said only to someone who typed it right. A verification code still signs in,
        // and leads to setting one's own password like any initial one.
        if (UserCredentialServiceImpl.initialPasswordExpired(credential, LocalDateTime.now())) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.INITIAL_PASSWORD_EXPIRED,
                    INITIAL_PASSWORD_EXPIRED_MESSAGE);
        }
        BusinessException webOnly = ClientInfo.current().isApp() ? webOnlyRefusal(account) : null;
        if (webOnly != null) {
            throw webOnly;
        }
        AccountOption option = this.optionOf(account, false, false);
        if (!option.selectable()) {
            throw orgUnavailable(deniedMessage(option));
        }
        return this.entering(account.getId(), new Proof(LoginMethod.PASSWORD, null));
    }

    @Override
    public AuthenticationResult authenticateByThirdParty(Long accountId, LoginMethod method) {
        UserAccount account = accountService.getById(accountId)
                .orElseThrow(() -> new BusinessException("Login denied: account not found."));
        BusinessException webOnly = ClientInfo.current().isApp() ? webOnlyRefusal(account) : null;
        if (webOnly != null) {
            throw webOnly;
        }
        // Checked before an initial password is asked for: replacing it would lead nowhere.
        AccountOption option = this.optionOf(account, false, false);
        if (!option.selectable()) {
            throw orgUnavailable(deniedMessage(option));
        }
        return this.entering(accountId, new Proof(method, null));
    }

    /**
     * Enter the account — unless its password is still the one an administrator set. That password
     * has passed through somebody else's hands, so its holder replaces it before any session opens,
     * however they proved who they are: with the password itself, or with a code. An account that
     * was never given an initial password is not asked for one.
     */
    private AuthenticationResult entering(Long accountId, Proof proof) {
        boolean initial = credentialService.findByAccount(accountId)
                .map(UserCredential::getInitialPassword).filter(Boolean.TRUE::equals).isPresent();
        if (!initial) {
            return AuthenticationResult.resolved(accountInfoService.getUserInfo(accountId), proof);
        }
        UserAccount account = accountService.getById(accountId)
                .orElseThrow(() -> new BusinessException("Login denied: account not found."));
        // The name goes with it: who they are is proven, so this is the account's holder.
        return AuthenticationResult.passwordChangePending(this.optionOf(account, false, false),
                account.getPreferredName(), account.getUsername(), this.issueAccountToken(accountId, proof), proof);
    }

    @Override
    @Transactional
    public AuthenticationResult setFirstPassword(String authToken, String newPassword) {
        return this.spendingPreAuthToken(authToken, held -> {
            UserAccount account = held.accountId() == null ? null
                    : accountService.getById(held.accountId()).orElse(null);
            UserCredential credential = account == null ? null
                    : credentialService.findByAccount(account.getId()).orElse(null);
            if (credential == null) {
                throw preAuthExpired();
            }
            if (!Boolean.TRUE.equals(credential.getInitialPassword())) {
                throw AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_ALREADY_SET,
                        "Your password is already set. Please log in again.");
            }
            // Typed back in, the initial password would stop being initial and stay known to whoever set it.
            if (credentialService.matchesPassword(credential, newPassword)) {
                throw new BusinessException("New password cannot be the same as the initial password.");
            }
            credentialService.setPassword(account, newPassword);
            history.record(LoginEvent.PASSWORD_SET, account.getId(), account.getTenantId(), null, null, null);
            // As whenever a holder sets or changes their password: every session the account has ends.
            // None is this one — it opens only once this returns, after the commit that signs them out.
            sessionService.revokeAccount(account.getId(), null, SessionRevokeReason.KICKED_BY_OTHER_DEVICE);
            AccountOption option = this.optionOf(account, false, false);
            if (!option.selectable()) {
                throw orgUnavailable(deniedMessage(option));
            }
            // Entered the way the person signed in: a code's proof still switches tenant afterwards.
            return AuthenticationResult.resolved(accountInfoService.getUserInfo(account.getId()),
                    new Proof(held.method(), held.identifier()));
        });
    }

    /**
     * The account whose password a code-based reset sets: the one registered with the identifier in
     * the tenant the Org ID names — one {@link #checkResetCode} listed — joined and not frozen.
     * Anything else is answered as a wrong code.
     */
    private UserAccount resetTarget(String tenantCode, String identifier) {
        Optional<UserAccount> target;
        if (!multiTenant()) {
            target = accountService.findRegisteredInTenant(null, identifier);
        } else {
            Long tenantId = tenantInfoService == null ? null : tenantInfoService.findTenantIdByCode(tenantCode);
            target = tenantId == null ? Optional.empty() : accountService.findRegisteredInTenant(tenantId, identifier);
        }
        UserAccount account = target
                .filter(found -> found.getStatus() != null && RESETTABLE_STATUSES.contains(found.getStatus()))
                .filter(LoginServiceImpl::hasUserName)
                .orElseThrow(LoginServiceImpl::incorrectCode);
        // Said only after the code passed, to whoever holds the account's own mobile or email.
        if (administrators.codeOnly(account)) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_LOGIN_NOT_ALLOWED, CODE_ONLY_MESSAGE);
        }
        return account;
    }

    /**
     * The accounts a reset code may set the password of, listed as a login code lists the accounts it
     * opens: the code proves the mobile or email, and every account registered with it is that
     * person's. Nobody types an Org ID first — the person picks the organization here, the way they
     * pick one after logging in with a code.
     *
     * <p>Listed: joined and not frozen, signing in with a password at all, in an organization that is
     * open. When none is, the reason is said, to the holder of the code only.
     */
    @Override
    public List<ResettableAccount> checkResetCode(String identifier, String code) {
        String proven = LoginIdentifiers.normalize(identifier);
        codeGuard.check(proven, code);
        List<UserAccount> registered = accountService.listRegisteredWith(proven);
        // No account has it: no code was ever sent, so this one was a guess. Answered as a wrong code.
        if (registered.isEmpty()) {
            throw incorrectCode();
        }
        List<UserAccount> resettable = registered.stream()
                .filter(account -> account.getStatus() != null && RESETTABLE_STATUSES.contains(account.getStatus()))
                .filter(account -> !administrators.codeOnly(account))
                .filter(LoginServiceImpl::hasUserName)
                .filter(account -> this.unavailableReason(account.getTenantId()) == null)
                .sorted(Comparator.comparing(UserAccount::getLastEnteredTime,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
        if (resettable.isEmpty()) {
            if (registered.stream().anyMatch(administrators::codeOnly)) {
                throw AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_LOGIN_NOT_ALLOWED, CODE_ONLY_MESSAGE);
            }
            // Invited, not joined: the link is the way in, and a password can be set once there.
            if (registered.stream().anyMatch(account -> account.getStatus() == AccountStatus.INVITED)) {
                throw AccountErrorCodes.refusal(AccountErrorCodes.INVITATION_PENDING, INVITATION_PENDING_MESSAGE);
            }
            throw new BusinessException(
                    "Your password can't be reset here. Please contact your organization administrator.");
        }
        return resettable.stream()
                .map(account -> new ResettableAccount(
                        tenantInfoService == null ? null : tenantInfoService.getTenantCode(account.getTenantId()),
                        tenantInfoService == null ? null : tenantInfoService.getTenantName(account.getTenantId()),
                        account.getUsername()))
                .toList();
    }

    @Override
    @Transactional
    public void resetPasswordByCode(String tenantCode, String identifier, String code, String newPassword) {
        // Before the code is spent: a password the rules refuse must not cost the person their code.
        PasswordPolicy.validate(newPassword);
        this.verifyCode(LoginIdentifiers.normalize(identifier), code);
        UserAccount account = this.resetTarget(tenantCode, identifier);
        boolean wasLocked = credentialService.findByAccount(account.getId())
                .map(credentialService::isPasswordLocked).orElse(false);
        credentialService.setPassword(account, newPassword);
        if (wasLocked) {
            history.record(LoginEvent.UNLOCKED, account.getId(), account.getTenantId(),
                    LoginChannel.of(identifier), null, null);
        }
        // This account's sessions and devices only: the password is its own.
        sessionService.revokeAccount(account.getId(), null, SessionRevokeReason.PASSWORD_RESET);
        if (pushDeviceService != null) {
            Long accountId = account.getId();
            AfterCommit.run("unregister push devices", () -> pushDeviceService.unregisterAccount(accountId));
        }
        securityLog.record(securityLog.entry(SecurityAction.PASSWORD_RESET,
                ClientInfo.current().isApp() ? SecurityLogSource.APP : SecurityLogSource.WEB, account));
    }

    @Override
    public void forgetPassword(String tenantCode, String email) {
        invitationService.forgotPassword(tenantCode, email);
    }

    @Override
    @Transactional
    public void resetPassword(String token, String newPassword) {
        invitationService.acceptToken(token, newPassword);
    }

    @Override
    public InvitationInfo inviteInfo(String token) {
        return invitationService.inspectToken(token);
    }

    // ── the single-use sign-in token ─────────────────────────────────

    /**
     * What a sign-in token stands for.
     *
     * @param identifier the mobile or email a code proved. On an identifier token it is what the
     *                   token opens: the accounts registered with it. On an account token it is only
     *                   carried along, for the session that follows; null when a password was the proof
     * @param accountId  the one account whose administrator-set password is waiting to be replaced;
     *                   null for an identifier token
     */
    private record PreAuth(String identifier, Long accountId, LoginMethod method, long issuedAt) {

        String encode() {
            String head = (accountId != null ? "A" : "I") + "|" + method.name() + "|" + issuedAt + "|";
            if (accountId == null) {
                return head + identifier;
            }
            return head + accountId + (identifier == null ? "" : "|" + identifier);
        }

        static PreAuth decode(String value) {
            String[] parts = value == null ? new String[0] : value.split("\\|", 4);
            if (parts.length != 4) {
                return null;
            }
            try {
                LoginMethod method = LoginMethod.valueOf(parts[1]);
                long issuedAt = Long.parseLong(parts[2]);
                if (!"A".equals(parts[0])) {
                    return new PreAuth(parts[3], null, method, issuedAt);
                }
                String[] account = parts[3].split("\\|", 2);
                return new PreAuth(account.length == 2 ? account[1] : null, Long.valueOf(account[0]), method, issuedAt);
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    private static String preAuthKey(String token) {
        return "login:preauth:" + token;
    }

    private String issueIdentifierToken(Proof proof) {
        return this.issue(new PreAuth(proof.identifier(), null, proof.method(), System.currentTimeMillis()));
    }

    private String issueAccountToken(Long accountId, Proof proof) {
        return this.issue(new PreAuth(proof.identifier(), accountId, proof.method(), System.currentTimeMillis()));
    }

    private String issue(PreAuth held) {
        String token = RandomUtils.randomString(PREAUTH_TOKEN_BYTES);
        cacheService.save(preAuthKey(token), held.encode(), PREAUTH_TTL_SECONDS);
        return token;
    }

    /**
     * {@inheritDoc}
     *
     * <p>Only for a session that proved an identifier: the token then opens what that identifier
     * opens. A password session proved one account, and that account is the one that just became
     * unavailable.
     */
    @Override
    public String issueReentryToken(SessionRecord session) {
        if (session == null || StringUtils.isBlank(session.provenIdentifier())) {
            return null;
        }
        return this.issueIdentifierToken(new Proof(methodOf(session), session.provenIdentifier()));
    }

    private static LoginMethod methodOf(SessionRecord session) {
        try {
            return session.loginMethod() == null ? fallbackMethod(session) : LoginMethod.valueOf(session.loginMethod());
        } catch (IllegalArgumentException e) {
            return fallbackMethod(session);
        }
    }

    private static LoginMethod fallbackMethod(SessionRecord session) {
        return LoginChannel.of(session.provenIdentifier()) == LoginChannel.EMAIL
                ? LoginMethod.EMAIL_CODE : LoginMethod.SMS_CODE;
    }

    /**
     * Whether a stored token still stands. An account token dies when that account's password is
     * set again after it was issued: the password it was earned with is gone. An identifier token
     * needs no such check — what it opens is looked up afresh when it is used.
     */
    private PreAuth standing(String value) {
        PreAuth held = PreAuth.decode(value);
        if (held == null || held.accountId() != null
                && sessionService.credentialsChangedSince(held.accountId(), held.issuedAt())) {
            return null;
        }
        return held;
    }

    /** Read a token without spending it. */
    private PreAuth resolvePreAuthToken(String authToken) {
        String value = StringUtils.isBlank(authToken) ? null : cacheService.get(preAuthKey(authToken));
        PreAuth held = this.standing(value);
        if (held == null && value != null) {
            cacheService.clear(preAuthKey(authToken));
        }
        if (held == null) {
            throw preAuthExpired();
        }
        return held;
    }

    /**
     * Spend a token on one step. Taken atomically, so two requests racing with the same token
     * cannot both pass; put back for the time it had left when the step refuses, so a mistyped
     * password or a wrong choice does not send the person back to the start.
     */
    private <T> T spendingPreAuthToken(String authToken, Function<PreAuth, T> step) {
        String value = StringUtils.isBlank(authToken) ? null : cacheService.getAndClear(preAuthKey(authToken));
        PreAuth held = this.standing(value);
        if (held == null) {
            throw preAuthExpired();
        }
        try {
            return step.apply(held);
        } catch (RuntimeException e) {
            long left = PREAUTH_TTL_SECONDS - (System.currentTimeMillis() - held.issuedAt()) / 1000;
            if (left > 0) {
                cacheService.save(preAuthKey(authToken), value, (int) left);
            }
            throw e;
        }
    }

    private static BusinessException preAuthExpired() {
        return AccountErrorCodes.refusal(AccountErrorCodes.AUTH_TOKEN_EXPIRED,
                "Your sign-in step expired. Please log in again.");
    }

    // ── joining ──────────────────────────────────────────────────────

    @Override
    public void sendJoinCode(String rawToken, String channel) {
        String address = invitationService.resolveJoinChannel(rawToken, channel);
        Optional<UserAccount> invited = invitationService.resolveJoinAccount(rawToken);
        Long tenantId = invited.map(UserAccount::getTenantId).orElse(null);
        if ("mobile".equalsIgnoreCase(channel)) {
            SmsCodeRoute.require(messageService, address);
            this.deliverMobileCode(address, tenantId);
        } else {
            this.deliverEmailCode(address, tenantId, invited.map(accountService::noticeNameOf).orElse(""));
        }
    }

    @Override
    public JoinVerification verifyJoinCode(String rawToken, String channel, String code) {
        String proven = "mobile".equalsIgnoreCase(channel) ? "mobile" : "email";
        String address = invitationService.resolveJoinChannel(rawToken, proven);
        this.verifyCode(LoginIdentifiers.normalize(address), code);
        return new JoinVerification(proofGuard.mint(rawToken, proven, address));
    }

    @Override
    public AuthenticationResult confirmJoin(String rawToken, String proof) {
        // Both read before the confirm: it spends the proof and closes the link.
        Optional<UserAccount> joining = invitationService.resolveJoinAccount(rawToken);
        // Null unless the proof was earned on THIS link. A repeated confirm is answered without a
        // proof being asked for, so the link alone — or the link with a proof from another
        // invitation — must never be what opens the account.
        String channel = proofGuard.channelOf(proof, rawToken);
        invitationService.confirmJoin(rawToken, proof);
        if (joining.isEmpty() || channel == null) {
            // A confirm repeated after it succeeded: nothing to enter with, so the client signs in.
            return AuthenticationResult.requireSignIn();
        }
        UserAccount account = joining.get();
        boolean byMobile = "mobile".equals(channel);
        // The address the code went to: the confirm above refuses a proof for any other.
        String identifier = LoginIdentifiers.normalize(byMobile ? account.getMobile() : account.getEmail());
        LoginMethod method = byMobile ? LoginMethod.SMS_CODE : LoginMethod.EMAIL_CODE;
        history.record(LoginEvent.LOGIN_SUCCESS, account.getId(), account.getTenantId(),
                byMobile ? LoginChannel.MOBILE : LoginChannel.EMAIL, method, null);
        return AuthenticationResult.resolved(accountInfoService.getUserInfo(account.getId()),
                        new Proof(method, identifier))
                .withPrefill(new AuthenticationResult.JoinPrefill(channel, identifier,
                        tenantInfoService == null ? null : tenantInfoService.getTenantCode(account.getTenantId()),
                        account.getUsername()));
    }

    // ── the accounts an identifier opens ─────────────────────────────

    private String unavailableReason(Long tenantId) {
        if (tenantInfoService == null || tenantInfoService.isTenantActive(tenantId)) {
            return null;
        }
        return "Unavailable";
    }

    /**
     * The accounts to offer, of those registered with a proven identifier.
     *
     * <p>Only joined accounts: an invitation is accepted through its link, never from here. A
     * consultant's account is offered while its authorization stands. The APP is offered neither
     * platform nor consultant accounts.
     */
    private List<AccountOption> optionsOf(List<UserAccount> registered) {
        boolean app = ClientInfo.current().isApp();
        List<UserAccount> listed = registered.stream()
                .filter(account -> !app || webOnlyRefusal(account) == null)
                .filter(account -> account.getConsultantId() != null
                        ? account.getStatus() == AccountStatus.ACTIVE && this.consultantMayEnter(account)
                        : account.getStatus() != null && LISTED_STATUSES.contains(account.getStatus()))
                .toList();
        if (listed.isEmpty()) {
            return List.of();
        }
        Set<Long> locked = credentialService.findPasswordLockedAccounts(
                listed.stream().map(UserAccount::getId).toList());
        Map<Long, LocalDateTime> enteredAt = new HashMap<>();
        listed.forEach(account -> {
            if (account.getLastEnteredTime() != null) {
                enteredAt.put(account.getId(), account.getLastEnteredTime());
            }
        });
        List<AccountOption> options = listed.stream()
                .map(account -> this.optionOf(account, locked.contains(account.getId()), false))
                .toList();
        // Of the ones that can be entered now, the one entered most recently.
        Long lastUsed = options.stream().filter(AccountOption::selectable)
                .map(AccountOption::accountId).filter(enteredAt::containsKey)
                .max(Comparator.comparing(enteredAt::get)).orElse(null);
        return options.stream()
                .map(option -> Objects.equals(option.accountId(), lastUsed) ? asLastUsed(option) : option)
                .sorted(Comparator.comparing(AccountOption::selectable).reversed())
                .toList();
    }

    private AccountOption optionOf(UserAccount account, boolean locked, boolean lastUsed) {
        Long tenantId = account.getTenantId();
        return new AccountOption(account.getId(), tenantId,
                tenantInfoService == null ? null : tenantInfoService.getTenantName(tenantId),
                tenantInfoService == null ? null : tenantInfoService.getTenantCode(tenantId),
                displayStatus(account.getStatus(), locked), locked,
                account.getConsultantId() != null, this.unavailableReason(tenantId), lastUsed);
    }

    private static AccountOption asLastUsed(AccountOption option) {
        return new AccountOption(option.accountId(), option.tenantId(), option.tenantName(), option.tenantCode(),
                option.status(), option.locked(), option.consultant(), option.unavailableReason(), true);
    }

    /** Whether the authorization behind a consultant's account stands today. */
    private boolean consultantMayEnter(UserAccount account) {
        return consultantService.grantStands(account.getId());
    }

    /**
     * The status the tenant list shows. A password lock is not stored on the account; it is shown
     * as Locked so the list explains itself, while a code still enters the account.
     */
    static AccountStatus displayStatus(AccountStatus stored, boolean passwordLocked) {
        if (stored == AccountStatus.ACTIVE && passwordLocked) {
            return AccountStatus.LOCKED;
        }
        return stored;
    }

    /**
     * The account to enter without asking: the only one there is, or — among several — the one
     * entered most recently.
     */
    static Long autoEnterAccount(List<AccountOption> options) {
        List<AccountOption> enterable = options.stream().filter(AccountOption::selectable).toList();
        if (options.size() == 1 && enterable.size() == 1) {
            return enterable.getFirst().accountId();
        }
        return enterable.stream().filter(AccountOption::lastUsed)
                .map(AccountOption::accountId).findFirst().orElse(null);
    }

    private static AuthenticationResult.NoEnterableReason noEnterableReason(List<UserAccount> registered,
                                                                            List<AccountOption> options) {
        if (!options.isEmpty()) {
            return null;
        }
        boolean onlyInvitations = !registered.isEmpty()
                && registered.stream().allMatch(LoginServiceImpl::awaitingJoin);
        return onlyInvitations ? AuthenticationResult.NoEnterableReason.NOT_JOINED
                : AuthenticationResult.NoEnterableReason.DEACTIVATED;
    }

    private static boolean awaitingJoin(UserAccount account) {
        return account.getStatus() == AccountStatus.PENDING || account.getStatus() == AccountStatus.INVITED;
    }

    private static BusinessException noCompanyRefusal(List<UserAccount> registered) {
        if (onlyConsultantAccounts(registered)) {
            return AccountErrorCodes.refusal(AccountErrorCodes.CONSULTANT_NO_ACCESS, CONSULTANT_NO_ACCESS_MESSAGE);
        }
        return registered.stream().anyMatch(LoginServiceImpl::awaitingJoin)
                ? AccountErrorCodes.refusal(AccountErrorCodes.INVITATION_PENDING, INVITATION_PENDING_MESSAGE)
                : AccountErrorCodes.refusal(AccountErrorCodes.NO_COMPANY, NO_COMPANY_MESSAGE);
    }

    @Override
    public List<AccountOption> listTenants(String authToken) {
        PreAuth held = this.resolvePreAuthToken(authToken);
        if (held.accountId() != null) {
            return accountService.getById(held.accountId())
                    .map(account -> List.of(this.optionOf(account, false, false))).orElse(List.of());
        }
        return this.optionsOf(accountService.listRegisteredWith(held.identifier()));
    }

    @Override
    public AuthenticationResult selectTenant(String authToken, Long accountId) {
        return this.spendingPreAuthToken(authToken, held -> {
            if (held.accountId() != null) {
                throw AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_REQUIRED, INITIAL_PASSWORD_FIRST_MESSAGE);
            }
            return this.enter(new Proof(held.method(), held.identifier()), accountId);
        });
    }

    /** Enter one of the accounts a proven identifier opens. */
    private AuthenticationResult enter(Proof proof, Long accountId) {
        List<UserAccount> registered = accountService.listRegisteredWith(proof.identifier());
        if (ClientInfo.current().isApp()) {
            BusinessException webOnly = registered.stream()
                    .filter(account -> Objects.equals(account.getId(), accountId))
                    .map(LoginServiceImpl::webOnlyRefusal).filter(Objects::nonNull).findFirst().orElse(null);
            if (webOnly != null) {
                throw webOnly;
            }
        }
        AccountOption chosen = this.optionsOf(registered).stream()
                .filter(option -> option.accountId().equals(accountId))
                .findFirst()
                .orElseThrow(() -> new BusinessException("That organization is not available for your account."));
        if (!chosen.selectable()) {
            throw orgUnavailable(deniedMessage(chosen));
        }
        return this.entering(accountId, proof);
    }

    // ── opening the session ──────────────────────────────────────────

    @Override
    public String openSession(AuthenticationResult result) {
        Assert.isTrue(result != null && result.isResolved() && result.proof() != null,
                "A session is opened for a resolved sign-in only.");
        return this.openSession(result.userInfo().getUserId(), result.proof().method(), result.proof().identifier());
    }

    @Override
    public String openSession(Long accountId, LoginMethod method, String provenIdentifier) {
        UserAccount account = accountService.getById(accountId)
                .orElseThrow(() -> new BusinessException("Login denied: account not found."));
        this.requireEnterableTenant(account.getTenantId());
        if (account.getStatus() != AccountStatus.ACTIVE && account.getStatus() != AccountStatus.LOCKED) {
            throw orgUnavailable(accountDeniedMessage(account.getStatus()));
        }
        ClientInfo client = ClientInfo.current();
        BusinessException webOnly = client.isApp() ? webOnlyRefusal(account) : null;
        if (webOnly != null) {
            throw webOnly;
        }
        // The one place a session opens, so the one place that holds the rule for every way in: each
        // sign-in asks for the initial password to be replaced first, and one that did not is refused here.
        if (credentialService.findByAccount(accountId)
                .map(UserCredential::getInitialPassword).filter(Boolean.TRUE::equals).isPresent()) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_REQUIRED, INITIAL_PASSWORD_FIRST_MESSAGE);
        }
        String sessionId = sessionStore.create(account.getId(), account.getTenantId(),
                method == null ? null : method.name(), StringUtils.trimToNull(provenIdentifier),
                client.platform(), client.appVersion(), client.deviceModel(), client.osVersion());
        accountService.markEntered(account.getId());
        return sessionId;
    }

    /**
     * No session is opened in a tenant that is not active, or still being set up. Skipped when
     * multi-tenancy is off; when it is on and the tenant module is missing, sign-in is refused
     * rather than let through unchecked.
     */
    private void requireEnterableTenant(Long tenantId) {
        if (!multiTenant()) {
            return;
        }
        if (tenantInfoService == null) {
            throw new BusinessException("Login denied: this organization is not active.");
        }
        if (!tenantInfoService.isTenantProvisioned(tenantId)) {
            throw new BusinessException("Login denied: this organization is still being set up.");
        }
        if (!tenantInfoService.isTenantActive(tenantId)) {
            throw new BusinessException("Login denied: this organization is not active.");
        }
    }

    // ── moving between tenants, signed in ────────────────────────────

    @Override
    public boolean canSwitchTenant(SessionRecord session) {
        if (StringUtils.isNotBlank(session.provenIdentifier())) {
            return this.optionsOf(accountService.listRegisteredWith(session.provenIdentifier())).stream()
                    .anyMatch(option -> !Objects.equals(option.accountId(), session.accountId()));
        }
        return accountService.getById(session.accountId())
                .map(account -> !StringUtils.isAllBlank(account.getMobile(), account.getEmail()))
                .orElse(false);
    }

    @Override
    public List<AccountOption> myTenants(SessionRecord session) {
        return this.optionsOf(accountService.listRegisteredWith(this.provenBy(session)));
    }

    /**
     * The identifier the session has proven, or the refusal that sends the client to prove one.
     * A session that signed in with a password — or through a third party — proved one account;
     * the accounts in other tenants are opened by a mobile or an email, and it has shown neither.
     */
    private String provenBy(SessionRecord session) {
        if (StringUtils.isNotBlank(session.provenIdentifier())) {
            return session.provenIdentifier();
        }
        UserAccount account = this.accountOf(session);
        String mobile = LoginIdentifiers.normalize(account.getMobile());
        String email = LoginIdentifiers.normalize(account.getEmail());
        if (mobile == null && email == null) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.SWITCH_UNAVAILABLE,
                    "This account has no mobile number or email to verify, so it cannot switch organization.");
        }
        BusinessException e = AccountErrorCodes.refusal(AccountErrorCodes.SWITCH_NEEDS_VERIFICATION,
                "Verify your mobile number or email to switch organization.");
        // The account's own contacts, to its own signed-in holder: shown as they are.
        if (mobile != null) {
            e.withErrorDetail("mobile", mobile);
            e.withErrorDetail("mobileReachable", SmsCodeRoute.reaches(messageService, mobile));
        }
        if (email != null) {
            e.withErrorDetail("email", email);
        }
        throw e;
    }

    private UserAccount accountOf(SessionRecord session) {
        return accountService.getById(session.accountId())
                .orElseThrow(() -> new UserNotFoundException("Invalid session ID"));
    }

    /** The session account's own mobile or email, by channel; refused when it has none. */
    private String ownContact(UserAccount account, String channel) {
        boolean byMobile = "mobile".equalsIgnoreCase(channel);
        if (!byMobile && !"email".equalsIgnoreCase(channel)) {
            throw new BusinessException("Verify with your mobile number or your email.");
        }
        String address = LoginIdentifiers.normalize(byMobile ? account.getMobile() : account.getEmail());
        if (address == null) {
            throw new BusinessException(byMobile ? "This account has no mobile number to verify."
                    : "This account has no email to verify.");
        }
        return address;
    }

    @Override
    public void sendSwitchCode(SessionRecord session, String channel) {
        UserAccount account = this.accountOf(session);
        String address = this.ownContact(account, channel);
        if ("mobile".equalsIgnoreCase(channel)) {
            SmsCodeRoute.require(messageService, address);
            this.deliverMobileCode(address, account.getTenantId());
        } else {
            this.deliverEmailCode(address, account.getTenantId(), accountService.noticeNameOf(account));
        }
    }

    @Override
    public List<AccountOption> verifySwitchCode(String sessionId, SessionRecord session, String channel,
                                                   String code) {
        String address = this.ownContact(this.accountOf(session), channel);
        this.verifyCode(address, code);
        // Kept for as long as this sign-in lasts, and carried to the session a switch opens.
        sessionStore.prove(sessionId, address)
                .orElseThrow(() -> new UserNotFoundException("Invalid session ID"));
        return this.optionsOf(accountService.listRegisteredWith(address));
    }

    @Override
    public AuthenticationResult switchTenant(SessionRecord session, Long accountId) {
        return this.enter(new Proof(methodOf(session), this.provenBy(session)), accountId);
    }

    @Override
    public AuthenticationResult leaveTenant(SessionRecord session) {
        if (StringUtils.isBlank(session.provenIdentifier())) {
            return AuthenticationResult.requireSignIn();
        }
        Proof proof = new Proof(methodOf(session), session.provenIdentifier());
        List<UserAccount> registered = accountService.listRegisteredWith(proof.identifier());
        List<AccountOption> options = this.optionsOf(registered);
        if (options.isEmpty()) {
            throw noCompanyRefusal(registered);
        }
        return AuthenticationResult.choicePending(options, this.issueIdentifierToken(proof), null, proof);
    }
}
