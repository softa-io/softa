package io.softa.starter.user.controller;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import io.softa.framework.base.utils.JsonUtils;
import io.softa.framework.orm.service.CacheService;
import io.softa.framework.web.response.ApiResponse;
import io.softa.starter.user.dto.MeCredentialRequests.ChangePasswordBody;
import io.softa.starter.user.dto.MeCredentialRequests.ChangeResult;
import io.softa.starter.user.dto.MeCredentialRequests.ChannelBody;
import io.softa.starter.user.dto.MeCredentialRequests.CheckNewBody;
import io.softa.starter.user.dto.MeCredentialRequests.CodeBody;
import io.softa.starter.user.dto.MeCredentialRequests.ConfirmBody;
import io.softa.starter.user.dto.MeCredentialRequests.NewValueCheck;
import io.softa.starter.user.dto.MeCredentialRequests.OtherTenants;
import io.softa.starter.user.dto.MeCredentialRequests.TicketBody;
import io.softa.starter.user.dto.MeCredentialRequests.TicketCodeBody;
import io.softa.starter.user.dto.MeCredentialRequests.TicketView;
import io.softa.starter.user.dto.MeCredentialRequests.VerifyCurrentBody;
import io.softa.starter.user.dto.MyAccountSummary;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.service.MyCredentialService;
import io.softa.starter.user.service.MyCredentialService.Contact;
import io.softa.starter.user.service.impl.UiContextBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The {@code /me/password/**}, {@code /me/mobile/**} and {@code /me/email/**} endpoints hand each step to
 * {@link MyCredentialService} as it came — the path saying which contact — and answer with what the step returned.
 */
@SuppressWarnings("unchecked")
class MeCredentialEndpointsTest {

    private final MyCredentialService credentials = mock(MyCredentialService.class);
    private final MeController controller = new MeController(mock(CacheService.class), mock(UiContextBuilder.class),
            mock(ObjectProvider.class), mock(ObjectProvider.class), credentials,
            mock(io.softa.starter.user.service.AccountInfoService.class),
            mock(io.softa.starter.user.service.UiEntrySettingsService.class));

    @Test
    void changingThePasswordGoesCodeTicketChange() {
        when(credentials.verifyCodeForPassword(Contact.EMAIL, "123456")).thenReturn("pw-ticket");

        controller.sendCode(new ChannelBody("email"));
        ApiResponse<TicketView> verified = controller.verifyPasswordCode(new CodeBody("email", "123456"));
        controller.changePassword(new ChangePasswordBody("pw-ticket", "N3w-password"));

        verify(credentials).sendCurrentCode(Contact.EMAIL);
        assertThat(verified.getData().ticket()).isEqualTo("pw-ticket");
        verify(credentials).changePassword("pw-ticket", "N3w-password");
    }

    @Test
    void changingTheMobileGoesProofNewNumberConfirm_withTheOldNumberVerifiedOnTheWayWhenOthersFollow() {
        when(credentials.verifyCurrent(Contact.MOBILE, "password", null, "secret", null)).thenReturn("proof");
        NewValueCheck check = new NewValueCheck("new-number", "NeedsOldCode", List.of());
        when(credentials.checkNew(Contact.MOBILE, "proof", "+6591234567")).thenReturn(check);
        when(credentials.verifyOld(Contact.MOBILE, "new-number", "111111")).thenReturn(new OtherTenants(List.of("Globex")));
        ChangeResult changed = new ChangeResult(List.of("Globex"), List.of());
        when(credentials.confirm(Contact.MOBILE, "new-number", "654321", true)).thenReturn(changed);

        ApiResponse<TicketView> proved = controller.verifyCurrent("mobile", new VerifyCurrentBody("password", null, "secret", null));
        ApiResponse<NewValueCheck> named = controller.checkNew("mobile", new CheckNewBody("proof", "+6591234567"));
        controller.resendCode("mobile", new TicketBody("new-number"));
        controller.sendOldCode("mobile", new TicketBody("new-number"));
        ApiResponse<OtherTenants> others = controller.verifyOld("mobile", new TicketCodeBody("new-number", "111111"));
        ApiResponse<ChangeResult> result = controller.confirm("mobile", new ConfirmBody("new-number", "654321", true));

        assertThat(proved.getData().ticket()).isEqualTo("proof");
        assertThat(named.getData()).isSameAs(check);
        verify(credentials).resendNewCode(Contact.MOBILE, "new-number");
        verify(credentials).sendOldCode(Contact.MOBILE, "new-number");
        assertThat(others.getData().tenants()).containsExactly("Globex");
        assertThat(result.getData()).isSameAs(changed);
    }

    @Test
    void theEmailTakesTheSamePath_underItsOwnName() {
        when(credentials.verifyCurrent(Contact.EMAIL, "code", "123456", null, null)).thenReturn("proof");

        assertThat(controller.verifyCurrent("email", new VerifyCurrentBody("code", "123456", null, null)).getData().ticket())
                .isEqualTo("proof");
        controller.confirm("email", new ConfirmBody("t", "654321", false));

        verify(credentials).confirm(Contact.EMAIL, "t", "654321", false);
    }

    @Test
    void addingAMobile_namesTheContactTheCodeWentTo() {
        // The account has no mobile yet: the code went to its email, and the body says so.
        when(credentials.verifyCurrent(Contact.MOBILE, "code", "123456", null, Contact.EMAIL)).thenReturn("proof");

        assertThat(controller.verifyCurrent("mobile", new VerifyCurrentBody("code", "123456", null, "email"))
                .getData().ticket()).isEqualTo("proof");
    }

    @Test
    void aPathThatIsNeitherMobileNorEmail_isRefused() {
        assertThatThrownBy(() -> controller.checkNew("password", new CheckNewBody("t", "x")))
                .isInstanceOf(RuntimeException.class);
        verifyNoInteractions(credentials);
    }

    @Test
    void theAccountSummary_isTheServices() {
        MyAccountSummary summary = new MyAccountSummary("+6591234567", "ada@acme.com", "+65 912****567",
                "a**@acme.com", "E001", "Acme", "ACME",
                AccountStatus.ACTIVE, true, false, true);
        when(credentials.summary()).thenReturn(summary);

        assertThat(controller.account().getData()).isSameAs(summary);
        // What the clients read, by name.
        assertThat(JsonUtils.objectToString(summary)).contains("\"canSwitchTenant\":true")
                .contains("\"mobile\":\"+6591234567\"").contains("\"tenantCode\":\"ACME\"")
                .contains("\"maskedMobile\":\"+65 912****567\"").contains("\"maskedEmail\":\"a**@acme.com\"");
    }

    @Test
    void theBodiesKeepTheirFieldNamesOnTheWire() {
        assertThat(JsonUtils.objectToString(new TicketView("t"))).isEqualTo("{\"ticket\":\"t\"}");
        VerifyCurrentBody proof = JsonUtils.stringToObject(
                "{\"method\":\"code\",\"verificationCode\":\"123456\"}", VerifyCurrentBody.class);
        assertThat(proof).isEqualTo(new VerifyCurrentBody("code", "123456", null, null));
        VerifyCurrentBody adding = JsonUtils.stringToObject(
                "{\"method\":\"code\",\"verificationCode\":\"123456\",\"channel\":\"email\"}", VerifyCurrentBody.class);
        assertThat(adding.channel()).isEqualTo("email");
        ChangePasswordBody change = JsonUtils.stringToObject(
                JsonUtils.objectToString(Map.of("ticket", "t", "newPassword", "p")), ChangePasswordBody.class);
        assertThat(change).isEqualTo(new ChangePasswordBody("t", "p"));
        // The box left unticked — or left out by an older client — carries nothing to other tenants.
        ConfirmBody confirm = JsonUtils.stringToObject("{\"ticket\":\"t\",\"verificationCode\":\"1\"}", ConfirmBody.class);
        assertThat(confirm.sync()).isFalse();
    }
}
