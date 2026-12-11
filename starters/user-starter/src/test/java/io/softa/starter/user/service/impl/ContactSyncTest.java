package io.softa.starter.user.service.impl;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.placeholder.TemplateEngine;
import io.softa.framework.orm.service.TenantInfoService;
import io.softa.framework.orm.domain.Filters;
import io.softa.starter.message.mail.dto.SendMailDTO;
import io.softa.starter.message.service.MessageService;
import io.softa.starter.user.dto.UserProfileDTO;
import io.softa.starter.user.entity.UserIdentity;
import io.softa.starter.user.service.UserInvitationService;
import io.softa.starter.user.service.UserProfileService;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.SecurityAction;
import io.softa.starter.user.service.UserIdentityService;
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
 * The enterprise email follows the employee record in every status; the invitation mobile follows
 * it only until the person joins.
 */
class ContactSyncTest {

    private static final Long ACCOUNT = 100L;

    private final MessageService messageService = mock(MessageService.class);
    private final UserAccountServiceImpl accountService = spy(new UserAccountServiceImpl());
    private final UserSecurityLogService securityLog = AccountServiceTestSupport.quiet(accountService);
    private final UserAccount account = new UserAccount();

    ContactSyncTest() {
        doReturn(false).when(accountService).isPlaceholderPerson(any(), any());
        ReflectionTestUtils.setField(accountService, "identityService", mock(UserIdentityService.class));
        ReflectionTestUtils.setField(accountService, "messageService", messageService);
        account.setId(ACCOUNT);
        account.setTenantId(1L);
        account.setProfileId(7L);
        account.setEmail("old@acme.com");
        account.setMobile("+6591111111");
        doReturn(Optional.of(account)).when(accountService).getById(ACCOUNT);
        doReturn(true).when(accountService).updateOne(any(UserAccount.class), anyBoolean());
        doReturn(null).when(accountService).enterpriseEmailRefusal(eq(ACCOUNT), any());
        // The account's person has an account elsewhere, unless a test says otherwise.
        doReturn(List.of(ACCOUNT, 200L)).when(accountService).listAccountIdsOf(7L);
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
    void thePlaceholderPersonsLoginMobile_followsTheInvitationMobile() {
        // Left on the old number, the placeholder would keep claiming a number the employee no
        // longer has, and block whoever owns it now.
        UserIdentityService identityService = mock(UserIdentityService.class);
        ReflectionTestUtils.setField(accountService, "identityService", identityService);
        UserInvitationService invitations = mock(UserInvitationService.class);
        ReflectionTestUtils.setField(accountService, "invitationService", invitations);
        doReturn(true).when(accountService).isPlaceholderPerson(7L, ACCOUNT);
        UserIdentity placeholder = new UserIdentity();
        placeholder.setId(70L);
        placeholder.setProfileId(7L);
        placeholder.setLoginMobile("+6591111111");
        when(identityService.findByProfile(7L)).thenReturn(Optional.of(placeholder));
        when(identityService.findByLoginIdentifier("+6592222222")).thenReturn(Optional.empty());
        account.setStatus(AccountStatus.PENDING);

        accountService.syncInviteMobile(ACCOUNT, "+6592222222");

        verify(identityService).updateLoginMobile(70L, "+6592222222");
    }

    @Test
    void aRealPersonsLoginMobile_staysTheirs_whenTheInvitationMobileChanges() {
        // The account was bound to someone who already signs in elsewhere: their login mobile is
        // theirs, in every company, and an employee record edited here must not move it.
        UserIdentityService identityService = mock(UserIdentityService.class);
        ReflectionTestUtils.setField(accountService, "identityService", identityService);
        UserInvitationService invitations = mock(UserInvitationService.class);
        ReflectionTestUtils.setField(accountService, "invitationService", invitations);
        doReturn(false).when(accountService).isPlaceholderPerson(7L, ACCOUNT);
        account.setStatus(AccountStatus.INVITED);

        accountService.syncInviteMobile(ACCOUNT, "+6592222222");

        assertThat(account.getMobile()).isEqualTo("+6592222222");
        verify(this.profileService(), never()).registerUserProfile(any(), any());
        verify(identityService, never()).updateLoginMobile(any(), any());
    }

    @Test
    void aPersonWhoSetAPasswordButNeverJoined_givesWayToANewPlaceholder_whenTheInvitationMobileChanges() {
        // Kept, they refused whoever verified the new number at /join, on every invitation after.
        UserIdentityService identityService = this.neverJoined("+6591111111");

        accountService.syncInviteMobile(ACCOUNT, "+6592222222");

        assertThat(account.getMobile()).isEqualTo("+6592222222");
        ArgumentCaptor<UserProfileDTO> placeholder = ArgumentCaptor.forClass(UserProfileDTO.class);
        verify(this.profileService()).registerUserProfile(eq(ACCOUNT), placeholder.capture());
        assertThat(placeholder.getValue().getFullName()).isEqualTo("Ada");
        verify(identityService, never()).updateLoginMobile(any(), any());
    }

    @Test
    void aPersonWhoSignsInWithTheNewNumberAlready_staysTheAccounts() {
        this.neverJoined("+6592222222");

        accountService.syncInviteMobile(ACCOUNT, "+6592222222");

        assertThat(account.getProfileId()).isEqualTo(7L);
        verify(this.profileService(), never()).registerUserProfile(any(), any());
    }

    private UserProfileService profileService() {
        return (UserProfileService) ReflectionTestUtils.getField(accountService, "profileService");
    }

    /** The account's person has a password, so is no placeholder, and no account but this one. */
    private UserIdentityService neverJoined(String loginMobile) {
        UserIdentityService identityService = mock(UserIdentityService.class);
        ReflectionTestUtils.setField(accountService, "identityService", identityService);
        UserInvitationService invitations = mock(UserInvitationService.class);
        ReflectionTestUtils.setField(accountService, "invitationService", invitations);
        doReturn(false).when(accountService).isPlaceholderPerson(7L, ACCOUNT);
        doReturn(List.of(ACCOUNT)).when(accountService).listAccountIdsOf(7L);
        UserIdentity identity = new UserIdentity();
        identity.setProfileId(7L);
        identity.setLoginMobile(loginMobile);
        when(identityService.findByProfile(7L)).thenReturn(Optional.of(identity));
        account.setStatus(AccountStatus.INVITED);
        account.setNickname("Ada");
        return identityService;
    }

    @Test
    void theEmailCheck_neverCountsTheAccountItIsAbout() {
        // /join replacing a placeholder: the account still names the placeholder until the bind is
        // written, and counting it refused every such join with EMAIL_TAKEN.
        UserAccount itself = new UserAccount();
        itself.setId(ACCOUNT);
        itself.setProfileId(5L);
        itself.setStatus(AccountStatus.ACTIVE);
        itself.setEmail("Ada@Acme.com");
        doReturn(List.of(itself)).when(accountService).searchList(any(Filters.class));

        assertThat(accountService.isEmailHeldByAnotherPerson("ada@acme.com", 9L, ACCOUNT)).isFalse();
        assertThat(accountService.isEmailHeldByAnotherPerson("ada@acme.com", 9L, null)).isTrue();
    }

    @Test
    void anEmailLookup_escapesLikeWildcards_andRefusesWhatIsNotAnAddress() {
        // Anonymous login screens reach this; "%@%" must not become a match-everything pattern.
        assertThat(UserAccountServiceImpl.likeLiteral("a_b%c@x.com")).isEqualTo("a\\_b\\%c@x.com");
        assertThat(accountService.findJoinedProfilesByEmail("%@%")).isEmpty();
        verify(accountService, never()).searchList(any(Filters.class));
    }
}
