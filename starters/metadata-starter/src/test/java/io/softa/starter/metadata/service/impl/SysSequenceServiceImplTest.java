package io.softa.starter.metadata.service.impl;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.orm.jdbc.JdbcProxy;
import io.softa.framework.orm.jdbc.database.SqlParams;
import io.softa.framework.orm.service.CacheService;
import io.softa.framework.orm.service.ModelService;
import io.softa.starter.metadata.entity.SysSequence;
import io.softa.starter.metadata.sequence.SequenceCodeOccupancy;
import io.softa.starter.metadata.sequence.TemplateRenderer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Changing the start value restarts numbering from it; any other edit leaves the counter alone. */
class SysSequenceServiceImplTest {

    private final JdbcProxy jdbcProxy = mock(JdbcProxy.class);
    private final SequenceCodeOccupancy occupancy = mock(SequenceCodeOccupancy.class);
    @SuppressWarnings("unchecked")
    private final ModelService<Long> modelService = mock(ModelService.class);
    private final SysSequenceServiceImpl service =
            new SysSequenceServiceImpl(mock(CacheService.class), jdbcProxy, new TemplateRenderer(), occupancy);

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "modelService", modelService);
        ReflectionTestUtils.setField(service, "modelName", "SysSequence");
        stored("{seq:4}");
        when(modelService.updateOne(anyString(), anyMap())).thenReturn(true);
        when(occupancy.taken(anyString(), anyCollection())).thenReturn(Set.of());
    }

    private void stored(String template) {
        Map<String, Object> row = Map.of("id", 1L, "code", "Employee.code", "template", template,
                "startValue", 1000000L, "incrementStep", 1);
        when(modelService.getById(eq("SysSequence"), eq(1L), anyCollection())).thenReturn(Optional.of(row));
    }

    private static SysSequence patch(Long startValue) {
        SysSequence patch = new SysSequence();
        patch.setId(1L);
        patch.setStartValue(startValue);
        return patch;
    }

    @Test
    void aChangedStartValueRestartsTheCounterOfThatRow() {
        service.updateOne(patch(1001L));

        ArgumentCaptor<SqlParams> sql = ArgumentCaptor.forClass(SqlParams.class);
        verify(jdbcProxy).update(eq("SysSequence"), sql.capture());
        assertThat(sql.getValue().getSql()).isEqualTo(SysSequenceServiceImpl.SQL_RESTART);
        assertThat(sql.getValue().getArgs()).isEqualTo(List.of(1L));
    }

    @Test
    void aSaveThatKeepsTheStartValueLeavesTheCounter() {
        service.updateOne(patch(1000000L));
        service.updateOne(patch(null));

        verify(jdbcProxy, never()).update(any(), any(SqlParams.class));
    }

    @Test
    void aStartValueWithOnlyUsedCodesAheadIsRefused() {
        when(occupancy.taken(anyString(), anyCollection()))
                .thenAnswer(inv -> new HashSet<>(inv.<Collection<String>>getArgument(1)));

        assertThatThrownBy(() -> service.updateOne(patch(1001L)))
                .isInstanceOf(BusinessException.class).hasMessageContaining("Start Value 1001 can't be used");
        verify(jdbcProxy, never()).update(any(), any(SqlParams.class));
    }

    @Test
    void usedCodesWithAFreeOneWithinReachAreSkippedLater() {
        // 1001 … 2000 in use, 2001 free: the last number an allocation still reaches.
        when(occupancy.taken(anyString(), anyCollection())).thenAnswer(inv -> {
            Set<String> hit = new HashSet<>(inv.<Collection<String>>getArgument(1));
            hit.remove("2001");
            return hit;
        });

        service.updateOne(patch(1001L));

        verify(jdbcProxy, times(1)).update(eq("SysSequence"), any(SqlParams.class));
    }

    @Test
    void aTemplateWithTheCompanyIsNotProbed() {
        stored("{companyAbbr}{seq:4}");

        service.updateOne(patch(1001L));

        verify(occupancy, never()).taken(anyString(), anyCollection());
        verify(jdbcProxy).update(eq("SysSequence"), any(SqlParams.class));
    }
}
