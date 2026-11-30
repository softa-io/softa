package io.softa.starter.permission.scope.contributor;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.context.EmpInfo;
import io.softa.framework.orm.domain.FilterUnit;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.enums.FieldType;
import io.softa.framework.orm.meta.MetaField;
import io.softa.framework.orm.meta.ModelManager;
import io.softa.starter.permission.scope.ReportingLineResolver;
import io.softa.starter.permission.spi.ScopeRule;
import io.softa.starter.permission.spi.ScopeType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * An All Reports rule reaches the rows of everyone below the holder, at every level: the employees themselves
 * by id, and the records that belong to them by {@code employeeId}.
 */
class AllReportsScopeContributorTest {

    private static final long HOLDER = 1L;

    private final ReportingLineResolver reportingLine = mock(ReportingLineResolver.class);
    private final AllReportsScopeContributor contributor = new AllReportsScopeContributor(reportingLine);

    private static Context holderCtx(Long employeeId) {
        Context ctx = new Context();
        ctx.setTenantId(9L);
        if (employeeId != null) {
            EmpInfo info = new EmpInfo();
            info.setEmpId(employeeId);
            ctx.setEmpInfo(info);
        }
        return ctx;
    }

    private static MetaField toOne(String relatedModel) {
        MetaField f = mock(MetaField.class);
        when(f.getFieldType()).thenReturn(FieldType.MANY_TO_ONE);
        when(f.getRelatedModel()).thenReturn(relatedModel);
        return f;
    }

    private Filters compile(Long holder, String model) {
        return ContextHolder.callWith(holderCtx(holder), () -> contributor.compile(rule(), model));
    }

    private static ScopeRule rule() {
        ScopeRule rule = new ScopeRule();
        rule.setScopeType(ScopeType.ALL_REPORTS);
        return rule;
    }

    private static void assertIdsIn(Filters f, String field, Set<Long> ids) {
        FilterUnit unit = f.getFilterUnit();
        assertThat(unit.getField()).isEqualTo(field);
        assertThat((List<Long>) unit.getValue()).containsExactlyInAnyOrderElementsOf(ids);
    }

    @Test
    void onEmployee_theRuleIsTheReportsThemselves() {
        when(reportingLine.allReportsOf(HOLDER)).thenReturn(Set.of(2L, 4L, 6L));

        assertIdsIn(compile(HOLDER, "Employee"), "id", Set.of(2L, 4L, 6L));
    }

    @Test
    void onARecordBelongingToAnEmployee_theRuleIsTheirRecords() {
        when(reportingLine.allReportsOf(HOLDER)).thenReturn(Set.of(2L, 4L));
        MetaField owner = toOne("Employee");
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            mm.when(() -> ModelManager.getModelFieldOrNull("LeaveRequest", "employeeId")).thenReturn(owner);

            assertIdsIn(compile(HOLDER, "LeaveRequest"), "employeeId", Set.of(2L, 4L));
        }
    }

    @Test
    void aHolderWithNobodyBelow_reachesNoRows() {
        when(reportingLine.allReportsOf(HOLDER)).thenReturn(Set.of());

        assertThat(Filters.isEmpty(compile(HOLDER, "Employee"))).isTrue();
    }

    @Test
    void aHolderWhoIsNoEmployee_reachesNoRows_withoutReadingTheLine() {
        assertThat(Filters.isEmpty(compile(null, "Employee"))).isTrue();
        verifyNoInteractions(reportingLine);
    }

    @Test
    void aModelWhoseEmployeeIdPointsElsewhere_reachesNoRows() {
        MetaField elsewhere = toOne("Candidate");
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            mm.when(() -> ModelManager.getModelFieldOrNull("Interview", "employeeId")).thenReturn(elsewhere);

            assertThat(Filters.isEmpty(compile(HOLDER, "Interview"))).isTrue();
        }
        verifyNoInteractions(reportingLine);
    }
}
