package io.softa.starter.user.service.impl;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.service.TenantInfoService;
import io.softa.starter.message.mail.dto.SendMailDTO;
import io.softa.starter.message.service.MessageService;
import io.softa.starter.message.sms.dto.SendSmsDTO;
import io.softa.starter.user.dto.AccountLinkResult;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserInvitation;
import io.softa.starter.user.entity.UserSecurityLog;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.InvitationPurpose;
import io.softa.starter.user.enums.SecurityAction;
import io.softa.starter.user.service.UserAccountService;
import io.softa.starter.user.service.UserCredentialService;
import io.softa.starter.user.service.UserSecurityLogService;

import static io.softa.starter.user.TestSystemConfigs.siteAt;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * What an invitation says, and that Send Invitation does not claim to have sent one no channel
 * could carry.
 */
class InvitationDeliveryTest {

    private static final Long TENANT = 200L;
    private static final Long USER_ID = 9001L;

    private final UserAccountService accountService = mock(UserAccountService.class);
    private final MessageService messageService = mock(MessageService.class);
    private final TenantInfoService tenants = mock(TenantInfoService.class);
    private UserInvitationServiceImpl service;
    private UserAccount account;
    private UserSecurityLogService securityLog;
    private AdministratorAccounts administrators;

    @BeforeEach
    void setUp() {
        service = spy(new UserInvitationServiceImpl(accountService, messageService,
                tenants, siteAt("https://app.example.test/")));
        doReturn(List.<UserInvitation>of()).when(service).searchList(any(Filters.class));
        doReturn(1L).when(service).createOne(any(UserInvitation.class));
        securityLog = InvitationServiceTestSupport.quiet(service);
        administrators = (AdministratorAccounts) ReflectionTestUtils.getField(service, "administrators");

        account = new UserAccount();
        account.setId(USER_ID);
        account.setTenantId(TENANT);
        account.setStatus(AccountStatus.PENDING);
        account.setEmail("ada@acme.com");
        account.setMobile("+6591234567");
        when(accountService.getById(USER_ID)).thenReturn(Optional.of(account));
        when(accountService.noticeNameOf(account)).thenReturn("Ada Lovelace");
        when(tenants.getTenantName(TENANT)).thenReturn("Acme Pte Ltd");
        when(tenants.getTenantCode(TENANT)).thenReturn("ACME");
        // Singapore's invitation carries its link, as its template is written.
        when(messageService.smsCarries(eq("+6591234567"), eq("user.invitation"), eq("link"))).thenReturn(true);
    }

    private void invite() {
        Context ctx = new Context();
        ctx.setTenantId(TENANT);
        ContextHolder.runWith(ctx, () -> service.invite(USER_ID, null));
    }

    @Test
    void bothChannelsNameTheCompanyAndTheEmployee() {
        invite();

        ArgumentCaptor<SendMailDTO> mail = ArgumentCaptor.forClass(SendMailDTO.class);
        ArgumentCaptor<SendSmsDTO> sms = ArgumentCaptor.forClass(SendSmsDTO.class);
        verify(messageService).sendMail(mail.capture());
        verify(messageService).sendSms(sms.capture());
        Map<String, Object> variables = mail.getValue().getTemplateVariables();
        assertThat(variables).containsEntry("companyName", "Acme Pte Ltd")
                .containsEntry("employeeName", "Ada Lovelace")
                .containsEntry("expiryDays", 7)
                .containsKey("link");
        assertThat(sms.getValue().getTemplateVariables()).isEqualTo(variables);
    }

    @Test
    void whenNoChannelCanCarryIt_theInvitationIsRefused() {
        doThrow(new BusinessException("No send server is configured")).when(messageService).requireMailRoute(any());
        doThrow(new BusinessException("No SMS provider configured for region SG"))
                .when(messageService).requireSmsRoute(anyString());

        // Thrown, so the token and the PENDING → INVITED change roll back with it.
        assertThatThrownBy(this::invite)
                .isInstanceOf(BusinessException.class)
                .hasMessage("Failed to send. Please try again.");
    }

    @Test
    void oneChannelThatCanCarryItIsEnough() {
        doThrow(new BusinessException("No SMS provider configured for region SG"))
                .when(messageService).requireSmsRoute(anyString());

        assertThatCode(this::invite).doesNotThrowAnyException();
        verify(messageService).sendMail(any());
        assertThat(account.getStatus()).isEqualTo(AccountStatus.INVITED);
    }

    /**
     * A channel with no route is still sent to, so its send record is written, Failed with the reason, as for every
     * other message: the invitation SMS of an unrouted country used to leave nothing behind, and looked never sent.
     */
    @Test
    void aChannelWithNoRouteIsStillSentToAndLeavesItsRecord() {
        doThrow(new BusinessException("No SMS provider configured for region SG"))
                .when(messageService).requireSmsRoute(anyString());

        invite();

        ArgumentCaptor<SendSmsDTO> sms = ArgumentCaptor.forClass(SendSmsDTO.class);
        verify(messageService).sendSms(sms.capture());
        assertThat(sms.getValue().getPhoneNumber()).isEqualTo("+6591234567");
        verify(messageService).sendMail(any());
    }

    /** A send message-starter refuses outright does not count as carried. */
    @Test
    void aRefusedSendDoesNotCountAsCarried() {
        account.setMobile(null);
        when(messageService.sendMail(any())).thenThrow(new BusinessException("Mail send rejected: address does not parse"));

        assertThatThrownBy(this::invite).hasMessage("Failed to send. Please try again.");
    }

    @Test
    void aNumberThatOnlySmsCanReach_isRefusedWhenSmsCannotCarryIt() {
        account.setEmail(null);
        doThrow(new BusinessException("No SMS provider configured for region SG"))
                .when(messageService).requireSmsRoute(anyString());

        assertThatThrownBy(this::invite).hasMessage("Failed to send. Please try again.");
    }

    // ── a text that would not get them in ──

    /** Malaysia's invitation is written without the link: carriers there block a text that has one. */
    private void aMalaysianMobileAlone() {
        account.setEmail(null);
        account.setMobile("+60123456789");
        when(messageService.canSendSms("+60123456789", "user.invitation")).thenReturn(true);
    }

    @Test
    void aMobileAlone_whoseInvitationCarriesNoLink_isRefused_andNothingIsSent() {
        aMalaysianMobileAlone();

        assertThatThrownBy(this::invite).isInstanceOf(BusinessException.class).hasMessage(
                "Texts to +60 numbers can't include links, and there's no email to send the invitation to. "
                        + "Copy the invitation link instead.");
        verify(messageService, never()).sendSms(any());
        verify(service, never()).createOne(any(UserInvitation.class));
        assertThat(account.getStatus()).isEqualTo(AccountStatus.PENDING);
        assertThat(service.invitationReaches(account)).isFalse();
    }

    /** A routed country with no invitation template is sent nothing: the record would only fail. */
    @Test
    void aMobileAlone_inACountryTheInvitationCannotBeTextedTo_isRefused() {
        account.setEmail(null);
        account.setMobile("+8613800138000");

        assertThatThrownBy(this::invite).hasMessage(
                "Texts can't be sent to +86 numbers, and there's no email to send the invitation to. "
                        + "Copy the invitation link instead.");
        verify(messageService, never()).sendSms(any());
        assertThat(account.getStatus()).isEqualTo(AccountStatus.PENDING);
    }

    @Test
    void besideAnEmail_theTextWithoutALinkStillGoesOut_andTheMailCarriesTheInvitation() {
        aMalaysianMobileAlone();
        account.setEmail("ada@acme.com");

        invite();

        verify(messageService).sendMail(any());
        verify(messageService).sendSms(any());
        assertThat(account.getStatus()).isEqualTo(AccountStatus.INVITED);
        assertThat(service.invitationReaches(account)).isTrue();
    }

    /** Texts go to the country, and none of them is the invitation: its record could only fail. */
    @Test
    void besideAnEmail_noTextGoesToACountryWithNoInvitationTemplate_andTheMailStillDoes() {
        account.setMobile("+8613800138000");
        when(messageService.canSendSms("+8613800138000")).thenReturn(true);

        invite();

        verify(messageService).sendMail(any());
        verify(messageService, never()).sendSms(any());
        assertThat(account.getStatus()).isEqualTo(AccountStatus.INVITED);
    }

    /** The mail could not go, and the text has no link: nothing carried the invitation. */
    @Test
    void aTextWithoutALink_doesNotCountAsCarryingTheInvitation() {
        aMalaysianMobileAlone();
        account.setEmail("ada@acme.com");
        doThrow(new BusinessException("No send server is configured")).when(messageService).requireMailRoute(any());

        assertThatThrownBy(this::invite).hasMessage("Failed to send. Please try again.");
    }

    @Test
    void provisioning_sendsNoTextThatCarriesNoLink_toAnAccountWithNoEmail() {
        aMalaysianMobileAlone();
        Context ctx = new Context();
        ctx.setTenantId(TENANT);

        assertThatCode(() -> ContextHolder.runWith(ctx, () -> service.inviteWithoutDeliveryCheck(USER_ID, null)))
                .doesNotThrowAnyException();
        verify(messageService, never()).sendSms(any());
        verify(service).createOne(any(UserInvitation.class));
    }

    @Test
    void anInvitationReaches_anEmail_orAMobileItsLinkCanBeTextedTo() {
        assertThat(service.invitationReaches(account)).isTrue();
        account.setEmail(null);
        assertThat(service.invitationReaches(account)).isTrue();
        account.setMobile(null);
        assertThat(service.invitationReaches(account)).isFalse();
        assertThat(service.invitationReaches(null)).isFalse();
    }

    @Test
    void provisioningKeepsTheInvitationWhateverTheChannels() {
        doThrow(new BusinessException("No send server is configured")).when(messageService).requireMailRoute(any());
        doThrow(new BusinessException("No SMS provider")).when(messageService).requireSmsRoute(anyString());
        Context ctx = new Context();
        ctx.setTenantId(TENANT);

        assertThatCode(() -> ContextHolder.runWith(ctx, () -> service.inviteWithoutDeliveryCheck(USER_ID, null)))
                .doesNotThrowAnyException();
        verify(service).createOne(any(UserInvitation.class));
    }

    // ── an administrator's invitation is an administrator's to send ──

    @Test
    void anAdministratorsAccount_isInvitedOnlyByAnAdministrator_andARefusalSendsNothing() {
        doThrow(new BusinessException("Only a tenant administrator can invite a tenant administrator's account."))
                .when(administrators).requireAdministratorFor(account, "invite");

        assertThatThrownBy(this::invite).hasMessageContaining("Only a tenant administrator");

        assertThat(account.getStatus()).isEqualTo(AccountStatus.PENDING);
        verify(service, never()).createOne(any(UserInvitation.class));
        verifyNoInteractions(messageService);
    }

    @Test
    void theLinkOfAnAccountThatSignsInByCodeOnly_orOfATenantAdministrator_isCopiedByNobody() {
        // The link alone joins: whoever copied it would hold the account — another administrator too.
        account.setStatus(AccountStatus.INVITED);
        when(administrators.isTenantAdmin(USER_ID)).thenReturn(true);
        assertThatThrownBy(() -> service.invitationLink(USER_ID, 7L)).hasMessageContaining("can't be copied");

        when(administrators.isTenantAdmin(USER_ID)).thenReturn(false);
        when(administrators.codeOnly(account)).thenReturn(true);
        assertThatThrownBy(() -> service.invitationLink(USER_ID, 7L)).hasMessageContaining("can't be copied");

        verify(service, never()).createOne(any(UserInvitation.class));
    }

    // ── a link copied to pass on ─────────────────────────────────────

    @Test
    void aCopiedLink_isAFreshJoinLink_thatNothingIsSentWith() {
        account.setStatus(AccountStatus.INVITED);

        AccountLinkResult result = service.invitationLink(USER_ID, 7L);

        assertThat(result.link()).startsWith("https://app.example.test/join?token=");
        assertThat(result.expiresAt()).isAfter(LocalDateTime.now().plusDays(6));
        assertThat(result.employeeName()).isEqualTo("Ada Lovelace");
        assertThat(result.tenantName()).isEqualTo("Acme Pte Ltd");
        assertThat(result.tenantCode()).isEqualTo("ACME");
        // There is an email to sign in with a code to: joining sets no password.
        assertThat(result.setsPassword()).isFalse();
        ArgumentCaptor<UserInvitation> written = ArgumentCaptor.forClass(UserInvitation.class);
        verify(service).createOne(written.capture());
        // Addressed to the account's own channels.
        assertThat(written.getValue().getMobile()).isEqualTo("+6591234567");
        assertThat(written.getValue().getEmail()).isEqualTo("ada@acme.com");
        assertThat(written.getValue().getInvitedBy()).isEqualTo(7L);
        assertThat(written.getValue().getPurpose()).isEqualTo(InvitationPurpose.INVITE);
        assertThat(written.getValue().getSentAt()).isNull();
        verify(messageService, never()).sendMail(any());
        verify(messageService, never()).sendSms(any());
    }

    @Test
    void copyingAPendingAccountsLink_movesItToInvited_asSendingWould() {
        AccountLinkResult result = service.invitationLink(USER_ID, 7L);

        assertThat(result.link()).startsWith("https://app.example.test/join?token=");
        assertThat(account.getStatus()).isEqualTo(AccountStatus.INVITED);
        verify(accountService).updateOne(account);
    }

    @Test
    void onlyAPendingOrInvitedAccountsLinkCanBeCopied() {
        for (AccountStatus status : new AccountStatus[] {AccountStatus.ACTIVE, AccountStatus.FROZEN,
                AccountStatus.DEACTIVATED}) {
            account.setStatus(status);
            assertThatThrownBy(() -> service.invitationLink(USER_ID, 7L)).as(status.name())
                    .hasMessage("Only a pending or invited account's link can be copied.");
        }
        verify(service, never()).createOne(any(UserInvitation.class));
    }

    /** No email, and a mobile in a country no SMS route serves: nothing a code could reach. */
    private void noContactACodeReaches() {
        account.setEmail(null);
        account.setMobile("+60123456789");
        account.setUsername("E0042");
    }

    @Test
    void anAccountNoCodeCanReach_joinsBySettingAPassword_andTheLinkSaysWhatItSignsInWith() {
        noContactACodeReaches();

        AccountLinkResult result = service.invitationLink(USER_ID, 7L);

        assertThat(result.setsPassword()).isTrue();
        assertThat(result.link()).startsWith("https://app.example.test/join?token=");
        assertThat(result.tenantCode()).isEqualTo("ACME");
        assertThat(result.username()).isEqualTo("E0042");
        assertThat(account.getStatus()).isEqualTo(AccountStatus.INVITED);
    }

    @Test
    void aMobileACodeCanReach_isEnough_withoutAnEmail() {
        noContactACodeReaches();
        when(messageService.canSendSms(eq("+60123456789"), anyString())).thenReturn(true);

        assertThat(service.invitationLink(USER_ID, 7L).setsPassword()).isFalse();
    }

    @Test
    void joiningByPassword_isRefused_withoutAnEmployeeId() {
        noContactACodeReaches();
        account.setUsername(null);
        assertThatThrownBy(() -> service.invitationLink(USER_ID, 7L))
                .hasMessageContaining("no Employee ID to sign in with");

        verify(service, never()).createOne(any(UserInvitation.class));
        // Refused before anything moved: the account is still waiting to be invited.
        assertThat(account.getStatus()).isEqualTo(AccountStatus.PENDING);
    }

    // ── Reset Password: a link that sets a joined account's password ──

    @Test
    void aResetLink_leadsToTheSetPasswordPage_addressedToNobody_andChangesNothingYet() {
        account.setStatus(AccountStatus.ACTIVE);
        account.setUsername("E0042");
        // No login email, and a mobile in a country no text goes to (canSendSms is false): no code
        // reaches the account, so only a link can.
        account.setEmail(null);

        AccountLinkResult result = service.resetPasswordLink(USER_ID, 7L);

        assertThat(result.link()).startsWith("https://app.example.test/set-password?token=");
        assertThat(result.setsPassword()).isTrue();
        assertThat(result.tenantCode()).isEqualTo("ACME");
        assertThat(result.username()).isEqualTo("E0042");
        ArgumentCaptor<UserInvitation> written = ArgumentCaptor.forClass(UserInvitation.class);
        verify(service).createOne(written.capture());
        assertThat(written.getValue().getPurpose()).isEqualTo(InvitationPurpose.ADMIN_PASSWORD_RESET);
        // Handed over, not sent: the row names no address, and nothing goes out.
        assertThat(written.getValue().getEmail()).isNull();
        assertThat(written.getValue().getMobile()).isNull();
        assertThat(written.getValue().getInvitedBy()).isEqualTo(7L);
        verify(messageService, never()).sendMail(any());
        verify(messageService, never()).sendSms(any());
        ArgumentCaptor<UserSecurityLog> logged = ArgumentCaptor.forClass(UserSecurityLog.class);
        verify(securityLog).record(logged.capture());
        assertThat(logged.getValue().getAction()).isEqualTo(SecurityAction.PASSWORD_RESET_LINK_ISSUED);
        // The password in use keeps working, and nobody is signed out, until the link is used.
        UserCredentialService credentials = (UserCredentialService) ReflectionTestUtils.getField(service,
                "credentialService");
        verify(credentials, never()).setPassword(any(), anyString());
        verifyNoInteractions(ReflectionTestUtils.getField(service, "sessionService"));
        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
    }

    @Test
    void aResetLink_isRefused_whereSomebodyElseCouldUseItToGetIn_orThereIsNothingToSignInWith() {
        account.setStatus(AccountStatus.ACTIVE);
        account.setUsername("E0042");
        assertThatThrownBy(() -> service.resetPasswordLink(USER_ID, USER_ID)).hasMessageContaining("your own account");

        account.setStatus(AccountStatus.INVITED);
        assertThatThrownBy(() -> service.resetPasswordLink(USER_ID, 7L))
                .hasMessageContaining("Send the invitation or copy the invitation link instead.");
        account.setStatus(AccountStatus.FROZEN);
        assertThatThrownBy(() -> service.resetPasswordLink(USER_ID, 7L)).hasMessageContaining("Unfreeze it first.");
        account.setStatus(AccountStatus.DEACTIVATED);
        assertThatThrownBy(() -> service.resetPasswordLink(USER_ID, 7L)).hasMessage("This account is closed.");

        account.setStatus(AccountStatus.ACTIVE);
        when(administrators.codeOnly(account)).thenReturn(true);
        assertThatThrownBy(() -> service.resetPasswordLink(USER_ID, 7L)).hasMessageContaining("verification code");
        when(administrators.codeOnly(account)).thenReturn(false);
        when(administrators.isTenantAdmin(USER_ID)).thenReturn(true);
        assertThatThrownBy(() -> service.resetPasswordLink(USER_ID, 7L)).hasMessageContaining("tenant administrator");
        when(administrators.isTenantAdmin(USER_ID)).thenReturn(false);
        account.setUsername(null);
        assertThatThrownBy(() -> service.resetPasswordLink(USER_ID, 7L)).hasMessageContaining("no Employee ID");

        verify(service, never()).createOne(any(UserInvitation.class));
        verify(securityLog, never()).record(any());
    }

    @Test
    void aResetLink_isRefused_whereACodeReachesTheAccount_theyResetItThemselves() {
        account.setStatus(AccountStatus.ACTIVE);
        account.setUsername("E0042");

        // A login email: Forgot password sends a code there.
        assertThatThrownBy(() -> service.resetPasswordLink(USER_ID, 7L)).hasMessage(
                "They can reset it themselves: Forgot password on the login page sends a code to their login email.");

        // No email, but a mobile in a country texts go to.
        account.setEmail(null);
        when(messageService.canSendSms(eq("+6591234567"), anyString())).thenReturn(true);
        assertThatThrownBy(() -> service.resetPasswordLink(USER_ID, 7L)).hasMessage(
                "They can reset it themselves: Forgot password on the login page sends a code to their login mobile.");

        // With no Employee ID a password signs in with nothing: that is said first.
        account.setEmail("ada@acme.com");
        account.setUsername(null);
        assertThatThrownBy(() -> service.resetPasswordLink(USER_ID, 7L)).hasMessageContaining("no Employee ID");

        verify(service, never()).createOne(any(UserInvitation.class));
        verify(securityLog, never()).record(any());
    }

    @Test
    void aResetLink_isGiven_toAnAccountWithNoContactAtAll() {
        account.setStatus(AccountStatus.LOCKED);
        account.setUsername("E0042");
        account.setEmail(null);
        account.setMobile(null);

        AccountLinkResult result = service.resetPasswordLink(USER_ID, 7L);

        assertThat(result.setsPassword()).isTrue();
        assertThat(result.link()).startsWith("https://app.example.test/set-password?token=");
    }
}
