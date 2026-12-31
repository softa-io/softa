package io.softa.starter.permission.scope;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import io.softa.framework.base.context.ContextUtils;
import io.softa.framework.base.enums.Operator;
import io.softa.framework.orm.constant.ModelConstant;
import io.softa.framework.orm.domain.FilterControl;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.meta.ModelManager;
import io.softa.framework.orm.scope.ReportManagedDepartments;
import io.softa.framework.orm.service.ModelService;

/**
 * The departments the people below an employee manage: {@link ReportingLineResolver} says who they are, at every
 * level and whatever their status, and a department counts when one of them is named by any of its
 * {@link EmployeeContextEnricher#MANAGING_FIELDS}, enabled or not, as for the departments a person manages.
 *
 * <p>Who manages a department is read from the database each time rather than cached: the answer depends on
 * everyone below the holder, so a cached one would have to be dropped for every manager above each change. The
 * data plane asks once per request, and only for a role carrying the condition; a tenant's departments number in
 * the hundreds, so all with a manager are read and matched here instead of sending every report's id to the
 * database.
 *
 * <p>Read past the caller's own row scope, which this is there to work out; the tenant filter stays.
 */
@Component
@RequiredArgsConstructor
public class ReportManagedDepartmentResolver implements ReportManagedDepartments {

    private final ModelService<Long> modelService;
    private final ReportingLineResolver reportingLine;

    @Override
    public Set<Long> managedByReportsOf(Long employeeId) {
        if (employeeId == null || !ModelManager.existModel(ModelConstant.DEPARTMENT_MODEL)) {
            return Set.of();
        }
        Set<Long> reports = reportingLine.allReportsOf(employeeId);
        if (reports.isEmpty()) {
            return Set.of();
        }
        Set<Long> departments = new HashSet<>();
        for (Map<String, Object> row : departmentsWithAManager()) {
            Long id = asLong(row.get(ModelConstant.ID));
            if (id != null && EmployeeContextEnricher.MANAGING_FIELDS.stream()
                    .map(field -> asLong(row.get(field)))
                    .anyMatch(manager -> manager != null && reports.contains(manager))) {
                departments.add(id);
            }
        }
        return departments;
    }

    private List<Map<String, Object>> departmentsWithAManager() {
        List<String> fields = new ArrayList<>(EmployeeContextEnricher.MANAGING_FIELDS);
        fields.add(ModelConstant.ID);
        Filters managed = Filters.or();
        managed.setChildren(EmployeeContextEnricher.MANAGING_FIELDS.stream()
                .map(field -> Filters.of(field, Operator.IS_SET, null)).toList());
        FlexQuery query = new FlexQuery(fields, managed);
        query.setFilterControl(FilterControl.bypassActiveControl());
        return ContextUtils.withoutPermissionChecks(
                () -> modelService.searchList(ModelConstant.DEPARTMENT_MODEL, query));
    }

    private static Long asLong(Object value) {
        if (value instanceof Number n) return n.longValue();
        if (value instanceof CharSequence cs && !cs.isEmpty()) {
            try {
                return Long.valueOf(cs.toString().trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
