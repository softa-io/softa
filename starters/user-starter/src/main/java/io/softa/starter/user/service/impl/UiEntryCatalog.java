package io.softa.starter.user.service.impl;

import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.stereotype.Component;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.domain.Orders;
import io.softa.framework.orm.service.ModelService;
import io.softa.framework.orm.startup.StartupSnapshot;
import io.softa.starter.user.dto.HiddenUiEntries;
import io.softa.starter.user.entity.Permission;
import io.softa.starter.user.entity.UiEntry;
import io.softa.starter.user.util.JsonArrayUtils;

/**
 * The entries a tenant may hide, each with the navigations and permissions it hides — a {@link StartupSnapshot}:
 * the catalogue and the permissions it is worked out from change only at startup.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class UiEntryCatalog implements StartupSnapshot {

    private record Entry(UiEntry row, Set<String> navigationIds, Set<String> permissionIds) {
    }

    private final ModelService<?> modelService;

    /** Entry id → entry, in display order; null until built. */
    private volatile Map<String, Entry> snapshot;

    @Override
    public Set<String> sourceModels() {
        return Set.of("UiEntry", "Permission");
    }

    @Override
    public void build() {
        List<UiEntry> rows = modelService.searchList("UiEntry",
                new FlexQuery().orderBy(Orders.ofAsc(UiEntry::getSortOrder)), UiEntry.class);
        Map<String, Entry> fresh = new LinkedHashMap<>();
        if (!rows.isEmpty()) {
            Map<String, Set<String>> permissionsOf = new HashMap<>();
            for (Permission p : modelService.searchList("Permission",
                    new FlexQuery(List.of("id", "navigationId")), Permission.class)) {
                permissionsOf.computeIfAbsent(p.getNavigationId(), k -> new HashSet<>()).add(p.getId());
            }
            for (UiEntry row : rows) {
                Set<String> navigations = JsonArrayUtils.toStringSet(row.getNavigationIds());
                Set<String> permissions = JsonArrayUtils.toStringSet(row.getPermissionIds());
                navigations.forEach(nav -> permissions.addAll(permissionsOf.getOrDefault(nav, Set.of())));
                permissions.removeAll(JsonArrayUtils.toStringSet(row.getExcludedPermissionIds()));
                fresh.put(row.getId(), new Entry(row, Set.copyOf(navigations), Set.copyOf(permissions)));
            }
        }
        this.snapshot = fresh;
        log.info("UiEntryCatalog loaded {} entries", fresh.size());
    }

    private Map<String, Entry> built() {
        Map<String, Entry> built = snapshot;
        if (built == null) {
            throw new IllegalStateException("UiEntryCatalog is read before it is built: it is built at startup, "
                    + "once the seed files the build owns have loaded, and nothing may ask it before.");
        }
        return built;
    }

    /** Every entry, in display order. */
    public List<UiEntry> entries() {
        return built().values().stream().map(Entry::row).toList();
    }

    public boolean contains(String entryId) {
        return built().containsKey(entryId);
    }

    /** What hiding these entries takes away; an id the catalogue does not have takes nothing. */
    public HiddenUiEntries hiding(Collection<String> entryIds) {
        Set<String> ids = new HashSet<>();
        Set<String> navigations = new HashSet<>();
        Set<String> permissions = new HashSet<>();
        for (String id : entryIds) {
            Entry entry = built().get(id);
            if (entry != null) {
                ids.add(id);
                navigations.addAll(entry.navigationIds());
                permissions.addAll(entry.permissionIds());
            }
        }
        return ids.isEmpty() ? HiddenUiEntries.NONE : new HiddenUiEntries(ids, navigations, permissions);
    }
}
