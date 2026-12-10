package io.softa.starter.metadata.service.impl;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import io.softa.framework.base.constant.RedisConstant;
import io.softa.framework.base.config.SystemConfig;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.jdbc.JdbcProxy;
import io.softa.framework.orm.jdbc.database.SqlParams;
import io.softa.framework.orm.sequence.exception.SequenceNotFoundException;
import io.softa.framework.orm.service.CacheService;
import io.softa.framework.orm.service.impl.EntityServiceImpl;
import io.softa.starter.metadata.entity.SysSequence;
import io.softa.starter.metadata.sequence.SequenceCodeOccupancy;
import io.softa.starter.metadata.sequence.TemplateRenderer;
import io.softa.starter.metadata.service.SysSequenceService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Plain {@link EntityServiceImpl} for {@link SysSequence}. Cache eviction
 * is handled inline in service mutation methods, following the same direct
 * clear pattern used by other modules.
 *
 * <p>An update that changes the start value restarts numbering from it: the counter is set so that
 * the next number is the new start value. Only an edit made through this service does so — a seed
 * re-load writes through {@code ModelService} and leaves a live counter where it is.
 */
@Service
@RequiredArgsConstructor
public class SysSequenceServiceImpl extends EntityServiceImpl<SysSequence, Long>
        implements SysSequenceService {

    /**
     * Computed from the row just written, and independent of the cached config. A counter never used
     * (null key) is left alone: it starts at the start value anyway.
     */
    static final String SQL_RESTART = """
            UPDATE sys_sequence
            SET current_value = start_value - increment_step
            WHERE id = ?
              AND last_reset_key IS NOT NULL
            """;

    /** How many numbers one occupancy lookup covers. */
    private static final int PROBE_CHUNK = 100;

    private final CacheService cacheService;
    private final JdbcProxy jdbcProxy;
    private final TemplateRenderer templateRenderer;
    private final SequenceCodeOccupancy sequenceCodeOccupancy;

    @Override
    public Long createOne(SysSequence entity) {
        Long id = super.createOne(entity);
        evictByEntity(entity);
        return id;
    }

    @Override
    public List<Long> createList(List<SysSequence> entities) {
        List<Long> ids = super.createList(entities);
        Set<String> evicted = new HashSet<>();
        if (entities != null) {
            for (SysSequence entity : entities) {
                evictByEntity(entity, evicted);
            }
        }
        return ids;
    }

    @Override
    @Transactional
    public boolean updateOne(SysSequence entity) {
        Long id = entity == null ? null : entity.getId();
        SysSequence before = id == null ? null : super.getById(id).orElse(null);
        boolean updated = super.updateOne(entity);
        if (updated) {
            restartIfMoved(before, entity);
            afterCommit(() -> evictByEntity(before));
        }
        return updated;
    }

    @Override
    @Transactional
    public boolean updateOne(SysSequence entity, boolean ignoreNull) {
        Long id = entity == null ? null : entity.getId();
        SysSequence before = id == null ? null : super.getById(id).orElse(null);
        boolean updated = super.updateOne(entity, ignoreNull);
        if (updated) {
            restartIfMoved(before, entity);
            afterCommit(() -> evictByEntity(before));
        }
        return updated;
    }

    @Override
    @Transactional
    public boolean updateList(List<SysSequence> entities) {
        Map<Long, SysSequence> beforeById = new HashMap<>();
        if (entities != null) {
            List<Long> ids = new ArrayList<>(entities.size());
            for (SysSequence entity : entities) {
                Long id = entity == null ? null : entity.getId();
                if (id != null) {
                    ids.add(id);
                }
            }
            if (!ids.isEmpty()) {
                for (SysSequence row : super.getByIds(ids)) {
                    if (row != null && row.getId() != null) {
                        beforeById.put(row.getId(), row);
                    }
                }
            }
        }
        boolean updated = super.updateList(entities);
        if (updated) {
            Set<String> evicted = new HashSet<>();
            if (entities != null) {
                for (SysSequence after : entities) {
                    Long id = after == null ? null : after.getId();
                    SysSequence before = id == null ? null : beforeById.get(id);
                    restartIfMoved(before, after);
                    afterCommit(() -> evictByEntity(before, evicted));
                }
            }
        }
        return updated;
    }

    /** Restart numbering from the start value when this update changed it; refuse one that could not number anything. */
    private void restartIfMoved(SysSequence before, SysSequence patch) {
        if (before == null || patch.getStartValue() == null
                || Objects.equals(before.getStartValue(), patch.getStartValue())) {
            return;
        }
        String template = patch.getTemplate() == null ? before.getTemplate() : patch.getTemplate();
        int step = patch.getIncrementStep() == null ? before.getIncrementStep() : patch.getIncrementStep();
        refuseUsedUpRange(before.getCode(), template, patch.getStartValue(), step);
        SqlParams restart = new SqlParams(SQL_RESTART);
        restart.addArgValue(before.getId());
        jdbcProxy.update(modelName, restart);
    }

    /**
     * An allocation gives up after skipping {@link SequenceServiceImpl#MAX_SKIPPED} codes in use, so a
     * start value with more than that ahead of it would fail every new record. Say so on the save that
     * sets it. Not judged with {@code {companyAbbr}}: which codes are ahead depends on the record's company.
     */
    private void refuseUsedUpRange(String code, String template, long startValue, int step) {
        if (TemplateRenderer.usesCompanyAbbr(template)) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        for (int from = 0; from <= SequenceServiceImpl.MAX_SKIPPED; from += PROBE_CHUNK) {
            Set<String> candidates = new HashSet<>();
            int to = Math.min(from + PROBE_CHUNK, SequenceServiceImpl.MAX_SKIPPED + 1);
            for (int i = from; i < to; i++) {
                candidates.add(templateRenderer.render(template, startValue + (long) i * step, now, code));
            }
            if (sequenceCodeOccupancy.taken(code, candidates).size() < candidates.size()) {
                return;
            }
        }
        throw new BusinessException("Start Value " + startValue + " can't be used: the next "
                + SequenceServiceImpl.MAX_SKIPPED + " numbers are already taken. Enter a higher number.");
    }

    /** Evicting before the commit would let a concurrent read cache the old row again. */
    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }

    @Override
    public boolean deleteById(Long id) {
        SysSequence before = id == null ? null : super.getById(id).orElse(null);
        boolean deleted = super.deleteById(id);
        if (deleted) {
            evictByEntity(before);
        }
        return deleted;
    }

    @Override
    public boolean deleteByIds(List<Long> ids) {
        List<SysSequence> rows = ids == null || ids.isEmpty()
                ? List.of()
                : super.searchList(new Filters().in(SysSequence::getId, ids));
        boolean deleted = super.deleteByIds(ids);
        if (deleted) {
            Set<String> evicted = new HashSet<>();
            for (SysSequence row : rows) {
                evictByEntity(row, evicted);
            }
        }
        return deleted;
    }

    @Override
    public SysSequence loadConfigByCode(String code) {
        Long tenantId = ContextHolder.getContext().getTenantId();
        String key = cacheKey(tenantId, code);
        SysSequence cached = cacheService.get(key, SysSequence.class);
        if (cached != null) {
            return cached;
        }

        FlexQuery q = new FlexQuery(new Filters().eq(SysSequence::getCode, code));
        SysSequence row = super.searchOne(q).orElseThrow(() -> new SequenceNotFoundException(code));
        cacheService.save(key, row, RedisConstant.FIVE_MINUTES);
        return row;
    }

    @Override
    public void evictConfigCache(Long tenantId, String code) {
        if (code == null || code.isBlank()) {
            return;
        }
        if (SystemConfig.env.isEnableMultiTenancy() && tenantId == null) {
            return;
        }
        cacheService.clear(cacheKey(tenantId, code.trim()));
    }

    private void evictByEntity(SysSequence row) {
        evictByEntity(row, null);
    }

    private void evictByEntity(SysSequence row, Set<String> evicted) {
        String key = cacheKeyOf(row);
        if (key == null) {
            return;
        }
        if (evicted != null && !evicted.add(key)) {
            return;
        }
        try {
            cacheService.clear(key);
        } catch (Exception ignored) {
            // Keep mutation flow unaffected by cache cleanup failures.
        }
    }

    private static String cacheKeyOf(SysSequence row) {
        if (row == null || row.getCode() == null) {
            return null;
        }
        if (SystemConfig.env.isEnableMultiTenancy() && row.getTenantId() == null) {
            return null;
        }
        String code = row.getCode().trim();
        if (code.isEmpty()) {
            return null;
        }
        return cacheKey(row.getTenantId(), code);
    }

    private static String cacheKey(Long tenantId, String code) {
        return RedisConstant.SEQUENCE_CONFIG
                + (SystemConfig.env.isEnableMultiTenancy() ? tenantId + ":" : "")
                + code;
    }
}
