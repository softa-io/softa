package io.softa.starter.user.service.impl;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.web.session.SessionErrorCodes;
import io.softa.framework.web.session.SessionRecord;
import io.softa.starter.message.mail.dto.SendMailDTO;
import io.softa.starter.user.constant.AccountErrorCodes;
import io.softa.starter.user.dto.AuthenticationResult;
import io.softa.starter.user.dto.AccountOption;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.LoginMethod;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Moving between tenants while signed in. A session that proved a mobile or an email may move
 * among the accounts it opens; one that signed in with a password proved a single account, and
 * has to prove that account's own mobile or email first.
 */
class SwitchTenantTest {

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
        when(world.messageService.canSendSms(any(), any())).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        world.close();
    }

    private static SessionRecord session(String method, String provenIdentifier) {
        return new SessionRecord(100L, ACME, method, provenIdentifier, null, null, null, null, LocalDateTime.now());
    }

    private static final SessionRecord BY_CODE = session("SMS_CODE", MOBILE);
    private static final SessionRecord BY_PASSWORD = session("PASSWORD", null);

    @Test
    void aSessionThatProvedItsMobile_seesAndEntersTheOtherTenant() {
        assertThat(world.service.myTenants(BY_CODE))
                .extracting(AccountOption::accountId).containsExactlyInAnyOrder(100L, 200L);

        AuthenticationResult moved = world.service.switchTenant(BY_CODE, 200L);

        assertThat(moved.userInfo().getUserId()).isEqualTo(200L);
        // What was proven is carried to the session the switch opens, so it can switch again.
        assertThat(moved.proof().method()).isEqualTo(LoginMethod.SMS_CODE);
        assertThat(moved.proof().identifier()).isEqualTo(MOBILE);
    }

    @Test
    void anAccountDeactivatedSinceTheListWasShown_isRefusedAsUnavailable_soTheClientListsAgain() {
        assertThat(world.service.myTenants(BY_CODE)).extracting(AccountOption::accountId).contains(200L);
        // Deactivating clears the contacts: the proven mobile no longer opens the account.
        atGlobex.setStatus(AccountStatus.DEACTIVATED);
        atGlobex.setMobile(null);
        atGlobex.setEmail(null);

        BusinessException refused = catchThrowableOfType(BusinessException.class,
                () -> world.service.switchTenant(BY_CODE, 200L));

        assertThat(refused.getErrorCode()).isEqualTo(SessionErrorCodes.ORG_UNAVAILABLE);
        assertThat(world.service.myTenants(BY_CODE)).extracting(AccountOption::accountId).containsExactly(100L);
    }

    @Test
    void anotherPersonsAccount_andOneThatDoesNotExist_areRefusedAlike() {
        world.account(900L, 9L, "X1", "+6580000000", "x@other.com");

        BusinessException anothers = catchThrowableOfType(BusinessException.class,
                () -> world.service.switchTenant(BY_CODE, 900L));
        BusinessException nobodys = catchThrowableOfType(BusinessException.class,
                () -> world.service.switchTenant(BY_CODE, 999L));

        // Told apart, the answer would say which ids are accounts.
        assertThat(anothers).hasMessage(nobodys.getMessage());
        assertThat(anothers.getErrorCode()).isEqualTo(nobodys.getErrorCode())
                .isEqualTo(SessionErrorCodes.ORG_UNAVAILABLE);
    }

    @Test
    void onTheApp_aConsultantsAccountIsNotAmongTheOrganizationsToSwitchTo() {
        UserAccount seat = world.account(500L, 5L, null, MOBILE, null);
        seat.setConsultantId(42L);
        when(world.consultantService.grantStands(500L)).thenReturn(true);
        assertThat(world.service.myTenants(BY_CODE)).extracting(AccountOption::accountId).contains(500L);

        ClientRequests.fromApp();

        assertThat(world.service.myTenants(BY_CODE))
                .extracting(AccountOption::accountId).containsExactlyInAnyOrder(100L, 200L);
        assertThat(catchThrowableOfType(BusinessException.class, () -> world.service.switchTenant(BY_CODE, 500L))
                .getErrorCode()).isEqualTo(AccountErrorCodes.CONSULTANT_APP_UNSUPPORTED);
    }

    @Test
    void onTheApp_aConsultantsAccountAloneIsNothingToSwitchTo() {
        String number = "+6577770000";
        world.account(700L, ACME, "E0700", number, null);
        UserAccount seat = world.account(500L, 5L, null, number, null);
        seat.setConsultantId(42L);
        when(world.consultantService.grantStands(500L)).thenReturn(true);
        SessionRecord byCode = new SessionRecord(700L, ACME, "SMS_CODE", number, null, null, null, null,
                LocalDateTime.now());
        assertThat(world.service.canSwitchTenant(byCode)).isTrue();

        ClientRequests.fromApp();

        assertThat(world.service.canSwitchTenant(byCode)).isFalse();
    }

    @Test
    void aPasswordSession_isAskedToVerify_andShownItsOwnContactsUnmasked() {
        BusinessException e = catchThrowableOfType(BusinessException.class, () -> world.service.myTenants(BY_PASSWORD));

        assertThat(e.getErrorCode()).isEqualTo(AccountErrorCodes.SWITCH_NEEDS_VERIFICATION);
        assertThat(e.getErrorDetails()).containsEntry("mobile", MOBILE).containsEntry("email", "ada@acme.com")
                .containsEntry("mobileReachable", true);
        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.switchTenant(BY_PASSWORD, 200L)).getErrorCode())
                .isEqualTo(AccountErrorCodes.SWITCH_NEEDS_VERIFICATION);
    }

    @Test
    void anAccountWithNothingToVerify_cannotSwitchAtAll() {
        atAcme.setMobile(null);
        atAcme.setEmail(null);

        assertThat(catchThrowableOfType(BusinessException.class, () -> world.service.myTenants(BY_PASSWORD))
                .getErrorCode()).isEqualTo(AccountErrorCodes.SWITCH_UNAVAILABLE);
    }

    @Test
    void theCodeGoesToTheAccountsOwnAddress_andPassingItIsKeptOnTheSession() {
        when(world.sessionStore.prove("sid", "ada@acme.com"))
                .thenReturn(Optional.of(session("PASSWORD", "ada@acme.com")));

        world.service.sendSwitchCode(BY_PASSWORD, "email");
        verify(world.codeGuard).store(org.mockito.ArgumentMatchers.eq("ada@acme.com"), any());
        verify(world.messageService).sendMail(any(SendMailDTO.class));

        List<AccountOption> options = world.service.verifySwitchCode("sid", BY_PASSWORD, "email", "123456");

        verify(world.codeGuard).verify("ada@acme.com", "123456");
        verify(world.sessionStore).prove("sid", "ada@acme.com");
        // The email opens the accounts registered with THAT email — here, only this one.
        assertThat(options).extracting(AccountOption::accountId).containsExactly(100L);
    }

    @Test
    void aWrongSwitchCode_provesNothing() {
        org.mockito.Mockito.doThrow(AccountErrorCodes.refusal(AccountErrorCodes.CODE_INCORRECT, "Incorrect code."))
                .when(world.codeGuard).verify(any(), any());

        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.verifySwitchCode("sid", BY_PASSWORD, "mobile", "000000")).getErrorCode())
                .isEqualTo(AccountErrorCodes.CODE_INCORRECT);
        verify(world.sessionStore, never()).prove(any(), any());
    }

    @Test
    void leaving_returnsToTheList_onlyForASessionThatProvedAnIdentifier() {
        AuthenticationResult list = world.service.leaveTenant(BY_CODE);
        assertThat(list.tenants()).hasSize(2);
        assertThat(world.service.selectTenant(list.authToken(), 200L).userInfo().getUserId()).isEqualTo(200L);

        AuthenticationResult signIn = world.service.leaveTenant(BY_PASSWORD);
        assertThat(signIn.signInRequired()).isTrue();
        assertThat(signIn.authToken()).isNull();
    }

    @Test
    void aReentryToken_isIssuedOnlyWhereThereIsSomethingToReenterWith() {
        assertThat(world.service.issueReentryToken(BY_PASSWORD)).isNull();

        String token = world.service.issueReentryToken(BY_CODE);
        assertThat(world.service.listTenants(token)).hasSize(2);
    }

    @Test
    void openingTheSession_recordsWhatWasProven_andWhenTheAccountWasEntered() {
        String sessionId = world.service.openSession(100L, LoginMethod.SMS_CODE, MOBILE);

        assertThat(sessionId).isEqualTo("session-new");
        verify(world.sessionStore).create(100L, ACME, "SMS_CODE", MOBILE, null, null, null, null);
        verify(world.accountService).markEntered(100L);
    }

    @Test
    void noSessionIsOpened_inATenantStillBeingSetUp() {
        when(world.tenants.isTenantProvisioned(ACME)).thenReturn(false);

        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.openSession(100L, LoginMethod.PASSWORD, null)))
                .hasMessageContaining("still being set up");
        verify(world.sessionStore, never()).create(any(), any(), any(), any(), any(), any(), any(), any());
    }
}
