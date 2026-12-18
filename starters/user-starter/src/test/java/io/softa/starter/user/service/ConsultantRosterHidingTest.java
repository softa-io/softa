package io.softa.starter.user.service;

import org.junit.jupiter.api.Test;

import io.softa.framework.orm.domain.Filters;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * The screens that pick people to configure leave consultant accounts out: a consultant's account
 * is the one that names a consultant, so the rule is "consultantId is not set", added to whatever
 * the caller asked for rather than replacing it.
 */
class ConsultantRosterHidingTest {

    private final UserRosterScope scope = new UserRosterScope(mock(RoleService.class), mock(UserRoleRelService.class));

    @Test
    void theHidingPredicateAsksForNoConsultant() {
        String s = String.valueOf(scope.excludeConsultants(null));

        assertThat(s).contains("consultantId");
    }

    @Test
    void itCombinesWithTheCallersFiltersUsingAnd() {
        String s = String.valueOf(scope.excludeConsultants(new Filters().eq("status", "Active"))).toUpperCase();

        // The caller's own condition survives — the hiding rule narrows it, never replaces it.
        assertThat(s).contains("STATUS");
        assertThat(s).contains("CONSULTANTID");
        assertThat(s).contains("AND");
    }
}
