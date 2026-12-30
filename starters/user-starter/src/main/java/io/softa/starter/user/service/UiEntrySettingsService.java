package io.softa.starter.user.service;

import java.util.List;
import java.util.Set;

import io.softa.framework.orm.service.EntityService;
import io.softa.starter.user.dto.HiddenUiEntries;
import io.softa.starter.user.dto.UiEntryView;
import io.softa.starter.user.entity.UiEntrySettings;

/** Which user interface entries the current tenant hides. */
public interface UiEntrySettingsService extends EntityService<UiEntrySettings, Long> {

    /** What the tenant's hidden entries take out of the interface. */
    HiddenUiEntries hidden();

    /** The entries the tenant may hide, in order: those of its plan's modules, and those that ignore the plan. */
    List<UiEntryView> offered();

    /**
     * Hide exactly these of the {@link #offered} entries. A hidden entry the plan no longer offers stays hidden,
     * since whoever saves cannot see it: it applies again when the plan does.
     *
     * @throws io.softa.framework.base.exception.BusinessException for an entry not offered
     */
    void save(Set<String> hiddenEntryIds);
}
