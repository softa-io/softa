package io.softa.starter.user.service.impl;


import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.web.session.SessionErrorCodes;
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
        when(world.credentialService.countPasswordAttempt(adasPassword)).thenReturn(1L);

        BusinessException e = refused("ACME", "E0042", "wrong");

        assertThat(e.getErrorCode()).isEqualTo(AccountErrorCodes.PASSWORD_INCORRECT);
        assertThat(e.getMessage()).isEqualTo("The organization ID, employee ID or password is incorrect.");
        verify(world.history).record(LoginEvent.LOGIN_FAILED, 100L, ACME, null, LoginMethod.PASSWORD,
                AccountErrorCodes.PASSWORD_INCORRECT);
        verify(world.history, never()).record(any(), eq(200L), any(), any(), any(), any());
    }

    @Test
    void theLastTriesBeforeTheLock_sayHowManyAreLeft() {
        when(world.credentialService.countPasswordAttempt(adasPassword)).thenReturn(8L);

        BusinessException e = refused("ACME", "E0042", "wrong");

        assertThat(e.getMessage()).contains("2 attempts left");
        assertThat(e.getErrorDetails()).containsEntry("remainingAttempts", 2);
    }

    @Test
    void theTenthFailure_locks_andSaysBothWaysOut() {
        when(world.credentialService.countPasswordAttempt(adasPassword))
                .thenReturn((long) UserCredentialService.FAILURES_BEFORE_LOCK);

        BusinessException e = refused("ACME", "E0042", "wrong");

        assertThat(e.getErrorCode()).isEqualTo(AccountErrorCodes.PASSWORD_LOCKED);
        assertThat(e.getMessage()).isEqualTo("Too many failed attempts. Password login is locked for 30 minutes."
                + " To log in now, use a verification code, or ask your organization administrator to set a new"
                + " password.");
        verify(world.history).record(LoginEvent.LOCKED, 100L, ACME, null, LoginMethod.PASSWORD, null);
        verify(world.credentialService).lockPassword(adasPassword, UserCredentialService.FAILURES_BEFORE_LOCK);
    }

    @Test
    void anAttemptPastTheBudget_takenByOthersInFlight_isRefusedUncompared_evenWhenRight() {
        when(world.credentialService.countPasswordAttempt(adasPassword))
                .thenReturn((long) UserCredentialService.FAILURES_BEFORE_LOCK + 1);

        assertThat(refused("ACME", "E0042", "Right-Passw0rd").getErrorCode())
                .isEqualTo(AccountErrorCodes.PASSWORD_LOCKED);
        verify(world.credentialService, never()).matchesPassword(any(), anyString());
        verify(world.credentialService, never()).lockPassword(any(), org.mockito.ArgumentMatchers.anyLong());
        verify(world.history).record(LoginEvent.LOGIN_FAILED, 100L, ACME, null, LoginMethod.PASSWORD,
                AccountErrorCodes.PASSWORD_LOCKED);
    }

    @Test
    void theRightPasswordOnTheLastPlace_signsIn() {
        when(world.credentialService.countPasswordAttempt(adasPassword))
                .thenReturn((long) UserCredentialService.FAILURES_BEFORE_LOCK);

        assertThat(world.service.authenticateByPassword("ACME", "E0042", "Right-Passw0rd").userInfo().getUserId())
                .isEqualTo(100L);
        verify(world.credentialService, never()).lockPassword(any(), org.mockito.ArgumentMatchers.anyLong());
        verify(world.credentialService).clearPasswordFailures(100L);
    }

    @Test
    void namesThatOpenNothing_pastTheBudget_areRefusedBeforeTheHash_likeARealAccount() {
        when(world.credentialService.countUnknownAttempt("ACME\nnobody"))
                .thenReturn((long) UserCredentialService.FAILURES_BEFORE_LOCK + 1);

        assertThat(refused("ACME", "nobody", "whatever").getErrorCode()).isEqualTo(AccountErrorCodes.PASSWORD_LOCKED);
        verify(world.credentialService, never()).matchesPassword(any(), anyString());
        verify(world.credentialService, never()).lockUnknown(anyString());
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
        when(world.credentialService.countUnknownAttempt(anyString())).thenReturn(1L);

        for (String[] attempt : new String[][] {{"NOSUCH", "E0042"}, {"ACME", "nobody"}, {"ACME", "E0099"}}) {
            BusinessException e = refused(attempt[0], attempt[1], "whatever");

            assertThat(e.getErrorCode()).as(attempt[0] + "/" + attempt[1])
                    .isEqualTo(AccountErrorCodes.PASSWORD_INCORRECT);
            assertThat(e.getMessage()).isEqualTo("The organization ID, employee ID or password is incorrect.");
        }
        // Each costs the time of one hash, and is counted under the names as typed.
        verify(world.credentialService, org.mockito.Mockito.times(3)).matchesPassword(null, "whatever");
        verify(world.credentialService).countUnknownAttempt("NOSUCH\nE0042");
        verify(world.credentialService).countUnknownAttempt("ACME\nnobody");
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
