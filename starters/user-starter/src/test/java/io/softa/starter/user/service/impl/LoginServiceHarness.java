package io.softa.starter.user.service.impl;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.config.SystemConfig;
import io.softa.framework.base.context.UserInfo;
import io.softa.framework.orm.service.CacheService;
import io.softa.framework.orm.service.TenantInfoService;
import io.softa.framework.web.session.SessionStore;
import io.softa.starter.message.push.service.AppPushDeviceService;
import io.softa.starter.message.service.MessageService;
import io.softa.starter.user.dto.JoinEntry;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserCredential;
import io.softa.starter.user.entity.UserSecurityLog;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.service.AccountInfoService;
import io.softa.starter.user.service.ConsultantService;
import io.softa.starter.user.service.UserAccountService;
import io.softa.starter.user.service.UserCredentialService;
import io.softa.starter.user.service.UserInvitationService;
import io.softa.starter.user.service.UserSecurityLogService;
import io.softa.starter.user.service.UserSessionService;
import io.softa.starter.user.util.LoginIdentifiers;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A {@link LoginServiceImpl} over a small world of tenants and accounts: the lookups the service
 * makes are answered from the accounts a test adds, the cache is a map, and everything else is a
 * mock a test can assert on. Multi-tenancy is switched on for the life of the harness; call
 * {@link #close()} when the test ends.
 */
final class LoginServiceHarness {

    final LoginServiceImpl service = new LoginServiceImpl();
    final Map<String, Object> cache = new HashMap<>();
    final CacheService cacheService = mock(CacheService.class);
    final UserAccountService accountService = mock(UserAccountService.class);
    final AccountInfoService accountInfoService = mock(AccountInfoService.class);
    final UserCredentialService credentialService = mock(UserCredentialService.class);
    final AdministratorAccounts administrators = mock(AdministratorAccounts.class);
    final TenantInfoService tenants = mock(TenantInfoService.class);
    final UserInvitationService invitationService = mock(UserInvitationService.class);
    final VerificationCodeGuard codeGuard = mock(VerificationCodeGuard.class);
    final ConsultantService consultantService = mock(ConsultantService.class);
    final JoinProofGuard proofGuard = mock(JoinProofGuard.class);
    final MessageService messageService = mock(MessageService.class);
    final SessionStore sessionStore = mock(SessionStore.class);
    final UserSessionService sessionService = mock(UserSessionService.class);
    final LoginHistoryRecorder history = mock(LoginHistoryRecorder.class);
    final UserSecurityLogService securityLog = mock(UserSecurityLogService.class);
    final AppPushDeviceService pushDeviceService = mock(AppPushDeviceService.class);
    final PasswordChangeNotices passwordNotices = mock(PasswordChangeNotices.class);

    private final List<UserAccount> accounts = new ArrayList<>();
    private final Map<String, Long> tenantIds = new HashMap<>();
    private final SystemConfig previousConfig = SystemConfig.env;

    LoginServiceHarness() {
        SystemConfig config = new SystemConfig();
        config.setEnableMultiTenancy(true);
        SystemConfig.env = config;

        doAnswer(inv -> cache.put(inv.getArgument(0), inv.getArgument(1)))
                .when(cacheService).save(anyString(), any(), anyInt());
        when(cacheService.get(anyString())).thenAnswer(inv -> (String) cache.get(inv.<String>getArgument(0)));
        when(cacheService.getAndClear(anyString())).thenAnswer(inv -> (String) cache.remove(inv.<String>getArgument(0)));
        doAnswer(inv -> cache.remove(inv.<String>getArgument(0))).when(cacheService).clear(anyString());

        when(accountService.getById(anyLong())).thenAnswer(inv -> accounts.stream()
                .filter(account -> account.getId().equals(inv.getArgument(0))).findFirst());
        when(accountService.findByUsername(any(), any())).thenAnswer(inv -> accounts.stream()
                .filter(account -> account.getTenantId().equals(inv.getArgument(0)))
                .filter(account -> inv.<String>getArgument(1).trim().equals(account.getUsername())).findFirst());
        when(accountService.listRegisteredWith(any())).thenAnswer(inv -> this.registeredWith(inv.getArgument(0)));
        when(accountService.findRegisteredInTenant(any(), any())).thenAnswer(inv ->
                this.registeredWith(inv.getArgument(1)).stream()
                        .filter(account -> account.getTenantId().equals(inv.getArgument(0))).findFirst());
        when(accountInfoService.getUserInfo(anyLong())).thenAnswer(inv -> {
            UserAccount account = accountService.getById(inv.<Long>getArgument(0)).orElseThrow();
            UserInfo userInfo = new UserInfo();
            userInfo.setUserId(account.getId());
            userInfo.setTenantId(account.getTenantId());
            return userInfo;
        });
        // As the tenant service reads a code: trimmed, and whatever its case.
        when(tenants.findTenantIdByCode(any())).thenAnswer(inv -> inv.getArgument(0) == null ? null
                : tenantIds.get(inv.<String>getArgument(0).trim().toUpperCase(java.util.Locale.ROOT)));
        when(tenants.isTenantActive(any())).thenReturn(true);
        when(tenants.isTenantProvisioned(any())).thenReturn(true);
        when(credentialService.findByAccount(any())).thenReturn(Optional.empty());
        when(credentialService.findPasswordLockedAccounts(any())).thenReturn(Set.of());
        when(securityLog.entry(any(), any(), any())).thenAnswer(inv -> {
            UserSecurityLog row = new UserSecurityLog();
            row.setAction(inv.getArgument(0));
            return row;
        });
        when(sessionStore.create(any(), any(), any(), any(), any(), any(), any(), any())).thenReturn("session-new");
        // A join link whose page asks for a code, unless a test says it sets a password.
        when(invitationService.inspectJoinToken(any())).thenReturn(
                JoinEntry.usable("Acme", null, null, null, null, null, false, true));

        for (String field : List.of("cacheService", "accountService", "accountInfoService", "credentialService",
                "administrators", "invitationService", "codeGuard", "consultantService", "proofGuard",
                "messageService", "sessionStore", "sessionService", "history", "securityLog", "pushDeviceService",
                "passwordNotices")) {
            ReflectionTestUtils.setField(service, field, ReflectionTestUtils.getField(this, field));
        }
        ReflectionTestUtils.setField(service, "tenantInfoService", tenants);
    }

    void close() {
        SystemConfig.env = previousConfig;
        ClientRequests.clear();
    }

    /** A tenant that exists: its code resolves, and it is active unless a test says otherwise. */
    void tenant(Long tenantId, String code) {
        tenantIds.put(code, tenantId);
        when(tenants.getTenantCode(tenantId)).thenReturn(code);
        when(tenants.getTenantName(tenantId)).thenReturn(code + " Pte Ltd");
    }

    UserAccount account(Long id, Long tenantId, String username, String mobile, String email) {
        UserAccount account = new UserAccount();
        account.setId(id);
        account.setTenantId(tenantId);
        account.setUsername(username);
        account.setMobile(mobile);
        account.setEmail(email);
        account.setStatus(AccountStatus.ACTIVE);
        accounts.add(account);
        return account;
    }

    /** Give an account a password; what is typed matches only {@code password}. */
    UserCredential password(UserAccount account, String password) {
        UserCredential credential = new UserCredential();
        credential.setId(account.getId() + 1000);
        credential.setAccountId(account.getId());
        credential.setPassword("hash-of-" + password);
        when(credentialService.findByAccount(account.getId())).thenReturn(Optional.of(credential));
        when(credentialService.matchesPassword(credential, password)).thenReturn(true);
        return credential;
    }

    private List<UserAccount> registeredWith(String identifier) {
        String wanted = LoginIdentifiers.normalize(identifier);
        return accounts.stream()
                .filter(account -> account.getStatus() != AccountStatus.DEACTIVATED)
                .filter(account -> wanted != null && (wanted.equals(LoginIdentifiers.normalize(account.getMobile()))
                        || wanted.equals(LoginIdentifiers.normalize(account.getEmail()))))
                .toList();
    }
}
