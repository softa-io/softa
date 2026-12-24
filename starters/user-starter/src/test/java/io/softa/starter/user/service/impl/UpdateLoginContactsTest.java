package io.softa.starter.user.service.impl;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.placeholder.PlaceholderUtils;
import io.softa.framework.orm.service.TenantInfoService;
import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.starter.message.mail.dto.SendMailDTO;
import io.softa.starter.message.service.MessageService;
import io.softa.starter.message.sms.dto.SendSmsDTO;
import io.softa.starter.user.dto.WorkContacts;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserSecurityLog;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.SecurityAction;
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
 * Update Login Contacts replaces a joined account's mobile and email with the personal mobile and the Work
 * Email on the employee record — that account's, in its own tenant — and nothing else.
 */
class UpdateLoginContactsTest {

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

    UpdateLoginContactsTest() {
        ReflectionTestUtils.setField(accountService, "messageService", messageService);
        ReflectionTestUtils.setField(accountService, "pushDeviceService", devices);
        account = accounts.add(ACCOUNT, ACME, AccountStatus.ACTIVE, row -> {
            row.setUsername("E001");
            row.setEmail("ada@acme.com");
            row.setMobile(OLD);
        });
        doReturn(NEW).when(accountService).archivePersonalMobile(ACCOUNT);
        // The record's Work Email is the account's: only the mobile changes unless a test says so.
        recordEmail("ada@acme.com");
    }

    private void recordEmail(String email) {
        doReturn(new WorkContacts(email, null)).when(accountService).archiveWorkContacts(ACCOUNT);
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
        // Only this account's change is offered to the consultant module; no other account's.
        verify(AccountServiceTestSupport.consultants(accountService)).adoptMobile(ACCOUNT, NEW);
        verify(AccountServiceTestSupport.consultants(accountService), never()).adoptMobile(eq(200L), any());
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
        verify(securityLog).entry(eq(SecurityAction.RESET_USER), any(), eq(account));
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
                .matches("changed on \\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2} \\(GMT[+-]?[\\d:]*\\)\\.");
    }

    @Test
    void aReasonIsRequired() {
        assertThatThrownBy(() -> accountService.resetWorkContacts(ACCOUNT, " "))
                .isInstanceOf(RuntimeException.class);
        assertThat(account.getMobile()).isEqualTo(OLD);
    }

    @Test
    void theSameNumberAndTheSameEmail_isNoChange() {
        doReturn("+65 9111-1111").when(accountService).archivePersonalMobile(ACCOUNT);
        recordEmail("Ada@Acme.com");

        assertThatThrownBy(() -> accountService.resetWorkContacts(ACCOUNT, "Verified"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("CONTACTS_UNCHANGED"));
        verifyNoInteractions(messageService);
    }

    @Test
    void aRecordWithNeitherAPersonalMobileNorAWorkEmail_isRefused() {
        doReturn(null).when(accountService).archivePersonalMobile(ACCOUNT);
        recordEmail(null);

        assertThatThrownBy(() -> accountService.resetWorkContacts(ACCOUNT, "Verified"))
                .hasMessageContaining("no personal mobile and no Work Email");
        assertThat(account.getMobile()).isEqualTo(OLD);
        assertThat(account.getEmail()).isEqualTo("ada@acme.com");
    }

    @Test
    void theEmailBecomesTheWorkEmail_andTheOldAddressAndTheMobileAreToldAboutIt() {
        doReturn(OLD).when(accountService).archivePersonalMobile(ACCOUNT);
        recordEmail("Ada.New@acme.com");

        accountService.resetWorkContacts(ACCOUNT, "Verified by passport");

        assertThat(account.getEmail()).isEqualTo("ada.new@acme.com");
        assertThat(account.getMobile()).isEqualTo(OLD);
        verify(AccountServiceTestSupport.consultants(accountService)).adoptEmail(ACCOUNT, "ada.new@acme.com");
        verify(sessions()).revokeAccount(ACCOUNT, null, SessionRevokeReason.RESET_USER);
        ArgumentCaptor<SendMailDTO> mail = ArgumentCaptor.forClass(SendMailDTO.class);
        ArgumentCaptor<SendSmsDTO> sms = ArgumentCaptor.forClass(SendSmsDTO.class);
        verify(messageService).sendMail(mail.capture());
        verify(messageService).sendSms(sms.capture());
        assertThat(mail.getValue().getTo()).containsExactly("ada@acme.com");
        assertThat(mail.getValue().getTemplateCode()).isEqualTo(UserAccountServiceImpl.TEMPLATE_EMAIL_CHANGED);
        assertThat(mail.getValue().getTemplateVariables()).containsEntry("newEmail", "a***@acme.com");
        assertThat(sms.getValue().getPhoneNumber()).isEqualTo(OLD);
        assertThat(sms.getValue().getTemplateCode()).isEqualTo(UserAccountServiceImpl.TEMPLATE_EMAIL_CHANGED);
        UserSecurityLog row = logged(SecurityAction.RESET_USER);
        assertThat(row.getOldValue()).isEqualTo("a***@acme.com");
        assertThat(row.getNewValue()).isEqualTo("a***@acme.com");
        assertThat(row.getReminderChannels()).isEqualTo("sms,email");
    }

    @Test
    void bothChange_eachOldAddressIsToldAboutItself_once_andEachIsLogged() {
        recordEmail("grace@acme.com");

        accountService.resetWorkContacts(ACCOUNT, "Verified by passport");

        assertThat(account.getMobile()).isEqualTo(NEW);
        assertThat(account.getEmail()).isEqualTo("grace@acme.com");
        ArgumentCaptor<SendMailDTO> mail = ArgumentCaptor.forClass(SendMailDTO.class);
        ArgumentCaptor<SendSmsDTO> sms = ArgumentCaptor.forClass(SendSmsDTO.class);
        verify(messageService).sendMail(mail.capture());
        verify(messageService).sendSms(sms.capture());
        assertThat(sms.getValue().getPhoneNumber()).isEqualTo(OLD);
        assertThat(sms.getValue().getTemplateCode()).isEqualTo(UserAccountServiceImpl.TEMPLATE_RESET_USER);
        assertThat(mail.getValue().getTo()).containsExactly("ada@acme.com");
        assertThat(mail.getValue().getTemplateCode()).isEqualTo(UserAccountServiceImpl.TEMPLATE_EMAIL_CHANGED);
        ArgumentCaptor<UserSecurityLog> rows = ArgumentCaptor.forClass(UserSecurityLog.class);
        verify(securityLog, org.mockito.Mockito.times(2)).record(rows.capture());
        assertThat(rows.getAllValues()).extracting(UserSecurityLog::getNewValue)
                .containsExactly("+65 922****222", "g***@acme.com");
        assertThat(rows.getAllValues()).extracting(UserSecurityLog::getReminderChannels)
                .containsExactly("sms", "email");
    }

    @Test
    void aRecordWithoutAPersonalMobile_resetsTheEmail_andLeavesTheMobile() {
        doReturn(null).when(accountService).archivePersonalMobile(ACCOUNT);
        recordEmail("grace@acme.com");

        accountService.resetWorkContacts(ACCOUNT, "Verified");

        assertThat(account.getMobile()).isEqualTo(OLD);
        assertThat(account.getEmail()).isEqualTo("grace@acme.com");
    }

    @Test
    void anEmailAnotherAccountOfTheTenantHas_isTaken_andNothingChanges() {
        recordEmail("grace@acme.com");
        accounts.add(300L, ACME, AccountStatus.ACTIVE, row -> {
            row.setEmail("Grace@acme.com");
            row.setUsername("E0077");
            row.setPreferredName("Grace Hopper");
        });

        // The administrator is told whose it is: they are the one who has to go and sort it out.
        assertThatThrownBy(() -> accountService.resetWorkContacts(ACCOUNT, "Verified"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo("EMAIL_TAKEN");
                    assertThat(e.getMessage()).isEqualTo("This email is already linked to Grace Hopper (E0077).");
                });
        assertThat(account.getMobile()).isEqualTo(OLD);
        assertThat(account.getEmail()).isEqualTo("ada@acme.com");
        verifyNoInteractions(messageService);
    }

    @Test
    void aNumberAnotherAccountOfTheTenantHas_isTaken() {
        accounts.add(300L, ACME, AccountStatus.INVITED, row -> {
            row.setMobile(NEW);
            row.setUsername("E0077");
        });

        // No name on that account: its Employee ID alone still says where to look.
        assertThatThrownBy(() -> accountService.resetWorkContacts(ACCOUNT, "Verified"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo("MOBILE_TAKEN");
                    assertThat(e.getMessage())
                            .isEqualTo("This mobile number is already linked to the account E0077.");
                });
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
        accounts.add(300L, ACME, AccountStatus.DEACTIVATED, row -> row.setPreviousMobile(NEW));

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
