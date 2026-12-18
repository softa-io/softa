package io.softa.starter.user.controller;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.context.UserInfo;
import io.softa.starter.user.dto.AuthenticationResult;
import io.softa.starter.user.dto.AuthenticationResult.JoinPrefill;
import io.softa.starter.user.dto.AuthenticationResult.Proof;
import io.softa.starter.user.dto.ConfirmJoinDTO;
import io.softa.starter.user.enums.LoginMethod;
import io.softa.starter.user.service.LoginService;
import io.softa.starter.user.service.MyCredentialService;
import io.softa.starter.user.service.MyCredentialService.Contact;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The last screen of a join offers to set a password. The code a password asks for is the one the
 * join has just checked, so the result of a join proven with a code carries the ticket
 * {@code /me/password/change} takes — and no other result does.
 */
class LoginControllerJoinPasswordTicketTest {

    private static final Long ACCOUNT = 100L;

    private final LoginService loginService = mock(LoginService.class);
    private final MyCredentialService credentials = mock(MyCredentialService.class);
    private final LoginController controller = new LoginController();
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    LoginControllerJoinPasswordTicketTest() {
        ReflectionTestUtils.setField(controller, "loginService", loginService);
        ReflectionTestUtils.setField(controller, "myCredentialService", credentials);
        when(loginService.openSession(any())).thenReturn("session-new");
    }

    private static ConfirmJoinDTO join() {
        ConfirmJoinDTO dto = new ConfirmJoinDTO();
        dto.setToken("token");
        dto.setProof("proof");
        return dto;
    }

    private void joined(JoinPrefill prefill, LoginMethod method) {
        UserInfo userInfo = new UserInfo();
        userInfo.setUserId(ACCOUNT);
        userInfo.setTenantId(1L);
        when(loginService.confirmJoin(any(), any(), any())).thenReturn(
                AuthenticationResult.resolved(userInfo, new Proof(method, prefill.value())).withPrefill(prefill));
    }

    @Test
    void aJoinProvenWithACode_carriesTheTicketForAFirstPassword() {
        this.joined(new JoinPrefill("mobile", "+6591234567", "ACME", "E001"), LoginMethod.SMS_CODE);
        when(credentials.passwordTicketAfterJoin(ACCOUNT, Contact.MOBILE)).thenReturn("ticket-1");

        JoinPrefill prefill = controller.confirmJoin(join(), response).getData().prefill();

        assertThat(prefill.passwordTicket()).isEqualTo("ticket-1");
        // The rest of what the last screen shows is as the join left it.
        assertThat(prefill.channel()).isEqualTo("mobile");
        assertThat(prefill.tenantCode()).isEqualTo("ACME");
        assertThat(prefill.username()).isEqualTo("E001");
    }

    @Test
    void anAccountThatMayHoldNoPassword_joinsWithNoTicket() {
        this.joined(new JoinPrefill("email", "ada@acme.com", "ACME", null), LoginMethod.EMAIL_CODE);
        when(credentials.passwordTicketAfterJoin(ACCOUNT, Contact.EMAIL)).thenReturn(null);

        assertThat(controller.confirmJoin(join(), response).getData().prefill().passwordTicket()).isNull();
    }

    @Test
    void aJoinByPassword_isNotOfferedAnother() {
        this.joined(new JoinPrefill("password", null, "ACME", "E001"), LoginMethod.PASSWORD);

        assertThat(controller.confirmJoin(join(), response).getData().prefill().passwordTicket()).isNull();
        verify(credentials, never()).passwordTicketAfterJoin(any(), any());
    }

    @Test
    void aConfirmRepeatedAfterItSucceeded_isHandedNothing() {
        when(loginService.confirmJoin(any(), any(), any())).thenReturn(AuthenticationResult.requireSignIn());

        assertThat(controller.confirmJoin(join(), response).getData().prefill()).isNull();
        verify(credentials, never()).passwordTicketAfterJoin(any(), any());
    }
}
