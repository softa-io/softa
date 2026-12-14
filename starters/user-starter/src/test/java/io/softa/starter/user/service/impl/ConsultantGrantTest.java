package io.softa.starter.user.service.impl;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.softa.framework.base.constant.BaseConstant;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.starter.user.dto.ConsultantGrantDTO;
import io.softa.starter.user.entity.ConsultantAuthorization;
import io.softa.starter.user.entity.ConsultantProfile;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.service.ConsultantService;

import static io.softa.starter.user.service.impl.ConsultantWorld.ACME;
import static io.softa.starter.user.service.impl.ConsultantWorld.BETA;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Authorizing a consultant into a tenant makes their account there; revoking closes it, as
 * off-boarding closes an employee's; authorizing again reopens the same row.
 */
class ConsultantGrantTest {

    private final ConsultantWorld world = new ConsultantWorld();
    private final ConsultantProfile ada = world.consultant("Ada Lovelace", "ada@advisers.com", "+6591234567");

    private static ConsultantService.AuthorizationChanges granting(Long tenantId) {
        ConsultantAuthorization grant = new ConsultantAuthorization();
        grant.setTenantId(tenantId);
        return new ConsultantService.AuthorizationChanges(List.of(grant), List.of(), List.of());
    }

    private static ConsultantService.AuthorizationChanges redating(Long grantId, LocalDate endDate) {
        ConsultantAuthorization grant = new ConsultantAuthorization();
        grant.setId(grantId);
        grant.setEndDate(endDate);
        return new ConsultantService.AuthorizationChanges(List.of(), List.of(grant), List.of());
    }

    // ── authorizing ──────────────────────────────────────────────────

    @Test
    void aGrant_makesTheConsultantsAccountInThatTenant_signedInToLikeAnyOther() {
        ConsultantAuthorization grant = world.authorize(ada, ACME, LocalDate.of(2027, 3, 31));

        UserAccount account = world.accounts.all().getFirst();
        assertThat(account.getTenantId()).isEqualTo(ACME);
        assertThat(account.getConsultant()).isTrue();
        assertThat(account.getConsultantId()).isEqualTo(ada.getId());
        // Nothing is pending: no invitation to accept, no password to set.
        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(account.getPreferredName()).isEqualTo("Ada Lovelace");
        // What a verification code finds it by, exactly as it finds an employee's account.
        assertThat(account.getMobile()).isEqualTo("+6591234567");
        assertThat(account.getEmail()).isEqualTo("ada@advisers.com");
        // Entered with a code only: no user name, and so no password.
        assertThat(account.getUsername()).isNull();
        // The grant names the account it admits to.
        assertThat(grant.getAccountId()).isEqualTo(account.getId());
        assertThat(grant.getEndDate()).isEqualTo(LocalDate.of(2027, 3, 31));
    }

    @Test
    void whereAnotherAccountOfTheTenantHasTheEmail_theAccountGoesWithoutOne() {
        world.employee(100L, ACME, "+6590000001", "ada@advisers.com");

        world.authorize(ada, ACME, null);

        UserAccount account = world.accountOf(ada, ACME);
        assertThat(account.getEmail()).isNull();
        assertThat(account.getMobile()).isEqualTo("+6591234567");
    }

    @Test
    void whereAnotherAccountOfTheTenantHasTheMobile_theGrantIsRefused() {
        // The same person as that tenant's employee, or somebody else's number: within a tenant a
        // mobile names one account, so nobody is both employee and consultant there.
        world.employee(100L, ACME, "+6591234567", null);

        assertThatThrownBy(() -> world.consultants.applyAuthorizations(ada.getId(), granting(ACME)))
                .isInstanceOf(BusinessException.class)
                .hasMessage("An account in Acme already uses this mobile number, so the consultant cannot use it there.");
        assertThat(world.grants).isEmpty();
    }

    @Test
    void theSameMobileInAnotherTenant_isNoObstacle() {
        world.employee(100L, BETA, "+6591234567", null);

        world.authorize(ada, ACME, null);

        assertThat(world.accountOf(ada, ACME).getMobile()).isEqualTo("+6591234567");
    }

    @Test
    void thePlatformsOwnTenant_isNotOneAConsultantIsAuthorizedInto() {
        when(world.tenants.getTenantName(BaseConstant.PLATFORM_TENANT_ID)).thenReturn("Platform");

        assertThatThrownBy(() -> world.consultants.applyAuthorizations(ada.getId(),
                granting(BaseConstant.PLATFORM_TENANT_ID)))
                .isInstanceOf(BusinessException.class).hasMessageContaining("not a tenant");
        // Refused before anything is written: no account for a grant that is not going to exist.
        verifyNoInteractions(world.authorizationService);
        assertThat(world.accounts.all()).isEmpty();
    }

    @Test
    void aGrantNeedsATenant_andOneThatExists() {
        assertThatThrownBy(() -> world.consultants.applyAuthorizations(ada.getId(), granting(null)))
                .hasMessage("Every authorization needs a tenant.");
        assertThatThrownBy(() -> world.consultants.applyAuthorizations(ada.getId(), granting(999L)))
                .hasMessage("No tenant exists with id 999.");
        assertThat(world.accounts.all()).isEmpty();
    }

    @Test
    void aTenantIsAuthorizedOnce() {
        world.authorize(ada, ACME, null);

        assertThatThrownBy(() -> world.consultants.applyAuthorizations(ada.getId(), granting(ACME)))
                .hasMessage("That tenant is authorized twice — one grant per tenant.");
        assertThat(world.accounts.all()).hasSize(1);
    }

    // ── changes, not a replacement set ───────────────────────────────

    @Test
    void aSaveThatChangedNothing_readsAndWritesNothing() {
        world.authorize(ada, ACME, null);
        clearInvocations(world.authorizationService, world.cache);

        world.consultants.applyAuthorizations(ada.getId(), ConsultantService.AuthorizationChanges.none());

        verifyNoInteractions(world.authorizationService, world.cache);
    }

    @Test
    void aGrantSomebodyElseRevokedMeanwhile_isRefused_notRecreated() {
        ConsultantAuthorization grant = world.authorize(ada, ACME, null);
        world.revoke(ada, grant);

        assertThatThrownBy(() -> world.consultants.applyAuthorizations(ada.getId(),
                redating(grant.getId(), LocalDate.of(2027, 1, 1))))
                .isInstanceOf(BusinessException.class).hasMessageContaining("no longer exists");
        assertThat(world.grants).isEmpty();
    }

    @Test
    void anEndDate_isMoved_andClearingItMakesTheGrantOpenEnded() {
        ConsultantAuthorization grant = world.authorize(ada, ACME, LocalDate.of(2027, 3, 31));

        world.consultants.applyAuthorizations(ada.getId(), redating(grant.getId(), null));

        assertThat(grant.getEndDate()).isNull();
        // Written with nulls kept: the null IS the edit.
        verify(world.authorizationService).updateOne(grant, false);
    }

    @Test
    void aRowSentBackUntouched_isNotWritten() {
        ConsultantAuthorization grant = world.authorize(ada, ACME, LocalDate.of(2027, 3, 31));

        world.consultants.applyAuthorizations(ada.getId(), redating(grant.getId(), LocalDate.of(2027, 3, 31)));

        verify(world.authorizationService, never()).updateOne(any(ConsultantAuthorization.class), anyBoolean());
    }

    // ── revoking ─────────────────────────────────────────────────────

    @Test
    void revoking_deletesTheGrant_andClosesTheAccountAsOffBoardingDoes() {
        ConsultantAuthorization grant = world.authorize(ada, ACME, null);
        UserAccount account = world.accountOf(ada, ACME);
        clearInvocations(world.cache);

        world.revoke(ada, grant);

        assertThat(world.grants).isEmpty();
        // The row stays: the tenant's audit log names it as the actor of what she did.
        assertThat(account.getStatus()).isEqualTo(AccountStatus.DEACTIVATED);
        // Moved aside, so a code no longer finds the account and the number is free in the tenant.
        assertThat(account.getMobile()).isNull();
        assertThat(account.getEmail()).isNull();
        assertThat(account.getClosedMobile()).isEqualTo("+6591234567");
        assertThat(account.getClosedEmail()).isEqualTo("ada@advisers.com");
        assertThat(account.getConsultantId()).isEqualTo(ada.getId());
        verify(world.sessions).revokeAccount(account.getId(), SessionRevokeReason.ORG_UNAVAILABLE);
        // The gate's cached yes goes at once: a revoke is how somebody is cut off now.
        verify(world.cache).clear(ConsultantAccessCheckerImpl.cacheKey(account.getId()));
    }

    @Test
    void anAccountTheTenantSuspended_keepsTheTenantsState_whenThePlatformRevokes() {
        ConsultantAuthorization grant = world.authorize(ada, ACME, null);
        UserAccount account = world.accountOf(ada, ACME);
        account.setStatus(AccountStatus.FROZEN);

        world.revoke(ada, grant);

        assertThat(world.grants).isEmpty();
        assertThat(account.getStatus()).isEqualTo(AccountStatus.FROZEN);
    }

    // ── authorizing again ────────────────────────────────────────────

    @Test
    void authorizingAgain_reopensTheSameAccount_withWhatTheProfileSaysNow() {
        ConsultantAuthorization first = world.authorize(ada, ACME, null);
        UserAccount account = world.accountOf(ada, ACME);
        world.revoke(ada, first);
        // Her number changed while she had no access there.
        ada.setMobile("+6598765432");

        ConsultantAuthorization again = world.authorize(ada, ACME, null);

        // One account per consultant and tenant: her history there stays one identity.
        assertThat(world.accounts.all()).hasSize(1);
        assertThat(again.getAccountId()).isEqualTo(account.getId());
        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(account.getMobile()).isEqualTo("+6598765432");
        assertThat(account.getEmail()).isEqualTo("ada@advisers.com");
        assertThat(account.getClosedMobile()).isNull();
        assertThat(account.getClosedEmail()).isNull();
    }

    @Test
    void authorizingAgain_doesNotLiftTheTenantsSuspension() {
        ConsultantAuthorization first = world.authorize(ada, ACME, null);
        UserAccount account = world.accountOf(ada, ACME);
        account.setStatus(AccountStatus.FROZEN);
        world.revoke(ada, first);

        ConsultantAuthorization again = world.authorize(ada, ACME, null);

        assertThat(again.getAccountId()).isEqualTo(account.getId());
        assertThat(account.getStatus()).isEqualTo(AccountStatus.FROZEN);
    }

    @Test
    void whenTheNumberWasGivenToAnEmployeeMeanwhile_authorizingAgainIsRefused() {
        world.revoke(ada, world.authorize(ada, ACME, null));
        world.employee(100L, ACME, "+6591234567", null);

        assertThatThrownBy(() -> world.consultants.applyAuthorizations(ada.getId(), granting(ACME)))
                .isInstanceOf(BusinessException.class).hasMessageContaining("An account in Acme already uses");
    }

    // ── what the platform's form shows ───────────────────────────────

    @Test
    void eachGrantIsShownWithItsTenantsName_andTheStatusOfItsAccount() {
        world.authorize(ada, ACME, LocalDate.of(2026, 12, 31));
        world.authorize(ada, BETA, null);
        // Authorized with no end date, and frozen by the customer anyway: the half of "can she get
        // in" the platform has no other way to learn about.
        world.accountOf(ada, BETA).setStatus(AccountStatus.FROZEN);

        assertThat(world.consultants.grantsOf(ada.getId()))
                .extracting(ConsultantGrantDTO::getTenantId, ConsultantGrantDTO::getTenantName,
                        ConsultantGrantDTO::getEndDate, ConsultantGrantDTO::getAccountStatus)
                .containsExactly(
                        tuple(ACME, "Acme", LocalDate.of(2026, 12, 31), AccountStatus.ACTIVE),
                        tuple(BETA, "Beta", null, AccountStatus.FROZEN));
    }
}
