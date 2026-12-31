package io.softa.starter.permission.scope;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.orm.constant.ModelConstant;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.meta.ModelManager;
import io.softa.framework.orm.service.ModelService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The departments the people below an employee manage: as head or as HR partner, whoever they are on the line,
 * read past the caller's own row scope and leaving the caller's context as it was.
 */
@SuppressWarnings("unchecked")
class ReportManagedDepartmentResolverTest {

    private static final long HOLDER = 1L;

    private final ModelService<Long> modelService = mock(ModelService.class);
    private final ReportingLineResolver line = mock(ReportingLineResolver.class);
    private final ReportManagedDepartmentResolver resolver = new ReportManagedDepartmentResolver(modelService, line);
    private MockedStatic<ModelManager> modelManager;

    @BeforeEach
    void setUp() {
        modelManager = Mockito.mockStatic(ModelManager.class);
        modelManager.when(() -> ModelManager.existModel(ModelConstant.DEPARTMENT_MODEL)).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        modelManager.close();
    }

    private Set<Long> managed() {
        Context context = new Context();
        context.setTenantId(9L);
        return ContextHolder.callWith(context, () -> {
            Set<Long> found = resolver.managedByReportsOf(HOLDER);
            assertThat(ContextHolder.getContext().isSkipPermissionCheck()).isFalse();
            return found;
        });
    }

    @Test
    void departmentsHeadedOrPartneredByAnyoneBelow_andNoOthers() {
        when(line.allReportsOf(HOLDER)).thenReturn(Set.of(2L, 3L));
        when(modelService.searchList(eq(ModelConstant.DEPARTMENT_MODEL), any(FlexQuery.class))).thenAnswer(call -> {
            assertThat(ContextHolder.getContext().isSkipPermissionCheck()).isTrue();
            assertThat(ContextHolder.getContext().getTenantId()).isEqualTo(9L);
            return List.of(
                    Map.of("id", 10L, "picEmpId", 2L),
                    Map.of("id", 11L, "picEmpId", 8L, "hrbpEmpId", "3"),
                    Map.of("id", 12L, "picEmpId", 8L, "hrbpEmpId", 9L),
                    // The holder's own: another condition's to name.
                    Map.of("id", 13L, "picEmpId", HOLDER));
        });

        assertThat(managed()).containsExactlyInAnyOrder(10L, 11L);
    }

    @Test
    void departmentsWithEitherManagerAreRead_disabledOnesIncluded() {
        when(line.allReportsOf(HOLDER)).thenReturn(Set.of(2L));

        managed();

        ArgumentCaptor<FlexQuery> query = ArgumentCaptor.forClass(FlexQuery.class);
        verify(modelService).searchList(eq(ModelConstant.DEPARTMENT_MODEL), query.capture());
        assertThat(query.getValue().getFields()).containsExactlyInAnyOrder("id", "picEmpId", "hrbpEmpId");
        assertThat(query.getValue().getFilters().toString()).contains("picEmpId", "hrbpEmpId", "OR", "IS SET");
        assertThat(query.getValue().getFilterControl()).isNotNull();
    }

    @Test
    void withoutReportsOrAnEmployee_noDepartmentIsRead() {
        when(line.allReportsOf(HOLDER)).thenReturn(Set.of());

        assertThat(managed()).isEmpty();
        assertThat(resolver.managedByReportsOf(null)).isEmpty();
        verify(modelService, never()).searchList(anyString(), any(FlexQuery.class));
    }
}
