package io.softa.starter.user.service.impl;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.service.UserIdentityService;
import io.softa.starter.user.service.UserSessionService;

import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

/** An administrator's password reset signs the person out everywhere, as every other reset does. */
class ForceResetPasswordTest {

    @Test
    void everySessionOfThePersonEnds() {
        UserIdentityService identityService = mock(UserIdentityService.class);
        UserSessionService sessionService = mock(UserSessionService.class);
        UserAccountServiceImpl accountService = spy(new UserAccountServiceImpl());
        ReflectionTestUtils.setField(accountService, "identityService", identityService);
        ReflectionTestUtils.setField(accountService, "sessionService", sessionService);
        UserAccount account = new UserAccount();
        account.setId(100L);
        account.setProfileId(7L);
        doReturn(Optional.of(account)).when(accountService).getById(100L);

        accountService.forceResetPassword(100L, "N3w-Passw0rd");

        InOrder order = inOrder(identityService, sessionService);
        order.verify(identityService).setPassword(account, "N3w-Passw0rd");
        order.verify(sessionService).revokePerson(7L, null, SessionRevokeReason.PASSWORD_RESET);
    }
}
