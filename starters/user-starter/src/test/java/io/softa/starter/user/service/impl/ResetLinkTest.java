package io.softa.starter.user.service.impl;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.config.SystemConfig;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.service.TenantInfoService;
import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.starter.message.service.MessageService;
import io.softa.starter.user.dto.InvitationInfo;
import io.softa.starter.user.dto.JoinEntry;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserInvitation;
import io.softa.starter.user.entity.UserSecurityLog;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.InvitationPurpose;
import io.softa.starter.user.enums.InvitationStatus;
import io.softa.starter.user.service.UserAccountService;
import io.softa.starter.user.service.MyCredentialService.Contact;
import io.softa.starter.user.service.UserCredentialService;
import io.softa.starter.user.service.UserSessionService;

import static io.softa.starter.user.TestSystemConfigs.siteAt;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The mailed reset link, and the join it shares a table with: each is for one tenant's account.
 * A link is asked for with a tenant code and an email, sets that account's password alone, and is
 * worth nothing once the account is no longer the one it was mailed for.
 */
class ResetLinkTest {

    private static final Long ACME = 1L;
    private static final Long ACCOUNT = 100L;
    private static final String LINK = "raw-token";

    private final UserAccountService accountService = mock(UserAccountService.class);
    private final MessageService messageService = mock(MessageService.class);
    private final TenantInfoService tenants = mock(TenantInfoService.class);
    private final UserInvitationServiceImpl service = spy(new UserInvitationServiceImpl(accountService,
            messageService, tenants, siteAt("https://app.example.test")));
    private final SystemConfig previousConfig = SystemConfig.env;
    private final UserAccount account = new UserAccount();
    private final UserInvitation invitation = new UserInvitation();

    @BeforeEach
    void setUp() {
        SystemConfig config = new SystemConfig();
        config.setEnableMultiTenancy(true);
        SystemConfig.env = config;
        InvitationServiceTestSupport.quiet(service);

        account.setId(ACCOUNT);
        account.setTenantId(ACME);
        account.setUsername("E0042");
        account.setEmail("ada@acme.com");
        account.setStatus(AccountStatus.ACTIVE);
        when(accountService.getById(ACCOUNT)).thenReturn(Optional.of(account));
        when(accountService.findRegisteredInTenant(ACME, "ada@acme.com")).thenReturn(Optional.of(account));
        when(tenants.findTenantIdByCode("ACME")).thenReturn(ACME);
        when(tenants.getTenantCode(ACME)).thenReturn("ACME");

        invitation.setId(55L);
        invitation.setUserId(ACCOUNT);
        invitation.setEmail("Ada@Acme.com");
        invitation.setPurpose(InvitationPurpose.PASSWORD_RESET);
        invitation.setStatus(InvitationStatus.PENDING);
        invitation.setExpiresAt(LocalDateTime.now().plusHours(1));
        doReturn(Optional.of(invitation)).when(service).searchOne(any(Filters.class));
        doReturn(List.<UserInvitation>of()).when(service).searchList(any(Filters.class));
        doReturn(true).when(service).updateOne(any(UserInvitation.class));
        doReturn(1L).when(service).createOne(any(UserInvitation.class));
    }

    @AfterEach
    void tearDown() {
        SystemConfig.env = previousConfig;
    }

    private UserCredentialService credentials() {
        return (UserCredentialService) ReflectionTestUtils.getField(service, "credentialService");
    }

    private UserSessionService sessions() {
        return (UserSessionService) ReflectionTestUtils.getField(service, "sessionService");
    }

    private AdministratorAccounts administrators() {
        return (AdministratorAccounts) ReflectionTestUtils.getField(service, "administrators");
    }

    private PasswordChangeNotices notices() {
        return (PasswordChangeNotices) ReflectionTestUtils.getField(service, "passwordNotices");
    }

    // ── using the link ───────────────────────────────────────────────

    @Test
    void theLink_setsThatAccountsPassword_andEndsThatAccountsSessions() {
        service.acceptToken(LINK, "N3w-Passw0rd!");

        verify(credentials()).setPassword(account, "N3w-Passw0rd!");
        verify(sessions()).revokeAccount(ACCOUNT, null, SessionRevokeReason.PASSWORD_RESET);
        assertThat(invitation.getStatus()).isEqualTo(InvitationStatus.ACCEPTED);
        // The mailbox took the link: the mobile is the contact told.
        verify(notices()).afterCommit(eq(account), any(UserSecurityLog.class), eq(Contact.EMAIL));
    }

    // ── an administrator's reset link (Reset Password) ───────────────

    /** An administrator's link is for an account no code reaches: no login email, no routed mobile. */
    private void adminResetLinkForAnAccountNoCodeReaches() {
        invitation.setPurpose(InvitationPurpose.ADMIN_PASSWORD_RESET);
        invitation.setEmail(null);
        account.setEmail(null);
        account.setMobile(null);
    }

    @Test
    void anAdministratorsLink_setsThePassword_endsEverySession_andTellsBothContacts() {
        // Handed over, not mailed: the row names no address, and none has to match.
        adminResetLinkForAnAccountNoCodeReaches();

        service.acceptToken(LINK, "N3w-Passw0rd!");

        verify(credentials()).setPassword(account, "N3w-Passw0rd!");
        verify(sessions()).revokeAccount(ACCOUNT, null, SessionRevokeReason.PASSWORD_RESET);
        assertThat(invitation.getStatus()).isEqualTo(InvitationStatus.ACCEPTED);
        verify(notices()).afterCommit(eq(account), any(UserSecurityLog.class), isNull());
    }

    @Test
    void anAdministratorsLink_alsoSetsALockedAccountsPassword() {
        adminResetLinkForAnAccountNoCodeReaches();
        account.setStatus(AccountStatus.LOCKED);

        service.acceptToken(LINK, "N3w-Passw0rd!");

        verify(credentials()).setPassword(account, "N3w-Passw0rd!");
    }

    @Test
    void anAdministratorsLink_isWorthless_onceTheAccountCouldNotBeGivenOne() {
        adminResetLinkForAnAccountNoCodeReaches();

        account.setStatus(AccountStatus.FROZEN);
        assertThatThrownBy(() -> service.acceptToken(LINK, "N3w-Passw0rd!")).isInstanceOf(BusinessException.class);
        account.setStatus(AccountStatus.ACTIVE);
        when(administrators().isTenantAdmin(ACCOUNT)).thenReturn(true);
        assertThatThrownBy(() -> service.acceptToken(LINK, "N3w-Passw0rd!")).isInstanceOf(BusinessException.class);
        when(administrators().isTenantAdmin(ACCOUNT)).thenReturn(false);
        account.setUsername(null);
        assertThatThrownBy(() -> service.acceptToken(LINK, "N3w-Passw0rd!")).isInstanceOf(BusinessException.class);

        verify(credentials(), never()).setPassword(any(), any());
    }

    @Test
    void anAdministratorsLink_isWorthless_onceACodeReachesTheAccount_atUseAndWhenOpened() {
        adminResetLinkForAnAccountNoCodeReaches();

        // A login email added since the link was copied: the person resets with a code now.
        account.setEmail("ada@acme.com");
        assertThatThrownBy(() -> service.acceptToken(LINK, "N3w-Passw0rd!"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("no longer valid");
        assertThat(service.inspectToken(LINK).isValid()).isFalse();

        // So does a mobile in a country texts go to.
        account.setEmail(null);
        account.setMobile("+6591234567");
        when(messageService.canSendSms(eq("+6591234567"), anyString())).thenReturn(true);
        assertThatThrownBy(() -> service.acceptToken(LINK, "N3w-Passw0rd!")).isInstanceOf(BusinessException.class);
        assertThat(service.inspectToken(LINK).isValid()).isFalse();

        // A mobile no text reaches is no way to reset: the link still holds.
        when(messageService.canSendSms(eq("+6591234567"), anyString())).thenReturn(false);
        assertThat(service.inspectToken(LINK).isValid()).isTrue();
        service.acceptToken(LINK, "N3w-Passw0rd!");

        verify(credentials()).setPassword(account, "N3w-Passw0rd!");
    }

    @Test
    void aSetPasswordLink_tellsThePageWhatTheNewPasswordSignsInWith() {
        adminResetLinkForAnAccountNoCodeReaches();
        when(tenants.getTenantName(ACME)).thenReturn("Acme Pte Ltd");

        InvitationInfo info = service.inspectToken(LINK);

        assertThat(info.isValid()).isTrue();
        assertThat(info.getPurpose()).isEqualTo(InvitationPurpose.ADMIN_PASSWORD_RESET);
        assertThat(info.getTenantName()).isEqualTo("Acme Pte Ltd");
        assertThat(info.getTenantCode()).isEqualTo("ACME");
        assertThat(info.getUsername()).isEqualTo("E0042");
    }

    @Test
    void anAdministratorsLink_isNotAJoinLink() {
        invitation.setPurpose(InvitationPurpose.ADMIN_PASSWORD_RESET);
        account.setStatus(AccountStatus.INVITED);

        assertThat(service.inspectJoinToken(LINK).reason()).isEqualTo(JoinEntry.Reason.LINK_INVALID);
    }

    @Test
    void theLinkIsWorthless_onceTheAccountIsNoLongerTheOneItWasMailedFor() {
        account.setEmail("someone.else@acme.com");
        assertThatThrownBy(() -> service.acceptToken(LINK, "N3w-Passw0rd!")).isInstanceOf(BusinessException.class);

        account.setEmail("ada@acme.com");
        account.setStatus(AccountStatus.FROZEN);
        assertThatThrownBy(() -> service.acceptToken(LINK, "N3w-Passw0rd!")).isInstanceOf(BusinessException.class);

        account.setStatus(AccountStatus.ACTIVE);
        when(administrators().codeOnly(account)).thenReturn(true);
        assertThatThrownBy(() -> service.acceptToken(LINK, "N3w-Passw0rd!")).isInstanceOf(BusinessException.class);

        verify(credentials(), never()).setPassword(any(), any());
    }

    @Test
    void anInvitationLink_isNotAWayToSetAPassword() {
        invitation.setPurpose(InvitationPurpose.INVITE);

        assertThatThrownBy(() -> service.acceptToken(LINK, "N3w-Passw0rd!"))
                .hasMessage("This link has already been used or is no longer valid.");
        verify(credentials(), never()).setPassword(any(), any());
    }

    @Test
    void anExpiredLink_isRefused_andNothingIsWritten() {
        invitation.setExpiresAt(LocalDateTime.now().minusMinutes(1));

        assertThatThrownBy(() -> service.acceptToken(LINK, "N3w-Passw0rd!")).hasMessageContaining("expired");
        // The refusal rolls the transaction back: expiry is read off expiresAt, not stored.
        assertThat(invitation.getStatus()).isEqualTo(InvitationStatus.PENDING);
        verify(credentials(), never()).setPassword(any(), any());
    }

    // ── joining ──────────────────────────────────────────────────────

    @Test
    void confirmingAnInvitation_activatesTheAccount_withTheLinkAlone_andSetsNoPassword() {
        for (InvitationPurpose purpose : new InvitationPurpose[] {InvitationPurpose.INVITE, InvitationPurpose.REINVITE}) {
            invitation.setPurpose(purpose);
            invitation.setStatus(InvitationStatus.PENDING);
            account.setStatus(AccountStatus.INVITED);
            account.setActivationTime(null);

            assertThat(service.confirmJoin(LINK, null)).as(purpose.name()).isTrue();

            assertThat(account.getStatus()).as(purpose.name()).isEqualTo(AccountStatus.ACTIVE);
            assertThat(account.getActivationTime()).isNotNull();
            assertThat(invitation.getStatus()).isEqualTo(InvitationStatus.ACCEPTED);
        }
        verify(credentials(), never()).setPassword(any(), any());
    }

    @Test
    void theConfirmPage_showsWhatTheAccountSignsInWith_masked() {
        invitation.setPurpose(InvitationPurpose.INVITE);
        account.setStatus(AccountStatus.INVITED);
        account.setEmail("ada@acme.com");
        account.setMobile("+6591234567");
        when(messageService.canSendSms("+6591234567")).thenReturn(true);

        JoinEntry entry = service.inspectJoinToken(LINK);

        assertThat(entry.usable()).isTrue();
        assertThat(entry.setsPassword()).isFalse();
        assertThat(entry.tenantCode()).isEqualTo("ACME");
        assertThat(entry.username()).isEqualTo("E0042");
        assertThat(entry.maskedEmail()).isNotBlank().doesNotContain("ada@acme.com");

        // A mobile no text reaches is not one the account signs in with: not shown.
        when(messageService.canSendSms("+6591234567")).thenReturn(false);
        assertThat(service.inspectJoinToken(LINK).maskedMobile()).isNull();
    }

    @Test
    void aSecondPressOfJoin_isAnsweredQuietly() {
        invitation.setPurpose(InvitationPurpose.INVITE);
        invitation.setStatus(InvitationStatus.ACCEPTED);

        // Answered, and as not having joined: the call that did has the session.
        assertThat(service.confirmJoin(LINK, null)).isFalse();

        verify(accountService, never()).updateOne(any(UserAccount.class));
    }

    // ── a copied link, once the account may no longer be joined from one ─────

    /** Copied while the account was an ordinary one — allowed — and held by whoever copied it. */
    private void copiedWhileOrdinary() {
        invitation.setPurpose(InvitationPurpose.INVITE);
        invitation.setStatus(InvitationStatus.PENDING);
        invitation.setSentAt(null);
        account.setStatus(AccountStatus.INVITED);
        account.setActivationTime(null);
        account.setEmail("ada@acme.com");
    }

    @Test
    void aLinkCopiedBeforeTheAccountWasMadeTenantAdmin_noLongerJoins() {
        copiedWhileOrdinary();
        when(administrators().isTenantAdmin(ACCOUNT)).thenReturn(true);

        JoinEntry entry = service.inspectJoinToken(LINK);
        assertThat(entry.usable()).isFalse();
        assertThat(entry.reason()).isEqualTo(JoinEntry.Reason.COPIED_LINK_REFUSED);
        // Nothing of the account is shown to whoever holds it.
        assertThat(entry.employeeName()).isNull();
        assertThat(entry.maskedEmail()).isNull();

        assertThatThrownBy(() -> service.confirmJoin(LINK, null)).isInstanceOf(BusinessException.class);
        assertThat(account.getStatus()).isEqualTo(AccountStatus.INVITED);
        assertThat(invitation.getStatus()).isEqualTo(InvitationStatus.PENDING);
        assertThat(service.resolveJoinAccount(LINK)).isEmpty();
    }

    @Test
    void aCopiedLinkOfAnAccountThatSignsInByCodeOnly_noLongerJoins() {
        copiedWhileOrdinary();
        when(administrators().codeOnly(account)).thenReturn(true);

        assertThat(service.inspectJoinToken(LINK).reason()).isEqualTo(JoinEntry.Reason.COPIED_LINK_REFUSED);
    }

    @Test
    void aLinkSentToATenantAdminsOwnMobileOrEmail_joins() {
        copiedWhileOrdinary();
        invitation.setSentAt(LocalDateTime.now());
        when(administrators().isTenantAdmin(ACCOUNT)).thenReturn(true);

        assertThat(service.inspectJoinToken(LINK).usable()).isTrue();
        assertThat(service.confirmJoin(LINK, null)).isTrue();
        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
    }

    @Test
    void aCopiedLinkOfAnOrdinaryAccount_joins() {
        copiedWhileOrdinary();

        assertThat(service.inspectJoinToken(LINK).usable()).isTrue();
    }

    // ── joining by setting a password ────────────────────────────────

    /** Invited, with no email and a mobile no SMS route serves: nothing a code could reach. */
    private void invitedWithNoContactACodeReaches() {
        invitation.setPurpose(InvitationPurpose.INVITE);
        account.setStatus(AccountStatus.INVITED);
        account.setEmail(null);
        account.setMobile("+60123456789");
    }

    @Test
    void anAccountNoCodeCanReach_isOfferedAPasswordToJoinWith() {
        invitedWithNoContactACodeReaches();
        when(tenants.getTenantName(ACME)).thenReturn("Acme Pte Ltd");

        JoinEntry entry = service.inspectJoinToken(LINK);

        assertThat(entry.usable()).isTrue();
        assertThat(entry.setsPassword()).isTrue();
        assertThat(entry.tenantCode()).isEqualTo("ACME");
        assertThat(entry.username()).isEqualTo("E0042");
        assertThat(entry.companyName()).isEqualTo("Acme Pte Ltd");
        // Nothing it could sign in with a code to.
        assertThat(entry.maskedEmail()).isNull();
        assertThat(entry.maskedMobile()).isNull();
    }

    @Test
    void anAccountWithNothingToSignInWith_isNotJoinable() {
        invitedWithNoContactACodeReaches();
        account.setUsername(null);
        assertThat(service.inspectJoinToken(LINK).reason()).isEqualTo(JoinEntry.Reason.NO_SIGN_IN);

        account.setUsername("E0042");
        when(administrators().isTenantAdmin(ACCOUNT)).thenReturn(true);
        assertThat(service.inspectJoinToken(LINK).reason()).isEqualTo(JoinEntry.Reason.NO_SIGN_IN);
    }

    @Test
    void joiningByPassword_setsIt_andActivates() {
        invitedWithNoContactACodeReaches();

        service.confirmJoin(LINK, "N3w-Passw0rd!");

        verify(credentials()).setPassword(account, "N3w-Passw0rd!");
        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(account.getActivationTime()).isNotNull();
        assertThat(invitation.getStatus()).isEqualTo(InvitationStatus.ACCEPTED);
    }

    @Test
    void joiningByPassword_withoutOne_joinsNobody() {
        invitedWithNoContactACodeReaches();

        assertThatThrownBy(() -> service.confirmJoin(LINK, " ")).hasMessage("Set a password to join.");
        assertThat(account.getStatus()).isEqualTo(AccountStatus.INVITED);
        verify(credentials(), never()).setPassword(any(), any());
    }
}
