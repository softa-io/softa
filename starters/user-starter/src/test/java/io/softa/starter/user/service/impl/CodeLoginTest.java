package io.softa.starter.user.service.impl;

import java.time.LocalDateTime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.softa.framework.base.constant.BaseConstant;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.web.session.SessionErrorCodes;
import io.softa.starter.message.mail.dto.SendMailDTO;
import io.softa.starter.message.sms.dto.SendSmsDTO;
import io.softa.starter.user.constant.AccountErrorCodes;
import io.softa.starter.user.dto.AuthenticationResult;
import io.softa.starter.user.dto.AccountOption;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.LoginChannel;
import io.softa.starter.user.enums.LoginEvent;
import io.softa.starter.user.enums.LoginMethod;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A verification code proves a mobile or an email, and opens the accounts registered with it —
 * in every tenant, which is the only thing that still reaches across tenants.
 */
class CodeLoginTest {

    private static final Long ACME = 1L;
    private static final Long GLOBEX = 2L;
    private static final String MOBILE = "+6591234567";

    private final LoginServiceHarness world = new LoginServiceHarness();
    private UserAccount atAcme;
    private UserAccount atGlobex;

    @BeforeEach
    void setUp() {
        world.tenant(ACME, "ACME");
        world.tenant(GLOBEX, "GLOBEX");
        atAcme = world.account(100L, ACME, "E0042", MOBILE, "ada@acme.com");
        atGlobex = world.account(200L, GLOBEX, "G7", MOBILE, "ada@globex.com");
    }

    @AfterEach
    void tearDown() {
        world.close();
    }

    private BusinessException refused(String identifier) {
        return catchThrowableOfType(BusinessException.class,
                () -> world.service.authenticateByCode(identifier, "123456"));
    }

    @Test
    void anIdentifierOneAccountHas_entersIt_andTheSessionWillCarryTheIdentifier() {
        AuthenticationResult result = world.service.authenticateByCode(" Ada@Acme.com ", "123456");

        verify(world.codeGuard).verify("ada@acme.com", "123456");
        assertThat(result.userInfo().getUserId()).isEqualTo(100L);
        assertThat(result.proof().method()).isEqualTo(LoginMethod.EMAIL_CODE);
        assertThat(result.proof().identifier()).isEqualTo("ada@acme.com");
        // Never given an initial password, so none is asked for.
        assertThat(result.mustSetPassword()).isFalse();
        verify(world.history).record(LoginEvent.LOGIN_SUCCESS, 100L, ACME, LoginChannel.EMAIL,
                LoginMethod.EMAIL_CODE, null);
    }

    @Test
    void aMobileInTwoTenants_neverEnteredBefore_asksWhichOne() {
        AuthenticationResult result = world.service.authenticateByCode("+65 9123 4567", "123456");

        assertThat(result.isResolved()).isFalse();
        assertThat(result.tenants()).extracting(AccountOption::accountId).containsExactlyInAnyOrder(100L, 200L);
        assertThat(result.tenants()).extracting(AccountOption::tenantCode).containsExactlyInAnyOrder("ACME", "GLOBEX");
        // Before a tenant is chosen there is no account to file the sign-in under.
        verify(world.history).record(LoginEvent.LOGIN_SUCCESS, null, null, LoginChannel.MOBILE,
                LoginMethod.SMS_CODE, null);

        AuthenticationResult entered = world.service.selectTenant(result.authToken(), 200L);

        assertThat(entered.userInfo().getUserId()).isEqualTo(200L);
        assertThat(entered.proof().identifier()).isEqualTo(MOBILE);
        // Spent on the choice.
        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.listTenants(result.authToken())).getErrorCode())
                .isEqualTo(AccountErrorCodes.AUTH_TOKEN_EXPIRED);
    }

    /**
     * HR set an initial password for Ada and she signs in with a code instead. The password is still
     * one somebody else has seen, so she replaces it before she is let in — and is then in by the
     * code she proved, which is what lets her switch tenant afterwards.
     */
    @Test
    void aCode_toAnAccountStillOnItsInitialPassword_replacesItFirst_andEntersByTheCode() {
        world.password(atAcme, "M6QD-3HXT-9KVB").setInitialPassword(true);
        atAcme.setPreferredName("Ada Lovelace");

        AuthenticationResult pending = world.service.authenticateByCode("ada@acme.com", "123456");

        assertThat(pending.isResolved()).isFalse();
        assertThat(pending.mustSetPassword()).isTrue();
        // What the page shows beside the new password: who, and what it signs in with.
        assertThat(pending.accountName()).isEqualTo("Ada Lovelace");
        assertThat(pending.accountUsername()).isEqualTo("E0042");
        assertThat(pending.tenants()).extracting(AccountOption::tenantCode).containsExactly("ACME");

        AuthenticationResult entered = world.service.setFirstPassword(pending.authToken(), "N3w-Passw0rd!");

        verify(world.credentialService).setPassword(atAcme, "N3w-Passw0rd!");
        assertThat(entered.userInfo().getUserId()).isEqualTo(100L);
        assertThat(entered.proof().method()).isEqualTo(LoginMethod.EMAIL_CODE);
        assertThat(entered.proof().identifier()).isEqualTo("ada@acme.com");
    }

    @Test
    void theTenantChosenFromTheList_isHeldToTheSameRule_theOtherIsNot() {
        world.password(atGlobex, "M6QD-3HXT-9KVB").setInitialPassword(true);
        AuthenticationResult choice = world.service.authenticateByCode(MOBILE, "123456");

        AuthenticationResult pending = world.service.selectTenant(choice.authToken(), 200L);

        assertThat(pending.isResolved()).isFalse();
        assertThat(pending.mustSetPassword()).isTrue();
        // The token is now that account's alone: it does not choose another tenant.
        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.selectTenant(pending.authToken(), 100L)).getErrorCode())
                .isEqualTo(AccountErrorCodes.PASSWORD_REQUIRED);
        AuthenticationResult entered = world.service.setFirstPassword(pending.authToken(), "N3w-Passw0rd!");
        assertThat(entered.userInfo().getUserId()).isEqualTo(200L);
        assertThat(entered.proof().identifier()).isEqualTo(MOBILE);

        // Acme's account never had an initial password: a fresh sign-in enters it as before.
        AuthenticationResult again = world.service.authenticateByCode(MOBILE, "123456");
        assertThat(world.service.selectTenant(again.authToken(), 100L).userInfo().getUserId()).isEqualTo(100L);
    }

    @Test
    void theTenantEnteredLast_isEnteredAgainWithoutAsking() {
        atAcme.setLastEnteredTime(LocalDateTime.now().minusDays(3));
        atGlobex.setLastEnteredTime(LocalDateTime.now().minusHours(1));

        assertThat(world.service.authenticateByCode(MOBILE, "123456").userInfo().getUserId()).isEqualTo(200L);
    }

    @Test
    void aLastUsedTenantThatCanNoLongerBeEntered_isNotTheDefault() {
        atGlobex.setLastEnteredTime(LocalDateTime.now().minusHours(1));
        atGlobex.setStatus(AccountStatus.FROZEN);

        AuthenticationResult result = world.service.authenticateByCode(MOBILE, "123456");

        // Two listed, one of them greyed out: the person is shown why rather than dropped into the other.
        assertThat(result.isResolved()).isFalse();
        assertThat(result.tenants()).filteredOn(AccountOption::selectable)
                .extracting(AccountOption::accountId).containsExactly(100L);
    }

    @Test
    void theTokenOpensOnlyWhatTheIdentifierOpens_lookedUpWhenItIsUsed() {
        AuthenticationResult result = world.service.authenticateByCode(MOBILE, "123456");
        UserAccount stranger = world.account(900L, 9L, "X1", "+6580000000", "x@other.com");

        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.selectTenant(result.authToken(), stranger.getId())))
                .hasMessage("That organization is not available for your account.");

        // The refusal did not cost the token, and a mobile changed meanwhile drops out by itself.
        atGlobex.setMobile("+6587654321");
        assertThat(world.service.listTenants(result.authToken()))
                .extracting(AccountOption::accountId).containsExactly(100L);
    }

    @Test
    void aFrozenAccountIsListed_andRefusedWhenChosen() {
        atGlobex.setStatus(AccountStatus.FROZEN);
        String token = world.service.authenticateByCode(MOBILE, "123456").authToken();

        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.selectTenant(token, 200L)).getErrorCode())
                .isEqualTo(SessionErrorCodes.ORG_UNAVAILABLE);
    }

    @Test
    void aPasswordLockDoesNotStopACode_itIsOnlyShown() {
        world.account(300L, 3L, "solo", "+6590000001", null);
        when(world.credentialService.findPasswordLockedAccounts(any())).thenReturn(java.util.Set.of(300L));

        assertThat(world.service.authenticateByCode("+6590000001", "123456").userInfo().getUserId()).isEqualTo(300L);
    }

    @Test
    void aWrongCode_andAnIdentifierNobodyHas_areTheSameRefusal_filedUnderNoTenant() {
        doThrow(AccountErrorCodes.refusal(AccountErrorCodes.CODE_INCORRECT, "Incorrect code. Please try again."))
                .when(world.codeGuard).verify(eq("ada@acme.com"), any());

        BusinessException wrong = refused("ada@acme.com");
        BusinessException nobody = refused("nobody@nowhere.com");

        assertThat(wrong.getErrorCode()).isEqualTo(nobody.getErrorCode()).isEqualTo(AccountErrorCodes.CODE_INCORRECT);
        assertThat(wrong.getMessage()).isEqualTo(nobody.getMessage());
        verify(world.history, org.mockito.Mockito.times(2)).record(LoginEvent.LOGIN_FAILED, null, null,
                LoginChannel.EMAIL, LoginMethod.EMAIL_CODE, AccountErrorCodes.CODE_INCORRECT);
    }

    @Test
    void onlyInvitationsNotYetAccepted_listNothing_andSayWhy() {
        atAcme.setStatus(AccountStatus.INVITED);
        atGlobex.setStatus(AccountStatus.PENDING);

        AuthenticationResult result = world.service.authenticateByCode(MOBILE, "123456");

        assertThat(result.tenants()).isEmpty();
        assertThat(result.noEnterableReason()).isEqualTo(AuthenticationResult.NoEnterableReason.NOT_JOINED);
        assertThat(result.authToken()).isNull();
    }

    @Test
    void theApp_isOfferedNeitherPlatformNorConsultantAccounts() {
        world.account(1L, BaseConstant.PLATFORM_TENANT_ID, null, MOBILE, null);
        ClientRequests.fromApp();

        assertThat(world.service.authenticateByCode(MOBILE, "123456").tenants())
                .extracting(AccountOption::accountId).containsExactlyInAnyOrder(100L, 200L);

        world.account(2L, BaseConstant.PLATFORM_TENANT_ID, null, "+6588880000", null);
        assertThat(refused("+6588880000").getErrorCode()).isEqualTo(AccountErrorCodes.PLATFORM_APP_UNSUPPORTED);
    }

    @Test
    void onTheApp_aConsultantsAccountIsLeftOut_andTheirOnlyEmployeeAccountIsEntered() {
        UserAccount seat = world.account(500L, 5L, null, "+6577770000", "c@advisers.com");
        seat.setConsultantId(42L);
        world.account(600L, ACME, "E0600", "+6577770000", null);
        when(world.consultantService.grantStands(500L)).thenReturn(true);
        ClientRequests.fromApp();

        AuthenticationResult result = world.service.authenticateByCode("+6577770000", "123456");

        // The employee account is the only one the APP offers, so it is entered with no choice.
        assertThat(result.userInfo().getUserId()).isEqualTo(600L);
    }

    @Test
    void aConsultantAccount_isOfferedOnlyWhileItsAuthorizationStands() {
        UserAccount seat = world.account(500L, 5L, null, "+6577770000", "c@advisers.com");
        seat.setConsultantId(42L);

        assertThat(refused("+6577770000").getErrorCode()).isEqualTo(AccountErrorCodes.CONSULTANT_NO_ACCESS);

        when(world.consultantService.grantStands(500L)).thenReturn(true);
        AuthenticationResult result = world.service.authenticateByCode("+6577770000", "123456");
        assertThat(result.userInfo().getUserId()).isEqualTo(500L);
    }

    // ── sending the code ─────────────────────────────────────────────

    @Test
    void aCodeIsCountedAndStoredForAnyAddress_butSentOnlyToOneSomebodyHas() {
        world.service.sendEmailCode("nobody@nowhere.com");

        verify(world.codeGuard).beforeSend("nobody@nowhere.com");
        verify(world.codeGuard).store(eq("nobody@nowhere.com"), any());
        verify(world.messageService, never()).sendMail(any(SendMailDTO.class));

        world.service.sendEmailCode("Ada@Acme.com");
        verify(world.messageService).sendMail(any(SendMailDTO.class));
    }

    @Test
    void aFailedSend_isNotToldToTheCaller() {
        when(world.messageService.canSendSms(any())).thenReturn(true);
        when(world.messageService.sendSms(any(SendSmsDTO.class))).thenThrow(new IllegalStateException("provider down"));

        assertThatCode(() -> world.service.sendMobileCode(MOBILE)).doesNotThrowAnyException();
    }
}
