package io.softa.starter.permission.scope;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import tools.jackson.core.type.TypeReference;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.service.CacheService;
import io.softa.framework.orm.service.ModelService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Who sits below an employee, at every level, from the tenant's reporting line — and the cache-aside it is
 * read through, the same one the department tree uses.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
class ReportingLineResolverTest {

    private static final long TENANT = 9L;
    private static final String KEY = "reporting-line:9";

    private ModelService modelService;
    private CacheService cacheService;
    private ReportingLineResolver resolver;

    @BeforeEach
    void setUp() {
        modelService = mock(ModelService.class);
        cacheService = mock(CacheService.class);
        resolver = new ReportingLineResolver(modelService, cacheService);
    }

    private static Context tenantCtx() {
        Context ctx = new Context();
        ctx.setTenantId(TENANT);
        return ctx;
    }

    /** The cached line, employee → manager. */
    private void line(Map<Long, Long> managerByEmployee) {
        doReturn(managerByEmployee).when(cacheService).get(eq(KEY), any(TypeReference.class));
    }

    private Set<Long> below(long employee) {
        return ContextHolder.callWith(tenantCtx(), () -> resolver.allReportsOf(employee));
    }

    @Test
    void everyLevelBelow_isReached_andNothingBesideOrAbove() {
        // 1 ← 2 ← 4 ← 6, 1 ← 3; 5 reports to 7, beside the line.
        line(Map.of(2L, 1L, 3L, 1L, 4L, 2L, 6L, 4L, 5L, 7L));

        assertThat(below(1)).containsExactlyInAnyOrder(2L, 3L, 4L, 6L);
        assertThat(below(2)).containsExactlyInAnyOrder(4L, 6L);
        assertThat(below(6)).isEmpty();
    }

    @Test
    void aLineThatLoopsBack_isWalkedOnceRound_withoutTheCallerThemselves() {
        // 1 ← 2 ← 3 ← 1: a loop someone wrote, one step at a time.
        line(Map.of(2L, 1L, 3L, 2L, 1L, 3L));

        assertThat(below(1)).containsExactlyInAnyOrder(2L, 3L);
    }

    @Test
    void aCacheMiss_loadsTheLineOnce_andCachesIt() {
        when(modelService.searchList(eq("Employee"), any(FlexQuery.class)))
                .thenReturn(List.of(Map.of("id", 2L, "piEmployeeId", 1L), Map.of("id", 3L, "piEmployeeId", 2L)));

        assertThat(below(1)).containsExactlyInAnyOrder(2L, 3L);
        verify(cacheService).save(eq(KEY), eq(Map.of(2L, 1L, 3L, 2L)), anyInt());
    }

    @Test
    void aLineReadBeforeAnEviction_removesItselfAfterTheWriteBack() {
        when(cacheService.get("reporting-line-mark:" + TENANT)).thenReturn("before", "after");
        when(modelService.searchList(eq("Employee"), any(FlexQuery.class)))
                .thenReturn(List.of(Map.of("id", 2L, "piEmployeeId", 1L)));

        below(1);

        verify(cacheService).save(eq(KEY), any(), anyInt());
        verify(cacheService).clear(KEY);
    }

    @Test
    void aLineThatCouldNotBeRead_reachesNobody_andIsNotCached() {
        when(modelService.searchList(eq("Employee"), any(FlexQuery.class))).thenThrow(new IllegalStateException());

        assertThat(below(1)).isEmpty();
        verify(cacheService, never()).save(eq(KEY), any(), anyInt());
    }

    @Test
    void anEviction_movesTheMarkBeforeClearingTheLine() {
        resolver.evict(TENANT);

        InOrder order = inOrder(cacheService);
        order.verify(cacheService).save(eq("reporting-line-mark:" + TENANT), any(), anyInt());
        order.verify(cacheService).clear(KEY);
    }

    @Test
    void noTenantBound_reachesNobody_withoutReadingAnything() {
        assertThat(resolver.allReportsOf(1L)).isEmpty();
        verify(modelService, never()).searchList(any(), any(FlexQuery.class));
        verify(cacheService, never()).get(any(), any(TypeReference.class));
    }
}
