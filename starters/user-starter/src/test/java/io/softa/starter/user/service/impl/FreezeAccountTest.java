package io.softa.starter.user.service.impl;

import java.time.LocalDateTime;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.exception.BusinessException;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import io.softa.starter.user.service.UserCredentialService;
import io.softa.starter.user.entity.UserCredential;

/**
 * Freeze / Unfreeze, which replaced Lock / Unlock.
 *
 * <p>A manual lock and the automatic password lockout were two mechanisms for two different
 * things wearing one name: the lockout reacts to guessing, lives on the credential and expires by
 * itself, while freezing is an administrator's decision about an account that only an
 * administrator lifts. The cell that matters most is Freeze-on-Locked: it clears the password lock
 * on the way through, or lifting the freeze hands back an account the lockout still refuses and the
 * administrator who lifted it cannot see why.
 */
class FreezeAccountTest {

    private static final Long ACCOUNT = 100L;

    private final UserAccountServiceImpl accountService = spy(new UserAccountServiceImpl());
    private final io.softa.starter.user.service.UserSecurityLogService securityLog =
            AccountServiceTestSupport.quiet(accountService);

    FreezeAccountTest() {
    }

    private UserAccount given(AccountStatus status) {
        UserAccount account = new UserAccount();
        account.setId(ACCOUNT);
        account.setStatus(status);
        doReturn(Optional.of(account)).when(accountService).getById(ACCOUNT);
        doReturn(true).when(accountService).updateOne(any(UserAccount.class));
        return account;
    }

    @Test
    void anActiveAccountCanBeFrozen() {
        UserAccount account = given(AccountStatus.ACTIVE);

        accountService.freezeAccount(ACCOUNT, "Under investigation");

        assertThat(account.getStatus()).isEqualTo(AccountStatus.FROZEN);
    }

    @Test
    void freezing_dropsTheAccountsPushDevices() {
        // A frozen company must not keep notifying the person; the sessions end on their next
        // request, but a device that never asks again would go on receiving pushes.
        given(AccountStatus.ACTIVE);
        io.softa.starter.message.push.service.AppPushDeviceService devices = mock(io.softa.starter.message.push.service.AppPushDeviceService.class);
        ReflectionTestUtils.setField(accountService, "pushDeviceService", devices);

        accountService.freezeAccount(ACCOUNT, "Under investigation");

        verify(devices).unregisterAccount(ACCOUNT);
    }

    @Test
    void freezing_dropsTheDevicesOnlyOnceItCommits_andAFailingRegistryDoesNotUndoIt() {
        UserAccount account = given(AccountStatus.ACTIVE);
        io.softa.starter.message.push.service.AppPushDeviceService devices = mock(io.softa.starter.message.push.service.AppPushDeviceService.class);
        org.mockito.Mockito.doThrow(new IllegalStateException("push store down")).when(devices).unregisterAccount(ACCOUNT);
        ReflectionTestUtils.setField(accountService, "pushDeviceService", devices);
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            accountService.freezeAccount(ACCOUNT, "Under investigation");
            assertThat(account.getStatus()).isEqualTo(AccountStatus.FROZEN);
            org.mockito.Mockito.verify(devices, org.mockito.Mockito.never()).unregisterAccount(ACCOUNT);

            org.assertj.core.api.Assertions.assertThatCode(() ->
                    org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
                            .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit))
                    .doesNotThrowAnyException();
            verify(devices).unregisterAccount(ACCOUNT);
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void freezingALockedAccount_clearsThePasswordLockOnTheWayThrough() {
        UserAccount account = given(AccountStatus.LOCKED);
        UserCredentialService credentials = (UserCredentialService)
                ReflectionTestUtils.getField(accountService, "credentialService");
        UserCredential credential = new UserCredential();
        credential.setPasswordLockedUntil(LocalDateTime.now().plusMinutes(20));
        when(credentials.findByAccount(ACCOUNT)).thenReturn(Optional.of(credential));

        accountService.freezeAccount(ACCOUNT, "Under investigation");

        assertThat(account.getStatus()).isEqualTo(AccountStatus.FROZEN);
        // This account's lock and count, nobody else's: lifting the freeze must not hand back an
        // account the lockout still refuses.
        verify(credentials).clearPasswordLock(ACCOUNT);
        verify(credentials).clearPasswordFailures(ACCOUNT);
    }

    @Test
    void freezing_cancelsTheLinksNotYetUsed_andLiftingItDoesNotBringThemBack() {
        io.softa.starter.user.service.UserInvitationService invitations =
                (io.softa.starter.user.service.UserInvitationService)
                        ReflectionTestUtils.getField(accountService, "invitationService");
        given(AccountStatus.ACTIVE);

        accountService.freezeAccount(ACCOUNT, "Under investigation");

        // A Reset Password link handed on before the freeze must not set a password after it.
        verify(invitations).revokeOutstandingLinks(ACCOUNT);

        accountService.unfreezeAccount(ACCOUNT, "Cleared");

        // Cancelled, not suspended: nothing about lifting the freeze touches the links again.
        org.mockito.Mockito.verifyNoMoreInteractions(invitations);
    }

    @Test
    void freezingAnAccountAlreadyFrozen_cancelsNothingAgain() {
        io.softa.starter.user.service.UserInvitationService invitations =
                (io.softa.starter.user.service.UserInvitationService)
                        ReflectionTestUtils.getField(accountService, "invitationService");
        given(AccountStatus.FROZEN);

        accountService.freezeAccount(ACCOUNT, "again");

        org.mockito.Mockito.verifyNoInteractions(invitations);
    }

    @Test
    void freezingIsIdempotent() {
        UserAccount account = given(AccountStatus.FROZEN);

        assertThatCode(() -> accountService.freezeAccount(ACCOUNT, "again"))
                .doesNotThrowAnyException();
        assertThat(account.getStatus()).isEqualTo(AccountStatus.FROZEN);
    }

    @Test
    void anInvitedOrOffBoardedAccountCannotBeFrozen() {
        for (AccountStatus status : new AccountStatus[] {
                AccountStatus.PENDING, AccountStatus.INVITED, AccountStatus.DEACTIVATED }) {
            given(status);
            assertThatThrownBy(() -> accountService.freezeAccount(ACCOUNT, "x"))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("Only an active account can be frozen");
        }
    }

    @Test
    void unfreezingWorksOnlyFromFrozen() {
        // Flipping an INVITED or DEACTIVATED row to ACTIVE here would land it in a state its own
        // flow never reaches: invited-but-active, or off-boarded-but-active.
        UserAccount frozen = given(AccountStatus.FROZEN);
        accountService.unfreezeAccount(ACCOUNT, "Cleared");
        assertThat(frozen.getStatus()).isEqualTo(AccountStatus.ACTIVE);

        given(AccountStatus.INVITED);
        assertThatThrownBy(() -> accountService.unfreezeAccount(ACCOUNT, "x"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Only a frozen account can be unfrozen");
    }
}
