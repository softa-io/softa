package io.softa.starter.user.service.impl;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.placeholder.PlaceholderUtils;
import io.softa.framework.orm.service.TenantInfoService;
import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.starter.message.mail.dto.SendMailDTO;
import io.softa.starter.message.service.MessageService;
import io.softa.starter.message.sms.dto.SendSmsDTO;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserSecurityLog;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.SecurityAction;
import io.softa.starter.user.event.LoginMobileChangedEvent;
import io.softa.starter.user.service.UserCredentialService;
import io.softa.starter.user.service.UserSecurityLogService;
import io.softa.starter.user.service.UserSessionService;
import io.softa.starter.message.push.service.AppPushDeviceService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.spy;

/**
 * Reset User replaces a joined account's mobile with the personal mobile on the employee record —
 * that account's, in its own tenant — and nothing else.
 */
class ResetUserTest {

    private static final Long ACCOUNT = 100L;
    private static final Long ACME = 1L;
    private static final String OLD = "+6591111111";
    private static final String NEW = "+6592222222";

    private final MessageService messageService = mock(MessageService.class);
    private final AppPushDeviceService devices = mock(AppPushDeviceService.class);
    private final UserAccountServiceImpl accountService = spy(new UserAccountServiceImpl());
    private final AccountRows accounts = AccountRows.behind(accountService);
    private final UserSecurityLogService securityLog = AccountServiceTestSupport.quiet(accountService);
    private final UserAccount account;

    ResetUserTest() {
        ReflectionTestUtils.setField(accountService, "messageService", messageService);
        ReflectionTestUtils.setField(accountService, "pushDeviceService", devices);
        account = accounts.add(ACCOUNT, ACME, AccountStatus.ACTIVE, row -> {
            row.setUsername("E001");
            row.setEmail("ada@acme.com");
            row.setMobile(OLD);
        });
        doReturn(NEW).when(accountService).archivePersonalMobile(ACCOUNT);
    }

    private UserCredentialService credentials() {
        return (UserCredentialService) ReflectionTestUtils.getField(accountService, "credentialService");
    }

    private UserSessionService sessions() {
        return (UserSessionService) ReflectionTestUtils.getField(accountService, "sessionService");
    }

    @Test
    void theAccountsMobileBecomesThePersonalMobile_andOnlyThat() {
        accountService.resetWorkContacts(ACCOUNT, "Verified by passport at front desk");

        assertThat(account.getMobile()).isEqualTo(NEW);
        // Same user name, same enterprise email, same status; the password is not touched.
        assertThat(account.getUsername()).isEqualTo("E001");
        assertThat(account.getEmail()).isEqualTo("ada@acme.com");
        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        verify(credentials(), never()).clearPassword(any());
        verify(credentials(), never()).setPassword(any(), any());
    }

    @Test
    void anAdministratorsAccount_isResetOnlyByAnAdministrator_andARefusalChangesNothing() {
        AdministratorAccounts administrators =
                (AdministratorAccounts) ReflectionTestUtils.getField(accountService, "administrators");
        doThrow(new BusinessException("Only a tenant administrator can reset a tenant administrator's account."))
                .when(administrators).requireAdministratorFor(account, "reset");

        assertThatThrownBy(() -> accountService.resetWorkContacts(ACCOUNT, "Verified by passport"))
                .hasMessageContaining("Only a tenant administrator");

        // Not the mobile HR put on the record, no session ended, nobody told.
        assertThat(account.getMobile()).isEqualTo(OLD);
        verify(sessions(), never()).revokeAccount(any(), any());
        verifyNoInteractions(messageService);
    }

    @Test
    void theSamePersonsAccountInAnotherTenant_isLeftAlone() {
        // The same old number on an account of another tenant: another account, reset by its own HR.
        UserAccount elsewhere = accounts.add(200L, 2L, AccountStatus.ACTIVE, row -> row.setMobile(OLD));

        accountService.resetWorkContacts(ACCOUNT, "Verified by passport");

        assertThat(elsewhere.getMobile()).isEqualTo(OLD);
        ApplicationEventPublisher events = AccountServiceTestSupport.events(accountService);
        // This tenant's records are told; no other tenant's.
        verify(events).publishEvent(new LoginMobileChangedEvent(ACME, ACCOUNT, NEW));
        verify(events, never()).publishEvent(new LoginMobileChangedEvent(2L, 200L, NEW));
        verify(sessions(), never()).revokeAccount(eq(200L), any(), any());
    }

    @Test
    void theLog_masksBothNumbers_asTheyAreShownEverywhere() {
        accountService.resetWorkContacts(ACCOUNT, "Verified by passport");

        UserSecurityLog row = logged(SecurityAction.RESET_USER);
        assertThat(row.getOldValue()).isEqualTo("+65 911****111");
        assertThat(row.getNewValue()).isEqualTo("+65 922****222");
    }

    @Test
    void everySessionAndDeviceOfTheAccountEnds_theOldNumberAndTheEmailAreTold_andItIsLogged() {
        accountService.resetWorkContacts(ACCOUNT, "Verified by passport");

        verify(sessions()).revokeAccount(ACCOUNT, null, SessionRevokeReason.RESET_USER);
        verify(devices).unregisterAccount(ACCOUNT);
        verify(messageService).sendSms(any(SendSmsDTO.class));
        verify(messageService).sendMail(any(SendMailDTO.class));
        verify(securityLog).entry(eq(SecurityAction.RESET_USER), any(), eq(account), any());
    }

    @Test
    void theNotices_nameThePersonTheCompanyAndTheMaskedNewNumber_toTheMinute() {
        TenantInfoService tenants = mock(TenantInfoService.class);
        when(tenants.getTenantName(ACME)).thenReturn("Acme Pte Ltd");
        ReflectionTestUtils.setField(accountService, "tenantInfoService", tenants);
        doReturn("Ada Lovelace").when(accountService).noticeNameOf(account);

        accountService.resetWorkContacts(ACCOUNT, "Verified by passport");

        ArgumentCaptor<SendSmsDTO> sms = ArgumentCaptor.forClass(SendSmsDTO.class);
        ArgumentCaptor<SendMailDTO> mail = ArgumentCaptor.forClass(SendMailDTO.class);
        verify(messageService).sendSms(sms.capture());
        verify(messageService).sendMail(mail.capture());
        Map<String, Object> variables = sms.getValue().getTemplateVariables();
        assertThat(mail.getValue().getTemplateVariables()).isEqualTo(variables);
        assertThat(variables).containsEntry("employeeName", "Ada Lovelace")
                .containsEntry("companyName", "Acme Pte Ltd")
                // The old number may be in a stranger's hands: never the new one in full.
                .containsEntry("newMobile", "+65 922****222");
        assertThat(PlaceholderUtils.replacePlaceholders("changed on {{time}}.", variables))
                .matches("changed on \\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}\\.");
    }

    @Test
    void aReasonIsRequired() {
        assertThatThrownBy(() -> accountService.resetWorkContacts(ACCOUNT, " "))
                .isInstanceOf(RuntimeException.class);
        assertThat(account.getMobile()).isEqualTo(OLD);
    }

    @Test
    void theSameNumber_isNoChange() {
        doReturn("+65 9111-1111").when(accountService).archivePersonalMobile(ACCOUNT);

        assertThatThrownBy(() -> accountService.resetWorkContacts(ACCOUNT, "Verified"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("MOBILE_UNCHANGED"));
    }

    @Test
    void aNumberAnotherAccountOfTheTenantHas_isTaken() {
        accounts.add(300L, ACME, AccountStatus.INVITED, row -> row.setMobile(NEW));

        assertThatThrownBy(() -> accountService.resetWorkContacts(ACCOUNT, "Verified"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("MOBILE_TAKEN"));
        assertThat(account.getMobile()).isEqualTo(OLD);
    }

    @Test
    void theSameNumberOnAnAccountOfAnotherTenant_isNoObstacle() {
        accounts.add(300L, 2L, AccountStatus.ACTIVE, row -> row.setMobile(NEW));

        accountService.resetWorkContacts(ACCOUNT, "Verified");

        assertThat(account.getMobile()).isEqualTo(NEW);
    }

    @Test
    void whatAClosedAccountLeftWith_isNoObstacle() {
        accounts.add(300L, ACME, AccountStatus.DEACTIVATED, row -> row.setClosedMobile(NEW));

        accountService.resetWorkContacts(ACCOUNT, "Verified");

        assertThat(account.getMobile()).isEqualTo(NEW);
    }

    @Test
    void anAccountNotJoinedYet_cannotBeReset() {
        account.setStatus(AccountStatus.INVITED);

        assertThatThrownBy(() -> accountService.resetWorkContacts(ACCOUNT, "Verified"))
                .isInstanceOf(BusinessException.class);
        assertThat(account.getMobile()).isEqualTo(OLD);
    }

    /** The security-log row of this action that was written. */
    private UserSecurityLog logged(SecurityAction action) {
        org.mockito.ArgumentCaptor<UserSecurityLog> rows = org.mockito.ArgumentCaptor.forClass(UserSecurityLog.class);
        verify(securityLog, org.mockito.Mockito.atLeastOnce()).record(rows.capture());
        return rows.getAllValues().stream().filter(row -> row.getAction() == action).findFirst().orElseThrow();
    }
}
