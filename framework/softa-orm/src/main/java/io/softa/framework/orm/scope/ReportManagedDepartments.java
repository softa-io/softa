package io.softa.framework.orm.scope;

import java.util.Set;

/**
 * Which departments the people below an employee on the reporting line manage, for the
 * {@link DepartmentGrantRules#TYPE_REPORTS_MANAGED_DEPARTMENTS} condition of a department grant. A contract here
 * because the side that authors a grant and the side that enforces it both need the answer and do not depend on
 * each other; an application without an implementation leaves the condition contributing nothing.
 */
@FunctionalInterface
public interface ReportManagedDepartments {

    /**
     * The departments managed by anyone below {@code employeeId}, at every level; the roots only, without what is
     * under them. Empty for a null employee, one with no reports, or reports who manage nothing.
     */
    Set<Long> managedByReportsOf(Long employeeId);
}
