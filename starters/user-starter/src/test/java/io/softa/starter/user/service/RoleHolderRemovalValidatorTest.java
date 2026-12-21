package io.softa.starter.user.service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.enums.AccessType;
import io.softa.framework.orm.service.ModelService;
import io.softa.framework.orm.service.validation.WriteContext;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The last holder of the administrator role is counted among accounts that are not closed: a closed account keeps
 * its roles and holds none of them.
 *
 * <p>Two memberships of the tenant administrator role: {@code 1} on an active account, {@code 2} on a closed one.
 * The stub answers a query that leaves the closed account in with both, and one narrowed to accounts in force with
 * only the active one.
 */
class RoleHolderRemovalValidatorTest {

    private static final String MEMBERSHIP = "UserRoleRel";
    private static final long ADMIN_ROLE = 100L;

    private ModelService<?> modelService;
    private RoleHolderRemovalValidator validator;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        modelService = mock(ModelService.class);
        validator = new RoleHolderRemovalValidator(modelService);
        when(modelService.searchList(eq("Role"), any(FlexQuery.class))).thenReturn(List.of(
                Map.of("id", ADMIN_ROLE, "name", "Tenant Admin", "code", "TENANT_ADMIN")));
    }

    private static boolean inForce(Filters filters) {
        return filters.toString().contains(RoleHolders.ACCOUNT_STATUS);
    }

    /** Memberships {@code active} and {@code closed} hold the role; the other is on a closed account. */
    private void holders(List<Long> active, List<Long> closed) {
        when(modelService.searchList(eq(MEMBERSHIP), any(FlexQuery.class))).thenAnswer(inv -> {
            FlexQuery query = inv.getArgument(1);
            List<Long> rows = new java.util.ArrayList<>(active);
            if (!inForce(query.getFilters())) rows.addAll(closed);
            return rows.stream().filter(id -> query.getFilters().toString().contains(String.valueOf(id)))
                    .map(id -> (Map<String, Object>) new HashMap<String, Object>(Map.of("id", id, "roleId", ADMIN_ROLE)))
                    .toList();
        });
        when(modelService.count(eq(MEMBERSHIP), any(Filters.class))).thenAnswer(inv -> {
            Filters filters = inv.getArgument(1);
            String text = filters.toString();
            List<Long> rows = new java.util.ArrayList<>(active);
            if (!inForce(filters)) rows.addAll(closed);
            if (text.contains("roleId")) return (long) rows.size();
            return rows.stream().filter(id -> text.contains(String.valueOf(id))).count();
        });
    }

    @Test
    @DisplayName("the sole administrator, closed, can have the role cleared: a rehire starts from no roles")
    void aClosedSoleAdministratorCanBeCleared() {
        holders(List.of(), List.of(2L));

        assertThatCode(() -> validator.validateDelete(MEMBERSHIP, List.of(2L))).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("the active administrator beside a closed one is the last holder and stays")
    void aClosedAdministratorIsNoFallback() {
        holders(List.of(1L), List.of(2L));

        assertThatThrownBy(() -> validator.validateDelete(MEMBERSHIP, List.of(1L)))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("a closed account's membership moved off the role takes no holder away")
    void movingAClosedMembershipIsNotRemovingAHolder() {
        holders(List.of(1L), List.of(2L));
        Map<String, Object> stored = Map.of("id", 2L, "roleId", ADMIN_ROLE);
        Map<String, Object> patch = Map.of("roleId", 200L);

        assertThatCode(() -> validator.validateUpdate(
                WriteContext.of(MEMBERSHIP, AccessType.UPDATE, patch, patch, stored))).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("the active administrator's membership moved off the role, with only a closed one left, is refused")
    void movingTheLastActiveMembershipIsRefused() {
        holders(List.of(1L), List.of(2L));
        Map<String, Object> stored = Map.of("id", 1L, "roleId", ADMIN_ROLE);
        Map<String, Object> patch = Map.of("roleId", 200L);

        assertThatThrownBy(() -> validator.validateUpdate(
                WriteContext.of(MEMBERSHIP, AccessType.UPDATE, patch, patch, stored)))
                .isInstanceOf(BusinessException.class);
    }
}
