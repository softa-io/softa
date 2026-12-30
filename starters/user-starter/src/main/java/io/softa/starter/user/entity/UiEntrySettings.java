package io.softa.starter.user.entity;

import java.io.Serial;
import lombok.Data;
import lombok.EqualsAndHashCode;
import tools.jackson.databind.JsonNode;

import io.softa.framework.orm.annotation.Field;
import io.softa.framework.orm.annotation.Index;
import io.softa.framework.orm.annotation.Model;
import io.softa.framework.orm.entity.AuditableModel;
import io.softa.framework.orm.enums.IdStrategy;

/**
 * Which {@link UiEntry entries} a tenant hides, from everyone in it. One row per tenant; a tenant without one
 * hides nothing.
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Model(label = "UI Entry Settings", idStrategy = IdStrategy.DISTRIBUTED_LONG, multiTenant = true, versionLock = true,
        description = "Which user interface entries this tenant hides")
@Index(indexName = "uk_ui_entry_settings_tenant", fields = {"tenantId"}, unique = true)
public class UiEntrySettings extends AuditableModel {

    @Serial
    private static final long serialVersionUID = 1L;

    @Field(label = "ID")
    private Long id;

    @Field(label = "Tenant ID")
    private Long tenantId;

    @Field(label = "Hidden Entry IDs", description = "Entries hidden (string array of UiEntry ids)")
    private JsonNode hiddenEntryIds;

    @Field(description = "Optimistic-lock version: two administrators changing the row at once do not undo each other")
    private Long version;
}
