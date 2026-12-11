package io.softa.starter.permission.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.enums.Operator;
import io.softa.framework.base.exception.PermissionException;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.RecordAccess;
import io.softa.framework.orm.enums.AccessType;
import io.softa.framework.orm.service.ModelService;
import io.softa.starter.permission.index.EndpointIndex;
import io.softa.starter.permission.scope.ScopeApplicabilityResolver;
import io.softa.starter.permission.scope.ScopeRuleCompiler;
import io.softa.starter.permission.spi.PermissionInfo;
import io.softa.starter.permission.spi.PermissionSnapshotProvider;
import io.softa.starter.permission.spi.RoleGrant;
import io.softa.starter.permission.spi.ScopeRule;
import io.softa.starter.permission.spi.ScopeType;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A custom permission — an action no standard endpoint stands for — reaches the rows of the roles holding it,
 * not the rows of every role that may view the model.
 *
 * <p>The case it exists for: a manager role that may cancel terminations in its own department, held beside a
 * directory role that views everyone. Judged by viewing, the directory role lends "everyone" to the cancel.
 */
class CustomPermissionScopeTest {

    private static final long TENANT = 1L;
    private static final long USER = 2L;

    private static final String VIEW = "permission.employee.view";
    private static final String CANCEL = "permission.employee.cancel-termination";
    private static final String REASSIGN = "permission.employee.reassign-direct-reports";

    /** What the compiler stub renders a department rule as. */
    private static final Filters MY_DEPARTMENTS = Filters.of("departmentId", Operator.IN, List.of(10L));

    private PermissionInfo pi;
    private ModelService<Long> modelService;
    private PermissionServiceImpl service;

    @BeforeEach
    void setUp() {
        pi = new PermissionInfo();
        PermissionSnapshotProvider provider = mock(PermissionSnapshotProvider.class);
        when(provider.get(anyLong(), anyLong())).thenAnswer(inv -> pi);

        EndpointIndex index = mock(EndpointIndex.class);
        when(index.modelActionPermissions("Employee", "view")).thenReturn(Set.of(VIEW));

        ScopeApplicabilityResolver applicability = mock(ScopeApplicabilityResolver.class);
        when(applicability.applicableFor("Employee"))
                .thenReturn(Set.of(ScopeType.ALL, ScopeType.MANAGED_DEPARTMENTS));

        modelService = mockModelService();
        service = new PermissionServiceImpl(provider, stubCompiler(), null, modelService, applicability,
                () -> index);

        // The manager cancels in their department; the directory views everyone.
        pi.setRoleGrants(List.of(
                role(1, Set.of(VIEW, CANCEL), ScopeType.MANAGED_DEPARTMENTS),
                role(2, Set.of(VIEW), ScopeType.ALL)));
    }

    @SuppressWarnings("unchecked")
    private static ModelService<Long> mockModelService() {
        return mock(ModelService.class);
    }

    /** ALL → no restriction; a department rule → {@link #MY_DEPARTMENTS}. */
    private static ScopeRuleCompiler stubCompiler() {
        ScopeRuleCompiler compiler = mock(ScopeRuleCompiler.class);
        when(compiler.compile(anyList(), anyString())).thenAnswer(inv -> {
            List<ScopeRule> rules = inv.getArgument(0);
            return rules.stream().anyMatch(r -> r.getScopeType() == ScopeType.ALL) ? null : MY_DEPARTMENTS;
        });
        return compiler;
    }

    private static RoleGrant role(long id, Set<String> permissions, ScopeType scope) {
        ScopeRule rule = new ScopeRule();
        rule.setScopeType(scope);
        RoleGrant g = new RoleGrant();
        g.setRoleId(id);
        g.setPermissions(new HashSet<>(permissions));
        Map<String, List<ScopeRule>> scopes = new HashMap<>();
        scopes.put("Employee", List.of(rule));
        g.setModelScopeMap(scopes);
        g.setModelScopeConditions(Map.of());
        g.setModelSensitiveFieldSetsMap(Map.of());
        return g;
    }

    private <T> T asUser(Supplier<T> body) {
        Context ctx = new Context();
        ctx.setTenantId(TENANT);
        ctx.setUserId(USER);
        return ContextHolder.callWith(ctx, body::get);
    }

    private void cancel(List<Long> ids) {
        asUser(() -> {
            service.checkIdsAccessHeldBy("Employee", ids, AccessType.READ, Set.of(CANCEL));
            return null;
        });
    }

    // ──────────────────────────── ids ────────────────────────────

    @Test
    @DisplayName("judged by viewing, the directory role lends everyone to the cancel — no count is even made")
    void viewingLendsTheDirectoryRows() {
        asUser(() -> {
            service.checkIdsAccess("Employee", List.of(99L), AccessType.READ);
            return null;
        });

        verify(modelService, never()).count(anyString(), any(Filters.class));
    }

    @Test
    @DisplayName("judged by the cancel, an employee outside the department is refused")
    void anIdOutsideTheHoldersIsRefused() {
        when(modelService.count(eq("Employee"), any(Filters.class))).thenReturn(0L);

        assertThatThrownBy(() -> cancel(List.of(99L))).isInstanceOf(PermissionException.class);

        ArgumentCaptor<Filters> counted = ArgumentCaptor.forClass(Filters.class);
        verify(modelService).count(eq("Employee"), counted.capture());
        assertThat(counted.getValue().toString()).contains("departmentId");
    }

    @Test
    @DisplayName("an employee in the department is let through")
    void anIdInsideTheHoldersPasses() {
        when(modelService.count(eq("Employee"), any(Filters.class))).thenReturn(1L);

        assertThatCode(() -> cancel(List.of(5L))).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("a permission none of the roles holds is refused, not answered with every role's rows")
    void aPermissionNobodyHoldsIsRefused() {
        assertThatThrownBy(() -> asUser(() -> {
            service.checkIdsAccessHeldBy("Employee", List.of(5L), AccessType.READ, Set.of(REASSIGN));
            return null;
        })).isInstanceOf(PermissionException.class);
    }

    @Test
    @DisplayName("roles holding the permission add their rows up")
    void holdersAddUp() {
        pi.setRoleGrants(List.of(
                role(1, Set.of(CANCEL), ScopeType.MANAGED_DEPARTMENTS),
                role(2, Set.of(CANCEL), ScopeType.ALL)));

        cancel(List.of(99L));

        verify(modelService, never()).count(anyString(), any(Filters.class));
    }

    @Test
    @DisplayName("a snapshot without per-role grants is one combined role, judged by its rows, not refused")
    void aSnapshotWithoutRoleGrantsIsOneRole() {
        pi.setRoleGrants(null);
        pi.setPermissions(Set.of(VIEW));
        when(modelService.count(eq("Employee"), any(Filters.class))).thenReturn(1L);

        assertThatCode(() -> cancel(List.of(99L))).doesNotThrowAnyException();
    }

    // ──────────────────────────── holdsOn ────────────────────────────

    @Test
    @DisplayName("holdsOn answers the same question without throwing")
    void holdsOnAnswers() {
        when(modelService.count(eq("Employee"), any(Filters.class))).thenReturn(0L, 1L);

        assertThat(asUser(() -> service.holdsOn("Employee", List.of(99L), Set.of(CANCEL)))).isFalse();
        assertThat(asUser(() -> service.holdsOn("Employee", List.of(5L), Set.of(CANCEL)))).isTrue();
        assertThat(asUser(() -> service.holdsOn("Employee", List.of(5L), Set.of(REASSIGN)))).isFalse();
    }

    @Test
    @DisplayName("holdsOn is asked of the person: skipping permission checks does not answer it")
    void holdsOnIgnoresSkippedChecks() {
        Context ctx = new Context();
        ctx.setTenantId(TENANT);
        ctx.setUserId(USER);
        ctx.setSkipPermissionCheck(true);

        assertThat(ContextHolder.callWith(ctx, () -> service.holdsOn("Employee", List.of(99L), Set.of(CANCEL))))
                .isFalse();
        assertThat(ContextHolder.callWith(new Context(), () -> service.holdsOn("Employee", List.of(99L), Set.of(CANCEL))))
                .as("nobody behind the call")
                .isTrue();
    }

    @Test
    @DisplayName("holdsOn with no ids asks only whether a role holds the permission")
    void holdsOnWithoutIds() {
        assertThat(asUser(() -> service.holdsOn("Employee", List.of(), Set.of(CANCEL)))).isTrue();
        assertThat(asUser(() -> service.holdsOn("Employee", List.of(), Set.of(REASSIGN)))).isFalse();
    }

    // ──────────────────────────── filters ────────────────────────────

    @Test
    @DisplayName("a query is narrowed to the holders' rows")
    void filtersNarrowToTheHolders() {
        Filters scoped = asUser(() -> service.appendScopeAccessFiltersHeldBy("Employee", new Filters(),
                AccessType.READ, Set.of(CANCEL)));

        assertThat(scoped.toString()).contains("departmentId");
    }

    @Test
    @DisplayName("a query for a permission nobody holds matches nothing")
    void filtersMatchNothingWithoutHolders() {
        Filters scoped = asUser(() -> service.appendScopeAccessFiltersHeldBy("Employee", new Filters(),
                AccessType.READ, Set.of(REASSIGN)));

        assertThat(scoped.toString()).isEqualTo(ScopeRuleCompiler.matchNone().toString());
    }

    // ──────────────────────────── per record ────────────────────────────

    @Test
    @DisplayName("each record tells which of the permissions asked about the caller may use on it")
    void recordAccessTellsThePermissionsPerRecord() {
        when(modelService.getIds(eq("Employee"), any(Filters.class))).thenReturn(new ArrayList<>(List.of(5L)));

        List<RecordAccess> access = asUser(() -> service.getRecordAccess("Employee", List.of(5L, 99L),
                List.of(CANCEL, REASSIGN)));

        assertThat(access).extracting(RecordAccess::permissions)
                .containsExactly(Set.of(CANCEL), Set.of());
    }

    @Test
    @DisplayName("a request asking about more permissions than a page could need is refused")
    void recordAccessRefusesTooManyPermissions() {
        List<String> many = java.util.stream.IntStream.rangeClosed(0, PermissionServiceImpl.MAX_PERMISSIONS_ASKED)
                .mapToObj(i -> "permission.x." + i).toList();

        assertThatThrownBy(() -> asUser(() -> service.getRecordAccess("Employee", List.of(5L), many)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("asking about no permission answers as before")
    void recordAccessWithoutPermissions() {
        List<RecordAccess> access = asUser(() -> service.getRecordAccess("Employee", List.of(5L), List.of()));

        assertThat(access).extracting(RecordAccess::permissions).containsExactly(Set.of());
    }
}
