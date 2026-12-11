package io.softa.starter.flow.runtime.spi.impl;

import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.enums.Operator;
import io.softa.framework.orm.domain.FilterUnit;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.enums.LogicOperator;
import io.softa.framework.orm.meta.ModelManager;
import io.softa.framework.orm.service.ModelService;
import io.softa.starter.flow.runtime.spi.ApproverInfo;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * {@link FlowOrgService} over the default HR conventions: approvers are login accounts, whatever their status;
 * employees without one count as nobody; the supervisor at the level asked and the department's own leader or HRBP,
 * never someone further up; a department's or a position's people are its employees in service; and every read skips
 * the caller's permission checks.
 */
class FlowOrgServiceTest {

    private final Map<String, List<Map<String, Object>>> tables = new HashMap<>();
    private final List<Boolean> permissionChecksSkipped = new ArrayList<>();
    @SuppressWarnings("unchecked")
    private final ModelService<Long> modelService = mock(ModelService.class);
    private FlowOrgService org;

    @BeforeEach
    void setUp() {
        when(modelService.searchList(anyString(), any(FlexQuery.class))).thenAnswer(invocation ->
                rows(invocation.getArgument(0), ((FlexQuery) invocation.getArgument(1)).getFilters()));
        when(modelService.getById(anyString(), anyLong(), anyCollection())).thenAnswer(invocation ->
                rows(invocation.getArgument(0), Filters.of("id", Operator.EQUAL, invocation.getArgument(1)))
                        .stream().findFirst());
        org = new FlowOrgService(modelService, null);

        employee(1L, 1001L, "Alice", 10L, 2L);
        employee(2L, 1002L, "Bob", 10L, 3L);
        employee(3L, null, "Carol", 1L, null);
        employee(4L, 1004L, "Dora", 1L, null);
        // A new hire: no account yet, a supervisor already.
        employee(5L, null, "Eve", 10L, 2L);
        department(1L, null, 4L, 4L);
        department(10L, 1L, 3L, null);
        row("Role", Map.of("id", 50L, "code", "HR_ADMIN"));
        row("UserRoleRel", Map.of("id", 1L, "userId", 1004L, "roleId", 50L));
        row("UserRoleRel", Map.of("id", 2L, "userId", 1099L, "roleId", 50L));
    }

    @Test
    void theSupervisorChainEndsAtAnEmployeeWithoutAccount() {
        assertEquals(1L, org.getEmployeeIdOfUser(1001L));
        assertEquals(1002L, org.getSupervisorOfEmployee(1L, 1).getUserId());
        assertNull(org.getSupervisorOfEmployee(1L, 2));
    }

    @Test
    void anEmployeeWithoutAnAccountStillHasASupervisorAndADepartment() {
        assertEquals(1002L, org.getSupervisorOfEmployee(5L, 1).getUserId());
        assertEquals(10L, org.getDeptIdOfEmployee(5L));
        assertNull(org.getEmployeeIdOfUser(1099L));
    }

    @Test
    void aLeaderOrHrbpIsTheDepartmentsOwnNeverItsParents() {
        assertEquals(new ApproverInfo(1004L, "Dora", 1L), org.getDeptLeader(1L));
        assertEquals(1004L, org.getDeptHrbp(1L).getUserId());
        // Department 10's leader has no account and it has no HRBP: nobody, not department 1's Dora.
        assertNull(org.getDeptLeader(10L));
        assertNull(org.getDeptHrbp(10L));
    }

    @Test
    void roleHoldersAreAccountsEvenWithoutAnEmployeeProfile() {
        List<ApproverInfo> holders = org.getUsersByRoleCodes(List.of("HR_ADMIN"));

        assertEquals(List.of(1004L, 1099L), holders.stream().map(ApproverInfo::getUserId).toList());
        assertEquals("Dora", holders.getFirst().getUserName());
    }

    @Test
    void departmentMembersAreTheirAccountsSubDepartmentsIncluded() {
        List<ApproverInfo> members = org.getUsersByDeptIds(List.of(1L), true);

        assertEquals(Set.of(1001L, 1002L, 1004L), members.stream().map(ApproverInfo::getUserId).collect(java.util.stream.Collectors.toSet()));
        assertEquals(10L, org.getDeptIdOfEmployee(1L));
    }

    @Test
    void aSupervisorWhoLeftIsStillTheSupervisorAtTheirLevel() {
        // Gina reports to Hank, who left (his account ended); Hank reported to Dora. Hank's level is Hank's: nobody
        // passes it on to Dora, who is level 2.
        employee(7L, 1007L, "Gina", 10L, 8L);
        employee(8L, 1008L, "Hank", 10L, 4L);
        accounts(Map.of(1007L, "Active", 1008L, "Deactivated", 1004L, "Active"));

        withAccounts(() -> {
            assertEquals(1008L, org.getSupervisorOfEmployee(7L, 1).getUserId());
            assertEquals(1004L, org.getSupervisorOfEmployee(7L, 2).getUserId());
        });
    }

    @Test
    void aChainThatLoopsBackEndsWhereItWouldRepeat() {
        // Jack and Kim report to each other.
        employee(11L, 1011L, "Jack", 10L, 12L);
        employee(12L, 1012L, "Kim", 10L, 11L);

        assertEquals(1012L, org.getSupervisorOfEmployee(11L, 1).getUserId());
        assertNull(org.getSupervisorOfEmployee(11L, 2));
        assertNull(org.getSupervisorOfEmployee(11L, 3));
    }

    @Test
    void supervisorsNotYetInvitedOrNotYetAcceptedAreFoundAllTheSame() {
        employee(7L, 1007L, "Gina", 10L, 8L);
        employee(8L, 1008L, "Hank", 10L, 9L);
        employee(9L, 1009L, "Ivy", 10L, null);
        accounts(Map.of(1008L, "Pending", 1009L, "Invited"));

        withAccounts(() -> {
            assertEquals(1008L, org.getSupervisorOfEmployee(7L, 1).getUserId());
            assertEquals(1009L, org.getSupervisorOfEmployee(7L, 2).getUserId());
        });
    }

    @Test
    void aLeaderWhoLeftIsStillTheDepartmentsLeader() {
        employee(8L, 1008L, "Hank", 20L, 4L);
        department(20L, 1L, 8L, null);
        accounts(Map.of(1008L, "Deactivated", 1004L, "Active"));

        withAccounts(() -> assertEquals(1008L, org.getDeptLeader(20L).getUserId()));
    }

    @Test
    void roleHoldersAndMembersAreFoundWhateverTheirAccountsStatus() {
        accounts(Map.of(1001L, "Active", 1002L, "Frozen", 1004L, "Active", 1099L, "Pending"));

        withAccounts(() -> {
            assertEquals(List.of(1004L, 1099L),
                    org.getUsersByRoleCodes(List.of("HR_ADMIN")).stream().map(ApproverInfo::getUserId).toList());
            assertEquals(Set.of(1001L, 1002L, 1004L), org.getUsersByDeptIds(List.of(1L), true).stream()
                    .map(ApproverInfo::getUserId).collect(java.util.stream.Collectors.toSet()));
        });
    }

    @Test
    void aClosedAccountKeepsItsRolesButApprovesNothingThroughThem() {
        // 1004 left: its HR_ADMIN grant waits for a termination undone. A frozen holder still approves.
        accounts(Map.of(1004L, "Deactivated", 1099L, "Frozen"));

        withAccounts(() -> assertEquals(List.of(1099L),
                org.getUsersByRoleCodes(List.of("HR_ADMIN")).stream().map(ApproverInfo::getUserId).toList()));
    }

    @Test
    void aDepartmentsOrAPositionsPeopleAreItsEmployeesInService() {
        // Frank left and Gwen has yet to start: both still hold department 10 and position 70, as Alice does.
        employee(6L, 1006L, "Frank", 10L, 2L).put("status", "Inactive");
        employee(7L, 1007L, "Gwen", 10L, 2L).put("status", "Pending");
        tables.get("Employee").stream()
                .filter(row -> List.of(1L, 6L, 7L).contains(row.get("id")))
                .forEach(row -> row.put("jobPositionId", 70L));

        try (MockedStatic<ModelManager> models = mockStatic(ModelManager.class)) {
            models.when(() -> ModelManager.existModel("Employee")).thenReturn(true);
            models.when(() -> ModelManager.existField("Employee", "status")).thenReturn(true);

            assertEquals(Set.of(1001L, 1002L), org.getUsersByDeptIds(List.of(10L), false).stream()
                    .map(ApproverInfo::getUserId).collect(java.util.stream.Collectors.toSet()));
            assertEquals(List.of(1001L),
                    org.getUsersByPositionIds(List.of(70L)).stream().map(ApproverInfo::getUserId).toList());
        }
    }

    @Test
    void aDisabledRoleMakesNoneOfItsHoldersAnApprover() {
        row("Role", Map.of("id", 60L, "code", "MANAGER", "active", false));
        row("UserRoleRel", Map.of("id", 3L, "userId", 1004L, "roleId", 60L));

        assertEquals(List.of(), org.getUsersByRoleCodes(List.of("MANAGER")));
        assertEquals(List.of(), org.getUsersByRoleIds(List.of(60L)));
        // The enabled role beside it still finds its holders.
        assertEquals(List.of(1004L, 1099L),
                org.getUsersByRoleIds(List.of(50L, 60L)).stream().map(ApproverInfo::getUserId).toList());
    }

    @Test
    void usersLookedUpByIdAreNamedWhetherTheySignInOrNot() {
        accounts(Map.of(1002L, "Deactivated"));

        withAccounts(() -> assertEquals("Bob", org.getUsersByIds(List.of(1002L)).getFirst().getUserName()));
    }

    @Test
    void theAccountsThatCannotActComeWithTheirStatus() {
        accounts(Map.of(1001L, "Active", 1002L, "Frozen", 1003L, "Invited"));

        withAccounts(() -> {
            Map<Long, String> expected = new LinkedHashMap<>();
            expected.put(1002L, "Frozen");
            expected.put(1003L, "Invited");
            expected.put(1099L, null);
            assertEquals(expected, org.getUnusableAccounts(List.of(1001L, 1002L, 1003L, 1099L)),
                    "an account the tenant does not have cannot act either");
        });
        assertEquals(Map.of(), org.getUnusableAccounts(List.of(1002L)), "without an account model every account can act");
    }

    @Test
    void everyReadSkipsTheCallersPermissionChecks() {
        org.getEmployeeIdOfUser(1001L);
        org.getSupervisorOfEmployee(1L, 1);
        org.getUsersByRoleCodes(List.of("HR_ADMIN"));

        assertFalse(permissionChecksSkipped.isEmpty());
        assertTrue(permissionChecksSkipped.stream().allMatch(Boolean::booleanValue));
    }

    /** An employee in service; the row, to change. */
    private Map<String, Object> employee(Long id, Long accountId, String name, Long deptId, Long supervisorId) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", id);
        row.put("userId", accountId);
        row.put("fullName", name);
        row.put("departmentId", deptId);
        row.put("piEmployeeId", supervisorId);
        row.put("status", "Active");
        row("Employee", row);
        return row;
    }

    private void department(Long id, Long parentId, Long leaderId, Long hrbpId) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", id);
        row.put("parentId", parentId);
        row.put("picEmpId", leaderId);
        row.put("hrbpEmpId", hrbpId);
        row("Department", row);
    }

    /** Login accounts and their statuses; an account not listed has no row. */
    private void accounts(Map<Long, String> statuses) {
        statuses.forEach((id, status) -> row("UserAccount", Map.of("id", id, "status", status)));
    }

    /** Runs {@code check} where the application has user-starter's account model, so account statuses count. */
    private static void withAccounts(Runnable check) {
        try (MockedStatic<ModelManager> models = mockStatic(ModelManager.class)) {
            models.when(() -> ModelManager.existModel("UserAccount")).thenReturn(true);
            check.run();
        }
    }

    private void row(String model, Map<String, Object> row) {
        tables.computeIfAbsent(model, k -> new ArrayList<>()).add(row);
    }

    /**
     * The rows of {@code model} matching EQUAL, NOT_EQUAL or IN conditions, joined by AND — all FlowOrgService
     * issues. A field {@code userId.status} reads the status of the account the row's {@code userId} names.
     */
    private List<Map<String, Object>> rows(String model, Filters filters) {
        permissionChecksSkipped.add(ContextHolder.existContext() && ContextHolder.getContext().isSkipPermissionCheck());
        return tables.getOrDefault(model, List.of()).stream().filter(row -> matches(row, filters)).toList();
    }

    private Object valueOf(Map<String, Object> row, String field) {
        if (!field.equals("userId.status")) {
            return row.get(field);
        }
        return tables.getOrDefault("UserAccount", List.of()).stream()
                .filter(account -> account.get("id").equals(row.get("userId")))
                .map(account -> account.get("status")).findFirst().orElse(null);
    }

    private boolean matches(Map<String, Object> row, Filters filters) {
        if (filters.getFilterUnit() == null) {
            if (filters.getLogicOperator() != LogicOperator.AND) {
                throw new IllegalArgumentException("Unexpected logic " + filters.getLogicOperator());
            }
            return filters.getChildren().stream().allMatch(child -> matches(row, child));
        }
        FilterUnit unit = filters.getFilterUnit();
        Object value = valueOf(row, unit.getField());
        return switch (unit.getOperator()) {
            case EQUAL -> Objects.equals(value, unit.getValue());
            // As SQL compares: a missing value is neither equal nor unequal.
            case NOT_EQUAL -> value != null && !Objects.equals(value, unit.getValue());
            case IN -> value != null && ((Collection<?>) unit.getValue()).contains(value);
            default -> throw new IllegalArgumentException("Unexpected operator " + unit.getOperator());
        };
    }
}
