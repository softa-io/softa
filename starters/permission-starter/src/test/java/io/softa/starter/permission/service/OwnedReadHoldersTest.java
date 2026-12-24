package io.softa.starter.permission.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.enums.Operator;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.enums.AccessType;
import io.softa.framework.orm.enums.FieldType;
import io.softa.framework.orm.enums.OnDelete;
import io.softa.framework.orm.meta.MetaField;
import io.softa.framework.orm.meta.ModelManager;
import io.softa.framework.orm.service.ModelService;
import io.softa.starter.permission.index.EndpointIndex;
import io.softa.starter.permission.scope.ScopeApplicabilityResolver;
import io.softa.starter.permission.scope.ScopeRuleCompiler;
import io.softa.starter.permission.sensitive.SensitiveFieldSetCache;
import io.softa.starter.permission.spi.PermissionEndpointSource.PermissionEndpointDef;
import io.softa.starter.permission.spi.PermissionInfo;
import io.softa.starter.permission.spi.PermissionSnapshotProvider;
import io.softa.starter.permission.spi.RoleGrant;
import io.softa.starter.permission.spi.ScopeRule;
import io.softa.starter.permission.spi.ScopeType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Who reads a record another model owns, when a permission somewhere also opens it on its own.
 *
 * <p>An employee owns a profile, so the employee page registers no view of profiles: they are read through
 * the employee. A leave request only refers to one, which does register the view. A user holding an HR role
 * and the self-service role then had one holder of the profile's view — self-service — and could open the
 * employees of their department but not those employees' profiles.
 */
class OwnedReadHoldersTest {

    private static final String PROFILE = "EmployeeProfile";
    private static final String EMPLOYEE_VIEW = "permission.employee.view";
    private static final String LEAVE_VIEW = "permission.leave.view";

    private static final Filters DEPARTMENT = Filters.of("departmentId", Operator.EQUAL, 5L);
    private static final Filters MYSELF = Filters.of("id", Operator.EQUAL, 1L);

    private final PermissionInfo pi = new PermissionInfo();
    private final SensitiveFieldSetCache sets = mock(SensitiveFieldSetCache.class);
    private MockedStatic<ModelManager> modelManager;
    private ModelService<Long> modelService;
    private PermissionServiceImpl service;
    private final List<PermissionEndpointDef> permissions = new ArrayList<>();
    private EndpointIndex index;

    @BeforeEach
    void setUp() {
        modelManager = Mockito.mockStatic(ModelManager.class);
        MetaField profile = mock(MetaField.class);
        when(profile.getFieldName()).thenReturn("employeeProfileId");
        when(profile.getFieldType()).thenReturn(FieldType.ONE_TO_ONE);
        when(profile.getRelatedModel()).thenReturn(PROFILE);
        when(profile.getOnDelete()).thenReturn(OnDelete.RESTRICT);
        modelManager.when(() -> ModelManager.existModel("Employee")).thenReturn(true);
        modelManager.when(() -> ModelManager.getModelFields("Employee")).thenReturn(List.of(profile));

        ScopeRuleCompiler compiler = mock(ScopeRuleCompiler.class);
        when(compiler.compile(anyList(), eq("Employee"))).thenAnswer(inv -> {
            List<ScopeRule> rules = inv.getArgument(0);
            return rules.getFirst().getScopeType() == ScopeType.SELF ? MYSELF : DEPARTMENT;
        });
        ScopeApplicabilityResolver applicability = mock(ScopeApplicabilityResolver.class);
        when(applicability.applicableFor(PROFILE)).thenReturn(Set.of(ScopeType.ALL, ScopeType.CUSTOM));

        modelService = mockModelService();
        when(modelService.getRelatedIds(eq("Employee"), any(Filters.class), eq("employeeProfileId")))
                .thenAnswer(inv -> inv.getArgument(1).toString().contains("departmentId") ? List.of(77L) : List.of(11L));

        MetaField reference = mock(MetaField.class);
        when(reference.getFieldName()).thenReturn("employeeProfileId");
        when(reference.getFieldType()).thenReturn(FieldType.MANY_TO_ONE);
        when(reference.getRelatedModel()).thenReturn(PROFILE);
        modelManager.when(() -> ModelManager.existModel("LeaveRequest")).thenReturn(true);
        modelManager.when(() -> ModelManager.getModelFields("LeaveRequest")).thenReturn(List.of(reference));
        // The index as it is built at startup: the views below are derived, not stated.
        permissions.add(new PermissionEndpointDef(EMPLOYEE_VIEW, null, "Employee"));
        permissions.add(new PermissionEndpointDef(LEAVE_VIEW, null, "LeaveRequest"));
        index = new EndpointIndex(() -> permissions);
        index.build();

        when(sets.hasSensitiveFieldsOn(PROFILE)).thenReturn(true);
        when(sets.allSensitiveFieldsOn(PROFILE)).thenReturn(Set.of("passportNo"));
        when(sets.grantedFieldsFor(eq(PROFILE), anySet())).thenAnswer(inv ->
                inv.<Set<String>>getArgument(1).contains("identity-documents") ? Set.of("passportNo") : Set.of());

        PermissionSnapshotProvider provider = mock(PermissionSnapshotProvider.class);
        when(provider.get(anyLong(), anyLong())).thenReturn(pi);
        service = new PermissionServiceImpl(provider, compiler, sets, modelService, applicability, () -> index);
    }

    @SuppressWarnings("unchecked")
    private static ModelService<Long> mockModelService() {
        return mock(ModelService.class);
    }

    @AfterEach
    void tearDown() {
        modelManager.close();
    }

    private static RoleGrant role(long id, ScopeType employees, String... permissions) {
        ScopeRule rule = new ScopeRule();
        rule.setScopeType(employees);
        RoleGrant g = new RoleGrant();
        g.setRoleId(id);
        g.setPermissions(Set.of(permissions));
        g.setModelScopeMap(Map.of("Employee", List.of(rule)));
        g.setModelScopeConditions(Map.of());
        g.setModelSensitiveFieldSetsMap(Map.of());
        return g;
    }

    private String profilesInReach() {
        Context ctx = new Context();
        ctx.setTenantId(1L);
        ctx.setUserId(42L);
        return ContextHolder.callWith(ctx,
                () -> service.rowScope(pi, PROFILE, AccessType.READ).toString());
    }

    @Test
    void theRoleReadingEmployeesReadsTheirProfilesBesideTheSelfServiceRole() {
        pi.setRoleGrants(List.of(
                role(1, ScopeType.MANAGED_DEPARTMENTS, EMPLOYEE_VIEW),
                role(2, ScopeType.SELF, LEAVE_VIEW)));

        assertThat(profilesInReach()).contains("77", "11");
    }

    @Test
    void aRoleThatMayNotReadEmployeesLendsNoProfiles() {
        // It holds rows of employees for some other action, but neither their view nor the profile's.
        pi.setRoleGrants(List.of(
                role(1, ScopeType.MANAGED_DEPARTMENTS, "permission.employee.export"),
                role(2, ScopeType.SELF, LEAVE_VIEW)));

        assertThat(profilesInReach()).contains("11").doesNotContain("77");
    }

    @Test
    void aProfilePageOfItsOwnKeepsToTheRolesHoldingIt() {
        // Reading every employee of a department must not widen what another role opens on purpose.
        permissions.add(new PermissionEndpointDef("permission.profile.view", null, PROFILE));
        index.build();
        pi.setRoleGrants(List.of(
                role(1, ScopeType.MANAGED_DEPARTMENTS, EMPLOYEE_VIEW),
                role(2, ScopeType.SELF, "permission.profile.view")));

        assertThat(profilesInReach()).contains("11").doesNotContain("77");
    }

    @Test
    void aPermissionListingTheProfilesEndpointsKeepsToTheRolesHoldingIt() {
        permissions.add(new PermissionEndpointDef("permission.employee.profile-list",
                List.of("POST /EmployeeProfile/searchList"), "Employee"));
        index.build();
        pi.setRoleGrants(List.of(
                role(1, ScopeType.MANAGED_DEPARTMENTS, EMPLOYEE_VIEW),
                role(2, ScopeType.SELF, "permission.employee.profile-list")));

        assertThat(profilesInReach()).contains("11").doesNotContain("77");
    }

    @Test
    void theProfilesItAddsShowNoSensitiveFieldItsRoleDoesNotGrant() {
        // Self-service grants one's own passport number; the HR role reads its department's profiles without it.
        RoleGrant self = role(2, ScopeType.SELF, LEAVE_VIEW);
        self.setModelSensitiveFieldSetsMap(Map.of(PROFILE, Set.of("identity-documents")));
        pi.setRoleGrants(List.of(role(1, ScopeType.MANAGED_DEPARTMENTS, EMPLOYEE_VIEW), self));
        // Of the rows asked about, the self-service role reaches the caller's own.
        when(modelService.getIds(eq(PROFILE), any(Filters.class))).thenAnswer(inv ->
                inv.getArgument(1).toString().contains("[11]") ? List.of(11L) : List.of(77L));
        Map<String, Object> mine = new HashMap<>(Map.of("id", 11L, "passportNo", "MINE"));
        Map<String, Object> theirs = new HashMap<>(Map.of("id", 77L, "passportNo", "THEIRS"));

        Context ctx = new Context();
        ctx.setTenantId(1L);
        ctx.setUserId(42L);
        ContextHolder.runWith(ctx, () -> service.maskRows(PROFILE, List.of(mine, theirs)));

        assertThat(mine).containsEntry("passportNo", "MINE");
        assertThat(theirs).containsEntry("passportNo", null);
    }
}
