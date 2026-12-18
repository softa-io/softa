package io.softa.starter.user.service.impl;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.starter.user.constant.AccountErrorCodes;
import io.softa.framework.base.utils.JsonUtils;
import io.softa.starter.user.dto.AuthenticationResult;
import io.softa.starter.user.dto.JoinEntry;
import io.softa.starter.user.dto.ResettableAccount;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserCredential;
import io.softa.starter.user.entity.UserSecurityLog;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.LoginChannel;
import io.softa.starter.user.enums.LoginEvent;
import io.softa.starter.user.enums.LoginMethod;
import io.softa.starter.user.enums.SecurityAction;
import io.softa.starter.user.service.MyCredentialService.Contact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Accepting an invitation, and resetting a password with a code: both end in one tenant's
 * account, and neither sets or touches anything in another tenant.
 */
class JoinAndResetLoginTest {

    private static final Long ACME = 1L;
    private static final Long GLOBEX = 2L;
    private static final String MOBILE = "+6591234567";
    private static final String LINK = "raw-token";

    private final LoginServiceHarness world = new LoginServiceHarness();
    private UserAccount atAcme;
    private UserAccount atGlobex;

    @BeforeEach
    void setUp() {
        world.tenant(ACME, "ACME");
        world.tenant(GLOBEX, "GLOBEX");
        atAcme = world.account(100L, ACME, "E0042", MOBILE, "ada@acme.com");
        atGlobex = world.account(200L, GLOBEX, "G7", MOBILE, "ada@globex.com");
    }

    @AfterEach
    void tearDown() {
        world.close();
    }

    // ── joining ──────────────────────────────────────────────────────

    @Test
    void passingTheJoinCode_mintsAProofForThatLinkChannelAndAddress() {
        when(world.invitationService.resolveJoinChannel(LINK, "mobile")).thenReturn("+65 9123 4567");
        when(world.proofGuard.mint(LINK, "mobile", "+65 9123 4567")).thenReturn("proof-1");

        assertThat(world.service.verifyJoinCode(LINK, "MOBILE", "123456").proof()).isEqualTo("proof-1");
        verify(world.codeGuard).verify(MOBILE, "123456");
    }

    @Test
    void confirming_entersTheAccountWithoutAPassword_andHandsOverWhatToSignInWithNextTime() {
        atAcme.setStatus(AccountStatus.INVITED);
        when(world.invitationService.resolveJoinAccount(LINK)).thenReturn(Optional.of(atAcme));
        when(world.proofGuard.channelOf("proof-1", LINK)).thenReturn("mobile");

        AuthenticationResult result = world.service.confirmJoin(LINK, "proof-1", null);

        verify(world.invitationService).confirmJoin(LINK, "proof-1", null);
        assertThat(result.userInfo().getUserId()).isEqualTo(100L);
        // Joining proved the invitation's mobile, so the session may switch tenant with it.
        assertThat(result.proof().method()).isEqualTo(LoginMethod.SMS_CODE);
        assertThat(result.proof().identifier()).isEqualTo(MOBILE);
        assertThat(result.prefill().channel()).isEqualTo("mobile");
        assertThat(result.prefill().value()).isEqualTo(MOBILE);
        assertThat(result.prefill().tenantCode()).isEqualTo("ACME");
        assertThat(result.prefill().username()).isEqualTo("E0042");
        verify(world.history).record(LoginEvent.LOGIN_SUCCESS, 100L, ACME, LoginChannel.MOBILE,
                LoginMethod.SMS_CODE, null);
    }

    @Test
    void aConfirmRepeatedAfterItSucceeded_sendsTheClientToSignIn() {
        when(world.invitationService.resolveJoinAccount(LINK)).thenReturn(Optional.empty());

        assertThat(world.service.confirmJoin(LINK, "spent", null).signInRequired()).isTrue();
    }

    @Test
    void theLinkOfAJoinedAccount_withAProofFromAnotherInvitation_opensNothing() {
        // The repeated confirm is answered without asking for a proof — so the answer must not be
        // a session. The link sits in a mailbox; a proof earned on one's own invitation is cheap.
        when(world.invitationService.resolveJoinAccount(LINK)).thenReturn(Optional.of(atAcme));
        when(world.proofGuard.channelOf("someone-elses-proof", LINK)).thenReturn(null);

        AuthenticationResult result = world.service.confirmJoin(LINK, "someone-elses-proof", null);

        assertThat(result.signInRequired()).isTrue();
        assertThat(result.userInfo()).isNull();
        verify(world.history, never()).record(any(), any(), any(), any(), any(), any());
    }

    @Test
    void aRefusedConfirm_entersNothing() {
        when(world.invitationService.resolveJoinAccount(LINK)).thenReturn(Optional.of(atAcme));
        when(world.proofGuard.channelOf("forged", LINK)).thenReturn("mobile");
        doThrow(new BusinessException("Verify the code first.")).when(world.invitationService)
                .confirmJoin(LINK, "forged", null);

        assertThat(catchThrowableOfType(BusinessException.class, () -> world.service.confirmJoin(LINK, "forged", null)))
                .hasMessage("Verify the code first.");
        verify(world.history, never()).record(any(), any(), any(), any(), any(), any());
    }

    /** No contact a code could reach: the link, handed over, and the password set on the page are all. */
    private void joiningByPassword() {
        atAcme.setStatus(AccountStatus.INVITED);
        when(world.invitationService.resolveJoinAccount(LINK)).thenReturn(Optional.of(atAcme));
        when(world.invitationService.inspectJoinToken(LINK))
                .thenReturn(JoinEntry.byPassword("ACME Pte Ltd", null, false, "ACME", "E0042"));
    }

    @Test
    void joiningByPassword_entersTheAccountByThatPassword_andFillsInThePasswordSignIn() {
        joiningByPassword();

        AuthenticationResult result = world.service.confirmJoin(LINK, null, "N3w-Passw0rd!");

        verify(world.invitationService).confirmJoin(LINK, null, "N3w-Passw0rd!");
        verify(world.proofGuard, never()).channelOf(any(), any());
        assertThat(result.userInfo().getUserId()).isEqualTo(100L);
        // A password proves no mobile or email: the session switches tenant only after a code.
        assertThat(result.proof().method()).isEqualTo(LoginMethod.PASSWORD);
        assertThat(result.proof().identifier()).isNull();
        assertThat(result.prefill().channel()).isEqualTo("password");
        assertThat(result.prefill().value()).isNull();
        assertThat(result.prefill().tenantCode()).isEqualTo("ACME");
        assertThat(result.prefill().username()).isEqualTo("E0042");
        verify(world.history).record(LoginEvent.LOGIN_SUCCESS, 100L, ACME, null, LoginMethod.PASSWORD, null);
    }

    @Test
    void joiningByPassword_withAPasswordTheRulesRefuse_doesNotSpendTheLink() {
        joiningByPassword();

        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.confirmJoin(LINK, null, "short"))).isNotNull();

        verify(world.invitationService, never()).confirmJoin(any(), any(), any());
    }

    // ── resetting a password with a code ─────────────────────────────

    @Test
    void theCodeIsChecked_withoutBeingSpent_andListsEveryOrganizationItCanReset_lastEnteredFirst() {
        atGlobex.setLastEnteredTime(LocalDateTime.of(2026, 12, 1, 9, 0));
        atAcme.setLastEnteredTime(LocalDateTime.of(2026, 11, 1, 9, 0));

        assertThat(world.service.checkResetCode(MOBILE, "123456")).containsExactly(
                new ResettableAccount("GLOBEX", "GLOBEX Pte Ltd", "G7", AccountStatus.ACTIVE),
                new ResettableAccount("ACME", "ACME Pte Ltd", "E0042", AccountStatus.ACTIVE));

        verify(world.codeGuard).check(MOBILE, "123456");
        verify(world.codeGuard, never()).verify(any(), any());
    }

    @Test
    void theList_leavesOutWhatNoResetOpens_codeOnly_closedOrganization_andShowsAFrozenOneLast() {
        world.tenant(3L, "INITECH");
        world.account(300L, 3L, "I1", MOBILE, null);
        when(world.tenants.isTenantActive(3L)).thenReturn(false);
        world.tenant(4L, "HOOLI");
        world.account(400L, 4L, "H9", MOBILE, null);
        // Entered more recently than Hooli's, and still after it: what can be picked comes first.
        atAcme.setLastEnteredTime(LocalDateTime.of(2026, 12, 1, 9, 0));
        atAcme.setStatus(AccountStatus.FROZEN);
        when(world.administrators.codeOnly(atGlobex)).thenReturn(true);

        List<ResettableAccount> listed = world.service.checkResetCode(MOBILE, "123456");

        assertThat(listed).containsExactly(
                new ResettableAccount("HOOLI", "HOOLI Pte Ltd", "H9", AccountStatus.ACTIVE),
                new ResettableAccount("ACME", "ACME Pte Ltd", "E0042", AccountStatus.FROZEN));
        // Listed so its holder learns where it went; not one to pick.
        assertThat(listed).extracting(ResettableAccount::selectable).containsExactly(true, false);
        assertThat(JsonUtils.objectToString(listed.get(1))).contains("\"selectable\":false")
                .contains("\"status\":\"Frozen\"");
    }

    @Test
    void frozenEverywhere_isStillAList_nothingInItToPick() {
        atAcme.setStatus(AccountStatus.FROZEN);
        atGlobex.setStatus(AccountStatus.FROZEN);

        assertThat(world.service.checkResetCode(MOBILE, "123456"))
                .extracting(ResettableAccount::selectable).containsExactly(false, false);
    }

    @Test
    void anAccountWithoutAUserName_isNotListed_norReset_itsPasswordCouldNeverBeUsed() {
        // No Employee ID to type at password sign-in; the reset would only sign it out everywhere.
        atAcme.setUsername(null);

        assertThat(world.service.checkResetCode(MOBILE, "123456"))
                .containsExactly(new ResettableAccount("GLOBEX", "GLOBEX Pte Ltd", "G7", AccountStatus.ACTIVE));
        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.resetPasswordByCode("ACME", MOBILE, "123456", "N3w-Passw0rd!")).getErrorCode())
                .isEqualTo(AccountErrorCodes.CODE_INCORRECT);
        verify(world.credentialService, never()).setPassword(any(), any());
        verify(world.sessionService, never()).revokeAccount(eq(100L), any(), any());
    }

    @Test
    void nothingToReset_saysWhy_toTheHolderOfTheCode() {
        // Signs in by code only: the same refusal the reset itself gives.
        when(world.administrators.codeOnly(atAcme)).thenReturn(true);
        when(world.administrators.codeOnly(atGlobex)).thenReturn(true);
        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.checkResetCode(MOBILE, "123456")).getErrorCode())
                .isEqualTo(AccountErrorCodes.PASSWORD_LOGIN_NOT_ALLOWED);

        // Invited, not joined: the link is the way in.
        when(world.administrators.codeOnly(any())).thenReturn(false);
        atAcme.setStatus(AccountStatus.INVITED);
        atGlobex.setUsername(null);
        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.checkResetCode(MOBILE, "123456")).getErrorCode())
                .isEqualTo(AccountErrorCodes.INVITATION_PENDING);

        // Nothing a password could sign in to: the administrator.
        atAcme.setStatus(AccountStatus.ACTIVE);
        atAcme.setUsername(null);
        BusinessException nowhere = catchThrowableOfType(BusinessException.class,
                () -> world.service.checkResetCode(MOBILE, "123456"));
        assertThat(nowhere)
                .hasMessage("Your password can't be reset here. Please contact your organization administrator.");
        // Coded like the two above: the client offers the way back to signing in on all three.
        assertThat(nowhere.getErrorCode()).isEqualTo(AccountErrorCodes.PASSWORD_RESET_UNAVAILABLE);
    }

    @Test
    void aMobileNoAccountHas_isAnsweredAsAWrongCode() {
        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.checkResetCode("+6598765432", "123456")).getErrorCode())
                .isEqualTo(AccountErrorCodes.CODE_INCORRECT);
    }

    @Test
    void theReset_setsThatTenantsPasswordOnly_andEndsThatAccountsSessionsOnly() {
        UserCredential locked = world.password(atAcme, "old");
        when(world.credentialService.isPasswordLocked(locked)).thenReturn(true);

        world.service.resetPasswordByCode("ACME", MOBILE, "123456", "N3w-Passw0rd!");

        InOrder order = inOrder(world.codeGuard, world.credentialService);
        order.verify(world.codeGuard).verify(MOBILE, "123456");
        order.verify(world.credentialService).setPassword(atAcme, "N3w-Passw0rd!");
        verify(world.credentialService, never()).setPassword(eq(atGlobex), any());
        verify(world.sessionService).revokeAccount(100L, null, SessionRevokeReason.PASSWORD_RESET);
        verify(world.sessionService, never()).revokeAccount(eq(200L), any(), any());
        verify(world.history).record(LoginEvent.UNLOCKED, 100L, ACME, LoginChannel.MOBILE, null, null);
        verify(world.securityLog).entry(eq(SecurityAction.PASSWORD_RESET), any(), eq(atAcme));
        // The mobile took the code: the email is the contact told.
        verify(world.passwordNotices).afterCommit(eq(atAcme), any(UserSecurityLog.class), eq(Contact.MOBILE));
    }

    @Test
    void aResetByTheEmailCode_isToldToTheMobile() {
        world.service.resetPasswordByCode("GLOBEX", "ada@globex.com", "123456", "N3w-Passw0rd!");

        verify(world.credentialService).setPassword(atGlobex, "N3w-Passw0rd!");
        verify(world.passwordNotices).afterCommit(eq(atGlobex), any(UserSecurityLog.class), eq(Contact.EMAIL));
    }

    @Test
    void aPasswordTheRulesRefuse_doesNotCostTheCode() {
        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.resetPasswordByCode("ACME", MOBILE, "123456", "short"))).isNotNull();

        verify(world.codeGuard, never()).verify(any(), any());
    }

    @Test
    void aTenantTheIdentifierHasNoAccountIn_isAnsweredAsAWrongCode() {
        world.tenant(3L, "INITECH");

        for (String code : new String[] {"INITECH", "NOSUCH"}) {
            assertThat(catchThrowableOfType(BusinessException.class,
                    () -> world.service.resetPasswordByCode(code, MOBILE, "123456", "N3w-Passw0rd!")).getErrorCode())
                    .as(code).isEqualTo(AccountErrorCodes.CODE_INCORRECT);
        }
        verify(world.credentialService, never()).setPassword(any(), any());
    }

    @Test
    void aFrozenAccount_andAnAccountThatSignsInByCodeOnly_haveNoPasswordToReset() {
        // Said as it is, to whoever holds the code: the list showed it frozen.
        atAcme.setStatus(AccountStatus.FROZEN);
        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.resetPasswordByCode("ACME", MOBILE, "123456", "N3w-Passw0rd!")))
                .hasMessage("This account is frozen. Please contact your organization administrator.");

        when(world.administrators.codeOnly(atGlobex)).thenReturn(true);
        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.resetPasswordByCode("GLOBEX", MOBILE, "123456", "N3w-Passw0rd!")).getErrorCode())
                .isEqualTo(AccountErrorCodes.PASSWORD_LOGIN_NOT_ALLOWED);
        verify(world.credentialService, never()).setPassword(any(), any());
    }
}
