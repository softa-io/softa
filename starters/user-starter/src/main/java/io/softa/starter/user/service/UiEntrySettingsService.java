package io.softa.starter.user.service;

import java.util.List;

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
     * Show or hide one of the {@link #offered} entries, leaving the others as they are: those another
     * administrator changes at the same moment, and a hidden one the plan no longer offers, which applies again
     * when the plan does.
     *
     * @throws io.softa.framework.base.exception.BusinessException for an entry not offered, or when the row keeps
     *                                                              changing under the write
     */
    void setVisible(String entryId, boolean visible);
}
