package io.softa.starter.user.service.impl;

import java.time.LocalDateTime;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.web.session.SessionErrorCodes;
import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.starter.user.constant.AccountErrorCodes;
import io.softa.starter.user.dto.AuthenticationResult;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserCredential;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.LoginEvent;
import io.softa.starter.user.enums.LoginMethod;
import io.softa.starter.user.service.UserCredentialService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Signing in with a tenant code, a user name and a password opens that one account — and says
 * nothing, to someone who does not have the password, about which codes and names exist.
 */
class PasswordLoginTest {

    private static final Long ACME = 1L;
    private static final Long GLOBEX = 2L;

    private final LoginServiceHarness world = new LoginServiceHarness();
    private UserAccount ada;
    private UserCredential adasPassword;

    @BeforeEach
    void setUp() {
        world.tenant(ACME, "ACME");
        world.tenant(GLOBEX, "GLOBEX");
        ada = world.account(100L, ACME, "E0042", "+6591234567", "ada@acme.com");
        adasPassword = world.password(ada, "Right-Passw0rd");
        // The same person, as far as anyone can tell, in another tenant — with another password.
        world.password(world.account(200L, GLOBEX, "E0042", "+6591234567", "ada@globex.com"), "Other-Passw0rd");
    }

    @AfterEach
    void tearDown() {
        world.close();
    }

    private BusinessException refused(String tenantCode, String username, String password) {
        return catchThrowableOfType(BusinessException.class,
                () -> world.service.authenticateByPassword(tenantCode, username, password));
    }

    @Test
    void theRightPassword_entersThatTenantsAccount_andProvesNoIdentifier() {
        AuthenticationResult result = world.service.authenticateByPassword(" acme ", " E0042 ", "Right-Passw0rd");

        assertThat(result.isResolved()).isTrue();
        assertThat(result.userInfo().getUserId()).isEqualTo(100L);
        // A password proves one account: nothing is carried that could open another tenant.
        assertThat(result.proof().method()).isEqualTo(LoginMethod.PASSWORD);
        assertThat(result.proof().identifier()).isNull();
        assertThat(result.authToken()).isNull();
        verify(world.credentialService).clearPasswordFailures(100L);
        verify(world.history).record(LoginEvent.LOGIN_SUCCESS, 100L, ACME, null, LoginMethod.PASSWORD, null);
    }

    @Test
    void theSameNameInAnotherTenant_isAnotherAccountWithItsOwnPassword() {
        assertThat(world.service.authenticateByPassword("GLOBEX", "E0042", "Other-Passw0rd").userInfo().getUserId())
                .isEqualTo(200L);
        assertThat(refused("GLOBEX", "E0042", "Right-Passw0rd").getErrorCode())
                .isEqualTo(AccountErrorCodes.PASSWORD_INCORRECT);
    }

    @Test
    void aWrongPassword_isCountedOnThatAccountOnly() {
        when(world.credentialService.recordPasswordFailure(adasPassword)).thenReturn(1L);

        BusinessException e = refused("ACME", "E0042", "wrong");

        assertThat(e.getErrorCode()).isEqualTo(AccountErrorCodes.PASSWORD_INCORRECT);
        assertThat(e.getMessage()).isEqualTo("Incorrect account or password.");
        verify(world.history).record(LoginEvent.LOGIN_FAILED, 100L, ACME, null, LoginMethod.PASSWORD,
                AccountErrorCodes.PASSWORD_INCORRECT);
        verify(world.history, never()).record(any(), eq(200L), any(), any(), any(), any());
    }

    @Test
    void theLastTriesBeforeTheLock_sayHowManyAreLeft() {
        when(world.credentialService.recordPasswordFailure(adasPassword)).thenReturn(8L);

        BusinessException e = refused("ACME", "E0042", "wrong");

        assertThat(e.getMessage()).contains("2 attempts left");
        assertThat(e.getErrorDetails()).containsEntry("remainingAttempts", 2);
    }

    @Test
    void theTenthFailure_locks_andSaysBothWaysOut() {
        when(world.credentialService.recordPasswordFailure(adasPassword))
                .thenReturn((long) UserCredentialService.FAILURES_BEFORE_LOCK);

        BusinessException e = refused("ACME", "E0042", "wrong");

        assertThat(e.getErrorCode()).isEqualTo(AccountErrorCodes.PASSWORD_LOCKED);
        assertThat(e.getMessage()).isEqualTo("Too many failed attempts. Password login is locked for 30 minutes."
                + " To log in now, use a verification code, or ask your organization administrator to set a new"
                + " password.");
        verify(world.history).record(LoginEvent.LOCKED, 100L, ACME, null, LoginMethod.PASSWORD, null);
    }

    @Test
    void whileLocked_evenTheRightPasswordIsRefused_withoutBeingChecked() {
        when(world.credentialService.isPasswordLocked(adasPassword)).thenReturn(true);

        assertThat(refused("ACME", "E0042", "Right-Passw0rd").getErrorCode())
                .isEqualTo(AccountErrorCodes.PASSWORD_LOCKED);
        verify(world.credentialService, never()).matchesPassword(any(), anyString());
    }

    @Test
    void anUnknownTenantCode_anUnknownName_andAnAccountWithoutAPassword_areAllAWrongPassword() {
        world.account(300L, ACME, "E0099", "+6590000000", null);     // never set a password
        when(world.credentialService.recordUnknownFailure(anyString())).thenReturn(1L);

        for (String[] attempt : new String[][] {{"NOSUCH", "E0042"}, {"ACME", "nobody"}, {"ACME", "E0099"}}) {
            BusinessException e = refused(attempt[0], attempt[1], "whatever");

            assertThat(e.getErrorCode()).as(attempt[0] + "/" + attempt[1])
                    .isEqualTo(AccountErrorCodes.PASSWORD_INCORRECT);
            assertThat(e.getMessage()).isEqualTo("Incorrect account or password.");
        }
        // Each costs the time of one hash, and is counted under the names as typed.
        verify(world.credentialService, org.mockito.Mockito.times(3)).matchesPassword(null, "whatever");
        verify(world.credentialService).recordUnknownFailure("NOSUCH\nE0042");
        verify(world.credentialService).recordUnknownFailure("ACME\nnobody");
    }

    @Test
    void namesThatOpenNothing_lockLikeARealAccountDoes() {
        when(world.credentialService.isUnknownLocked("ACME\nnobody")).thenReturn(true);

        assertThat(refused("acme", "nobody", "whatever").getErrorCode())
                .isEqualTo(AccountErrorCodes.PASSWORD_LOCKED);
    }

    @Test
    void aTenantAdministrator_signsInWithTheirOwnPassword_likeAnyoneElse() {
        when(world.administrators.isTenantAdmin(100L)).thenReturn(true);

        assertThat(world.service.authenticateByPassword("ACME", "E0042", "Right-Passw0rd").isResolved()).isTrue();
    }

    /**
     * Whoever set an initial password has seen it. An employee given one and then made an
     * administrator must not be an account HR can walk into: the initial password opens nothing,
     * and its holder signs in with a code and sets their own.
     */
    @Test
    void anInitialPassword_opensNothingOnATenantAdministratorsAccount() {
        when(world.administrators.isTenantAdmin(100L)).thenReturn(true);
        when(world.credentialService.recordPasswordFailure(adasPassword)).thenReturn(1L);
        adasPassword.setInitialPassword(true);

        // Someone guessing learns nothing: a wrong password is a wrong password.
        assertThat(refused("ACME", "E0042", "wrong").getErrorCode()).isEqualTo(AccountErrorCodes.PASSWORD_INCORRECT);
        BusinessException refusal = refused("ACME", "E0042", "Right-Passw0rd");
        assertThat(refusal.getErrorCode()).isEqualTo(AccountErrorCodes.PASSWORD_LOGIN_NOT_ALLOWED);
        assertThat(refusal).hasMessageContaining("verification code").hasMessageContaining("set your own password");
    }

    /**
     * An initial password handed over and never used should not stay a way in. Past its time the
     * right password is refused, and said so only to whoever typed it right; a wrong one is still a
     * wrong one. A password set before initial passwords expired has no expiry and keeps working.
     */
    @Test
    void anExpiredInitialPassword_isRefused_onlyToWhoeverTypedItRight() {
        when(world.credentialService.recordPasswordFailure(adasPassword)).thenReturn(1L);
        adasPassword.setInitialPassword(true);
        adasPassword.setInitialPasswordExpiresAt(LocalDateTime.now().minusMinutes(1));

        assertThat(refused("ACME", "E0042", "wrong").getErrorCode()).isEqualTo(AccountErrorCodes.PASSWORD_INCORRECT);
        BusinessException refusal = refused("ACME", "E0042", "Right-Passw0rd");
        assertThat(refusal.getErrorCode()).isEqualTo(AccountErrorCodes.INITIAL_PASSWORD_EXPIRED);
        assertThat(refusal).hasMessage(LoginServiceImpl.INITIAL_PASSWORD_EXPIRED_MESSAGE);

        adasPassword.setInitialPasswordExpiresAt(LocalDateTime.now().plusMinutes(1));
        assertThat(world.service.authenticateByPassword("ACME", "E0042", "Right-Passw0rd").mustSetPassword()).isTrue();

        adasPassword.setInitialPasswordExpiresAt(null);
        assertThat(world.service.authenticateByPassword("ACME", "E0042", "Right-Passw0rd").mustSetPassword()).isTrue();
    }

    @Test
    void aFrozenAccount_orAnInactiveTenant_isRefusedAsUnavailable() {
        ada.setStatus(AccountStatus.FROZEN);
        assertThat(refused("ACME", "E0042", "Right-Passw0rd").getErrorCode())
                .isEqualTo(SessionErrorCodes.ORG_UNAVAILABLE);

        ada.setStatus(AccountStatus.ACTIVE);
        when(world.tenants.isTenantActive(ACME)).thenReturn(false);
        assertThat(refused("ACME", "E0042", "Right-Passw0rd").getErrorCode())
                .isEqualTo(SessionErrorCodes.ORG_UNAVAILABLE);
    }

    @Test
    void anAdministratorSetPassword_mustBeReplacedBeforeTheAccountIsEntered() {
        adasPassword.setInitialPassword(true);
        ada.setPreferredName("Ada Lovelace");

        AuthenticationResult pending = world.service.authenticateByPassword("ACME", "E0042", "Right-Passw0rd");

        assertThat(pending.isResolved()).isFalse();
        assertThat(pending.mustSetPassword()).isTrue();
        // The page that asks for the new password greets its holder by name.
        assertThat(pending.accountName()).isEqualTo("Ada Lovelace");
        assertThat(pending.accountUsername()).isEqualTo("E0042");
        assertThat(pending.authToken()).isNotBlank();
        // The token opens nothing until the password is replaced.
        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.selectTenant(pending.authToken(), 100L)).getErrorCode())
                .isEqualTo(AccountErrorCodes.PASSWORD_REQUIRED);

        AuthenticationResult entered = world.service.setFirstPassword(pending.authToken(), "N3w-Passw0rd!");

        verify(world.credentialService).setPassword(ada, "N3w-Passw0rd!");
        verify(world.history).record(LoginEvent.PASSWORD_SET, 100L, ACME, null, null, null);
        // Every session the account has ends, as on any password its holder sets; the one this opens
        // comes after.
        verify(world.sessionService).revokeAccount(100L, null, SessionRevokeReason.KICKED_BY_OTHER_DEVICE);
        assertThat(entered.userInfo().getUserId()).isEqualTo(100L);
        assertThat(entered.proof().identifier()).isNull();
        // Spent: the same token does not set a second password.
        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.setFirstPassword(pending.authToken(), "An0ther-Passw0rd!")).getErrorCode())
                .isEqualTo(AccountErrorCodes.AUTH_TOKEN_EXPIRED);
    }

    @Test
    void aPasswordTheRulesRefuse_leavesTheTokenUsable() {
        adasPassword.setInitialPassword(true);
        String token = world.service.authenticateByPassword("ACME", "E0042", "Right-Passw0rd").authToken();
        org.mockito.Mockito.doThrow(new BusinessException("Password is too weak."))
                .doNothing().when(world.credentialService).setPassword(eq(ada), anyString());

        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.setFirstPassword(token, "weak"))).hasMessage("Password is too weak.");

        assertThat(world.service.setFirstPassword(token, "N3w-Passw0rd!").isResolved()).isTrue();
    }

    @Test
    void theInitialPasswordTypedBackIn_isRefused_andTheTokenStaysUsable() {
        // Kept, it would stop being initial and stay known to whoever set it.
        adasPassword.setInitialPassword(true);
        String token = world.service.authenticateByPassword("ACME", "E0042", "Right-Passw0rd").authToken();

        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.setFirstPassword(token, "Right-Passw0rd")))
                .hasMessage("New password cannot be the same as the initial password.");
        verify(world.credentialService, org.mockito.Mockito.never()).setPassword(eq(ada), anyString());

        assertThat(world.service.setFirstPassword(token, "N3w-Passw0rd!").isResolved()).isTrue();
    }

    @Test
    void theTokenDies_whenTheAdministratorSetsThePasswordAgain() {
        adasPassword.setInitialPassword(true);
        String token = world.service.authenticateByPassword("ACME", "E0042", "Right-Passw0rd").authToken();
        when(world.sessionService.credentialsChangedSince(eq(100L), org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(true);

        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.setFirstPassword(token, "N3w-Passw0rd!")).getErrorCode())
                .isEqualTo(AccountErrorCodes.AUTH_TOKEN_EXPIRED);
    }

    @Test
    void theApp_refusesAPlatformAccount_afterItsPasswordWasRight() {
        UserAccount root = world.account(1L, io.softa.framework.base.constant.BaseConstant.PLATFORM_TENANT_ID,
                "root", null, "root@softa.io");
        world.tenant(io.softa.framework.base.constant.BaseConstant.PLATFORM_TENANT_ID, "PLATFORM");
        world.password(root, "Root-Passw0rd");
        ClientRequests.fromApp();

        assertThat(refused("PLATFORM", "root", "Root-Passw0rd").getErrorCode())
                .isEqualTo(AccountErrorCodes.PLATFORM_APP_UNSUPPORTED);
    }
}
