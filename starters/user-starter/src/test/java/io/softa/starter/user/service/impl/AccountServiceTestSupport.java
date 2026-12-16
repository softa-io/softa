package io.softa.starter.user.service.impl;

import org.springframework.test.util.ReflectionTestUtils;

import io.softa.starter.user.entity.UserSecurityLog;
import io.softa.starter.user.service.UserInvitationService;
import io.softa.starter.user.service.UserSecurityLogService;
import io.softa.starter.user.service.UserSessionService;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import io.softa.starter.user.service.AccountInfoService;
import io.softa.starter.user.service.ConsultantService;
import io.softa.starter.user.service.UserCredentialService;

/**
 * Collaborators every account-service test needs and none of them is about: the security log, the
 * session revocations and the invitation links that a status change touches on the side, and the
 * consultant module a change of mobile or email is offered to.
 */
final class AccountServiceTestSupport {

    private AccountServiceTestSupport() {
    }

    /** Wires quiet mocks for the side effects; returns the security log for tests that assert on it. */
    static UserSecurityLogService quiet(UserAccountServiceImpl accountService) {
        UserSecurityLogService securityLog = mock(UserSecurityLogService.class);
        when(securityLog.entry(any(), any(), any())).thenAnswer(invocation -> {
            UserSecurityLog row = new UserSecurityLog();
            row.setAction(invocation.getArgument(0));
            return row;
        });
        ReflectionTestUtils.setField(accountService, "securityLog", securityLog);
        ReflectionTestUtils.setField(accountService, "sessionService", mock(UserSessionService.class));
        ReflectionTestUtils.setField(accountService, "invitationService", mock(UserInvitationService.class));
        ReflectionTestUtils.setField(accountService, "loginHistory", mock(LoginHistoryRecorder.class));
        ReflectionTestUtils.setField(accountService, "mobileFormat", InvitationServiceTestSupport.mobileFormat());
        ReflectionTestUtils.setField(accountService, "accountInfoService", mock(AccountInfoService.class));
        ReflectionTestUtils.setField(accountService, "credentialService", mock(UserCredentialService.class));
        ReflectionTestUtils.setField(accountService, "administrators", mock(AdministratorAccounts.class));
        ReflectionTestUtils.setField(accountService, "consultantService", mock(ConsultantService.class));
        ReflectionTestUtils.setField(accountService, "passwordNotices", mock(PasswordChangeNotices.class));
        return securityLog;
    }

    /** The password-change notices {@link #quiet} wired, for tests that assert on what was told. */
    static PasswordChangeNotices passwordNotices(Object service) {
        return (PasswordChangeNotices) ReflectionTestUtils.getField(service, "passwordNotices");
    }

    /** The consultant service {@link #quiet} wired, for tests that assert on what it was offered. */
    static ConsultantService consultants(UserAccountServiceImpl accountService) {
        return (ConsultantService) ReflectionTestUtils.getField(accountService, "consultantService");
    }
}
