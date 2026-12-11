package io.softa.starter.user.service.impl;

import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.placeholder.TemplateEngine;
import io.softa.framework.orm.service.TenantInfoService;
import io.softa.starter.message.mail.dto.SendMailDTO;
import io.softa.starter.message.service.MessageService;
import io.softa.starter.message.sms.dto.SendSmsDTO;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.SecurityAction;
import io.softa.starter.user.service.UserSecurityLogService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The enterprise email follows the employee record in every status but closed; the invitation mobile
 * follows it only until the account is joined — after that the number is its holder's to change.
 */
class ContactSyncTest {

    private static final Long ACCOUNT = 100L;

    private final MessageService messageService = mock(MessageService.class);
    private final UserAccountServiceImpl accountService = spy(new UserAccountServiceImpl());
    private final UserSecurityLogService securityLog = AccountServiceTestSupport.quiet(accountService);
    private final UserAccount account = new UserAccount();

    ContactSyncTest() {
        ReflectionTestUtils.setField(accountService, "messageService", messageService);
        account.setId(ACCOUNT);
        account.setTenantId(1L);
        account.setEmail("old@acme.com");
        account.setMobile("+6591111111");
        doReturn(Optional.of(account)).when(accountService).getById(ACCOUNT);
        doReturn(true).when(accountService).updateOne(any(UserAccount.class), anyBoolean());
        doReturn(null).when(accountService).enterpriseEmailRefusal(eq(ACCOUNT), any());
    }

    @Test
    void aJoinedAccountsEmailChange_tellsTheOldAddress_andIsLogged() {
        account.setStatus(AccountStatus.ACTIVE);

        accountService.syncEnterpriseEmail(ACCOUNT, "new@acme.com");

        assertThat(account.getEmail()).isEqualTo("new@acme.com");
        verify(messageService).sendMail(any(SendMailDTO.class));
        verify(securityLog).entry(eq(SecurityAction.ENTERPRISE_EMAIL_CHANGED), any(), eq(account), any());
    }

    @Test
    void theEmailChangeNotice_namesThePersonTheCompanyAndTheMaskedNewAddress_toTheMinute() {
        account.setStatus(AccountStatus.ACTIVE);
        TenantInfoService tenants = mock(TenantInfoService.class);
        when(tenants.getTenantName(1L)).thenReturn("Acme Pte Ltd");
        ReflectionTestUtils.setField(accountService, "tenantInfoService", tenants);
        doReturn("Ada Lovelace").when(accountService).noticeNameOf(account);

        accountService.syncEnterpriseEmail(ACCOUNT, "new@acme.com");

        ArgumentCaptor<SendMailDTO> mail = ArgumentCaptor.forClass(SendMailDTO.class);
        verify(messageService).sendMail(mail.capture());
        Map<String, Object> variables = mail.getValue().getTemplateVariables();
        assertThat(variables).containsEntry("employeeName", "Ada Lovelace")
                .containsEntry("companyName", "Acme Pte Ltd")
                // Sent to the OLD address, which may no longer be the person's.
                .containsEntry("newEmail", "n***@acme.com");
        assertThat(TemplateEngine.renderHtml("<p>was changed on {{time}}.</p>", variables))
                .matches("<p>was changed on \\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}\\.</p>");
    }

    @Test
    void anEmailClearedFromTheRecord_isStillNoticed() {
        // Map.of refuses nulls; a cleared Work Email must not turn the notice into an exception.
        account.setStatus(AccountStatus.ACTIVE);

        accountService.syncEnterpriseEmail(ACCOUNT, " ");

        ArgumentCaptor<SendMailDTO> mail = ArgumentCaptor.forClass(SendMailDTO.class);
        verify(messageService).sendMail(mail.capture());
        assertThat(mail.getValue().getTemplateVariables()).containsEntry("newEmail", "");
    }

    @Test
    void aClosedAccount_takesNoEmailBack() {
        // Closing released the address for the next hire; writing it back would block them.
        account.setStatus(AccountStatus.DEACTIVATED);
        account.setEmail(null);

        accountService.syncEnterpriseEmail(ACCOUNT, "old@acme.com");

        assertThat(account.getEmail()).isNull();
        verify(accountService, never()).updateOne(any(UserAccount.class), anyBoolean());
    }

    @Test
    void anInvitedAccountsEmailChange_isSilent() {
        account.setStatus(AccountStatus.INVITED);

        accountService.syncEnterpriseEmail(ACCOUNT, "new@acme.com");

        assertThat(account.getEmail()).isEqualTo("new@acme.com");
        verifyNoInteractions(messageService);
    }

    @Test
    void anEmailSomeoneElseHolds_isTaken() {
        account.setStatus(AccountStatus.ACTIVE);
        doReturn("That work email is already linked to another person's account.")
                .when(accountService).enterpriseEmailRefusal(ACCOUNT, "taken@acme.com");

        assertThatThrownBy(() -> accountService.syncEnterpriseEmail(ACCOUNT, "taken@acme.com"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("EMAIL_TAKEN"));
        assertThat(account.getEmail()).isEqualTo("old@acme.com");
    }

    @Test
    void theInvitationMobileFollowsTheRecord_onlyBeforeJoining() {
        account.setStatus(AccountStatus.PENDING);
        accountService.syncInviteMobile(ACCOUNT, "+6592222222");
        assertThat(account.getMobile()).isEqualTo("+6592222222");

        account.setStatus(AccountStatus.ACTIVE);
        accountService.syncInviteMobile(ACCOUNT, "+6593333333");
        assertThat(account.getMobile()).isEqualTo("+6592222222");
    }

    @Test
    void theInvitationMobile_isLeftAlone_whenOnlyItsSpellingDiffers() {
        account.setStatus(AccountStatus.INVITED);

        accountService.syncInviteMobile(ACCOUNT, "+65 9111-1111");

        assertThat(account.getMobile()).isEqualTo("+6591111111");
        verify(accountService, never()).updateOne(any(UserAccount.class), anyBoolean());
    }

    @Test
    void aJoinedAccountsEmailChange_alsoTellsTheAccountsOwnMobile() {
        account.setStatus(AccountStatus.ACTIVE);

        accountService.syncEnterpriseEmail(ACCOUNT, "new@acme.com");

        ArgumentCaptor<SendSmsDTO> sms = ArgumentCaptor.forClass(SendSmsDTO.class);
        verify(messageService).sendSms(sms.capture());
        assertThat(sms.getValue().getPhoneNumber()).isEqualTo("+6591111111");
    }

    @Test
    void anEmailLookup_escapesLikeWildcards() {
        // Anonymous login screens reach this; "%@%" must not become a match-everything pattern.
        assertThat(UserAccountServiceImpl.likeLiteral("a_b%c@x.com")).isEqualTo("a\\_b\\%c@x.com");
    }
}
