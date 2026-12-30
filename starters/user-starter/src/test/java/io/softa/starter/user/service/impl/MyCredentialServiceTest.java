package io.softa.starter.user.service.impl;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.message.MessageScope;
import io.softa.framework.orm.service.CacheService;
import io.softa.framework.orm.service.TenantInfoService;
import io.softa.framework.web.session.SessionRecord;
import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.starter.message.mail.dto.SendMailDTO;
import io.softa.starter.message.service.MessageService;
import io.softa.starter.message.sms.dto.SendSmsDTO;
import io.softa.starter.user.constant.AccountErrorCodes;
import io.softa.starter.user.dto.MeCredentialRequests.ChangeResult;
import io.softa.starter.user.dto.MeCredentialRequests.NewValueCheck;
import io.softa.starter.user.dto.MeCredentialRequests.SkippedTenant;
import io.softa.starter.user.dto.MyAccountSummary;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserCredential;
import io.softa.starter.user.entity.UserSecurityLog;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.LoginEvent;
import io.softa.starter.user.enums.SecurityAction;
import io.softa.starter.user.service.LoginService;
import io.softa.starter.user.service.MyCredentialService.Contact;
import io.softa.starter.user.service.UserAccountService;
import io.softa.starter.user.service.UserCredentialService;
import io.softa.starter.user.service.UserSecurityLogService;
import io.softa.starter.user.service.UserSessionService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The holder of the signed-in account changing its password, its mobile and its email.
 *
 * <p>Each step spends the ticket of the one before. The change is this account's: the same person's
 * accounts in other tenants follow only when asked to, only after the OLD value has taken a code,
 * and each in a transaction of its own. Every other device of an account that changed is signed out
 * while the one making the change stays.
 */
class MyCredentialServiceTest {

    private static final Long ACCOUNT = 100L;
    private static final Long ACME = 1L;
    private static final Long GLOBEX = 2L;
    private static final Long INITECH = 3L;
    private static final String MOBILE = "+6591234567";
    private static final String NEW_MOBILE = "+6598765432";
    private static final String EMAIL = "ada@acme.com";
    private static final String NEW_EMAIL = "ada.l@acme.com";
    private static final String SESSION = "this-device";

    private final Map<String, String> cache = new HashMap<>();
    private final Map<String, Integer> ttls = new HashMap<>();
    private final Map<String, Long> counters = new HashMap<>();
    private final Map<String, Set<String>> sets = new HashMap<>();
    private final UserAccountService accountService = mock(UserAccountService.class);
    private final UserCredentialService credentialService = mock(UserCredentialService.class);
    private final AdministratorAccounts administrators = mock(AdministratorAccounts.class);
    private final LoginService loginService = mock(LoginService.class);
    private final VerificationCodeGuard codeGuard = mock(VerificationCodeGuard.class);
    private final MessageService messages = mock(MessageService.class);
    /** Every send, in order, with the tenant it was made in. */
    private final List<Sent> sends = new ArrayList<>();
    private final UserSessionService sessions = mock(UserSessionService.class);
    private final UserSecurityLogService securityLog = mock(UserSecurityLogService.class);
    private final LoginHistoryRecorder history = mock(LoginHistoryRecorder.class);
    private final TenantInfoService tenants = mock(TenantInfoService.class);
    private final PasswordChangeNotices passwordNotices = mock(PasswordChangeNotices.class);
    private final MyCredentialServiceImpl service = new MyCredentialServiceImpl();
    private final UserAccount account = new UserAccount();
    private final UserCredential credential = new UserCredential();

    MyCredentialServiceTest() {
        ReflectionTestUtils.setField(service, "accountService", accountService);
        ReflectionTestUtils.setField(service, "credentialService", credentialService);
        ReflectionTestUtils.setField(service, "administrators", administrators);
        ReflectionTestUtils.setField(service, "loginService", loginService);
        ReflectionTestUtils.setField(service, "codeGuard", codeGuard);
        ReflectionTestUtils.setField(service, "cacheService", inMemoryCache());
        ReflectionTestUtils.setField(service, "messageService", messages);
        when(messages.sendMail(any())).thenAnswer(inv -> this.recordSend(inv.getArgument(0)));
        when(messages.sendSms(any())).thenAnswer(inv -> this.recordSend(inv.getArgument(0)));
        when(messages.canSendSms(anyString(), anyString())).thenReturn(true);
        ReflectionTestUtils.setField(service, "sessionService", sessions);
        ReflectionTestUtils.setField(service, "securityLog", securityLog);
        ReflectionTestUtils.setField(service, "history", history);
        ReflectionTestUtils.setField(service, "mobileFormat", InvitationServiceTestSupport.mobileFormat());
        ReflectionTestUtils.setField(service, "tenantInfoService", tenants);
        ReflectionTestUtils.setField(service, "passwordNotices", passwordNotices);
        // No transaction is open in a unit test: each "new transaction" runs its work at once, and
        // what waits for a commit runs at once too.
        ReflectionTestUtils.setField(service, "transactionManager", mock(PlatformTransactionManager.class));

        account.setId(ACCOUNT);
        account.setTenantId(ACME);
        account.setStatus(AccountStatus.ACTIVE);
        account.setUsername("E001");
        account.setMobile(MOBILE);
        account.setEmail(EMAIL);
        when(accountService.getById(ACCOUNT)).thenReturn(Optional.of(account));
        // The service writes the value where the rows live; the test's row follows.
        doAnswer(inv -> {
            this.rowOf(inv.getArgument(0)).setMobile(inv.getArgument(1));
            return null;
        }).when(accountService).changeMobile(anyLong(), anyString());
        doAnswer(inv -> {
            this.rowOf(inv.getArgument(0)).setEmail(inv.getArgument(1));
            return null;
        }).when(accountService).changeEmail(anyLong(), anyString());
        credential.setAccountId(ACCOUNT);
        credential.setPassword("hash");
        when(credentialService.hasPassword(ACCOUNT)).thenReturn(true);
        when(credentialService.findByAccount(ACCOUNT)).thenReturn(Optional.of(credential));
        when(credentialService.matchesPassword(credential, "right")).thenReturn(true);
        when(administrators.ownPasswordAllowed(eq(account), eq(true))).thenReturn(true);
        when(sessions.currentSessionId()).thenReturn(SESSION);
        when(tenants.getTenantName(ACME)).thenReturn("Acme");
        when(tenants.getTenantName(GLOBEX)).thenReturn("Globex");
        when(tenants.getTenantName(INITECH)).thenReturn("Initech");
        when(tenants.getTenantCode(ACME)).thenReturn("ACME");
        when(securityLog.entry(any(), any(), any())).thenAnswer(invocation -> {
            UserSecurityLog row = new UserSecurityLog();
            row.setAction(invocation.getArgument(0));
            row.setAccountId(invocation.<UserAccount>getArgument(2).getId());
            return row;
        });
    }

    private final Map<Long, UserAccount> others = new HashMap<>();

    private UserAccount rowOf(Long id) {
        return ACCOUNT.equals(id) ? account : others.get(id);
    }

    /** The same person's joined account in another tenant, holding the same mobile and email. */
    private UserAccount elsewhere(Long id, Long tenantId) {
        UserAccount other = new UserAccount();
        other.setId(id);
        other.setTenantId(tenantId);
        other.setStatus(AccountStatus.ACTIVE);
        other.setMobile(MOBILE);
        other.setEmail(EMAIL);
        others.put(id, other);
        when(accountService.listJoinedElsewhere(eq(account), anyString()))
                .thenAnswer(inv -> List.copyOf(others.values()));
        return other;
    }

    private CacheService inMemoryCache() {
        CacheService cacheService = mock(CacheService.class);
        doAnswer(inv -> {
            ttls.put(inv.getArgument(0), inv.getArgument(2));
            return cache.put(inv.getArgument(0), inv.getArgument(1).toString());
        }).when(cacheService).save(anyString(), any(), anyInt());
        when(cacheService.get(anyString())).thenAnswer(inv -> cache.get(inv.<String>getArgument(0)));
        when(cacheService.getAndClear(anyString())).thenAnswer(inv -> cache.remove(inv.<String>getArgument(0)));
        when(cacheService.increment(anyString(), anyLong()))
                .thenAnswer(inv -> counters.merge(inv.getArgument(0), 1L, Long::sum));
        when(cacheService.addToBoundedSet(anyString(), anyString(), anyInt(), anyInt())).thenAnswer(inv -> {
            Set<String> set = sets.computeIfAbsent(inv.getArgument(0), k -> new HashSet<>());
            if (set.contains(inv.<String>getArgument(1))) {
                return true;
            }
            if (set.size() >= inv.<Integer>getArgument(2)) {
                return false;
            }
            return set.add(inv.getArgument(1));
        });
        return cacheService;
    }

    private <T> T signedIn(Supplier<T> action) {
        Context context = new Context();
        context.setUserId(ACCOUNT);
        context.setTenantId(ACME);
        return ContextHolder.callWith(context, action::get);
    }

    private void signedIn(Runnable action) {
        this.signedIn(() -> {
            action.run();
            return null;
        });
    }

    private static String errorCodeOf(Throwable e) {
        return ((BusinessException) e).getErrorCode();
    }

    private record Sent(Object message, Long tenantId) {

        String template() {
            return message instanceof SendSmsDTO sms ? sms.getTemplateCode() : ((SendMailDTO) message).getTemplateCode();
        }

        String to() {
            return message instanceof SendSmsDTO sms ? sms.getPhoneNumber() : ((SendMailDTO) message).getTo().getFirst();
        }

        MessageScope scope() {
            return message instanceof SendSmsDTO sms ? sms.getScope() : ((SendMailDTO) message).getScope();
        }

        Map<String, Object> variables() {
            return message instanceof SendSmsDTO sms ? sms.getTemplateVariables()
                    : ((SendMailDTO) message).getTemplateVariables();
        }
    }

    private Long recordSend(Object message) {
        sends.add(new Sent(message, ContextHolder.getContext().getTenantId()));
        return 1L;
    }

    /** What was sent that is not a verification code. */
    private List<Sent> notices() {
        return sends.stream().filter(sent -> !"user.verification-code".equals(sent.template())).toList();
    }

    private List<Sent> codes() {
        return sends.stream().filter(sent -> "user.verification-code".equals(sent.template())).toList();
    }

    private UserSecurityLog logged(SecurityAction action, Long accountId) {
        ArgumentCaptor<UserSecurityLog> rows = ArgumentCaptor.forClass(UserSecurityLog.class);
        verify(securityLog, atLeastOnce()).record(rows.capture());
        return rows.getAllValues().stream()
                .filter(row -> row.getAction() == action && accountId.equals(row.getAccountId()))
                .findFirst().orElseThrow();
    }

    private String proved(Contact contact, String method) {
        return "password".equals(method)
                ? signedIn(() -> service.verifyCurrent(contact, "password", null, "right", null))
                : signedIn(() -> service.verifyCurrent(contact, "code", "123456", null, null));
    }

    private NewValueCheck named(Contact contact, String method, String newValue) {
        String ticket = proved(contact, method);
        return signedIn(() -> service.checkNew(contact, ticket, newValue));
    }

    // ── the summary ─────────────────────────────────────────────────

    @Test
    void theSummary_carriesTheHoldersMobileAndEmail_maskedAndInFull_andWhatTheAccountMayDo() {
        SessionRecord session = mock(SessionRecord.class);
        when(sessions.currentSession()).thenReturn(Optional.of(session));
        when(loginService.canSwitchTenant(session)).thenReturn(true);

        MyAccountSummary summary = signedIn(service::summary);

        // Their own values, to themselves, in full — and masked, which is what the page shows until
        // its holder asks to see them.
        assertThat(summary.mobile()).isEqualTo(MOBILE);
        assertThat(summary.email()).isEqualTo(EMAIL);
        assertThat(summary.maskedMobile()).isNotEqualTo(MOBILE).contains("*").startsWith("+65");
        assertThat(summary.maskedEmail()).isNotEqualTo(EMAIL).contains("*").endsWith("@acme.com");
        assertThat(summary.username()).isEqualTo("E001");
        assertThat(summary.tenantName()).isEqualTo("Acme");
        assertThat(summary.tenantCode()).isEqualTo("ACME");
        assertThat(summary.accountStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(summary.passwordAllowed()).isTrue();
        assertThat(summary.hasPassword()).isTrue();
        assertThat(summary.canSwitchTenant()).isTrue();
    }

    @Test
    void theSummary_ofAnAccountThatSignsInWithCodesOnly_offersNoPassword() {
        when(credentialService.hasPassword(ACCOUNT)).thenReturn(false);
        when(administrators.ownPasswordAllowed(account, false)).thenReturn(false);

        MyAccountSummary summary = signedIn(service::summary);

        assertThat(summary.passwordAllowed()).isFalse();
        assertThat(summary.hasPassword()).isFalse();
        // No session to ask (the call did not come through one): nothing to switch to.
        assertThat(summary.canSwitchTenant()).isFalse();
    }

    @Test
    void aCallerWithNoRoleAtAll_stillReachesTheirOwnAccount() {
        // An employee who joined a minute ago holds no role; "Me" must work all the same.
        when(accountService.getById(ACCOUNT)).thenAnswer(inv -> {
            assertThat(ContextHolder.getContext().isSkipPermissionCheck()).isTrue();
            return Optional.of(account);
        });

        assertThat(signedIn(service::summary).mobile()).isEqualTo(MOBILE);
    }

    // ── password ────────────────────────────────────────────────────

    @Test
    void theCode_goesToTheAccountsOwnMobileOrEmail_underTheSharedLimits() {
        signedIn(() -> service.sendCurrentCode(Contact.MOBILE));
        signedIn(() -> service.sendCurrentCode(Contact.EMAIL));

        verify(codeGuard).beforeSend(MOBILE);
        verify(codeGuard).store(eq(MOBILE), anyString());
        verify(codeGuard).beforeSend(EMAIL);
        assertThat(codes()).extracting(Sent::to).containsExactly(MOBILE, EMAIL);
        // The mail goes through the platform's servers: a tenant may have none of its own.
        assertThat(codes().get(1).scope()).isEqualTo(MessageScope.PLATFORM);
    }

    @Test
    void anAccountWithNoMobile_isToldSo() {
        account.setMobile(null);

        assertThatThrownBy(() -> signedIn(() -> service.sendCurrentCode(Contact.MOBILE)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.MOBILE_NOT_SET));
        account.setEmail(null);
        assertThatThrownBy(() -> signedIn(() -> service.sendCurrentCode(Contact.EMAIL)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.EMAIL_NOT_SET));
    }

    @Test
    void aMobileOfACountryNoSmsRouteServes_isToldSo_insteadOfWaitingForACode() {
        when(messages.canSendSms(eq(MOBILE), anyString())).thenReturn(false);

        assertThatThrownBy(() -> signedIn(() -> service.sendCurrentCode(Contact.MOBILE)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.SMS_UNAVAILABLE));
        verify(codeGuard, never()).beforeSend(anyString());
    }

    @Test
    void changingThePassword_setsThisAccountsPassword_signsOutEveryOtherDevice_keepsThisOne_andIsLogged() {
        String ticket = signedIn(() -> service.verifyCodeForPassword(Contact.EMAIL, "123456"));
        signedIn(() -> service.changePassword(ticket, "N3w-password"));

        verify(codeGuard).verify(EMAIL, "123456");
        verify(credentialService).setPassword(account, "N3w-password");
        verify(sessions).revokeAccount(ACCOUNT, SESSION, SessionRevokeReason.KICKED_BY_OTHER_DEVICE);
        // Logged with the notice, which goes to the contact the code did not: the email took it here.
        verify(passwordNotices).afterCommit(eq(account),
                argThat(row -> row.getAction() == SecurityAction.PASSWORD_CHANGED), eq(Contact.EMAIL));
        // Spent: the same ticket does not change it twice.
        assertThatThrownBy(() -> signedIn(() -> service.changePassword(ticket, "An0ther-password")))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.TICKET_EXPIRED));
    }

    @Test
    void aPasswordChangedByTheMobilesCode_isToldToTheEmail() {
        String ticket = signedIn(() -> service.verifyCodeForPassword(Contact.MOBILE, "123456"));
        signedIn(() -> service.changePassword(ticket, "N3w-password"));

        verify(passwordNotices).afterCommit(eq(account), any(UserSecurityLog.class), eq(Contact.MOBILE));
    }

    @Test
    void anAccountJustJoined_isHandedATicket_thatSetsItsFirstPassword_withNoCode_andTellsNobody() {
        when(credentialService.hasPassword(ACCOUNT)).thenReturn(false);
        when(administrators.ownPasswordAllowed(account, false)).thenReturn(true);

        // Asked by the join itself, which is signed in to nothing yet.
        String ticket = service.passwordTicketAfterJoin(ACCOUNT);
        signedIn(() -> service.changePassword(ticket, "N3w-password"));

        verify(codeGuard, never()).verify(anyString(), anyString());
        verify(credentialService).setPassword(account, "N3w-password");
        // Part of joining: on the security log, and no "your password was changed" message.
        verify(securityLog).record(any(UserSecurityLog.class));
        verify(passwordNotices, never()).afterCommit(any(), any(), any());
    }

    @Test
    void aJoinedAccountThatHasAPassword_orMayHoldNone_isHandedNoTicket() {
        // It has one already: it is changed the usual way, with a code.
        assertThat(service.passwordTicketAfterJoin(ACCOUNT)).isNull();

        // A consultant's or a platform account's, or one with no user name.
        when(credentialService.hasPassword(ACCOUNT)).thenReturn(false);
        when(administrators.ownPasswordAllowed(account, false)).thenReturn(false);
        assertThat(service.passwordTicketAfterJoin(ACCOUNT)).isNull();

        assertThat(service.passwordTicketAfterJoin(null)).isNull();
    }

    @Test
    void aPasswordTicket_isNotOneForChangingTheMobile() {
        String ticket = signedIn(() -> service.verifyCodeForPassword(Contact.MOBILE, "123456"));

        assertThatThrownBy(() -> signedIn(() -> service.checkNew(Contact.MOBILE, ticket, NEW_MOBILE)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.TICKET_EXPIRED));
    }

    @Test
    void anAccountThatSignsInWithCodesOnly_hasNoPasswordToChange() {
        when(administrators.ownPasswordAllowed(account, true)).thenReturn(false);

        assertThatThrownBy(() -> signedIn(() -> service.verifyCodeForPassword(Contact.MOBILE, "123456")))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.PASSWORD_LOGIN_NOT_ALLOWED));
        verify(codeGuard, never()).verify(anyString(), anyString());
    }

    @Test
    void aLiftedLock_isRecordedWhenThePasswordChanges() {
        credential.setPasswordLockedUntil(LocalDateTime.now().plusMinutes(10));
        when(credentialService.isPasswordLocked(credential)).thenReturn(true);
        String ticket = signedIn(() -> service.verifyCodeForPassword(Contact.MOBILE, "123456"));

        signedIn(() -> service.changePassword(ticket, "N3w-password"));

        verify(history).record(LoginEvent.UNLOCKED, ACCOUNT, ACME, null, null, null);
    }

    @Test
    void aPasswordTheRulesRefuse_keepsTheTicket_soTheHolderCanTryAnother() {
        String ticket = signedIn(() -> service.verifyCodeForPassword(Contact.MOBILE, "123456"));
        doThrow(new BusinessException("Too weak.")).when(credentialService).setPassword(account, "weak");

        assertThatThrownBy(() -> signedIn(() -> service.changePassword(ticket, "weak")))
                .hasMessage("Too weak.");
        signedIn(() -> service.changePassword(ticket, "N3w-password"));

        verify(credentialService).setPassword(account, "N3w-password");
        verify(sessions).revokeAccount(ACCOUNT, SESSION, SessionRevokeReason.KICKED_BY_OTHER_DEVICE);
    }

    // ── tickets ─────────────────────────────────────────────────────

    @Test
    void eachStepsTicket_opensOnlyTheNextStep_onTheSameContact() {
        String password = signedIn(() -> service.verifyCodeForPassword(Contact.MOBILE, "123456"));
        String mobile = proved(Contact.MOBILE, "code");

        // A password ticket names no new mobile; a mobile ticket changes no password, and names no new email.
        assertThatThrownBy(() -> signedIn(() -> service.checkNew(Contact.MOBILE, password, NEW_MOBILE)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.TICKET_EXPIRED));
        assertThatThrownBy(() -> signedIn(() -> service.changePassword(mobile, "N3w-password")))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.TICKET_EXPIRED));
        assertThatThrownBy(() -> signedIn(() -> service.checkNew(Contact.EMAIL, mobile, NEW_EMAIL)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.TICKET_EXPIRED));
        // Presented where it belongs, each still works: a wrong door does not burn the ticket.
        assertThat(signedIn(() -> service.checkNew(Contact.MOBILE, mobile, NEW_MOBILE)).ticket()).isNotBlank();
        signedIn(() -> service.changePassword(password, "N3w-password"));
    }

    @Test
    void aTicketFromAnotherAccount_isRefused_andKeptForItsOwner() {
        String ticket = proved(Contact.MOBILE, "code");
        UserAccount intruder = new UserAccount();
        intruder.setId(200L);
        intruder.setTenantId(ACME);
        intruder.setMobile("+6590000001");
        when(accountService.getById(200L)).thenReturn(Optional.of(intruder));
        Context other = new Context();
        other.setUserId(200L);
        other.setTenantId(ACME);

        assertThatThrownBy(() -> ContextHolder.callWith(other, () -> service.checkNew(Contact.MOBILE, ticket, NEW_MOBILE)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.TICKET_EXPIRED));

        assertThat(signedIn(() -> service.checkNew(Contact.MOBILE, ticket, NEW_MOBILE)).ticket()).isNotBlank();
    }

    @Test
    void aValueReplacedAfterItWasProven_voidsTheTicket_atEveryLaterStep() {
        // HR's Update Login Contacts puts the record's mobile on the account between two steps.
        String toName = proved(Contact.MOBILE, "code");
        account.setMobile("+6590000001");
        assertThatThrownBy(() -> signedIn(() -> service.checkNew(Contact.MOBILE, toName, NEW_MOBILE)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.TICKET_EXPIRED))
                .hasMessageContaining("changed since you started");

        account.setMobile(MOBILE);
        NewValueCheck check = named(Contact.MOBILE, "password", NEW_MOBILE);
        account.setMobile("+6590000001");
        // No code goes to a number this change did not set out from.
        assertThatThrownBy(() -> signedIn(() -> service.sendOldCode(Contact.MOBILE, check.ticket())))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.TICKET_EXPIRED));
        assertThatThrownBy(() -> signedIn(() -> service.verifyOld(Contact.MOBILE, check.ticket(), "111111")))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.TICKET_EXPIRED));
        assertThat(codes()).extracting(Sent::to).doesNotContain("+6590000001");
        verify(codeGuard, never()).verify(eq("+6590000001"), anyString());
    }

    @Test
    void aTicketPutBackAfterAFailedStep_keepsTheLifetimeItHadLeft() {
        String ticket = proved(Contact.MOBILE, "code");
        String key = cache.keySet().stream().filter(k -> k.startsWith("me:ticket:")).findFirst().orElseThrow();
        assertThat(ttls.get(key)).isEqualTo(MyCredentialServiceImpl.TICKET_TTL_SECONDS);

        assertThatThrownBy(() -> signedIn(() -> service.checkNew(Contact.MOBILE, ticket, MOBILE)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.MOBILE_UNCHANGED));

        // Not a fresh ten minutes: failing a step is not a way to hold a ticket open for ever.
        assertThat(ttls.get(key)).isLessThanOrEqualTo(MyCredentialServiceImpl.TICKET_TTL_SECONDS);
        assertThat(cache).containsKey(key);
    }

    // ── proving it is them ──────────────────────────────────────────

    @Test
    void aWrongPassword_countsTowardTheSameLockAsSigningIn() {
        when(credentialService.countPasswordAttempt(credential)).thenReturn(2L);

        assertThatThrownBy(() -> signedIn(() -> service.verifyCurrent(Contact.MOBILE, "password", null, "wrong", null)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.PASSWORD_INCORRECT));
        verify(credentialService).countPasswordAttempt(credential);

        when(credentialService.countPasswordAttempt(credential)).thenReturn((long) UserCredentialService.FAILURES_BEFORE_LOCK);
        assertThatThrownBy(() -> signedIn(() -> service.verifyCurrent(Contact.MOBILE, "password", null, "wrong", null)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.PASSWORD_LOCKED));
        verify(history).record(LoginEvent.LOCKED, ACCOUNT, ACME, null, null, null);
    }

    @Test
    void aLockedPassword_cannotProveItIsThem() {
        when(credentialService.isPasswordLocked(credential)).thenReturn(true);

        assertThatThrownBy(() -> signedIn(() -> service.verifyCurrent(Contact.MOBILE, "password", null, "right", null)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.PASSWORD_LOCKED));
    }

    @Test
    void anAccountWithNoPassword_provesItWithACode() {
        when(credentialService.hasPassword(ACCOUNT)).thenReturn(false);

        assertThatThrownBy(() -> signedIn(() -> service.verifyCurrent(Contact.MOBILE, "password", null, "right", null)))
                .isInstanceOf(BusinessException.class).hasMessageContaining("no password");
        assertThat(proved(Contact.MOBILE, "code")).isNotBlank();
        verify(codeGuard).verify(MOBILE, "123456");
    }

    @Test
    void provingItIsThem_isCappedPerDay_soAPasswordCannotOpenEndlessSends() {
        for (int i = 0; i < MyCredentialServiceImpl.DAILY_VERIFY_LIMIT; i++) {
            proved(Contact.MOBILE, "password");
        }

        assertThatThrownBy(() -> proved(Contact.MOBILE, "password"))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.TOO_MANY_REQUESTS));
    }

    // ── naming the new value ────────────────────────────────────────

    @Test
    void theNewNumber_mustDiffer_mustBeFreeInThisTenant_andTheTicketIsKept() {
        String ticket = proved(Contact.MOBILE, "code");
        UserAccount colleague = new UserAccount();
        colleague.setId(300L);
        when(accountService.findContactHolderInTenant(ACME, "+6590000009", ACCOUNT)).thenReturn(Optional.of(colleague));

        assertThatThrownBy(() -> signedIn(() -> service.checkNew(Contact.MOBILE, ticket, "+65 9123 4567")))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.MOBILE_UNCHANGED));
        assertThatThrownBy(() -> signedIn(() -> service.checkNew(Contact.MOBILE, ticket, "+6590000009")))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.MOBILE_TAKEN));
        assertThat(codes()).isEmpty();

        NewValueCheck check = signedIn(() -> service.checkNew(Contact.MOBILE, ticket, NEW_MOBILE));

        // Asked of this tenant alone: who holds the number elsewhere is none of this account's business.
        verify(accountService).findContactHolderInTenant(ACME, NEW_MOBILE, ACCOUNT);
        assertThat(check.sync()).isEqualTo(MyCredentialServiceImpl.SYNC_NONE);
        assertThat(codes()).extracting(Sent::to).containsExactly(NEW_MOBILE);
    }

    @Test
    void aNumberWithoutItsCountryCode_orOfTheWrongLength_isRefused_andTheTicketKept() {
        String ticket = proved(Contact.MOBILE, "code");

        assertThatThrownBy(() -> signedIn(() -> service.checkNew(Contact.MOBILE, ticket, "98765432")))
                .isInstanceOf(RuntimeException.class);
        assertThatThrownBy(() -> signedIn(() -> service.checkNew(Contact.MOBILE, ticket, "+65987654")))
                .isInstanceOf(RuntimeException.class);

        assertThat(signedIn(() -> service.checkNew(Contact.MOBILE, ticket, "+65 9876 5432")).ticket()).isNotBlank();
    }

    @Test
    void aNumberOfACountryNoSmsRouteServes_isRefusedBeforeACodeIsSent_orTheProbeCounted() {
        String ticket = proved(Contact.MOBILE, "code");
        when(messages.canSendSms(eq(NEW_MOBILE), anyString())).thenReturn(false);

        assertThatThrownBy(() -> signedIn(() -> service.checkNew(Contact.MOBILE, ticket, NEW_MOBILE)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.SMS_UNAVAILABLE));

        assertThat(sets).isEmpty();
        assertThat(codes()).isEmpty();
    }

    @Test
    void anAddressThatIsNotOne_isRefused() {
        String ticket = proved(Contact.EMAIL, "code");

        for (String bad : new String[] {"ada", "ada@acme", "ada @acme.com", "@acme.com", " "}) {
            assertThatThrownBy(() -> signedIn(() -> service.checkNew(Contact.EMAIL, ticket, bad)))
                    .isInstanceOf(BusinessException.class).hasMessage("Enter a valid email address.");
        }
        assertThat(signedIn(() -> service.checkNew(Contact.EMAIL, ticket, " Ada.L@Acme.com ")).ticket()).isNotBlank();
        assertThat(codes()).extracting(Sent::to).containsExactly(NEW_EMAIL);
    }

    @Test
    void probingValues_isCappedPerDay_takenOnesIncluded_butTheSameValueAgainIsFree() {
        String ticket = proved(Contact.MOBILE, "code");
        when(accountService.findContactHolderInTenant(eq(ACME), anyString(), eq(ACCOUNT)))
                .thenReturn(Optional.of(new UserAccount()));
        for (int i = 0; i < MyCredentialServiceImpl.DAILY_NEW_VALUE_LIMIT; i++) {
            String probe = "+659000000" + i;
            assertThatThrownBy(() -> signedIn(() -> service.checkNew(Contact.MOBILE, ticket, probe)))
                    .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.MOBILE_TAKEN));
        }

        assertThatThrownBy(() -> signedIn(() -> service.checkNew(Contact.MOBILE, ticket, NEW_MOBILE)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.TOO_MANY_REQUESTS));
        // One already asked about is answered again; and emails are counted apart from mobiles.
        assertThatThrownBy(() -> signedIn(() -> service.checkNew(Contact.MOBILE, ticket, "+6590000000")))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.MOBILE_TAKEN));
        assertThat(sets.get("me:new-email:account:" + ACCOUNT)).isNull();
    }

    // ── confirming: this account ────────────────────────────────────

    @Test
    void aChangeProvenWithACodeFromTheOldNumber_changesThisAccount_andTellsOnlyTheAccountsEmail() {
        NewValueCheck check = named(Contact.MOBILE, "code", NEW_MOBILE);

        ChangeResult result = signedIn(() -> service.confirm(Contact.MOBILE, check.ticket(), "654321", false));

        verify(codeGuard).verify(NEW_MOBILE, "654321");
        verify(accountService).changeMobile(ACCOUNT, NEW_MOBILE);
        assertThat(account.getMobile()).isEqualTo(NEW_MOBILE);
        // This device stays; every other one of the account is signed out.
        verify(sessions).revokeAccount(ACCOUNT, SESSION, SessionRevokeReason.KICKED_BY_OTHER_DEVICE);
        // The session goes on listing tenants by the value it has just shown it holds.
        verify(sessions).proveCurrent(NEW_MOBILE);
        // The old number took a code: whoever holds it made the change, and needs no telling. The
        // mailbox took no part, and hears: a code to the phone says nothing to it.
        assertThat(notices()).extracting(Sent::to).containsExactly(EMAIL);
        assertThat(notices().getFirst().template()).isEqualTo(MyCredentialServiceImpl.TEMPLATE_LOGIN_MOBILE_CHANGED);
        UserSecurityLog row = logged(SecurityAction.LOGIN_MOBILE_CHANGED, ACCOUNT);
        assertThat(row.getOldValue()).isEqualTo("+65 912****567");
        assertThat(row.getNewValue()).isEqualTo("+65 987****432");
        assertThat(row.getReminderChannels()).isEqualTo("email");
        assertThat(result.synced()).isEmpty();
        assertThat(result.skipped()).isEmpty();
    }

    @Test
    void aChangeProvenWithThePasswordAlone_isToldToTheOldNumber_andToTheAccountsEmail() {
        NewValueCheck check = named(Contact.MOBILE, "password", NEW_MOBILE);

        signedIn(() -> service.confirm(Contact.MOBILE, check.ticket(), "654321", false));

        assertThat(account.getMobile()).isEqualTo(NEW_MOBILE);
        assertThat(notices()).extracting(Sent::to).containsExactly(MOBILE, EMAIL);
        assertThat(notices()).allSatisfy(sent -> {
            assertThat(sent.template()).isEqualTo(MyCredentialServiceImpl.TEMPLATE_LOGIN_MOBILE_CHANGED);
            // The platform's notice, filed under the account's tenant.
            assertThat(sent.scope()).isEqualTo(MessageScope.PLATFORM);
            assertThat(sent.tenantId()).isEqualTo(ACME);
            // In full: it is the owner being told their own numbers.
            assertThat(sent.variables()).containsEntry("oldMobile", "+65 91234567")
                    .containsEntry("newMobile", "+65 98765432");
        });
        UserSecurityLog row = logged(SecurityAction.LOGIN_MOBILE_CHANGED, ACCOUNT);
        assertThat(row.getReminderChannels()).isEqualTo("sms,email");
        assertThat(row.getReminderResult()).isEqualTo("sms:sent,email:sent");
    }

    @Test
    void aNoticeThatCannotBeSent_isRecordedAsFailed_andTheChangeStands() {
        NewValueCheck check = named(Contact.MOBILE, "password", NEW_MOBILE);
        when(messages.sendSms(any())).thenThrow(new BusinessException("No route."));

        signedIn(() -> service.confirm(Contact.MOBILE, check.ticket(), "654321", false));

        assertThat(account.getMobile()).isEqualTo(NEW_MOBILE);
        assertThat(logged(SecurityAction.LOGIN_MOBILE_CHANGED, ACCOUNT).getReminderResult())
                .isEqualTo("sms:failed,email:sent");
    }

    @Test
    void theNoticeAndTheLogRow_waitForTheCommit() {
        NewValueCheck check = named(Contact.MOBILE, "password", NEW_MOBILE);
        TransactionSynchronizationManager.initSynchronization();
        try {
            signedIn(() -> service.confirm(Contact.MOBILE, check.ticket(), "654321", false));

            assertThat(notices()).as("nothing told before the change commits").isEmpty();
            verify(securityLog, never()).record(any());
            for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
                sync.afterCommit();
            }
            assertThat(notices()).hasSize(2);
            assertThat(logged(SecurityAction.LOGIN_MOBILE_CHANGED, ACCOUNT).getReminderResult())
                    .isEqualTo("sms:sent,email:sent");
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void aWrongCodeForTheNewValue_changesNothing_andKeepsTheTicket() {
        NewValueCheck check = named(Contact.MOBILE, "code", NEW_MOBILE);
        doThrow(new BusinessException("Incorrect code.")).when(codeGuard).verify(NEW_MOBILE, "000000");

        assertThatThrownBy(() -> signedIn(() -> service.confirm(Contact.MOBILE, check.ticket(), "000000", false)))
                .hasMessage("Incorrect code.");
        verify(accountService, never()).changeMobile(anyLong(), anyString());

        signedIn(() -> service.confirm(Contact.MOBILE, check.ticket(), "654321", false));
        assertThat(account.getMobile()).isEqualTo(NEW_MOBILE);
    }

    @Test
    void twoAccountsConfirmingOneNumber_theSecondIsToldItIsTaken() {
        NewValueCheck check = named(Contact.MOBILE, "code", NEW_MOBILE);
        // The unique index answers when the check a moment earlier could not.
        doThrow(new DuplicateKeyException("uk_user_account_tenant_mobile"))
                .when(accountService).changeMobile(ACCOUNT, NEW_MOBILE);

        assertThatThrownBy(() -> signedIn(() -> service.confirm(Contact.MOBILE, check.ticket(), "654321", false)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.MOBILE_TAKEN));
        verify(sessions, never()).revokeAccount(any(), any(), any());
        verify(sessions, never()).proveCurrent(anyString());
    }

    @Test
    void theSendAgain_goesToTheValueNamed_andKeepsTheTicket() {
        NewValueCheck check = named(Contact.MOBILE, "code", NEW_MOBILE);

        signedIn(() -> service.resendNewCode(Contact.MOBILE, check.ticket()));

        assertThat(codes()).extracting(Sent::to).containsExactly(NEW_MOBILE, NEW_MOBILE);
        signedIn(() -> service.confirm(Contact.MOBILE, check.ticket(), "654321", false));
        assertThat(account.getMobile()).isEqualTo(NEW_MOBILE);
    }

    // ── the first mobile, the first email ───────────────────────────

    @Test
    void anAccountWithNoMobileYet_addsOne_withTheCodeSentToIt_alone_andItsEmailIsTold() {
        account.setMobile(null);

        NewValueCheck check = signedIn(() -> service.checkNew(Contact.MOBILE, null, NEW_MOBILE));
        assertThat(account.getMobile()).isNull();
        signedIn(() -> service.confirm(Contact.MOBILE, check.ticket(), "654321", false));

        verify(codeGuard).verify(NEW_MOBILE, "654321");
        assertThat(check.sync()).isEqualTo(MyCredentialServiceImpl.SYNC_NONE);
        assertThat(account.getMobile()).isEqualTo(NEW_MOBILE);
        assertThat(notices()).extracting(Sent::to).containsExactly(EMAIL);
    }

    @Test
    void anAccountWithNoContactAndNoPassword_addsItsFirst_theSameWay() {
        account.setMobile(null);
        account.setEmail(null);
        when(credentialService.hasPassword(ACCOUNT)).thenReturn(false);

        NewValueCheck check = signedIn(() -> service.checkNew(Contact.EMAIL, " ", NEW_EMAIL));
        signedIn(() -> service.confirm(Contact.EMAIL, check.ticket(), "654321", false));

        assertThat(account.getEmail()).isEqualTo(NEW_EMAIL);
    }

    @Test
    void addingWithoutATicket_countsTheNumbersNamed_likeAnyOther() {
        account.setMobile(null);
        for (int i = 0; i < MyCredentialServiceImpl.DAILY_NEW_VALUE_LIMIT; i++) {
            String named = "+659000000" + i;
            signedIn(() -> service.checkNew(Contact.MOBILE, null, named));
        }

        assertThatThrownBy(() -> signedIn(() -> service.checkNew(Contact.MOBILE, null, NEW_MOBILE)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.TOO_MANY_REQUESTS));
        assertThat(codes()).hasSize(MyCredentialServiceImpl.DAILY_NEW_VALUE_LIMIT);
    }

    @Test
    void anAccountWithNoMobileYet_addsOne_provedByACodeToItsEmail_andItsEmailIsTold() {
        account.setMobile(null);

        String ticket = signedIn(() -> service.verifyCurrent(Contact.MOBILE, "code", "123456", null, Contact.EMAIL));
        NewValueCheck check = signedIn(() -> service.checkNew(Contact.MOBILE, ticket, NEW_MOBILE));
        signedIn(() -> service.confirm(Contact.MOBILE, check.ticket(), "654321", true));

        verify(codeGuard).verify(EMAIL, "123456");
        assertThat(check.sync()).isEqualTo(MyCredentialServiceImpl.SYNC_NONE);
        assertThat(account.getMobile()).isEqualTo(NEW_MOBILE);
        // Nothing was replaced: no old number to tell, and no other tenant holds "the old value". A
        // way in was added all the same, so the account's email hears of it.
        assertThat(notices()).extracting(Sent::to).containsExactly(EMAIL);
        Sent notice = notices().getFirst();
        assertThat(notice.template()).isEqualTo(MyCredentialServiceImpl.TEMPLATE_LOGIN_MOBILE_CHANGED);
        assertThat(notice.scope()).isEqualTo(MessageScope.PLATFORM);
        assertThat(notice.variables()).containsEntry("oldMobile", "").containsEntry("newMobile", "+65 98765432");
        verify(accountService, never()).listJoinedElsewhere(any(), any());
        UserSecurityLog row = logged(SecurityAction.LOGIN_MOBILE_CHANGED, ACCOUNT);
        assertThat(row.getOldValue()).isNull();
        assertThat(row.getReminderChannels()).isEqualTo("email");
        assertThat(row.getReminderResult()).isEqualTo("email:sent");
    }

    @Test
    void anAccountWithNoEmailYet_addsOne_provedByItsPassword_andItsMobileIsTold() {
        account.setEmail(null);

        String ticket = proved(Contact.EMAIL, "password");
        NewValueCheck check = signedIn(() -> service.checkNew(Contact.EMAIL, ticket, NEW_EMAIL));
        signedIn(() -> service.confirm(Contact.EMAIL, check.ticket(), "654321", false));

        // Proved with the password alone: the phone took no part, and hears that an address was added.
        assertThat(notices()).extracting(Sent::to).containsExactly(MOBILE);
        Sent notice = notices().getFirst();
        assertThat(notice.template()).isEqualTo(MyCredentialServiceImpl.TEMPLATE_LOGIN_EMAIL_CHANGED);
        assertThat(notice.variables()).containsEntry("oldEmail", "").containsEntry("newEmail", NEW_EMAIL);
        assertThat(logged(SecurityAction.LOGIN_EMAIL_CHANGED, ACCOUNT).getReminderChannels()).isEqualTo("sms");
    }

    @Test
    void anAddedEmail_isNotTexted_toAMobileNoTextReaches() {
        account.setEmail(null);
        when(messages.canSendSms(eq(MOBILE), anyString())).thenReturn(false);

        String ticket = proved(Contact.EMAIL, "password");
        NewValueCheck check = signedIn(() -> service.checkNew(Contact.EMAIL, ticket, NEW_EMAIL));
        signedIn(() -> service.confirm(Contact.EMAIL, check.ticket(), "654321", false));

        assertThat(account.getEmail()).isEqualTo(NEW_EMAIL);
        assertThat(notices()).isEmpty();
        assertThat(logged(SecurityAction.LOGIN_EMAIL_CHANGED, ACCOUNT).getReminderChannels()).isNull();
    }

    @Test
    void anAccountWithNoEmailYet_addsOne_provedByItsPassword_andTheCodeNeedNotBeNamed() {
        account.setEmail(null);

        String ticket = proved(Contact.EMAIL, "password");
        NewValueCheck check = signedIn(() -> service.checkNew(Contact.EMAIL, ticket, NEW_EMAIL));
        signedIn(() -> service.confirm(Contact.EMAIL, check.ticket(), "654321", false));
        assertThat(account.getEmail()).isEqualTo(NEW_EMAIL);

        // A code with no channel named goes to the other contact when adding: the mobile here.
        account.setEmail(null);
        assertThat(proved(Contact.EMAIL, "code")).isNotBlank();
        verify(codeGuard).verify(MOBILE, "123456");
    }

    @Test
    void theCodeMustBeTheOneTheStepAsksFor() {
        // Replacing: the code went to the value replaced, not to the other contact.
        assertThatThrownBy(() -> signedIn(() -> service.verifyCurrent(Contact.MOBILE, "code", "123456", null,
                Contact.EMAIL))).hasMessage("Verify with the code sent to your current login mobile, or with your password.");
        // Adding: the contact being added has no value to have taken one.
        account.setMobile(null);
        assertThatThrownBy(() -> signedIn(() -> service.verifyCurrent(Contact.MOBILE, "code", "123456", null,
                Contact.MOBILE))).hasMessage("Verify with the code sent to your login email, or with your password.");
        verify(codeGuard, never()).verify(anyString(), anyString());
    }

    @Test
    void anAccountWithNothingToProveItWith_isSentToItsAdministrator() {
        account.setMobile(null);
        account.setEmail(null);
        when(credentialService.hasPassword(ACCOUNT)).thenReturn(false);

        assertThatThrownBy(() -> signedIn(() -> service.verifyCurrent(Contact.MOBILE, "code", "123456", null, null)))
                .hasMessage("Ask your organization administrator to add your login mobile.");
        assertThatThrownBy(() -> signedIn(() -> service.verifyCurrent(Contact.EMAIL, "password", null, "x", null)))
                .hasMessage("Ask your organization administrator to add your login email.");
    }

    @Test
    void anAccountThatHasAMobile_cannotSkipProvingIt() {
        assertThatThrownBy(() -> signedIn(() -> service.checkNew(Contact.MOBILE, null, NEW_MOBILE)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.TICKET_EXPIRED));
        assertThatThrownBy(() -> signedIn(() -> service.checkNew(Contact.MOBILE, " ", NEW_MOBILE)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.TICKET_EXPIRED));
        assertThat(codes()).isEmpty();
    }

    // ── the email ───────────────────────────────────────────────────

    @Test
    void theEmail_changesTheSameWay_andAPasswordProofIsToldToTheOldAddress_andToTheAccountsMobile() {
        NewValueCheck check = named(Contact.EMAIL, "password", NEW_EMAIL);

        signedIn(() -> service.confirm(Contact.EMAIL, check.ticket(), "654321", false));

        verify(accountService).changeEmail(ACCOUNT, NEW_EMAIL);
        verify(sessions).proveCurrent(NEW_EMAIL);
        assertThat(notices()).extracting(Sent::to).containsExactly(EMAIL, MOBILE);
        assertThat(notices()).allSatisfy(notice -> {
            assertThat(notice.template()).isEqualTo(MyCredentialServiceImpl.TEMPLATE_LOGIN_EMAIL_CHANGED);
            assertThat(notice.scope()).isEqualTo(MessageScope.PLATFORM);
            assertThat(notice.variables()).containsEntry("oldEmail", EMAIL).containsEntry("newEmail", NEW_EMAIL);
        });
        UserSecurityLog row = logged(SecurityAction.LOGIN_EMAIL_CHANGED, ACCOUNT);
        assertThat(row.getOldValue()).isEqualTo("a***@acme.com");
        assertThat(row.getReminderChannels()).isEqualTo("email,sms");
        assertThat(row.getReminderResult()).isEqualTo("email:sent,sms:sent");
    }

    @Test
    void anEmailChangeProvenWithACodeFromTheOldAddress_isTextedToTheAccountsMobile_whenTextsReachIt() {
        NewValueCheck check = named(Contact.EMAIL, "code", NEW_EMAIL);

        signedIn(() -> service.confirm(Contact.EMAIL, check.ticket(), "654321", false));

        // The old address took a code, so it is not mailed; the phone took no part, and hears.
        assertThat(notices()).extracting(Sent::to).containsExactly(MOBILE);
        assertThat(logged(SecurityAction.LOGIN_EMAIL_CHANGED, ACCOUNT).getReminderChannels()).isEqualTo("sms");
    }

    @Test
    void anEmailChange_isNotTexted_toAMobileNoTextReaches() {
        when(messages.canSendSms(eq(MOBILE), anyString())).thenReturn(false);
        NewValueCheck check = named(Contact.EMAIL, "code", NEW_EMAIL);

        signedIn(() -> service.confirm(Contact.EMAIL, check.ticket(), "654321", false));

        assertThat(notices()).isEmpty();
        assertThat(logged(SecurityAction.LOGIN_EMAIL_CHANGED, ACCOUNT).getReminderChannels()).isNull();
    }

    @Test
    void anEmailAnotherAccountOfTheTenantHas_isTaken() {
        String ticket = proved(Contact.EMAIL, "code");
        when(accountService.findContactHolderInTenant(ACME, NEW_EMAIL, ACCOUNT)).thenReturn(Optional.of(new UserAccount()));

        assertThatThrownBy(() -> signedIn(() -> service.checkNew(Contact.EMAIL, ticket, NEW_EMAIL)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.EMAIL_TAKEN));
        assertThatThrownBy(() -> signedIn(() -> service.checkNew(Contact.EMAIL, ticket, "ADA@acme.com")))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.EMAIL_UNCHANGED));
    }

    // ── the other tenants ───────────────────────────────────────────

    @Test
    void whoProvedTheOldNumberWithACode_isToldWhichOtherTenantsCanFollow() {
        elsewhere(200L, GLOBEX);
        elsewhere(300L, INITECH);

        NewValueCheck check = named(Contact.MOBILE, "code", NEW_MOBILE);

        assertThat(check.sync()).isEqualTo(MyCredentialServiceImpl.SYNC_READY);
        assertThat(check.tenants()).containsExactlyInAnyOrder("Globex", "Initech");
        // Looked up by the number they hold now.
        verify(accountService).listJoinedElsewhere(account, MOBILE);
    }

    @Test
    void whoProvedOnlyThePassword_isToldThatOthersExist_notWhich_untilTheOldNumberTakesACode() {
        elsewhere(200L, GLOBEX);

        NewValueCheck check = named(Contact.MOBILE, "password", NEW_MOBILE);

        // The password proves this account. Which other tenants the number opens is the number's to show.
        assertThat(check.sync()).isEqualTo(MyCredentialServiceImpl.SYNC_NEEDS_OLD_CODE);
        assertThat(check.tenants()).isEmpty();

        signedIn(() -> service.sendOldCode(Contact.MOBILE, check.ticket()));
        assertThat(codes()).extracting(Sent::to).containsExactly(NEW_MOBILE, MOBILE);
        assertThat(signedIn(() -> service.verifyOld(Contact.MOBILE, check.ticket(), "111111")).tenants())
                .containsExactly("Globex");
        verify(codeGuard).verify(MOBILE, "111111");
    }

    @Test
    void anOldNumberNoSmsRouteServes_cannotTakeACode_soOnlyThisTenantChanges() {
        elsewhere(200L, GLOBEX);
        when(messages.canSendSms(eq(MOBILE), anyString())).thenReturn(false);

        NewValueCheck check = named(Contact.MOBILE, "password", NEW_MOBILE);

        assertThat(check.sync()).isEqualTo(MyCredentialServiceImpl.SYNC_UNAVAILABLE);
        assertThat(check.tenants()).isEmpty();
    }

    @Test
    void carryingTheChange_withoutTheOldValueVerified_isSentBack_withTheNewCodeUnspent() {
        elsewhere(200L, GLOBEX);
        NewValueCheck check = named(Contact.MOBILE, "password", NEW_MOBILE);

        assertThatThrownBy(() -> signedIn(() -> service.confirm(Contact.MOBILE, check.ticket(), "654321", true)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.SYNC_NEEDS_VERIFICATION));

        verify(codeGuard, never()).verify(eq(NEW_MOBILE), anyString());
        verify(accountService, never()).changeMobile(anyLong(), anyString());
        // The ticket is still good: verify the old number, then confirm with the same code.
        signedIn(() -> service.verifyOld(Contact.MOBILE, check.ticket(), "111111"));
        ChangeResult result = signedIn(() -> service.confirm(Contact.MOBILE, check.ticket(), "654321", true));
        assertThat(result.synced()).containsExactly("Globex");
    }

    @Test
    void aWrongCodeForTheOldValue_leavesItUnverified() {
        elsewhere(200L, GLOBEX);
        NewValueCheck check = named(Contact.MOBILE, "password", NEW_MOBILE);
        doThrow(new BusinessException("Incorrect code.")).when(codeGuard).verify(MOBILE, "000000");

        assertThatThrownBy(() -> signedIn(() -> service.verifyOld(Contact.MOBILE, check.ticket(), "000000")))
                .hasMessage("Incorrect code.");

        assertThatThrownBy(() -> signedIn(() -> service.confirm(Contact.MOBILE, check.ticket(), "654321", true)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.SYNC_NEEDS_VERIFICATION));
    }

    @Test
    void theOtherTenants_followEachInItsOwnTenant_signedOutEverywhere_andAreNotToldAgain() {
        UserAccount globex = elsewhere(200L, GLOBEX);
        UserAccount initech = elsewhere(300L, INITECH);
        List<Long> tenantsWrittenIn = new ArrayList<>();
        doAnswer(inv -> {
            tenantsWrittenIn.add(ContextHolder.getContext().getTenantId());
            this.rowOf(inv.getArgument(0)).setMobile(inv.getArgument(1));
            return null;
        }).when(accountService).changeMobile(anyLong(), anyString());
        NewValueCheck check = named(Contact.MOBILE, "code", NEW_MOBILE);

        ChangeResult result = signedIn(() -> service.confirm(Contact.MOBILE, check.ticket(), "654321", true));

        assertThat(result.synced()).containsExactlyInAnyOrder("Globex", "Initech");
        assertThat(result.skipped()).isEmpty();
        assertThat(globex.getMobile()).isEqualTo(NEW_MOBILE);
        assertThat(initech.getMobile()).isEqualTo(NEW_MOBILE);
        // The signed-in account first, in its tenant; then each other, in its own — where that
        // tenant's records follow.
        assertThat(tenantsWrittenIn.getFirst()).isEqualTo(ACME);
        assertThat(tenantsWrittenIn).containsExactlyInAnyOrder(ACME, GLOBEX, INITECH);
        // Nobody is signed in to those from this device: every session of theirs ends.
        verify(sessions).revokeAccount(200L, null, SessionRevokeReason.LOGIN_IDENTIFIER_CHANGED);
        verify(sessions).revokeAccount(300L, null, SessionRevokeReason.LOGIN_IDENTIFIER_CHANGED);
        verify(sessions).revokeAccount(ACCOUNT, SESSION, SessionRevokeReason.KICKED_BY_OTHER_DEVICE);
        // Each is asked whether the number is free in ITS tenant, and logged under ITS account.
        verify(accountService).findContactHolderInTenant(GLOBEX, NEW_MOBILE, 200L);
        assertThat(logged(SecurityAction.LOGIN_MOBILE_CHANGED, 200L).getNewValue()).isEqualTo("+65 987****432");
        // The old number took a code, so no text. The signed-in account's mailbox hears, once: the
        // accounts that follow are the same person's, and are not told again.
        assertThat(notices()).extracting(Sent::to).containsExactly(EMAIL);
        assertThat(notices().getFirst().tenantId()).isEqualTo(ACME);
        assertThat(logged(SecurityAction.LOGIN_MOBILE_CHANGED, 200L).getReminderChannels()).isNull();
    }

    @Test
    void aNumberResetOntoTheAccountMidway_carriesNothing_toTheOtherTenantsThatHoldIt() {
        // HR changes their own number, the old one proven with a code. Before confirming they put
        // someone else's number on their record and run Update Login Contacts on their own account, sign in again,
        // and confirm with the box ticked: that person's accounts elsewhere must not follow.
        NewValueCheck check = named(Contact.MOBILE, "code", NEW_MOBILE);
        String victims = "+6590000001";
        UserAccount victim = elsewhere(200L, GLOBEX);
        victim.setMobile(victims);
        account.setMobile(victims);

        assertThatThrownBy(() -> signedIn(() -> service.confirm(Contact.MOBILE, check.ticket(), "654321", true)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.TICKET_EXPIRED));

        assertThat(victim.getMobile()).isEqualTo(victims);
        assertThat(account.getMobile()).isEqualTo(victims);
        verify(accountService, never()).changeMobile(anyLong(), anyString());
        // Spent: the same ticket does not work once the number is put back either.
        account.setMobile(MOBILE);
        assertThatThrownBy(() -> signedIn(() -> service.confirm(Contact.MOBILE, check.ticket(), "654321", true)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.TICKET_EXPIRED))
                .hasMessage("This step has expired. Please start again.");
    }

    @Test
    void anAccountThatHadNoMobile_cannotConfirmOnceOneWasPutOnIt() {
        account.setMobile(null);
        String ticket = proved(Contact.MOBILE, "password");
        NewValueCheck check = signedIn(() -> service.checkNew(Contact.MOBILE, ticket, NEW_MOBILE));
        account.setMobile(MOBILE);

        assertThatThrownBy(() -> signedIn(() -> service.confirm(Contact.MOBILE, check.ticket(), "654321", false)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.TICKET_EXPIRED));
        verify(accountService, never()).changeMobile(anyLong(), anyString());
    }

    @Test
    void aTenantWhereTheNumberIsTaken_isSkipped_andTheOthersStillFollow() {
        UserAccount globex = elsewhere(200L, GLOBEX);
        UserAccount initech = elsewhere(300L, INITECH);
        when(accountService.findContactHolderInTenant(GLOBEX, NEW_MOBILE, 200L)).thenReturn(Optional.of(new UserAccount()));
        NewValueCheck check = named(Contact.MOBILE, "code", NEW_MOBILE);

        ChangeResult result = signedIn(() -> service.confirm(Contact.MOBILE, check.ticket(), "654321", true));

        assertThat(account.getMobile()).isEqualTo(NEW_MOBILE);
        assertThat(globex.getMobile()).isEqualTo(MOBILE);
        assertThat(initech.getMobile()).isEqualTo(NEW_MOBILE);
        assertThat(result.synced()).containsExactly("Initech");
        assertThat(result.skipped()).containsExactly(new SkippedTenant("Globex", MyCredentialServiceImpl.SKIPPED_TAKEN));
        verify(sessions, never()).revokeAccount(eq(200L), any(), any());
    }

    @Test
    void aTenantWhereTheChangeFails_isSkippedAsFailed_andUndoesNothingElse() {
        elsewhere(200L, GLOBEX);
        doAnswer(inv -> {
            if (Long.valueOf(200L).equals(inv.getArgument(0))) {
                throw new IllegalStateException("The account could not be written.");
            }
            this.rowOf(inv.getArgument(0)).setMobile(inv.getArgument(1));
            return null;
        }).when(accountService).changeMobile(anyLong(), anyString());
        NewValueCheck check = named(Contact.MOBILE, "code", NEW_MOBILE);

        ChangeResult result = signedIn(() -> service.confirm(Contact.MOBILE, check.ticket(), "654321", true));

        assertThat(account.getMobile()).isEqualTo(NEW_MOBILE);
        assertThat(result.synced()).isEmpty();
        assertThat(result.skipped()).containsExactly(new SkippedTenant("Globex", MyCredentialServiceImpl.SKIPPED_FAILED));
    }

    @Test
    void whenTheSignedInAccountCannotTakeTheNumber_noOtherTenantChanges() {
        UserAccount globex = elsewhere(200L, GLOBEX);
        NewValueCheck check = named(Contact.MOBILE, "code", NEW_MOBILE);
        // Taken between naming it and confirming it.
        when(accountService.findContactHolderInTenant(ACME, NEW_MOBILE, ACCOUNT)).thenReturn(Optional.of(new UserAccount()));

        assertThatThrownBy(() -> signedIn(() -> service.confirm(Contact.MOBILE, check.ticket(), "654321", true)))
                .satisfies(e -> assertThat(errorCodeOf(e)).isEqualTo(AccountErrorCodes.MOBILE_TAKEN));

        assertThat(account.getMobile()).isEqualTo(MOBILE);
        assertThat(globex.getMobile()).isEqualTo(MOBILE);
        verify(accountService, never()).changeMobile(anyLong(), anyString());
    }

    @Test
    void withoutTheBoxTicked_theOtherTenantsKeepTheirNumber() {
        UserAccount globex = elsewhere(200L, GLOBEX);
        NewValueCheck check = named(Contact.MOBILE, "code", NEW_MOBILE);

        ChangeResult result = signedIn(() -> service.confirm(Contact.MOBILE, check.ticket(), "654321", false));

        assertThat(account.getMobile()).isEqualTo(NEW_MOBILE);
        assertThat(globex.getMobile()).isEqualTo(MOBILE);
        assertThat(result.synced()).isEmpty();
        verify(accountService, never()).changeMobile(eq(200L), anyString());
    }

    @Test
    void theEmail_isCarriedToTheOtherTenantsTheSameWay() {
        UserAccount globex = elsewhere(200L, GLOBEX);
        NewValueCheck check = named(Contact.EMAIL, "code", NEW_EMAIL);

        ChangeResult result = signedIn(() -> service.confirm(Contact.EMAIL, check.ticket(), "654321", true));

        verify(accountService, atLeastOnce()).listJoinedElsewhere(account, EMAIL);
        assertThat(globex.getEmail()).isEqualTo(NEW_EMAIL);
        assertThat(result.synced()).containsExactly("Globex");
        // Told once, at the signed-in account's mobile.
        assertThat(notices()).extracting(Sent::to).containsExactly(MOBILE);
        assertThat(notices().getFirst().tenantId()).isEqualTo(ACME);
    }
}
