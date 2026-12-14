package io.softa.starter.user.service.impl;

import java.time.LocalDateTime;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.orm.service.TenantInfoService;
import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.starter.message.mail.dto.SendMailDTO;
import io.softa.starter.message.push.service.AppPushDeviceService;
import io.softa.starter.message.service.MessageService;
import io.softa.starter.message.sms.dto.SendSmsDTO;
import io.softa.starter.user.config.InitialPasswordProperties;
import io.softa.starter.user.constant.AccountErrorCodes;
import io.softa.starter.user.dto.InitialPasswordResult;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserCredential;
import io.softa.starter.user.entity.UserSecurityLog;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.LoginEvent;
import io.softa.starter.user.enums.SecurityAction;
import io.softa.starter.user.service.UserCredentialService;
import io.softa.starter.user.service.UserInvitationService;
import io.softa.starter.user.service.UserSecurityLogService;
import io.softa.starter.user.service.UserSessionService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * An administrator sets an initial password: generated here, shown once, good for this account
 * alone, and replaced by its holder at the next sign-in.
 */
class SetInitialPasswordTest {

    private static final Long ACCOUNT = 100L;
    private static final Long OPERATOR = 1L;
    private static final Long TENANT = 5L;

    private final MessageService messageService = mock(MessageService.class);
    private final AppPushDeviceService devices = mock(AppPushDeviceService.class);
    private final TenantInfoService tenants = mock(TenantInfoService.class);
    private final UserAccountServiceImpl accountService = spy(new UserAccountServiceImpl());
    private final UserSecurityLogService securityLog = AccountServiceTestSupport.quiet(accountService);
    private final UserAccount account = new UserAccount();

    SetInitialPasswordTest() {
        ReflectionTestUtils.setField(accountService, "messageService", messageService);
        ReflectionTestUtils.setField(accountService, "pushDeviceService", devices);
        ReflectionTestUtils.setField(accountService, "tenantInfoService", tenants);
        account.setId(ACCOUNT);
        account.setTenantId(TENANT);
        account.setUsername("E0042");
        account.setPreferredName("Ada L");
        account.setMobile("+6591234567");
        account.setEmail("ada@acme.com");
        account.setStatus(AccountStatus.ACTIVE);
        doReturn(Optional.of(account)).when(accountService).getById(ACCOUNT);
        doReturn(true).when(accountService).updateOne(any(UserAccount.class));
        doReturn("Ada L").when(accountService).noticeNameOf(account);
        doReturn("2026-12-11 10:00").when(accountService).noticeTimeOf(account);
        when(tenants.getTenantCode(TENANT)).thenReturn("ACME");
        when(tenants.getTenantName(TENANT)).thenReturn("Acme Pte Ltd");
        when(messageService.canSendSms(anyString())).thenReturn(true);
    }

    private InitialPasswordResult set() {
        return this.setAs(OPERATOR);
    }

    private InitialPasswordResult setAs(Long operator) {
        Context context = new Context();
        context.setUserId(operator);
        context.setTenantId(TENANT);
        return ContextHolder.callWith(context, () -> accountService.setInitialPassword(ACCOUNT));
    }

    private BusinessException refused() {
        return catchThrowableOfType(BusinessException.class, this::set);
    }

    private <T> T wired(String field, Class<T> type) {
        return type.cast(ReflectionTestUtils.getField(accountService, field));
    }

    private UserCredentialService credentials() {
        return wired("credentialService", UserCredentialService.class);
    }

    @Test
    void thePasswordIsGenerated_storedAsAnInitialOne_andReturnedWithWhatToSignInWith() {
        InitialPasswordResult result = set();

        // Twelve characters in three groups; the hyphens are part of what is typed.
        assertThat(result.initialPassword()).matches("[A-HJ-KM-NP-Za-hj-km-np-z2-9]{4}(-[A-HJ-KM-NP-Za-hj-km-np-z2-9]{4}){2}");
        verify(credentials()).setInitialPassword(account, result.initialPassword(), result.expiresAt());
        assertThat(result.tenantCode()).isEqualTo("ACME");
        assertThat(result.username()).isEqualTo("E0042");
        assertThat(result.name()).isEqualTo("Ada L");
        // Never the same one twice.
        assertThat(set().initialPassword()).isNotEqualTo(result.initialPassword());
    }

    @Test
    void thePasswordWorksForTheConfiguredDays_andTheAdministratorIsToldUntilWhen() {
        LocalDateTime before = LocalDateTime.now();
        InitialPasswordResult result = set();

        assertThat(result.expiresAt()).isBetween(before.plusDays(7), LocalDateTime.now().plusDays(7));

        wired("initialPasswordProperties", InitialPasswordProperties.class).setValidDays(3);
        assertThat(set().expiresAt()).isBefore(before.plusDays(4));
    }

    @Test
    void thisAccountsSessionsEnd_itsDevicesGo_andItsOutstandingLinksStopWorking() {
        set();

        verify(wired("sessionService", UserSessionService.class))
                .revokeAccount(ACCOUNT, null, SessionRevokeReason.PASSWORD_RESET);
        verify(devices).unregisterAccount(ACCOUNT);
        verify(wired("invitationService", UserInvitationService.class)).revokeOutstandingLinks(ACCOUNT);
    }

    @Test
    void aLockedPassword_isUnlockedByIt() {
        UserCredential locked = new UserCredential();
        when(credentials().findByAccount(ACCOUNT)).thenReturn(Optional.of(locked));
        when(credentials().isPasswordLocked(locked)).thenReturn(true);

        set();

        verify(wired("loginHistory", LoginHistoryRecorder.class))
                .record(LoginEvent.UNLOCKED, ACCOUNT, TENANT, null, null, null);
    }

    @Test
    void anAccountNotYetInvited_becomesActive_withoutAnInvitation() {
        account.setStatus(AccountStatus.PENDING);

        set();

        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(account.getActivationTime()).isNotNull();
        verify(accountService).updateOne(account);
        verify(wired("invitationService", UserInvitationService.class), never()).invite(any(), any());
    }

    @Test
    void theHolderIsTold_atTheirOwnMobileAndEmail_withoutThePassword_andItIsLogged() {
        InitialPasswordResult result = set();

        ArgumentCaptor<SendSmsDTO> sms = ArgumentCaptor.forClass(SendSmsDTO.class);
        ArgumentCaptor<SendMailDTO> mail = ArgumentCaptor.forClass(SendMailDTO.class);
        verify(messageService).sendSms(sms.capture());
        verify(messageService).sendMail(mail.capture());
        assertThat(mail.getValue().getTemplateCode()).isEqualTo("user.initial-password-set");
        assertThat(mail.getValue().getTemplateVariables().toString())
                .contains("Ada L").contains("Acme Pte Ltd").doesNotContain(result.initialPassword());
        assertThat(sms.getValue().getTemplateVariables().toString()).doesNotContain(result.initialPassword());

        ArgumentCaptor<UserSecurityLog> row = ArgumentCaptor.forClass(UserSecurityLog.class);
        verify(securityLog).entry(eq(SecurityAction.INITIAL_PASSWORD_SET), any(), eq(account));
        verify(securityLog).record(row.capture());
        assertThat(row.getValue().getReminderChannels()).isEqualTo("sms,email");
        assertThat(row.getValue().getReminderResult()).isEqualTo("sms:sent,email:sent");
        // The log says who and for whom — never what the password is.
        assertThat(row.getValue().toString()).doesNotContain(result.initialPassword());
    }

    @Test
    void aNumberNoSmsRouteServes_isSimplyNotTexted() {
        when(messageService.canSendSms(anyString())).thenReturn(false);

        set();

        verify(messageService, never()).sendSms(any(SendSmsDTO.class));
        verify(messageService).sendMail(any(SendMailDTO.class));
    }

    @Test
    void notForYourOwnAccount() {
        assertThat(catchThrowableOfType(BusinessException.class, () -> this.setAs(ACCOUNT)))
                .hasMessage("You cannot set an initial password for your own account.");
        verify(credentials(), never()).setInitialPassword(any(), any(), any());
    }

    @Test
    void notWhileInvited_frozenOrClosed() {
        account.setStatus(AccountStatus.INVITED);
        assertThat(refused()).hasMessageContaining("Revoke the invitation first");

        account.setStatus(AccountStatus.FROZEN);
        assertThat(refused()).hasMessageContaining("Unfreeze it first");

        account.setStatus(AccountStatus.DEACTIVATED);
        assertThat(refused()).hasMessageContaining("closed account");

        verify(credentials(), never()).setInitialPassword(any(), any(), any());
    }

    @Test
    void notForAnAccountThatSignsInByCodeOnly_norForOneWithNoUserName() {
        when(wired("administrators", AdministratorAccounts.class).codeOnly(account)).thenReturn(true);
        assertThat(refused().getErrorCode()).isEqualTo(AccountErrorCodes.PASSWORD_LOGIN_NOT_ALLOWED);

        when(wired("administrators", AdministratorAccounts.class).codeOnly(account)).thenReturn(false);
        account.setUsername(" ");
        assertThat(refused()).hasMessageContaining("no user name");

        verify(credentials(), never()).setInitialPassword(any(), any(), any());
    }

    /** Whoever sets an initial password has seen it: on an administrator's account that is a way in. */
    @Test
    void notForATenantAdministratorsAccount_whichSetsItsOwn() {
        when(wired("administrators", AdministratorAccounts.class).isTenantAdmin(account.getId())).thenReturn(true);

        assertThat(refused()).hasMessageContaining("tenant administrator sets their own password");
        verify(credentials(), never()).setInitialPassword(any(), any(), any());
    }
}
