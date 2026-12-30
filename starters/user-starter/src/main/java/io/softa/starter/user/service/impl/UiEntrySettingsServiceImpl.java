package io.softa.starter.user.service.impl;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.context.ContextUtils;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.exception.VersionException;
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

    /** One retry: a second writer in the same instant is rare, a third is not waited for. */
    private static final int WRITE_ATTEMPTS = 2;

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
    public void setVisible(String entryId, boolean visible) {
        if (entryId == null || offeredEntries().stream().noneMatch(e -> e.getId().equals(entryId))) {
            throw new BusinessException("There is no entry {0} to show or hide.", entryId);
        }
        // Each attempt is a statement of its own, not one transaction: the next has to see what the other writer left.
        for (int attempt = 0; attempt < WRITE_ATTEMPTS; attempt++) {
            if (written(entryId, visible)) {
                return;
            }
        }
        throw new BusinessException("The settings were changed by someone else just now. Please try again.");
    }

    /** False when another writer got in between the read and the write. */
    private boolean written(String entryId, boolean visible) {
        Optional<UiEntrySettings> current = current();
        Set<String> before = hiddenIds(current);
        // An entry the catalogue dropped is forgotten along the way.
        Set<String> hidden = before.stream().filter(catalog::contains).collect(Collectors.toCollection(TreeSet::new));
        if (visible) {
            hidden.remove(entryId);
        } else {
            hidden.add(entryId);
        }
        if (current.isPresent() && hidden.equals(before)) {
            return true;
        }
        UiEntrySettings row = new UiEntrySettings();
        row.setHiddenEntryIds(JsonUtils.objectToJsonNode(hidden));
        try {
            if (current.isEmpty()) {
                this.createOne(row);
            } else {
                // The list alone, at the version it was read at: written only if nobody wrote since.
                row.setId(current.get().getId());
                row.setVersion(current.get().getVersion());
                this.updateOne(row);
            }
            return true;
        } catch (VersionException | DuplicateKeyException e) {
            // Changed, or created, by someone else meanwhile.
            return false;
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
