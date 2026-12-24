package io.softa.starter.user.service.impl;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.exception.BusinessException;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserCredential;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.LoginEvent;
import io.softa.starter.user.service.UserCredentialService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Changing one's own password asks for the current one — and that question is on the same terms as
 * the login screen. Without the lock it was a second door onto the same password, with no limit:
 * anyone holding a signed-in session could guess there for as long as they liked.
 */
class ChangeMyPasswordLockTest {

    private static final Long ACCOUNT = 100L;
    private static final Long TENANT = 1L;

    private final UserAccountServiceImpl accountService = spy(new UserAccountServiceImpl());
    private final UserAccount account = new UserAccount();
    private final UserCredential credential = new UserCredential();
    private final UserCredentialService credentialService;

    ChangeMyPasswordLockTest() {
        AccountServiceTestSupport.quiet(accountService);
        credentialService = (UserCredentialService) ReflectionTestUtils.getField(accountService, "credentialService");
        AdministratorAccounts administrators =
                (AdministratorAccounts) ReflectionTestUtils.getField(accountService, "administrators");
        account.setId(ACCOUNT);
        account.setTenantId(TENANT);
        account.setUsername("E001");
        account.setStatus(AccountStatus.ACTIVE);
        doReturn(Optional.of(account)).when(accountService).getById(ACCOUNT);
        credential.setId(11L);
        credential.setAccountId(ACCOUNT);
        credential.setPassword("hash");
        when(credentialService.hasPassword(ACCOUNT)).thenReturn(true);
        when(credentialService.findByAccount(ACCOUNT)).thenReturn(Optional.of(credential));
        when(credentialService.matchesPassword(credential, "Right-Passw0rd")).thenReturn(true);
        when(administrators.ownPasswordAllowed(account, true)).thenReturn(true);
    }

    private void change(String current) {
        Context context = new Context();
        context.setUserId(ACCOUNT);
        ContextHolder.runWith(context, () -> accountService.changeMyPassword(current, "N3w-Passw0rd"));
    }

    private LoginHistoryRecorder history() {
        return (LoginHistoryRecorder) ReflectionTestUtils.getField(accountService, "loginHistory");
    }

    @Test
    void aWrongOldPassword_isCounted_onTheAccountsLoginCounter() {
        when(credentialService.countPasswordAttempt(credential)).thenReturn(3L);

        assertThatThrownBy(() -> change("wrong"))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo("PASSWORD_INCORRECT");
                    assertThat(e.getMessage()).isEqualTo("Incorrect old password.");
                });

        verify(credentialService).countPasswordAttempt(credential);
        verify(credentialService, never()).setPassword(any(), anyString());
    }

    @Test
    void nearTheLimit_theAttemptsLeftAreNamed() {
        when(credentialService.countPasswordAttempt(credential)).thenReturn(9L);

        assertThatThrownBy(() -> change("wrong"))
                .hasMessage("Incorrect old password. 1 attempt left before password login locks for 30 minutes.");
    }

    @Test
    void theFailureThatReachesTheLimit_locks() {
        when(credentialService.countPasswordAttempt(credential))
                .thenReturn((long) UserCredentialService.FAILURES_BEFORE_LOCK);

        assertThatThrownBy(() -> change("wrong"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("PASSWORD_LOCKED"));

        // This account's lock, in its tenant: the same person's account elsewhere has its own password.
        verify(history()).record(LoginEvent.LOCKED, ACCOUNT, TENANT, null, null, null);
        verify(credentialService).lockPassword(credential, UserCredentialService.FAILURES_BEFORE_LOCK);
        verify(credentialService, never()).setPassword(any(), anyString());
    }

    @Test
    void anAttemptPastTheBudget_takenByOthersInFlight_isRefusedUncompared_evenWhenRight() {
        when(credentialService.countPasswordAttempt(credential))
                .thenReturn((long) UserCredentialService.FAILURES_BEFORE_LOCK + 1);

        assertThatThrownBy(() -> change("Right-Passw0rd"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("PASSWORD_LOCKED"));

        verify(credentialService, never()).matchesPassword(any(), anyString());
        verify(credentialService, never()).lockPassword(any(), org.mockito.ArgumentMatchers.anyLong());
        verify(credentialService, never()).setPassword(any(), anyString());
    }

    @Test
    void whileLocked_evenTheRightPasswordIsRefused_andNotChecked() {
        // Checked before the password, or "locked" versus "incorrect" would confirm a guess.
        when(credentialService.isPasswordLocked(credential)).thenReturn(true);

        // Signed in already: nothing about logging in, only the lock.
        assertThatThrownBy(() -> change("Right-Passw0rd"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("PASSWORD_LOCKED"))
                .hasMessage("Too many failed attempts. Your password is locked for 30 minutes.");

        verify(credentialService, never()).matchesPassword(any(), anyString());
        verify(credentialService, never()).countPasswordAttempt(any());
        verify(credentialService, never()).setPassword(any(), anyString());
    }

    @Test
    void theLockIsWrittenInItsOwnTransaction_soTheRefusalCannotRollItBack() throws NoSuchMethodException {
        // changeMyPassword is transactional and refuses by throwing; in the caller's transaction the
        // lock would be rolled back with the refusal, while the cache counter has already counted it.
        Transactional tx = UserCredentialServiceImpl.class
                .getMethod("lockPassword", UserCredential.class, long.class)
                .getAnnotation(Transactional.class);
        assertThat(tx).isNotNull();
        assertThat(tx.propagation()).isEqualTo(Propagation.REQUIRES_NEW);
    }

    @Test
    void theRightPassword_clearsTheCount_andChangesIt() {
        change("Right-Passw0rd");

        verify(credentialService).clearPasswordFailures(ACCOUNT);
        // Counted before it was compared, as every attempt is; the count is then given up.
        verify(credentialService).countPasswordAttempt(credential);
        verify(credentialService, never()).lockPassword(any(), org.mockito.ArgumentMatchers.anyLong());
        verify(credentialService).setPassword(account, "N3w-Passw0rd");
    }

    @Test
    void theNewPassword_mustNotBeTheOldOne() {
        when(credentialService.matchesPassword(credential, "N3w-Passw0rd")).thenReturn(true);
        when(credentialService.matchesPassword(credential, "Right-Passw0rd")).thenReturn(true);

        assertThatThrownBy(() -> change("Right-Passw0rd"))
                .isInstanceOf(BusinessException.class).hasMessageContaining("same as the old password");
        verify(credentialService, never()).setPassword(any(), anyString());
    }

    @Test
    void anAccountThatSignsInWithCodesOnly_hasNoPasswordToChange() {
        AdministratorAccounts administrators =
                (AdministratorAccounts) ReflectionTestUtils.getField(accountService, "administrators");
        when(administrators.ownPasswordAllowed(account, true)).thenReturn(false);

        assertThatThrownBy(() -> change("Right-Passw0rd"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("PASSWORD_LOGIN_NOT_ALLOWED"));
        verify(credentialService, never()).matchesPassword(any(), anyString());
    }
}
