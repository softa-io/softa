package io.softa.starter.flow.runtime.spi.impl;

import java.util.*;
import java.util.function.Supplier;
import org.springframework.util.StringUtils;

import io.softa.framework.base.context.ContextUtils;
import io.softa.framework.base.enums.Operator;
import io.softa.framework.orm.constant.ModelConstant;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.domain.Orders;
import io.softa.framework.orm.domain.Page;
import io.softa.framework.orm.enums.ConvertType;
import io.softa.framework.orm.meta.ModelManager;
import io.softa.framework.orm.service.ModelService;
import io.softa.framework.orm.vo.ModelReference;
import io.softa.starter.flow.runtime.spi.ApproverInfo;
import io.softa.starter.flow.runtime.spi.DirectoryDepartment;
import io.softa.starter.flow.runtime.spi.DirectoryPerson;
import io.softa.starter.flow.runtime.spi.OrganizationService;

/**
 * Default {@link OrganizationService}: reads the organization through the metadata-driven
 * {@link ModelService}, by the HR conventions permission-starter reads — {@code Employee},
 * {@code Department}, and user-starter's {@code UserRoleRel}, {@code Role} and {@code UserAccount}. The model and field
 * names are fixed: permission-starter and the applications read the same ones, so an application on other models
 * implements {@link OrganizationService} itself. Only the people pickers' model is set per application
 * ({@code softa.flow.org.directory-model}).
 *
 * <p>Approvers are login accounts, found as the organization names them, whatever their status: an
 * employee takes part through the account on {@code Employee.userId}, and one without an account is
 * nobody. A role holder is an account, and approves even without an employee profile — but not a
 * closed one ({@link #CLOSED_ACCOUNT_STATUS}): it keeps its roles for a termination undone, and holds
 * none for anything else. Supervisors,
 * department leaders and HRBPs are stored as employee ids and translated to their accounts: the
 * supervisor at the level asked, the department's own leader or HRBP — nobody when that one is not
 * set or has no account, never someone further up. A department's or a position's people are its
 * employees in service ({@link #IN_SERVICE}). An approver who cannot sign in keeps the task until an
 * administrator moves it. Whether an account signs in ({@link #ACTIVE_ACCOUNT_STATUSES}) decides
 * only whom the pickers offer and whom an action may hand a step to ({@link #getUnusableAccounts}).
 *
 * <p>Every read skips row-scope and field checks, the tenant still applying: who approves a
 * submission must not depend on what the submitter may see. The one exception is the people pickers' search
 * ({@link #searchPeople}): what a caller may pick is theirs to see, so it reads the directory model with their own
 * row scope.
 */
public class FlowOrgService implements OrganizationService {

    /** Employee model. */
    public static final String EMPLOYEE_MODEL = "Employee";
    /** Field on the employee model that holds the employee's login account id — the approver id. */
    private static final String ACCOUNT_ID_FIELD = "userId";
    /** Field on the employee model that holds the display name. */
    private static final String NAME_FIELD = "fullName";
    /** Field on the employee model that holds the employee code, shown beside the name in the directory. */
    private static final String CODE_FIELD = "code";
    /** Field on the employee model that holds the department id. */
    private static final String DEPT_ID_FIELD = "departmentId";
    /** Field on the employee model that holds the job position id. */
    private static final String POSITION_ID_FIELD = "jobPositionId";
    /** Field on the employee model that holds the direct supervisor's employee id. */
    private static final String SUPERVISOR_ID_FIELD = "piEmployeeId";
    /** Field on the employee model that holds the employment status. */
    private static final String EMPLOYMENT_STATUS_FIELD = "status";
    /**
     * The employment status of an employee in service: a department's or a position's people are those holding it,
     * not those who left or have yet to start. Not applied when the employee model has no status field.
     */
    private static final String IN_SERVICE = "Active";

    /** Department model. */
    public static final String DEPARTMENT_MODEL = "Department";
    /** Field on the department model that holds its name. */
    private static final String DEPT_NAME_FIELD = "name";
    /** Field on the department model that holds its code, shown beside the name in the directory. */
    private static final String DEPT_CODE_FIELD = "code";
    /** Field on the department model that holds the department leader's employee id. */
    private static final String DEPT_LEADER_ID_FIELD = "picEmpId";
    /** Field on the department model that holds the department HRBP's employee id. */
    private static final String DEPT_HRBP_ID_FIELD = "hrbpEmpId";
    /** Field on the department model that holds the parent department id. */
    private static final String PARENT_DEPT_ID_FIELD = "parentId";

    /** User-role assignment model. */
    private static final String ROLE_MODEL = "UserRoleRel";
    /** Field on the assignment model that holds the role id. */
    private static final String ROLE_ID_FIELD = "roleId";
    /** Field on the assignment model that holds the login account id. */
    private static final String ROLE_USER_ID_FIELD = "userId";
    /** Role model, for looking roles up by code. */
    private static final String ROLE_DEFINITION_MODEL = "Role";
    /** Field on the role model that holds the role code. */
    private static final String ROLE_CODE_FIELD = "code";
    /** Field on the role model that holds the role name. */
    private static final String ROLE_NAME_FIELD = "name";
    /** Field on the role model that says whether the role is in force. */
    private static final String ROLE_ACTIVE_FIELD = "active";

    /** Login account model (user-starter's), whose status says whether an account signs in. */
    public static final String ACCOUNT_MODEL = "UserAccount";
    /** Field on the account model that holds its status. */
    private static final String ACCOUNT_STATUS_FIELD = "status";
    /**
     * The account statuses that sign in — user-starter's: the people the pickers offer, and whom an action may hand a
     * step to. An account in any other — not yet invited, invited but not accepted, frozen, its membership ended —
     * is neither. Finding approvers never reads it. Not applied when the application has no account model.
     */
    private static final List<String> ACTIVE_ACCOUNT_STATUSES = List.of("Active");
    /**
     * The status of an account whose membership is over (user-starter's). It keeps its roles, so a
     * termination undone gives them back, and they make it nobody's approver meanwhile. Frozen,
     * locked or not yet joined accounts are approvers like any other: their membership is not over.
     */
    private static final String CLOSED_ACCOUNT_STATUS = "Deactivated";

    /** Maximum depth of the walk down to sub-departments (guards against cycles). */
    private static final int MAX_DEPT_DEPTH = 10;

    /** Rows one read of a people search takes while it looks for people whose account signs in. */
    static final int PEOPLE_BATCH = 500;

    private final ModelService<Long> modelService;
    /**
     * The model the people pickers search: a directory of the employees — typically a read-only projection of the
     * employee model with only what a directory shows — whose row scope, granted per role, decides whom each caller
     * may pick. Its fields go by the employee model's names. The employee model itself, its row scope included, when
     * none is set. Finding approvers by rule never reads it: a supervisor or a department leader is found whatever
     * the submitter may see.
     */
    private final String directoryModel;

    /**
     * @param directoryModel the people pickers' model ({@code softa.flow.org.directory-model}); blank for the employee
     *                       model
     */
    @SuppressWarnings("unchecked")
    public FlowOrgService(ModelService<?> modelService, String directoryModel) {
        this.modelService = (ModelService<Long>) modelService;
        this.directoryModel = StringUtils.hasText(directoryModel) ? directoryModel : EMPLOYEE_MODEL;
    }

    @Override
    public List<ApproverInfo> getUsersByIds(List<Long> userIds) {
        if (userIds == null || userIds.isEmpty()) {
            return List.of();
        }
        // Every account asked for, whether it can approve now or not: these name people.
        return employees(Filters.of(ACCOUNT_ID_FIELD, Operator.IN, userIds)).stream()
                .map(this::toUser)
                .filter(Objects::nonNull)
                .toList();
    }

    @Override
    public List<ApproverInfo> getUsersByRoleIds(List<Long> roleIds) {
        if (roleIds == null || roleIds.isEmpty()) {
            return List.of();
        }
        // A disabled role grants nothing to the people holding it, so it makes none of them an approver either:
        // its holders keep the role, ready for when it is enabled again, but a step naming it finds nobody.
        List<Long> inForce = rolesInForce(roleIds);
        if (inForce.isEmpty()) {
            return List.of();
        }
        Filters holders = Filters.of(ROLE_ID_FIELD, Operator.IN, inForce);
        if (ModelManager.existModel(ACCOUNT_MODEL)) {
            holders = Filters.and(holders, Filters.of(ROLE_USER_ID_FIELD + "." + ACCOUNT_STATUS_FIELD,
                    Operator.NOT_EQUAL, CLOSED_ACCOUNT_STATUS));
        }
        FlexQuery query = new FlexQuery(holders);
        query.setFields(List.of(ROLE_USER_ID_FIELD));
        List<Long> accountIds = read(() -> modelService.searchList(ROLE_MODEL, query)).stream()
                .map(row -> toLong(row.get(ROLE_USER_ID_FIELD)))
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, ApproverInfo> employees = new HashMap<>();
        getUsersByIds(accountIds).forEach(user -> employees.put(user.getUserId(), user));
        return accountIds.stream()
                .map(accountId -> employees.getOrDefault(accountId, new ApproverInfo(accountId, null)))
                .toList();
    }

    /** The roles among these that are enabled; a role whose flag is unset counts as enabled. */
    private List<Long> rolesInForce(List<Long> roleIds) {
        FlexQuery query = new FlexQuery(Filters.of(ModelConstant.ID, Operator.IN, roleIds));
        query.setFields(List.of(ModelConstant.ID, ROLE_ACTIVE_FIELD));
        return read(() -> modelService.searchList(ROLE_DEFINITION_MODEL, query)).stream()
                .filter(row -> !Boolean.FALSE.equals(row.get(ROLE_ACTIVE_FIELD)))
                .map(row -> toLong(row.get(ModelConstant.ID)))
                .filter(Objects::nonNull)
                .toList();
    }

    @Override
    public List<ApproverInfo> getUsersByRoleCodes(List<String> roleCodes) {
        if (roleCodes == null || roleCodes.isEmpty()) {
            return List.of();
        }
        FlexQuery query = new FlexQuery(Filters.of(ROLE_CODE_FIELD, Operator.IN, roleCodes));
        query.setFields(List.of(ModelConstant.ID));
        List<Long> roleIds = read(() -> modelService.searchList(ROLE_DEFINITION_MODEL, query)).stream()
                .map(row -> toLong(row.get(ModelConstant.ID)))
                .filter(Objects::nonNull)
                .toList();
        return getUsersByRoleIds(roleIds);
    }

    @Override
    public List<ApproverInfo> getUsersByDeptIds(List<Long> deptIds, boolean includeSubDepts) {
        if (deptIds == null || deptIds.isEmpty()) {
            return List.of();
        }
        Set<Long> targets = new LinkedHashSet<>(deptIds);
        if (includeSubDepts) {
            deptIds.forEach(deptId -> targets.addAll(getSubDeptIds(deptId)));
        }
        return toUsers(employeesInService(Filters.of(DEPT_ID_FIELD, Operator.IN, List.copyOf(targets))));
    }

    @Override
    public List<ApproverInfo> getUsersByPositionIds(List<Long> positionIds) {
        if (positionIds == null || positionIds.isEmpty()) {
            return List.of();
        }
        return toUsers(employeesInService(Filters.of(POSITION_ID_FIELD, Operator.IN, positionIds)));
    }

    @Override
    public Long getEmployeeIdOfUser(Long userId) {
        if (userId == null) {
            return null;
        }
        Map<String, Object> employee = employeeOfAccount(userId);
        return employee == null ? null : toLong(employee.get(ModelConstant.ID));
    }

    @Override
    public Long getUserIdOfEmployee(Long employeeId) {
        if (employeeId == null) {
            return null;
        }
        Map<String, Object> employee = employeeById(employeeId);
        return employee == null ? null : toLong(employee.get(ACCOUNT_ID_FIELD));
    }

    @Override
    public ApproverInfo getSupervisorOfEmployee(Long employeeId, int level) {
        if (employeeId == null || level < 1) {
            return null;
        }
        // Each employee once: a chain that loops back ends where it would repeat.
        Set<Long> walked = new HashSet<>(List.of(employeeId));
        Map<String, Object> employee = employeeById(employeeId);
        for (int i = 0; i < level && employee != null; i++) {
            employee = supervisorOf(employee, walked);
        }
        return employee == null ? null : toUser(employee);
    }

    /** The employee's supervisor, or null at the top of the chain or where it would loop back to one walked. */
    private Map<String, Object> supervisorOf(Map<String, Object> employee, Set<Long> walked) {
        Long supervisorId = toLong(employee.get(SUPERVISOR_ID_FIELD));
        return supervisorId == null || !walked.add(supervisorId) ? null : employeeById(supervisorId);
    }

    @Override
    public ApproverInfo getDeptLeader(Long deptId) {
        return deptMember(deptId, DEPT_LEADER_ID_FIELD);
    }

    @Override
    public ApproverInfo getDeptHrbp(Long deptId) {
        return deptMember(deptId, DEPT_HRBP_ID_FIELD);
    }

    @Override
    public Map<Long, String> getEmployeeNames(Collection<Long> employeeIds) {
        return namesOf(EMPLOYEE_MODEL, NAME_FIELD, employeeIds);
    }

    @Override
    public Map<Long, String> getDeptNames(Collection<Long> deptIds) {
        return namesOf(DEPARTMENT_MODEL, DEPT_NAME_FIELD, deptIds);
    }

    /**
     * The accounts whose status is not one of {@link #ACTIVE_ACCOUNT_STATUSES}, each with its status — null for an
     * account the tenant does not have. None when the application has no account model to ask.
     */
    @Override
    public Map<Long, String> getUnusableAccounts(Collection<Long> userIds) {
        List<Long> ids = userIds == null ? List.of() : userIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty() || !ModelManager.existModel(ACCOUNT_MODEL)) {
            return Map.of();
        }
        Map<Long, String> statuses = accountStatuses(ids);
        Map<Long, String> unusable = new LinkedHashMap<>();
        for (Long id : ids) {
            String status = statuses.get(id);
            if (!signsIn(status)) {
                unusable.put(id, status);
            }
        }
        return unusable;
    }

    /**
     * People with a login account that signs in, matched through the directory model's search fields
     * ({@code searchName}), by name — read with the caller's own row scope: the scope each role holds on the directory
     * model decides whom its holders may pick. Department and position come back named as references — labels, read
     * past the row scope of their own models.
     *
     * <p>Whether an account signs in is asked past the caller's permissions, not as a condition of the read: a
     * condition on the account is answered within the caller's own range on accounts, and someone who manages no
     * account would find nobody. The directory is read on, batch after batch, until {@code limit} people who can act
     * are found or it ends.
     */
    @Override
    public List<DirectoryPerson> searchPeople(String keyword, int limit) {
        if (!ModelManager.existModel(ACCOUNT_MODEL)) {
            return toPeople(modelService.searchList(directoryModel, peopleQuery(keyword, false, limit)), false);
        }
        Map<Long, DirectoryPerson> people = new LinkedHashMap<>();
        for (int number = 1; people.size() < limit; number++) {
            // A query of its own for each batch: reading one rewrites its filters.
            List<Map<String, Object>> rows = modelService.searchPage(directoryModel, peopleQuery(keyword, false, null),
                    Page.<Map<String, Object>>ofCursorPage(number, PEOPLE_BATCH)).getRows();
            toPeople(rows, true).stream()
                    .filter(person -> Boolean.TRUE.equals(person.active()))
                    .forEach(person -> people.putIfAbsent(person.id(), person));
            if (rows.size() < PEOPLE_BATCH) {
                break;
            }
        }
        return people.values().stream().limit(limit).toList();
    }

    /**
     * Every login account matching {@code keyword}, by name, at most {@code limit}, for the flow designer and the
     * operations console, past the caller's row scope: the directory's people, and the accounts it leaves out for want
     * of an employee record — a tenant's administrators — by their own name. An account that belongs to an employee
     * reads as that employee, whichever of the two the keyword matched. Only accounts that sign in unless
     * {@code includeInactive}; each says whether it does.
     */
    @Override
    public List<DirectoryPerson> searchAllPeople(String keyword, boolean includeInactive, int limit) {
        Map<Long, DirectoryPerson> people = new LinkedHashMap<>();
        toPeople(read(() -> modelService.searchList(directoryModel, peopleQuery(keyword, !includeInactive,
                limit))), includeInactive).forEach(person -> people.put(person.id(), person));
        List<DirectoryPerson> accounts = accountsMatching(keyword, includeInactive, limit);
        Map<Long, DirectoryPerson> employees = new HashMap<>();
        getPeople(accounts.stream().map(DirectoryPerson::id).filter(id -> !people.containsKey(id)).toList())
                .forEach(person -> employees.put(person.id(), person));
        accounts.forEach(account -> people.putIfAbsent(account.id(), employees.getOrDefault(account.id(), account)));
        return people.values().stream()
                .sorted(Comparator.comparing(person -> person.name() == null ? "" : person.name(),
                        String.CASE_INSENSITIVE_ORDER))
                .limit(limit)
                .toList();
    }

    /**
     * These login accounts as the directory shows them, whether they sign in or not, past the caller's row scope — the
     * names of people already picked. An account without an employee record is left out.
     */
    @Override
    public List<DirectoryPerson> getPeople(Collection<Long> userIds) {
        List<Long> ids = distinct(userIds);
        if (ids.isEmpty()) {
            return List.of();
        }
        FlexQuery query = new FlexQuery(personFields(), Filters.of(ACCOUNT_ID_FIELD, Operator.IN, ids));
        query.setConvertType(ConvertType.REFERENCE);
        Map<Long, DirectoryPerson> people = new HashMap<>();
        for (DirectoryPerson person : toPeople(read(() -> modelService.searchList(directoryModel, query)), true)) {
            people.put(person.id(), person);
        }
        return ids.stream().map(people::get).filter(Objects::nonNull).toList();
    }

    /**
     * The directory's read of people: those with a login account, matched on {@code keyword} through the search fields,
     * by name, at most {@code limit} when given; with {@code signingIn}, only those whose account signs in — for a read
     * past the caller's permissions only (see {@link #searchPeople}).
     */
    private FlexQuery peopleQuery(String keyword, boolean signingIn, Integer limit) {
        Filters filters = Filters.of(ACCOUNT_ID_FIELD, Operator.IS_SET, null);
        if (StringUtils.hasText(keyword)) {
            filters = Filters.and(filters, Filters.of(ModelConstant.SEARCH_NAME, Operator.CONTAINS, keyword.trim()));
        }
        if (signingIn && ModelManager.existModel(ACCOUNT_MODEL)) {
            filters = Filters.and(filters, Filters.of(ACCOUNT_ID_FIELD + "." + ACCOUNT_STATUS_FIELD,
                    Operator.IN, ACTIVE_ACCOUNT_STATUSES));
        }
        // Then by id: two people of one name keep their places when a picker asks again for more.
        FlexQuery query = new FlexQuery(personFields(), filters,
                Orders.ofAsc(NAME_FIELD).addAsc(ModelConstant.ID));
        query.setConvertType(ConvertType.REFERENCE);
        query.setLimitSize(limit);
        return query;
    }

    /**
     * Login accounts matching {@code keyword} through the account model's own search fields, the first {@code limit} by
     * id, oldest first — the accounts a tenant starts with, its administrators among them, rather than the employees
     * invited last — the caller orders them by name among the employees; each says whether it signs in, and only those
     * that do unless {@code includeInactive}. None when the application has no account model.
     */
    private List<DirectoryPerson> accountsMatching(String keyword, boolean includeInactive, int limit) {
        if (!ModelManager.existModel(ACCOUNT_MODEL)) {
            return List.of();
        }
        Filters filters = includeInactive ? new Filters()
                : Filters.of(ACCOUNT_STATUS_FIELD, Operator.IN, ACTIVE_ACCOUNT_STATUSES);
        if (StringUtils.hasText(keyword)) {
            filters = Filters.and(filters, Filters.of(ModelConstant.SEARCH_NAME, Operator.CONTAINS, keyword.trim()));
        }
        FlexQuery query = new FlexQuery(filters, Orders.ofAsc(ModelConstant.ID));
        List<Map<String, Object>> rows = read(() -> modelService.searchName(ACCOUNT_MODEL, query,
                Page.ofCursorPage(limit)));
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<Long, String> statuses = accountStatuses(rows.stream()
                .map(row -> toLong(row.get(ModelConstant.ID)))
                .filter(Objects::nonNull)
                .toList());
        List<DirectoryPerson> accounts = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Long id = toLong(row.get(ModelConstant.ID));
            if (id != null) {
                accounts.add(new DirectoryPerson(id, textOf(row.get(ModelConstant.DISPLAY_NAME)), null, null, null,
                        signsIn(statuses.get(id))));
            }
        }
        return accounts;
    }

    /** The roles' names from the role model, past the caller's permissions: ids first, then codes, each once. */
    @Override
    public List<String> getRoleNames(Collection<Long> roleIds, Collection<String> roleCodes) {
        List<Long> ids = distinct(roleIds);
        List<String> codes = roleCodes == null ? List.of()
                : roleCodes.stream().filter(StringUtils::hasText).distinct().toList();
        if (ids.isEmpty() && codes.isEmpty()) {
            return List.of();
        }
        Filters byId = ids.isEmpty() ? null : Filters.of(ModelConstant.ID, Operator.IN, ids);
        Filters byCode = codes.isEmpty() ? null : Filters.of(ROLE_CODE_FIELD, Operator.IN, codes);
        FlexQuery query = new FlexQuery(byId == null ? byCode : byCode == null ? byId : Filters.or(byId, byCode));
        query.setFields(List.of(ModelConstant.ID, ROLE_CODE_FIELD, ROLE_NAME_FIELD));
        Map<Long, String> namesById = new HashMap<>();
        Map<String, String> namesByCode = new HashMap<>();
        for (Map<String, Object> role : read(() -> modelService.searchList(ROLE_DEFINITION_MODEL, query))) {
            String name = textOf(role.get(ROLE_NAME_FIELD));
            if (name == null) {
                continue;
            }
            Long id = toLong(role.get(ModelConstant.ID));
            if (id != null) {
                namesById.put(id, name);
            }
            String code = textOf(role.get(ROLE_CODE_FIELD));
            if (code != null) {
                namesByCode.put(code, name);
            }
        }
        Set<String> names = new LinkedHashSet<>();
        ids.stream().map(namesById::get).filter(Objects::nonNull).forEach(names::add);
        codes.stream().map(namesByCode::get).filter(Objects::nonNull).forEach(names::add);
        return List.copyOf(names);
    }

    @Override
    public List<DirectoryDepartment> searchDepartments(String keyword, int limit) {
        Filters filters = StringUtils.hasText(keyword)
                ? Filters.of(ModelConstant.SEARCH_NAME, Operator.CONTAINS, keyword.trim()) : null;
        FlexQuery query = new FlexQuery(departmentFields(), filters,
                Orders.ofAsc(DEPT_NAME_FIELD).addAsc(ModelConstant.ID));
        query.setConvertType(ConvertType.REFERENCE);
        query.setLimitSize(limit);
        return read(() -> modelService.searchList(DEPARTMENT_MODEL, query)).stream()
                .map(this::toDepartment)
                .toList();
    }

    @Override
    public List<DirectoryDepartment> getDepartments(Collection<Long> deptIds) {
        List<Long> ids = distinct(deptIds);
        if (ids.isEmpty()) {
            return List.of();
        }
        FlexQuery query = new FlexQuery(departmentFields(), Filters.of(ModelConstant.ID, Operator.IN, ids));
        query.setConvertType(ConvertType.REFERENCE);
        // A department closed since a flow named it still names it.
        query.getFilterControl().setSkipActiveControl(true);
        Map<Long, DirectoryDepartment> departments = new HashMap<>();
        for (Map<String, Object> row : read(() -> modelService.searchList(DEPARTMENT_MODEL, query))) {
            DirectoryDepartment department = toDepartment(row);
            if (department.id() != null) {
                departments.put(department.id(), department);
            }
        }
        return ids.stream().map(departments::get).filter(Objects::nonNull).toList();
    }

    /** One read of a model's rows by id: their names, the rows without one left out. */
    private Map<Long, String> namesOf(String model, String nameField, Collection<Long> ids) {
        List<Long> distinct = ids == null ? List.of() : ids.stream().filter(Objects::nonNull).distinct().toList();
        if (distinct.isEmpty()) {
            return Map.of();
        }
        Map<Long, String> names = new HashMap<>();
        for (Map<String, Object> row : read(() -> modelService.getByIds(model, distinct, List.of(ModelConstant.ID, nameField)))) {
            Long id = toLong(row.get(ModelConstant.ID));
            Object name = row.get(nameField);
            if (id != null && name != null && !name.toString().isBlank()) {
                names.put(id, name.toString());
            }
        }
        return names;
    }

    @Override
    public Long getDeptIdOfEmployee(Long employeeId) {
        if (employeeId == null) {
            return null;
        }
        Map<String, Object> employee = employeeById(employeeId);
        return employee == null ? null : toLong(employee.get(DEPT_ID_FIELD));
    }

    @Override
    public List<Long> getSubDeptIds(Long deptId) {
        if (deptId == null) {
            return List.of();
        }
        List<Long> result = new ArrayList<>();
        List<Long> level = List.of(deptId);
        for (int depth = 0; !level.isEmpty() && depth < MAX_DEPT_DEPTH; depth++) {
            FlexQuery query = new FlexQuery(Filters.of(PARENT_DEPT_ID_FIELD, Operator.IN, level));
            query.setFields(List.of(ModelConstant.ID));
            List<Long> children = read(() -> modelService.searchList(DEPARTMENT_MODEL, query)).stream()
                    .map(row -> toLong(row.get(ModelConstant.ID)))
                    .filter(id -> id != null && !id.equals(deptId) && !result.contains(id))
                    .toList();
            result.addAll(children);
            level = children;
        }
        return Collections.unmodifiableList(result);
    }

    // ── Helpers ────────────────────────────────────────────────────────────

    /**
     * The person a department names in {@code field} (an employee id), by their login account; null when it names
     * none, or one without an account. Never its parent's.
     */
    private ApproverInfo deptMember(Long deptId, String field) {
        if (deptId == null) {
            return null;
        }
        Map<String, Object> dept = read(() -> modelService.getById(DEPARTMENT_MODEL, deptId, List.of(field)))
                .orElse(null);
        Long employeeId = dept == null ? null : toLong(dept.get(field));
        Map<String, Object> employee = employeeId == null ? null : employeeById(employeeId);
        return employee == null ? null : toUser(employee);
    }

    private List<Map<String, Object>> employees(Filters filters) {
        FlexQuery query = new FlexQuery(filters);
        query.setFields(employeeFields());
        return read(() -> modelService.searchList(EMPLOYEE_MODEL, query));
    }

    /** The employees matching {@code filters} who are in service ({@link #IN_SERVICE}). */
    private List<Map<String, Object>> employeesInService(Filters filters) {
        if (ModelManager.existModel(EMPLOYEE_MODEL) && ModelManager.existField(EMPLOYEE_MODEL, EMPLOYMENT_STATUS_FIELD)) {
            filters = Filters.and(filters, Filters.of(EMPLOYMENT_STATUS_FIELD, Operator.EQUAL, IN_SERVICE));
        }
        return employees(filters);
    }

    private Map<String, Object> employeeOfAccount(Long accountId) {
        List<Map<String, Object>> rows = employees(Filters.of(ACCOUNT_ID_FIELD, Operator.EQUAL, accountId));
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private Map<String, Object> employeeById(Long employeeId) {
        return read(() -> modelService.getById(EMPLOYEE_MODEL, employeeId, employeeFields())).orElse(null);
    }

    private List<String> employeeFields() {
        return List.of(ModelConstant.ID, ACCOUNT_ID_FIELD, NAME_FIELD, DEPT_ID_FIELD,
                POSITION_ID_FIELD, SUPERVISOR_ID_FIELD);
    }

    /** The employees as users, by their login accounts; those without one are left out. */
    private List<ApproverInfo> toUsers(List<Map<String, Object>> employees) {
        return employees.stream().map(this::toUser).filter(Objects::nonNull).toList();
    }

    /**
     * Of these accounts, the ones that sign in: their status is one of {@link #ACTIVE_ACCOUNT_STATUSES}. All of them
     * when the application has no account model to ask.
     */
    private Set<Long> signingIn(Collection<Long> accountIds) {
        if (accountIds.isEmpty() || !ModelManager.existModel(ACCOUNT_MODEL)) {
            return new HashSet<>(accountIds);
        }
        Set<Long> signingIn = new HashSet<>();
        accountStatuses(accountIds).forEach((id, status) -> {
            if (signsIn(status)) {
                signingIn.add(id);
            }
        });
        return signingIn;
    }

    /** The status of each of these accounts the tenant has, by account id; null for one without a status. */
    private Map<Long, String> accountStatuses(Collection<Long> accountIds) {
        FlexQuery query = new FlexQuery(Filters.of(ModelConstant.ID, Operator.IN, List.copyOf(accountIds)));
        query.setFields(List.of(ModelConstant.ID, ACCOUNT_STATUS_FIELD));
        Map<Long, String> statuses = new HashMap<>();
        for (Map<String, Object> account : read(() -> modelService.searchList(ACCOUNT_MODEL, query))) {
            Long id = toLong(account.get(ModelConstant.ID));
            Object status = account.get(ACCOUNT_STATUS_FIELD);
            if (id != null) {
                statuses.put(id, status == null ? null : status.toString());
            }
        }
        return statuses;
    }

    /** Whether an account of this status signs in: it is one of {@link #ACTIVE_ACCOUNT_STATUSES}. */
    private boolean signsIn(String status) {
        return status != null && ACTIVE_ACCOUNT_STATUSES.contains(status);
    }

    /** The employee as a user, by their login account; null without one. */
    private ApproverInfo toUser(Map<String, Object> employee) {
        Long accountId = toLong(employee.get(ACCOUNT_ID_FIELD));
        if (accountId == null) {
            return null;
        }
        Object name = employee.get(NAME_FIELD);
        return new ApproverInfo(accountId, name == null ? null : name.toString(),
                toLong(employee.get(DEPT_ID_FIELD)));
    }

    /** What the directory reads of a person: account, name, department, position, and the code where there is one. */
    private List<String> personFields() {
        List<String> fields = new ArrayList<>(List.of(ModelConstant.ID, ACCOUNT_ID_FIELD, NAME_FIELD,
                DEPT_ID_FIELD, POSITION_ID_FIELD));
        if (ModelManager.existField(directoryModel, CODE_FIELD)) {
            fields.add(CODE_FIELD);
        }
        return fields;
    }

    /** What the directory reads of a department: name, parent, and the code where there is one. */
    private List<String> departmentFields() {
        List<String> fields = new ArrayList<>(List.of(ModelConstant.ID, DEPT_NAME_FIELD,
                PARENT_DEPT_ID_FIELD));
        if (ModelManager.existField(DEPARTMENT_MODEL, DEPT_CODE_FIELD)) {
            fields.add(DEPT_CODE_FIELD);
        }
        return fields;
    }

    /**
     * Employees read as references, as the directory shows them: one per account, the first an account appears on.
     * Whether each signs in is asked when {@code askStatuses}; otherwise the read already kept only those who do.
     */
    private List<DirectoryPerson> toPeople(List<Map<String, Object>> employees, boolean askStatuses) {
        Map<Long, Map<String, Object>> byAccount = new LinkedHashMap<>();
        for (Map<String, Object> employee : employees) {
            Long accountId = idOf(employee.get(ACCOUNT_ID_FIELD));
            if (accountId != null) {
                byAccount.putIfAbsent(accountId, employee);
            }
        }
        Set<Long> signingIn = askStatuses ? signingIn(byAccount.keySet()) : byAccount.keySet();
        List<DirectoryPerson> people = new ArrayList<>(byAccount.size());
        byAccount.forEach((accountId, employee) -> people.add(new DirectoryPerson(accountId,
                textOf(employee.get(NAME_FIELD)), textOf(employee.get(CODE_FIELD)),
                labelOf(employee.get(DEPT_ID_FIELD)), labelOf(employee.get(POSITION_ID_FIELD)),
                signingIn.contains(accountId))));
        return people;
    }

    private DirectoryDepartment toDepartment(Map<String, Object> department) {
        return new DirectoryDepartment(idOf(department.get(ModelConstant.ID)),
                textOf(department.get(DEPT_NAME_FIELD)), textOf(department.get(DEPT_CODE_FIELD)),
                labelOf(department.get(PARENT_DEPT_ID_FIELD)));
    }

    private static List<Long> distinct(Collection<Long> ids) {
        return ids == null ? List.of() : ids.stream().filter(Objects::nonNull).distinct().toList();
    }

    /** A to-one value's id, whether it was read as a reference or as the bare id. */
    private static Long idOf(Object value) {
        if (value instanceof ModelReference reference) {
            return toLong(reference.getId());
        }
        if (value instanceof Map<?, ?> reference) {
            return toLong(reference.get(ModelConstant.ID));
        }
        return toLong(value);
    }

    /** A to-one value's display name, when it was read as a reference; null otherwise. */
    private static String labelOf(Object value) {
        if (value instanceof ModelReference reference) {
            return textOf(reference.getDisplayName());
        }
        return value instanceof Map<?, ?> reference ? textOf(reference.get(ModelConstant.DISPLAY_NAME)) : null;
    }

    private static String textOf(Object value) {
        return value == null || value.toString().isBlank() ? null : value.toString();
    }

    private static <T> T read(Supplier<T> query) {
        return ContextUtils.withoutPermissionChecks(query);
    }

    private static Long toLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        String text = value.toString().trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
