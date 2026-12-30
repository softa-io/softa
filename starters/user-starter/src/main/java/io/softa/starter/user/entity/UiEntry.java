package io.softa.starter.user.entity;

import java.io.Serial;
import lombok.Data;
import lombok.EqualsAndHashCode;
import tools.jackson.databind.JsonNode;

import io.softa.framework.orm.annotation.Field;
import io.softa.framework.orm.annotation.Model;
import io.softa.framework.orm.entity.AuditableModel;
import io.softa.framework.orm.enums.IdStrategy;

/**
 * An entry of the user interface a tenant may hide: a page, a tab, or something only a client shows.
 *
 * <p>The catalogue is the application's, seeded like {@link Navigation} and {@link Permission} and loaded at
 * startup; which entries a tenant hides is its {@link UiEntrySettings}. Hiding takes the entry's navigations and
 * permissions out of what {@code /me/uiContext} answers and out of nothing else: roles keep their grants and
 * the endpoints stay open to whoever holds them.
 *
 * <p>The permissions an entry hides are those registered under {@link #navigationIds}, plus
 * {@link #permissionIds}, less {@link #excludedPermissionIds}. An entry with none of the three is only a code, for
 * a client whose entry asks no permission and goes by {@code hiddenEntries} instead.
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Model(label = "UI Entry", idStrategy = IdStrategy.EXTERNAL_ID, displayName = {"name"}, searchName = {"name"},
        defaultOrder = {"sortOrder"}, description = "An entry of the user interface a tenant may hide")
public class UiEntry extends AuditableModel {

    @Serial
    private static final long serialVersionUID = 1L;

    @Field(label = "ID", length = 128, description = "Entry code: what a tenant's settings store and clients are told")
    private String id;

    @Field(length = 128, description = "Display name on the settings page")
    private String name;

    @Field(length = 256, description = "Where the entry shows")
    private String description;

    @Field(label = "Module ID", length = 64,
            description = "Module the entry belongs to, as plans name it; empty for one that belongs to none")
    private String moduleId;

    @Field(description = "Offered whatever the tenant's plan includes: for an entry the plan does not take away")
    private Boolean ignoresPlan;

    @Field(label = "Navigation IDs",
            description = "Navigations the entry hides (string array): pages and tabs, not the groups above them")
    private JsonNode navigationIds;

    @Field(label = "Permission IDs",
            description = "Permissions the entry hides besides those under its navigations (string array)")
    private JsonNode permissionIds;

    @Field(label = "Excluded Permission IDs",
            description = "Permissions under its navigations the entry leaves alone (string array)")
    private JsonNode excludedPermissionIds;

    @Field(description = "Order on the settings page")
    private Integer sortOrder;
}
