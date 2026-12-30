package io.softa.starter.user.service.impl;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.context.ContextUtils;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.utils.JsonUtils;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.service.EntitlementService;
import io.softa.framework.orm.service.impl.EntityServiceImpl;
import io.softa.starter.user.dto.HiddenUiEntries;
import io.softa.starter.user.dto.UiEntryView;
import io.softa.starter.user.entity.UiEntry;
import io.softa.starter.user.entity.UiEntrySettings;
import io.softa.starter.user.service.UiEntrySettingsService;
import io.softa.starter.user.util.JsonArrayUtils;

@Service
public class UiEntrySettingsServiceImpl extends EntityServiceImpl<UiEntrySettings, Long>
        implements UiEntrySettingsService {

    @Autowired
    private UiEntryCatalog catalog;

    /** Absent without tenant-starter: every entry is then offered. */
    @Autowired
    private ObjectProvider<EntitlementService> entitlementServiceProvider;

    @Override
    public HiddenUiEntries hidden() {
        // An application that declares no entries has nothing to look up.
        return catalog.entries().isEmpty() ? HiddenUiEntries.NONE : catalog.hiding(hiddenIds(current()));
    }

    @Override
    public List<UiEntryView> offered() {
        Set<String> hidden = hiddenIds(current());
        return offeredEntries().stream()
                .map(e -> new UiEntryView(e.getId(), e.getName(), e.getDescription(), e.getModuleId(),
                        !hidden.contains(e.getId())))
                .toList();
    }

    @Override
    @Transactional
    public void save(Set<String> hiddenEntryIds) {
        if (hiddenEntryIds == null) {
            throw new BusinessException("Say which entries to hide; an empty list shows them all.");
        }
        Set<String> offered = offeredEntries().stream().map(UiEntry::getId).collect(Collectors.toSet());
        for (String id : hiddenEntryIds) {
            if (!offered.contains(id)) {
                throw new BusinessException("There is no entry {0} to hide.", id);
            }
        }
        Optional<UiEntrySettings> current = current();
        Set<String> hidden = new TreeSet<>(hiddenEntryIds);
        hiddenIds(current).stream().filter(id -> catalog.contains(id) && !offered.contains(id)).forEach(hidden::add);

        UiEntrySettings row = current.orElseGet(UiEntrySettings::new);
        row.setHiddenEntryIds(JsonUtils.objectToJsonNode(hidden));
        if (row.getId() == null) {
            this.createOne(row);
        } else {
            this.updateOne(row);
        }
    }

    private List<UiEntry> offeredEntries() {
        EntitlementService entitlement = entitlementServiceProvider.getIfAvailable();
        if (entitlement == null) {
            return catalog.entries();
        }
        Set<String> modules = entitlement.entitledModules(ContextHolder.getContext().getTenantId());
        return catalog.entries().stream()
                .filter(e -> Boolean.TRUE.equals(e.getIgnoresPlan()) || e.getModuleId() == null
                        || (modules != null && modules.contains(e.getModuleId())))
                .toList();
    }

    /**
     * The tenant's row, read past the caller's row scope: it applies to everyone in the tenant, and hardly anyone
     * holds a scope for it. The tenant filter is the framework's.
     */
    private Optional<UiEntrySettings> current() {
        return ContextUtils.withoutPermissionChecks(() -> this.searchList(new Filters())).stream().findFirst();
    }

    private static Set<String> hiddenIds(Optional<UiEntrySettings> row) {
        return row.map(r -> JsonArrayUtils.toStringSet(r.getHiddenEntryIds())).orElseGet(Set::of);
    }
}
