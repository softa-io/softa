package io.softa.starter.user.service.impl;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;

import io.softa.starter.user.entity.ConsultantAuthorization;
import io.softa.starter.user.entity.ConsultantProfile;
import io.softa.starter.user.entity.UserAccount;

import static io.softa.starter.user.service.impl.ConsultantWorld.ACME;
import static io.softa.starter.user.service.impl.ConsultantWorld.BETA;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * Whether a consultant's account may be entered, and when.
 *
 * <p>Asked by the account: the grant that names it must cover today and its consultant must be
 * enabled. The dates are read against the calendar, so a grant lapses with nothing having run
 * overnight. The tenant's own state is a separate question on top ({@code canEnter}).
 */
class ConsultantAccessTest {

    private final ConsultantWorld world = new ConsultantWorld();
    private final ConsultantProfile ada = world.consultant("Ada", "ada@advisers.com", "+6591234567");

    private Long accountIn(Long tenantId, LocalDate endDate) {
        world.authorize(ada, tenantId, endDate);
        return world.accountOf(ada, tenantId).getId();
    }

    @Test
    void anOpenEndedGrant_admits() {
        assertThat(world.consultants.grantStands(accountIn(ACME, null))).isTrue();
    }

    @Test
    void aDatedGrant_admitsThroughItsLastDay_andNotTheDayAfter() {
        Long account = accountIn(ACME, LocalDate.of(2026, 12, 11));

        assertThat(world.consultants.grantStands(account)).isTrue();
        world.today = LocalDate.of(2026, 12, 12);
        assertThat(world.consultants.grantStands(account)).isFalse();
    }

    @Test
    void aDisabledConsultant_entersNowhere_andReEnablingRestoresWhatWasThere() {
        Long acme = accountIn(ACME, null);
        Long beta = accountIn(BETA, null);

        world.consultants.setActive(ada.getId(), false);
        assertThat(world.consultants.grantStands(acme)).isFalse();
        assertThat(world.consultants.grantStands(beta)).isFalse();
        // The grants were not touched.
        assertThat(world.grants).hasSize(2);

        world.consultants.setActive(ada.getId(), true);
        assertThat(world.consultants.grantStands(acme)).isTrue();
    }

    @Test
    void theSwitch_dropsTheGatesCachedAnswerForEveryAccount() {
        Long acme = accountIn(ACME, null);
        Long beta = accountIn(BETA, null);

        world.consultants.setActive(ada.getId(), false);

        org.mockito.Mockito.verify(world.cache, org.mockito.Mockito.atLeastOnce())
                .clear(ConsultantAccessCheckerImpl.cacheKey(acme));
        org.mockito.Mockito.verify(world.cache, org.mockito.Mockito.atLeastOnce())
                .clear(ConsultantAccessCheckerImpl.cacheKey(beta));
    }

    @Test
    void anAccountNoGrantNames_isNotAdmitted() {
        ConsultantAuthorization grant = world.authorize(ada, ACME, null);
        Long account = world.accountOf(ada, ACME).getId();
        world.accountOf(ada, ACME).setStatus(io.softa.starter.user.enums.AccountStatus.FROZEN);
        // Frozen by the tenant, so the revoke leaves the row as it is — and nothing admits to it.
        world.revoke(ada, grant);

        assertThat(world.consultants.grantStands(account)).isFalse();
        assertThat(world.consultants.grantStands(null)).isFalse();
    }

    @Test
    void theGrantIsTheAccountsOwn_notAnyoneElsesWithTheSameMobile() {
        accountIn(ACME, null);
        // The same person, as Beta's employee, with the same number.
        UserAccount employee = world.employee(100L, BETA, "+6591234567", null);

        // Whatever lets her into Beta is Beta's account; her consultancy says nothing about it.
        assertThat(world.consultants.grantStands(employee.getId())).isFalse();
    }

    @Test
    void aTenantThePlatformHasClosed_isNotEntered_thoughTheGrantStillStands() {
        Long account = accountIn(ACME, null);
        when(world.tenants.isTenantActive(ACME)).thenReturn(false);

        assertThat(world.consultants.canEnter(account, ACME)).isFalse();
        // The relationship exists and cannot be used right now: the tenant list keeps the row, greyed.
        assertThat(world.consultants.grantStands(account)).isTrue();
    }

    @Test
    void anOpenTenantWithAStandingGrant_isEntered() {
        Long account = accountIn(ACME, null);

        assertThat(world.consultants.canEnter(account, ACME)).isTrue();
        assertThat(world.consultants.canEnter(account, null)).isFalse();
        assertThat(world.consultants.canEnter(null, ACME)).isFalse();
    }
}
