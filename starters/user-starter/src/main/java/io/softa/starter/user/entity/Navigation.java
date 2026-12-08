package io.softa.starter.user.entity;

import java.io.Serial;
import java.util.List;
import lombok.Data;
import lombok.EqualsAndHashCode;

import io.softa.framework.orm.annotation.Field;
import io.softa.framework.orm.annotation.Index;
import io.softa.framework.orm.annotation.Model;
import io.softa.framework.orm.entity.AuditableModel;
import io.softa.framework.orm.enums.FieldType;
import io.softa.framework.orm.enums.IdStrategy;
import io.softa.starter.user.enums.NavigationType;

/**
 * Navigation node — sidebar / route entry registered by dev's manifest.
 * Forms a tree via parentId; type ∈ GROUP / MENU / BUTTON / TAB.
 * Loaded from data-system/navigation.json at startup.
 *
 * <p><b>Metadata note:</b> these annotations are reconciled only where the app's {@code scanner-scope} names
 * this package ({@code io.softa.starter.user.entity}); elsewhere the authoritative metadata is the live
 * {@code sys_*} rows, and a field added here — {@code moduleId} — needs its column and {@code sys_field} row
 * added the way that deployment adds catalog columns. Until it has them the plan gate reads every navigation
 * by its id's first segment, and a navigation seed that carries the field is refused.
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Model(idStrategy = IdStrategy.EXTERNAL_ID, displayName = {"name"}, searchName = {"name"}, defaultOrder = {"parentId", "sortOrder"})
@Index(indexName = "idx_navigation_parent", fields = {"parentId"})
public class Navigation extends AuditableModel {

    @Serial
    private static final long serialVersionUID = 1L;

    @Field(label = "ID", length = 128, description = "Navigation ID, business-named (e.g. core-hr.employee.employee)")
    private String id;

    @Field(label = "Parent ID", fieldType = FieldType.MANY_TO_ONE, relatedModel = Navigation.class,
            description = "Parent navigation ID; null for top-level nodes")
    private String parentId;

    @Field(description = "Display name (e.g. 'Employees')")
    private String name;

    @Field(length = 128,
            description = "Frontend route (Next.js dynamic segments allowed). Null for GROUP / TAB / pure-container MENU")
    private String route;

    @Field(description = "Node type: GROUP / MENU / BUTTON / TAB")
    private NavigationType type;

    @Field(length = 32,
            description = "Primary model code (PascalCase, matches sys_model.model_name). Null for GROUP and pure-container MENU")
    private String model;

    @Field(description = "Sort order within siblings")
    private Integer sortOrder;

    /**
     * The module this navigation counts under for the tenant's plan, when it is not the first segment of its
     * id — see {@code NavIds.moduleOf(String, String)}. Written on the row itself, never inherited from the
     * parent: the frontend's generator writes a page's value onto its tabs.
     */
    @Field(length = 32, description = "Plan module this navigation counts under (= PlanEntitlement.moduleId); "
            + "null = the first segment of its id")
    private String moduleId;

    @Field(fieldType = FieldType.ONE_TO_MANY, relatedModel = Permission.class, relatedField = "navigationId",
            description = "Permissions registered under this navigation")
    private List<Permission> permissions;
}
