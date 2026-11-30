package io.softa.starter.permission.scope.contributor;

import java.util.List;
import java.util.Set;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.context.EmpInfo;
import io.softa.framework.orm.constant.ModelConstant;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.enums.FieldType;
import io.softa.framework.orm.meta.MetaField;
import io.softa.framework.orm.meta.ModelManager;
import io.softa.starter.permission.scope.ReportingLineResolver;
import io.softa.starter.permission.spi.ScopeContributor;
import io.softa.starter.permission.spi.ScopeRule;
import io.softa.starter.permission.spi.ScopeType;

/**
 * {@link ScopeType#ALL_REPORTS} — the rows of everyone below the caller on the reporting line, at every
 * level. Direct Reports stops at the first level ({@code piEmployeeId = the caller}); this one follows the
 * line all the way down, through {@link ReportingLineResolver}.
 *
 * <p>The people are resolved in the application layer and the rule compiles to their ids: {@code id IN (...)}
 * on {@code Employee} itself, {@code employeeId IN (...)} on a model whose records belong to an employee. A
 * caller with no employee, or with nobody below them, contributes no rows. Applicability is the
 * {@code DataScopeType} row's {@code applicableFields}, which a model can meet with an {@code employeeId} that
 * does not point at Employee: on such a model the rule reaches no rows, and says so in the log.
 */
@Slf4j
@Component
public class AllReportsScopeContributor implements ScopeContributor {

    private static final String EMPLOYEE_MODEL = ModelConstant.EMPLOYEE_MODEL;
    private static final String EMPLOYEE_FIELD = ModelConstant.EMPLOYEE_FIELD;

    private final ReportingLineResolver reportingLine;

    public AllReportsScopeContributor(ReportingLineResolver reportingLine) {
        this.reportingLine = reportingLine;
    }

    @Override
    public ScopeType scopeType() {
        return ScopeType.ALL_REPORTS;
    }

    @Override
    public Filters compile(ScopeRule rule, String modelName) {
        String column = anchorOf(modelName);
        if (column == null) {
            log.warn("ALL_REPORTS on model '{}', whose records belong to no employee (neither {} nor a to-one {} "
                    + "onto it); the rule reaches no rows", modelName, EMPLOYEE_MODEL, EMPLOYEE_FIELD);
            return new Filters();
        }
        EmpInfo info = ContextHolder.getContext().getEmpInfo();
        Long employeeId = info == null ? null : info.getEmpId();
        if (employeeId == null) return new Filters();
        Set<Long> reports = reportingLine.allReportsOf(employeeId);
        return reports.isEmpty() ? new Filters() : new Filters().in(column, List.copyOf(reports));
    }

    /**
     * The column holding the employee a row is about: the id on Employee, {@code employeeId} elsewhere; null on
     * a model whose records belong to no employee.
     */
    private static String anchorOf(String modelName) {
        if (EMPLOYEE_MODEL.equals(modelName)) {
            return ModelConstant.ID;
        }
        MetaField owner = ModelManager.getModelFieldOrNull(modelName, EMPLOYEE_FIELD);
        if (owner != null && FieldType.TO_ONE_TYPES.contains(owner.getFieldType())
                && EMPLOYEE_MODEL.equals(owner.getRelatedModel())) {
            return EMPLOYEE_FIELD;
        }
        return null;
    }
}
