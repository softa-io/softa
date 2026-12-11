package io.softa.starter.user.service.impl;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.ReflectionUtils;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.exception.PermissionException;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserCredential;
import io.softa.starter.user.service.UserCredentialService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The self-service account calls read the caller's own row past row scope.
 *
 * <p>UserAccount has no employee or department anchor, so a role without a grant on it reads no
 * row at all — its own included. Personal settings, change password and set first password all
 * failed with "Some UserAccount ids are outside your READ scope" for every Employee or Manager. The
 * stub below answers only when the scope is skipped, the way the real scope would refuse otherwise.
 */
class MyOwnAccountPastRowScopeTest {

    private static final Long USER = 100L;

    private final UserCredentialService credentialService = mock(UserCredentialService.class);
    private final AdministratorAccounts administrators = mock(AdministratorAccounts.class);
    private final UserAccountServiceImpl accountService = spy(new UserAccountServiceImpl());
    private final UserAccount account = new UserAccount();
    private final UserCredential credential = new UserCredential();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(accountService, "credentialService", credentialService);
        ReflectionTestUtils.setField(accountService, "administrators", administrators);
        // A password change also reaches collaborators that vary by branch (signing other devices
        // out, the security log, login history). Every service-typed field left unset gets a plain
        // mock, so this test is about the row read alone and reads the same on every branch.
        ReflectionUtils.doWithFields(UserAccountServiceImpl.class, field -> {
            ReflectionUtils.makeAccessible(field);
            if (field.getType().isInterface() && field.getType().getName().startsWith("io.softa")
                    && ReflectionUtils.getField(field, accountService) == null) {
                ReflectionUtils.setField(field, accountService, mock(field.getType()));
            }
        });
        account.setId(USER);
        account.setUsername("E001");
        doAnswer(call -> {
            if (!ContextHolder.getContext().isSkipPermissionCheck()) {
                throw new PermissionException("Some UserAccount ids are outside your READ scope");
            }
            return Optional.of(account);
        }).when(accountService).getById(USER);
        credential.setAccountId(USER);
        when(administrators.ownPasswordAllowed(eq(account), anyBoolean())).thenReturn(true);
    }

    private static Context signedInAs(Long userId) {
        Context context = new Context();
        context.setUserId(userId);
        return context;
    }

    @Test
    void getMyOwnAccount_readsTheRowPastScope_andLeavesTheCallersContextAlone() {
        Context context = signedInAs(USER);

        Optional<UserAccount> account = ContextHolder.callWith(context, () -> accountService.getMyOwnAccount(USER));

        assertThat(account).map(UserAccount::getId).contains(USER);
        assertThat(context.isSkipPermissionCheck()).isFalse();
    }

    @Test
    void canSetMyFirstPassword_answersForARoleWithoutAGrant() {
        assertThat(ContextHolder.callWith(signedInAs(USER), accountService::canSetMyFirstPassword)).isTrue();
    }

    @Test
    void changeMyPassword_reachesTheCredentialForARoleWithoutAGrant() {
        credential.setPassword("stored-hash");
        when(credentialService.hasPassword(USER)).thenReturn(true);
        when(credentialService.findByAccount(USER)).thenReturn(Optional.of(credential));
        when(credentialService.matchesPassword(credential, "old-password")).thenReturn(true);

        ContextHolder.runWith(signedInAs(USER), () -> accountService.changeMyPassword("old-password", "New-password-1"));

        verify(credentialService).setPassword(account, "New-password-1");
    }

    @Test
    void setMyFirstPassword_reachesTheCredentialForARoleWithoutAGrant() {
        ContextHolder.runWith(signedInAs(USER), () -> accountService.setMyFirstPassword("New-password-1"));

        verify(credentialService).setPassword(account, "New-password-1");
    }
}
