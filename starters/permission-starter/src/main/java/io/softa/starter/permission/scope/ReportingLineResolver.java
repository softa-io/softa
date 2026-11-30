package io.softa.starter.permission.scope;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;

import io.softa.framework.base.constant.RedisConstant;
import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.orm.constant.ModelConstant;
import io.softa.framework.orm.domain.FilterControl;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.service.CacheService;
import io.softa.framework.orm.service.ModelService;

/**
 * Who sits below an employee on the reporting line, at every level — for
 * {@code AllReportsScopeContributor}. Backed by a per-tenant Redis cache of the tenant's reporting line,
 * the same cache-aside as {@link DepartmentIdPathResolver}.
 *
 * <h3>Cache model</h3>
 * The tenant's whole reporting line is cached as one {@code {employeeId → managerId}} map under
 * {@code reporting-line:{tenantId}}: every employee that has a manager, with that manager. A lookup reads
 * the map (from the DB once on a miss), inverts it and walks down from the employee, so a query of a model
 * with an All Reports rule costs no query of its own once the map is cached.
 *
 * <p>The manager is the employee's {@code piEmployeeId}, the field the Direct Reports type filters on
 * ({@code DataScopeType.Builtin.json}). The HR app evicts the map through {@link #evict} whenever a
 * reporting line changes; {@link #CACHE_TTL_SECONDS} is the backstop for a change that commits with no
 * tenant bound to evict against, or one written past the service. A map read before a change and written
 * back after its eviction finds the change's mark moved and removes itself, as the department tree does.
 *
 * <h3>Query semantics</h3>
 * The map is loaded under {@code skipPermissionCheck=true}: the All Reports rule on the queried model is what
 * authorises reading who reports to whom, as the Direct Reports rule reads {@code piEmployeeId} through the
 * join without a scope on Employee of its own. The tenant filter is kept, so a tenant only caches its own
 * reporting line; with no tenant bound nothing is loaded (fail-closed). Every employee whose row exists is
 * on the line, whatever their status, as they are for Direct Reports. A line that loops back on itself
 * (A reports to B, B to A) is walked once round: everyone on the loop is below the caller, nobody twice.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReportingLineResolver {

    static final String MANAGER_FIELD = "piEmployeeId";

    private static final String CACHE_KEY_PREFIX = "reporting-line:";

    /** Changes with every eviction, so a load that overlapped one can tell. Outlives any load. */
    private static final String MARK_KEY_PREFIX = "reporting-line-mark:";

    /** Backstop expiry for the cached line. Reporting-line changes evict eagerly via {@link #evict}. */
    private static final int CACHE_TTL_SECONDS = RedisConstant.FIVE_MINUTES;

    private static final TypeReference<Map<Long, Long>> LINE_TYPE = new TypeReference<>() {};

    private final ModelService<Long> modelService;
    private final CacheService cacheService;

    /**
     * Everyone below {@code employeeId} on the reporting line — direct reports, their reports, and so on down —
     * never the employee themselves. Empty when the employee has no reports, when no tenant is bound or when the
     * line could not be read.
     */
    public Set<Long> allReportsOf(Long employeeId) {
        if (employeeId == null) return Set.of();
        Map<Long, List<Long>> reportsByManager = invert(tenantLine());
        Set<Long> below = new HashSet<>();
        Deque<Long> next = new ArrayDeque<>(reportsByManager.getOrDefault(employeeId, List.of()));
        while (!next.isEmpty()) {
            Long report = next.poll();
            if (report.equals(employeeId) || !below.add(report)) continue;
            next.addAll(reportsByManager.getOrDefault(report, List.of()));
        }
        return below;
    }

    /**
     * Drop the cached reporting line of a tenant; the next lookup reloads it. Public so the HR app's event
     * adapter can evict whenever an employee's manager changes, a manager's reports come or go included.
     */
    public void evict(Long tenantId) {
        if (tenantId == null) return;
        try {
            // Before the clear: a line read from the old rows and written back after the clear finds the mark
            // changed and removes itself (tenantLine).
            cacheService.save(MARK_KEY_PREFIX + tenantId, UUID.randomUUID().toString(), RedisConstant.ONE_HOUR);
        } catch (Throwable t) {
            log.warn("ReportingLineResolver — marking the reporting line of {} changed failed", tenantId, t);
        }
        try {
            cacheService.clear(CACHE_KEY_PREFIX + tenantId);
        } catch (Throwable t) {
            log.warn("ReportingLineResolver — evicting reporting-line:{} failed; TTL will expire it", tenantId, t);
        }
    }

    private static Map<Long, List<Long>> invert(Map<Long, Long> managerByEmployee) {
        Map<Long, List<Long>> reportsByManager = new HashMap<>();
        managerByEmployee.forEach((employee, manager) ->
                reportsByManager.computeIfAbsent(manager, k -> new ArrayList<>()).add(employee));
        return reportsByManager;
    }

    /**
     * The current tenant's {@code {employeeId → managerId}} map, read-through cached in Redis. Empty when no
     * tenant is bound (fail-closed) or the line could not be read; a line that could not be read is not cached.
     */
    private Map<Long, Long> tenantLine() {
        Long tenantId = ContextHolder.existContext() ? ContextHolder.getContext().getTenantId() : null;
        if (tenantId == null) {
            log.debug("ReportingLineResolver — no tenant bound; skipping reporting-line resolution");
            return Map.of();
        }
        String key = CACHE_KEY_PREFIX + tenantId;
        try {
            Map<Long, Long> cached = cacheService.get(key, LINE_TYPE);
            if (cached != null) return cached;
        } catch (Throwable t) {
            log.warn("ReportingLineResolver — Redis read for {} failed; falling back to DB", key, t);
        }
        String mark = lineMark(tenantId);
        Map<Long, Long> line = loadLineFromDb();
        if (line == null) return Map.of();
        try {
            cacheService.save(key, line, CACHE_TTL_SECONDS);
            if (!Objects.equals(mark, lineMark(tenantId))) {
                cacheService.clear(key);
            }
        } catch (Throwable t) {
            log.warn("ReportingLineResolver — Redis write for {} failed; served from DB", key, t);
        }
        return line;
    }

    private String lineMark(Long tenantId) {
        try {
            return cacheService.get(MARK_KEY_PREFIX + tenantId);
        } catch (Throwable t) {
            log.warn("ReportingLineResolver — line mark read for {} failed; continuing", tenantId, t);
            return null;
        }
    }

    /**
     * Load every employee of the current tenant that has a manager, in one query, scope bypassed and tenant
     * filter kept. {@code null} when the read failed, as opposed to a tenant where nobody has a manager.
     */
    private Map<Long, Long> loadLineFromDb() {
        Context ctx = ContextHolder.getContext();
        boolean previous = ctx != null && ctx.isSkipPermissionCheck();
        if (ctx != null) ctx.setSkipPermissionCheck(true);
        try {
            FlexQuery query = new FlexQuery(List.of(ModelConstant.ID, MANAGER_FIELD),
                    new Filters().isSet(MANAGER_FIELD));
            query.setFilterControl(FilterControl.bypassActiveControl());
            List<Map<String, Object>> rows = modelService.searchList(ModelConstant.EMPLOYEE_MODEL, query);
            Map<Long, Long> line = new HashMap<>(rows.size());
            for (Map<String, Object> row : rows) {
                Long id = coerceLong(row.get(ModelConstant.ID));
                Long manager = coerceLong(row.get(MANAGER_FIELD));
                if (id != null && manager != null) {
                    line.put(id, manager);
                }
            }
            return line;
        } catch (Throwable t) {
            log.warn("ReportingLineResolver — reporting-line DB load failed; treating it as empty", t);
            return null;
        } finally {
            if (ctx != null) ctx.setSkipPermissionCheck(previous);
        }
    }

    private static Long coerceLong(Object value) {
        if (value instanceof Number n) return n.longValue();
        if (value instanceof CharSequence cs && !cs.isEmpty()) {
            try {
                return Long.parseLong(cs.toString().trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
