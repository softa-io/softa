package io.softa.starter.user.controller;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.RequestContextHolder;

import io.softa.framework.base.constant.BaseConstant;
import io.softa.framework.base.context.UserInfo;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.exception.UserNotFoundException;
import io.softa.framework.web.session.SessionErrorCodes;
import io.softa.framework.web.session.SessionRecord;
import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.framework.web.session.SessionStore;
import io.softa.starter.user.constant.AccountErrorCodes;
import io.softa.starter.user.dto.AccountOption;
import io.softa.starter.user.dto.AuthenticationResult;
import io.softa.starter.user.dto.AuthenticationResult.Proof;
import io.softa.starter.user.dto.LoginSetFirstPasswordDTO;
import io.softa.starter.user.dto.SwitchCodeDTO;
import io.softa.starter.user.dto.SwitchTenantDTO;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.LoginMethod;
import io.softa.starter.user.service.LoginService;
import io.softa.starter.user.service.impl.LoginHistoryRecorder;
import io.softa.starter.user.util.ClientInfo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The endpoints that act on the session itself — listing the tenants it can reach, switching,
 * leaving. They run outside the session filter, so the checks it would make are theirs.
 */
class LoginControllerSessionTest {

    private static final String SID = "session-old";
    private static final SessionRecord SESSION =
            new SessionRecord(100L, 1L, "SMS_CODE", "+6591234567", null, null, null, null, LocalDateTime.now());

    private final LoginService loginService = mock(LoginService.class);
    private final SessionStore sessionStore = mock(SessionStore.class);
    private final LoginHistoryRecorder loginHistory = mock(LoginHistoryRecorder.class);
    private final LoginController controller = new LoginController();
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    LoginControllerSessionTest() {
        ReflectionTestUtils.setField(controller, "loginService", loginService);
        ReflectionTestUtils.setField(controller, "sessionStore", sessionStore);
        ReflectionTestUtils.setField(controller, "loginHistory", loginHistory);
        request.setCookies(new Cookie(BaseConstant.SESSION_ID, SID));
        when(sessionStore.peek(SID)).thenReturn(Optional.of(SESSION));
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
    }

    private static AuthenticationResult enteredAt(Long accountId, Long tenantId) {
        UserInfo userInfo = new UserInfo();
        userInfo.setUserId(accountId);
        userInfo.setTenantId(tenantId);
        return AuthenticationResult.resolved(userInfo, new Proof(LoginMethod.SMS_CODE, "+6591234567"));
    }

    private static SwitchTenantDTO to(Long accountId) {
        SwitchTenantDTO dto = new SwitchTenantDTO();
        dto.setAccountId(accountId);
        return dto;
    }

    @Test
    void aSwitch_opensTheNewSessionBeforeEndingTheOld_andIsRecordedOnce() {
        AuthenticationResult entered = enteredAt(200L, 2L);
        when(loginService.switchTenant(SESSION, 200L)).thenReturn(entered);
        when(loginService.openSession(entered)).thenReturn("session-new");

        controller.switchTenant(to(200L), request, response);

        InOrder order = inOrder(loginService, sessionStore);
        order.verify(loginService).openSession(entered);
        order.verify(sessionStore).revoke(SID, SessionRevokeReason.SWITCHED_TENANT);
        verify(loginHistory).recordSwitch(100L, 200L, 2L);
        assertThat(response.getCookie(BaseConstant.SESSION_ID).getValue()).isEqualTo("session-new");
    }

    /**
     * The account in the other tenant still holds an initial password: the switch answers with the
     * step that replaces it and moves nobody. Setting the password is what moves them — the new
     * session opens, the old one ends, and the switch is recorded once.
     */
    @Test
    void aSwitchToAnInitialPassword_movesNobodyUntilItIsReplaced() {
        AuthenticationResult pending = AuthenticationResult.passwordChangePending(
                new AccountOption(200L, 2L, "Globex", "GLOBEX", AccountStatus.ACTIVE, false, false, null, false),
                "Ada Lovelace", "G7", "token", new Proof(LoginMethod.SMS_CODE, "+6591234567"));
        when(loginService.switchTenant(SESSION, 200L)).thenReturn(pending);

        AuthenticationResult answered = controller.switchTenant(to(200L), request, response).getData();

        assertThat(answered.mustSetPassword()).isTrue();
        verify(loginService, never()).openSession(any());
        verify(sessionStore, never()).revoke(any(), any());
        verify(loginHistory, never()).recordSwitch(any(), any(), any());

        AuthenticationResult entered = enteredAt(200L, 2L);
        when(loginService.setFirstPassword("token", "N3w-Passw0rd!")).thenReturn(entered);
        when(loginService.openSession(entered)).thenReturn("session-new");
        LoginSetFirstPasswordDTO dto = new LoginSetFirstPasswordDTO();
        dto.setAuthToken("token");
        dto.setNewPassword("N3w-Passw0rd!");

        controller.setFirstPassword(dto, request, response);

        verify(sessionStore).revoke(SID, SessionRevokeReason.SWITCHED_TENANT);
        verify(loginHistory).recordSwitch(100L, 200L, 2L);
        assertThat(response.getCookie(BaseConstant.SESSION_ID).getValue()).isEqualTo("session-new");
    }

    /** Signing in afresh carries no session: the first password ends nothing and records no switch. */
    @Test
    void aFirstPasswordAtSignIn_endsNoSession() {
        request.setCookies();
        AuthenticationResult entered = enteredAt(100L, 1L);
        when(loginService.setFirstPassword("token", "N3w-Passw0rd!")).thenReturn(entered);
        when(loginService.openSession(entered)).thenReturn("session-new");
        LoginSetFirstPasswordDTO dto = new LoginSetFirstPasswordDTO();
        dto.setAuthToken("token");
        dto.setNewPassword("N3w-Passw0rd!");

        controller.setFirstPassword(dto, request, response);

        verify(sessionStore, never()).revoke(any(), any());
        verify(loginHistory, never()).recordSwitch(any(), any(), any());
    }

    @Test
    void aRefusedSwitch_leavesThePersonWhereTheyWere() {
        when(loginService.switchTenant(SESSION, 200L)).thenThrow(
                AccountErrorCodes.refusal(AccountErrorCodes.SWITCH_NEEDS_VERIFICATION, "Verify first."));

        assertThatThrownBy(() -> controller.switchTenant(to(200L), request, response))
                .isInstanceOf(BusinessException.class);

        verify(sessionStore, never()).revoke(any(), any());
        verify(loginHistory, never()).recordSwitch(any(), any(), any());
    }

    @Test
    void verifyingTheSwitchCode_provesItOnTheSessionTheRequestCarries() {
        SwitchCodeDTO dto = new SwitchCodeDTO();
        dto.setChannel("email");
        dto.setVerificationCode("123456");
        when(loginService.verifySwitchCode(SID, SESSION, "email", "123456")).thenReturn(List.of());

        controller.verifySwitchCode(dto, request);

        verify(loginService).verifySwitchCode(SID, SESSION, "email", "123456");
    }

    @Test
    void leaving_endsTheSession_whateverThereIsToGoBackTo() {
        when(loginService.leaveTenant(SESSION)).thenReturn(AuthenticationResult.requireSignIn());

        AuthenticationResult result = controller.leaveTenant(request, response).getData();

        assertThat(result.signInRequired()).isTrue();
        verify(sessionStore).revoke(SID, SessionRevokeReason.LEFT_TENANT);
        assertThat(response.getCookie(BaseConstant.SESSION_ID).getMaxAge()).isZero();
    }

    @Test
    void aSessionThatIsGone_orPresentedByAnotherKindOfClient_isAnExpiredSession() {
        when(sessionStore.peek(SID)).thenReturn(Optional.empty());
        assertThat(catchThrowableOfType(UserNotFoundException.class, () -> controller.myTenants(request))
                .getErrorCode()).isEqualTo(SessionErrorCodes.SESSION_EXPIRED);

        // An APP request carries its session in a header; a web session's cookie is not its session.
        MockHttpServletRequest fromApp = new MockHttpServletRequest();
        fromApp.addHeader(ClientInfo.PLATFORM_HEADER, "ios");
        fromApp.addHeader(BaseConstant.SESSION_ID_HEADER, SID);
        when(sessionStore.peek(SID)).thenReturn(Optional.of(SESSION));
        assertThat(catchThrowableOfType(UserNotFoundException.class, () -> controller.myTenants(fromApp))
                .getErrorCode()).isEqualTo(SessionErrorCodes.SESSION_EXPIRED);

        verify(loginService, never()).myTenants(any());
    }
}
