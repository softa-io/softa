package io.softa.starter.user.service.impl;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.message.MessageScope;
import io.softa.framework.orm.service.TenantInfoService;
import io.softa.starter.message.mail.dto.SendMailDTO;
import io.softa.starter.message.service.MessageService;
import io.softa.starter.message.sms.dto.SendSmsDTO;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserSecurityLog;
import io.softa.starter.user.enums.SecurityAction;
import io.softa.starter.user.service.MyCredentialService.Contact;
import io.softa.starter.user.service.UserAccountService;
import io.softa.starter.user.service.UserSecurityLogService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The notice that a password was set, changed or reset: told to the contacts that did not prove the
 * change, after the change commits, and recorded on its security log row either way.
 */
class PasswordChangeNoticesTest {

    private static final Long ACME = 1L;
    private static final String MOBILE = "+6591234567";
    private static final String EMAIL = "ada@acme.com";

    private final MessageService messages = mock(MessageService.class);
    private final UserAccountService accounts = mock(UserAccountService.class);
    private final UserSecurityLogService securityLog = mock(UserSecurityLogService.class);
    private final TenantInfoService tenants = mock(TenantInfoService.class);
    private final PasswordChangeNotices notices = new PasswordChangeNotices();
    private final UserAccount account = new UserAccount();
    private final UserSecurityLog row = new UserSecurityLog();

    PasswordChangeNoticesTest() {
        ReflectionTestUtils.setField(notices, "messageService", messages);
        ReflectionTestUtils.setField(notices, "accountService", accounts);
        ReflectionTestUtils.setField(notices, "securityLog", securityLog);
        ReflectionTestUtils.setField(notices, "tenantInfoService", tenants);
        account.setId(100L);
        account.setTenantId(ACME);
        account.setMobile(MOBILE);
        account.setEmail(EMAIL);
        row.setAction(SecurityAction.PASSWORD_CHANGED);
        when(messages.canSendSms(eq(MOBILE), anyString())).thenReturn(true);
        when(accounts.noticeNameOf(account)).thenReturn("Ada Lovelace");
        when(accounts.noticeTimeOf(account)).thenReturn("2026-12-16 14:30");
        when(tenants.getTenantName(ACME)).thenReturn("Acme Pte Ltd");
    }

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void provedByTheMobilesCode_isToldToTheEmailOnly() {
        notices.afterCommit(account, row, Contact.MOBILE);

        ArgumentCaptor<SendMailDTO> mail = ArgumentCaptor.forClass(SendMailDTO.class);
        verify(messages).sendMail(mail.capture());
        verify(messages, never()).sendSms(any());
        assertThat(mail.getValue().getTo()).containsExactly(EMAIL);
        assertThat(mail.getValue().getTemplateCode()).isEqualTo("user.password-changed");
        // The platform's notice, filled in with who, where and when — never the password.
        assertThat(mail.getValue().getScope()).isEqualTo(MessageScope.PLATFORM);
        assertThat(mail.getValue().getTemplateVariables()).containsEntry("employeeName", "Ada Lovelace")
                .containsEntry("companyName", "Acme Pte Ltd").containsEntry("time", "2026-12-16 14:30");
        assertThat(row.getReminderChannels()).isEqualTo("email");
        assertThat(row.getReminderResult()).isEqualTo("email:sent");
        verify(securityLog).record(row);
    }

    @Test
    void provedByTheEmail_isToldToTheMobileOnly() {
        notices.afterCommit(account, row, Contact.EMAIL);

        ArgumentCaptor<SendSmsDTO> sms = ArgumentCaptor.forClass(SendSmsDTO.class);
        verify(messages).sendSms(sms.capture());
        verify(messages, never()).sendMail(any());
        assertThat(sms.getValue().getPhoneNumber()).isEqualTo(MOBILE);
        assertThat(sms.getValue().getTemplateCode()).isEqualTo("user.password-changed");
        assertThat(row.getReminderChannels()).isEqualTo("sms");
    }

    @Test
    void provedByNoCode_isToldToBoth() {
        notices.afterCommit(account, row, null);

        verify(messages).sendSms(any());
        verify(messages).sendMail(any());
        assertThat(row.getReminderChannels()).isEqualTo("sms,email");
        assertThat(row.getReminderResult()).isEqualTo("sms:sent,email:sent");
    }

    @Test
    void aMobileNoSmsRouteServes_isNotTexted() {
        when(messages.canSendSms(eq(MOBILE), anyString())).thenReturn(false);

        notices.afterCommit(account, row, null);

        verify(messages, never()).sendSms(any());
        assertThat(row.getReminderChannels()).isEqualTo("email");
    }

    @Test
    void anAccountWithNowhereToTell_isLoggedOnly() {
        account.setEmail(null);

        notices.afterCommit(account, row, Contact.MOBILE);

        verify(messages, never()).sendSms(any());
        verify(messages, never()).sendMail(any());
        assertThat(row.getReminderChannels()).isNull();
        verify(securityLog).record(row);
    }

    @Test
    void aSendThatFails_isRecordedAsFailed_andDoesNotThrow() {
        when(messages.sendMail(any())).thenThrow(new BusinessException("No mail server."));

        notices.afterCommit(account, row, Contact.MOBILE);

        assertThat(row.getReminderResult()).isEqualTo("email:failed");
        verify(securityLog).record(row);
    }

    @Test
    void nothingIsSentOrLogged_beforeTheChangeCommits() {
        TransactionSynchronizationManager.initSynchronization();

        notices.afterCommit(account, row, null);

        verify(messages, never()).sendMail(any());
        verify(securityLog, never()).record(any());
        List<TransactionSynchronization> waiting = TransactionSynchronizationManager.getSynchronizations();
        waiting.forEach(TransactionSynchronization::afterCommit);
        verify(messages).sendMail(any());
        verify(securityLog).record(row);
    }
}
