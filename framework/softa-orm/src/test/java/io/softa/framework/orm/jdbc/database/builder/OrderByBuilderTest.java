package io.softa.framework.orm.jdbc.database.builder;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.exception.IllegalArgumentException;
import io.softa.framework.orm.constant.ModelConstant;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.domain.Orders;
import io.softa.framework.orm.domain.Page;
import io.softa.framework.orm.enums.FieldType;
import io.softa.framework.orm.jdbc.database.SqlWrapper;
import io.softa.framework.orm.meta.MetaField;
import io.softa.framework.orm.meta.MetaModel;
import io.softa.framework.orm.meta.ModelManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that ORDER BY supports dynamic cascaded field aliases
 * declared on the model (`dynamic=true && cascadedField`).
 * The alias must be auto-expanded to its underlying `a.b` cascade path,
 * producing `tN.column` plus the matching LEFT JOIN.
 * <p>Also verifies that DISTINCT queries never receive an implicit ORDER BY
 * (model `defaultOrder` fallback, cursor-page primary-key stabilizer) — MySQL error 3065 /
 * PostgreSQL reject ORDER BY columns outside the DISTINCT select list.</p>
 */
class OrderByBuilderTest {

    private static final String MAIN_MODEL = "Employee";
    private static final String MAIN_TABLE = "employee";
    private static final String RELATED_MODEL = "User";
    private static final String RELATED_TABLE = "user_info";

    @Test
    void orderByDynamicCascadedAliasAscRewritesToUnderlyingPath() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            stubMainModel(mm);
            stubManagerNameCascade(mm);

            SqlWrapper sqlWrapper = new SqlWrapper(MAIN_MODEL);
            FlexQuery flexQuery = new FlexQuery();
            flexQuery.setOrders(Orders.ofAsc("mgrName"));

            new OrderByBuilder(sqlWrapper, flexQuery).build();

            assertEquals("t1.full_name ASC,", orderByClause(sqlWrapper));
            assertTrue(joinClause(sqlWrapper).contains("LEFT JOIN " + RELATED_TABLE + " t1"),
                    "expected LEFT JOIN to user_info, got: " + joinClause(sqlWrapper));
        }
    }

    @Test
    void orderByDynamicCascadedAliasDescRewritesToUnderlyingPath() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            stubMainModel(mm);
            stubManagerNameCascade(mm);

            SqlWrapper sqlWrapper = new SqlWrapper(MAIN_MODEL);
            FlexQuery flexQuery = new FlexQuery();
            flexQuery.setOrders(Orders.ofDesc("mgrName"));

            new OrderByBuilder(sqlWrapper, flexQuery).build();

            assertEquals("t1.full_name DESC,", orderByClause(sqlWrapper));
        }
    }

    @Test
    void orderByMixesDynamicCascadedAliasAndStoredField() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            stubMainModel(mm);
            stubManagerNameCascade(mm);
            stubStoredField(mm, MAIN_MODEL, "createdAt", "created_at");

            SqlWrapper sqlWrapper = new SqlWrapper(MAIN_MODEL);
            FlexQuery flexQuery = new FlexQuery();
            flexQuery.setOrders(Orders.ofAsc("mgrName").addDesc("createdAt"));

            new OrderByBuilder(sqlWrapper, flexQuery).build();

            assertEquals("t1.full_name ASC,t.created_at DESC,", orderByClause(sqlWrapper));
        }
    }

    @Test
    void cursorPageAppendsStableIdOrderAfterDynamicCascadedAlias() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            stubMainModel(mm);
            stubManagerNameCascade(mm);

            SqlWrapper sqlWrapper = new SqlWrapper(MAIN_MODEL);
            FlexQuery flexQuery = new FlexQuery();
            flexQuery.setOrders(Orders.ofAsc("mgrName"));
            Page<Object> page = new Page<>(1, 50, true, true);

            new OrderByBuilder(sqlWrapper, flexQuery, page).build();

            assertEquals("t1.full_name ASC,t.id ASC,", orderByClause(sqlWrapper));
        }
    }

    @Test
    void orderByDirectCascadePathStillWorks() {
        // Regression: passing the cascade path directly (`manager.name`) is unchanged
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            stubMainModel(mm);
            stubManagerNameCascade(mm);

            SqlWrapper sqlWrapper = new SqlWrapper(MAIN_MODEL);
            FlexQuery flexQuery = new FlexQuery();
            flexQuery.setOrders(Orders.ofAsc("manager.name"));

            new OrderByBuilder(sqlWrapper, flexQuery).build();

            assertEquals("t1.full_name ASC,", orderByClause(sqlWrapper));
        }
    }

    @Test
    void orderByDynamicCascadedAliasRecordsAccessOnAliasAndCascadePath() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            stubMainModel(mm);
            stubManagerNameCascade(mm);

            SqlWrapper sqlWrapper = new SqlWrapper(MAIN_MODEL);
            FlexQuery flexQuery = new FlexQuery();
            flexQuery.setOrders(Orders.ofAsc("mgrName"));

            new OrderByBuilder(sqlWrapper, flexQuery).build();

            @SuppressWarnings("unchecked")
            Map<String, Set<String>> accessed =
                    (Map<String, Set<String>>) ReflectionTestUtils.getField(sqlWrapper, "accessModelFields");
            assertTrue(accessed.get(MAIN_MODEL).contains("mgrName"),
                    "alias must be recorded on the main model for permission checks");
            assertTrue(accessed.get(MAIN_MODEL).contains("manager"),
                    "cascade head must be recorded on the main model");
            assertTrue(accessed.get(RELATED_MODEL).contains("name"),
                    "cascade tail must be recorded on the related model");
        }
    }

    @Test
    void distinctQuerySkipsModelDefaultOrderFallback() {
        // getRelatedIds-style query: SELECT DISTINCT <fk> must not inherit the model's
        // defaultOrder — its column is outside the select list (MySQL error 3065).
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            stubMainModel(mm, Orders.ofAsc("createdTime"));
            stubStoredField(mm, MAIN_MODEL, "createdTime", "created_time");

            SqlWrapper sqlWrapper = new SqlWrapper(MAIN_MODEL);
            FlexQuery flexQuery = new FlexQuery();
            flexQuery.setDistinct(true);

            new OrderByBuilder(sqlWrapper, flexQuery).build();

            assertEquals("", orderByClause(sqlWrapper));
        }
    }

    @Test
    void nonDistinctQueryStillFallsBackToModelDefaultOrder() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            stubMainModel(mm, Orders.ofAsc("createdTime"));
            stubStoredField(mm, MAIN_MODEL, "createdTime", "created_time");

            SqlWrapper sqlWrapper = new SqlWrapper(MAIN_MODEL);
            FlexQuery flexQuery = new FlexQuery();

            new OrderByBuilder(sqlWrapper, flexQuery).build();

            assertEquals("t.created_time ASC,", orderByClause(sqlWrapper));
        }
    }

    @Test
    void distinctQueryKeepsExplicitOrders() {
        // Explicit orders on a DISTINCT query are the caller's responsibility — pass through.
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            stubMainModel(mm, Orders.ofAsc("createdTime"));
            stubStoredField(mm, MAIN_MODEL, "createdAt", "created_at");

            SqlWrapper sqlWrapper = new SqlWrapper(MAIN_MODEL);
            FlexQuery flexQuery = new FlexQuery();
            flexQuery.setDistinct(true);
            flexQuery.setOrders(Orders.ofAsc("createdAt"));

            new OrderByBuilder(sqlWrapper, flexQuery).build();

            assertEquals("t.created_at ASC,", orderByClause(sqlWrapper));
        }
    }

    @Test
    void distinctCursorPageDoesNotAppendStableIdOrder() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            stubMainModel(mm);
            stubStoredField(mm, MAIN_MODEL, "createdAt", "created_at");

            SqlWrapper sqlWrapper = new SqlWrapper(MAIN_MODEL);
            FlexQuery flexQuery = new FlexQuery();
            flexQuery.setDistinct(true);
            flexQuery.setOrders(Orders.ofAsc("createdAt"));
            Page<Object> page = new Page<>(1, 50, true, true);

            new OrderByBuilder(sqlWrapper, flexQuery, page).build();

            assertEquals("t.created_at ASC,", orderByClause(sqlWrapper));
        }
    }

    /**
     * Read across the timeline, the slices of one record share its {@code id}: only {@code sliceId}, the
     * physical key, makes a cursor page's order total, so a page boundary that falls between two slices
     * of one record neither repeats nor skips either.
     */
    @Test
    void cursorPageOnTimelineModelEndsWithSliceId() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            stubMainModel(mm);
            mm.when(() -> ModelManager.isTimelineModel(MAIN_MODEL)).thenReturn(true);
            mm.when(() -> ModelManager.getModelPrimaryKey(MAIN_MODEL)).thenReturn(ModelConstant.SLICE_ID);
            mm.when(() -> ModelManager.getModelFieldColumn(MAIN_MODEL, ModelConstant.SLICE_ID)).thenReturn("slice_id");

            SqlWrapper sqlWrapper = new SqlWrapper(MAIN_MODEL);
            Page<Object> page = Page.ofCursorPage(50);

            new OrderByBuilder(sqlWrapper, new FlexQuery(), page).build();

            assertEquals("t.id DESC,t.slice_id DESC,", orderByClause(sqlWrapper));
        }
    }

    /**
     * A list page is a query of its own, like the next one: rows tied on the order could come back in a different
     * order each time and land on two pages or on none. The primary key ends the order, in the direction of the
     * first sort, so rows of one date listed newest first stay newest first.
     */
    @Test
    void offsetPageEndsWithThePrimaryKeyInTheFirstSortsDirection() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            stubMainModel(mm);
            stubStoredField(mm, MAIN_MODEL, "createdAt", "created_at");
            FlexQuery flexQuery = new FlexQuery();
            flexQuery.setOrders(Orders.ofDesc("createdAt"));

            SqlWrapper sqlWrapper = new SqlWrapper(MAIN_MODEL);
            new OrderByBuilder(sqlWrapper, flexQuery, Page.of(2, 50)).build();

            assertEquals("t.created_at DESC,t.id DESC,", orderByClause(sqlWrapper));
        }
    }

    @Test
    void offsetPageInAscendingOrderEndsWithTheKeyAscending() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            stubMainModel(mm, Orders.ofAsc("createdAt"));
            stubStoredField(mm, MAIN_MODEL, "createdAt", "created_at");

            SqlWrapper sqlWrapper = new SqlWrapper(MAIN_MODEL);
            new OrderByBuilder(sqlWrapper, new FlexQuery(), Page.of(1, 50)).build();

            assertEquals("t.created_at ASC,t.id ASC,", orderByClause(sqlWrapper));
        }
    }

    /** An order that already names the key is total: nothing is added, whichever way it sorts the key. */
    @Test
    void offsetPageWhoseOrderNamesTheKeyGetsNothingAdded() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            stubMainModel(mm);
            stubStoredField(mm, MAIN_MODEL, "createdAt", "created_at");
            FlexQuery flexQuery = new FlexQuery();
            flexQuery.setOrders(Orders.ofDesc("createdAt").addAsc(ModelConstant.ID));

            SqlWrapper sqlWrapper = new SqlWrapper(MAIN_MODEL);
            new OrderByBuilder(sqlWrapper, flexQuery, Page.of(1, 50)).build();

            assertEquals("t.created_at DESC,t.id ASC,", orderByClause(sqlWrapper));
        }
    }

    @Test
    void distinctOffsetPageDoesNotAppendTheKey() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            stubMainModel(mm);
            stubStoredField(mm, MAIN_MODEL, "createdAt", "created_at");
            FlexQuery flexQuery = new FlexQuery();
            flexQuery.setDistinct(true);
            flexQuery.setOrders(Orders.ofDesc("createdAt"));

            SqlWrapper sqlWrapper = new SqlWrapper(MAIN_MODEL);
            new OrderByBuilder(sqlWrapper, flexQuery, Page.of(1, 50)).build();

            assertEquals("t.created_at DESC,", orderByClause(sqlWrapper));
        }
    }

    /** A paged read naming no order, on a model without a defaultOrder, lists the newest first. */
    @Test
    void pagedReadWithoutAnyOrderFallsBackToNewestFirst() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            stubMainModel(mm);

            SqlWrapper sqlWrapper = new SqlWrapper(MAIN_MODEL);
            new OrderByBuilder(sqlWrapper, new FlexQuery(), Page.of(1, 50)).build();

            assertEquals("t.id DESC,", orderByClause(sqlWrapper));
        }
    }

    /**
     * The fallback is a paged read's only: a non-paged read naming no order, on such a model, is not sorted. A
     * record's lines and tags are not left this way: the relation processors fill in their order (see
     * {@code RelationEntryOrderTest}).
     */
    @Test
    void nonPagedReadWithoutAnyOrderIsNotSorted() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            stubMainModel(mm);

            SqlWrapper sqlWrapper = new SqlWrapper(MAIN_MODEL);
            new OrderByBuilder(sqlWrapper, new FlexQuery()).build();

            assertEquals("", orderByClause(sqlWrapper));
        }
    }

    // -- helpers --

    @Test
    void orderByAToManyRelationIsRefusedWithItsReason() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            stubMainModel(mm);
            MetaField roles = stubField(mm, "roles", FieldType.MANY_TO_MANY);
            ReflectionTestUtils.setField(roles, "dynamic", true);
            ReflectionTestUtils.setField(roles, "relatedModel", RELATED_MODEL);

            IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                    () -> orderBy("roles"));

            // No column to name: built anyway, it reached the database as `t.roles` and failed there.
            assertTrue(refused.getMessage().contains("Cannot sort by 'roles' (ManyToMany)"), refused.getMessage());
            assertTrue(refused.getMessage().contains(MAIN_MODEL), refused.getMessage());
        }
    }

    @Test
    void orderByAFieldWorkedOutOnReadIsRefusedWithItsReason() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            stubMainModel(mm);
            MetaField locked = stubField(mm, "locked", FieldType.BOOLEAN);
            ReflectionTestUtils.setField(locked, "dynamic", true);

            IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                    () -> orderBy("locked"));

            assertTrue(refused.getMessage().contains("'locked' is not stored"), refused.getMessage());
        }
    }

    @Test
    void aRefusedFieldRefusesTheOrderItSharesWithGoodOnes() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            stubMainModel(mm);
            stubStoredField(mm, MAIN_MODEL, "createdAt", "created_at");
            MetaField roles = stubField(mm, "roles", FieldType.MANY_TO_MANY);
            ReflectionTestUtils.setField(roles, "dynamic", true);
            ReflectionTestUtils.setField(roles, "relatedModel", RELATED_MODEL);

            SqlWrapper sqlWrapper = new SqlWrapper(MAIN_MODEL);
            FlexQuery flexQuery = new FlexQuery();
            flexQuery.setOrders(Orders.ofAsc("createdAt").addDesc("roles"));

            assertThrows(IllegalArgumentException.class, () -> new OrderByBuilder(sqlWrapper, flexQuery).build());
        }
    }

    private static void orderBy(String field) {
        FlexQuery flexQuery = new FlexQuery();
        flexQuery.setOrders(Orders.ofAsc(field));
        new OrderByBuilder(new SqlWrapper(MAIN_MODEL), flexQuery).build();
    }

    private static MetaField stubField(MockedStatic<ModelManager> mm, String fieldName, FieldType type) {
        MetaField field = new MetaField();
        ReflectionTestUtils.setField(field, "modelName", MAIN_MODEL);
        ReflectionTestUtils.setField(field, "fieldName", fieldName);
        ReflectionTestUtils.setField(field, "fieldType", type);
        ReflectionTestUtils.setField(field, "columnName", fieldName);
        mm.when(() -> ModelManager.existField(MAIN_MODEL, fieldName)).thenReturn(true);
        mm.when(() -> ModelManager.getModelField(MAIN_MODEL, fieldName)).thenReturn(field);
        return field;
    }

    private static void stubMainModel(MockedStatic<ModelManager> mm) {
        stubMainModel(mm, null);
    }

    private static void stubMainModel(MockedStatic<ModelManager> mm, Orders defaultOrder) {
        MetaModel mainModel = new MetaModel();
        ReflectionTestUtils.setField(mainModel, "modelName", MAIN_MODEL);
        ReflectionTestUtils.setField(mainModel, "tableName", MAIN_TABLE);
        if (defaultOrder != null) {
            ReflectionTestUtils.setField(mainModel, "defaultOrder", defaultOrder);
        }
        mm.when(() -> ModelManager.getModel(MAIN_MODEL)).thenReturn(mainModel);
        mm.when(() -> ModelManager.existModel(Mockito.anyString())).thenReturn(true);

        MetaModel relatedModel = new MetaModel();
        ReflectionTestUtils.setField(relatedModel, "modelName", RELATED_MODEL);
        ReflectionTestUtils.setField(relatedModel, "tableName", RELATED_TABLE);
        mm.when(() -> ModelManager.getModel(RELATED_MODEL)).thenReturn(relatedModel);

        mm.when(() -> ModelManager.isTimelineModel(Mockito.anyString())).thenReturn(false);
        mm.when(() -> ModelManager.isMultiTenantControl(Mockito.anyString())).thenReturn(false);
        mm.when(() -> ModelManager.getModelPrimaryKey(Mockito.anyString())).thenReturn(ModelConstant.ID);
        mm.when(() -> ModelManager.getModelFieldColumn(MAIN_MODEL, ModelConstant.ID)).thenReturn("id");
        stubStoredField(mm, MAIN_MODEL, ModelConstant.ID, "id");
    }

    private static void stubManagerNameCascade(MockedStatic<ModelManager> mm) {
        // Dynamic cascaded alias: mgrName → manager.name (declared on the main model)
        MetaField mgrName = new MetaField();
        ReflectionTestUtils.setField(mgrName, "modelName", MAIN_MODEL);
        ReflectionTestUtils.setField(mgrName, "fieldName", "mgrName");
        ReflectionTestUtils.setField(mgrName, "fieldType", FieldType.STRING);
        ReflectionTestUtils.setField(mgrName, "dynamic", true);
        ReflectionTestUtils.setField(mgrName, "cascadedField", "manager.name");
        mm.when(() -> ModelManager.existField(MAIN_MODEL, "mgrName")).thenReturn(true);
        mm.when(() -> ModelManager.getModelField(MAIN_MODEL, "mgrName")).thenReturn(mgrName);

        // ManyToOne field: manager → User
        MetaField manager = new MetaField();
        ReflectionTestUtils.setField(manager, "modelName", MAIN_MODEL);
        ReflectionTestUtils.setField(manager, "fieldName", "manager");
        ReflectionTestUtils.setField(manager, "fieldType", FieldType.MANY_TO_ONE);
        ReflectionTestUtils.setField(manager, "columnName", "manager_id");
        ReflectionTestUtils.setField(manager, "relatedModel", RELATED_MODEL);
        ReflectionTestUtils.setField(manager, "relatedField", "id");
        mm.when(() -> ModelManager.existField(MAIN_MODEL, "manager")).thenReturn(true);
        mm.when(() -> ModelManager.getModelField(MAIN_MODEL, "manager")).thenReturn(manager);
        mm.when(() -> ModelManager.getModelFieldColumn(RELATED_MODEL, "id")).thenReturn("id");

        // Stored field on related model: name → full_name column
        MetaField name = new MetaField();
        ReflectionTestUtils.setField(name, "modelName", RELATED_MODEL);
        ReflectionTestUtils.setField(name, "fieldName", "name");
        ReflectionTestUtils.setField(name, "fieldType", FieldType.STRING);
        ReflectionTestUtils.setField(name, "columnName", "full_name");
        mm.when(() -> ModelManager.existField(RELATED_MODEL, "name")).thenReturn(true);
        mm.when(() -> ModelManager.getModelField(RELATED_MODEL, "name")).thenReturn(name);
    }

    private static void stubStoredField(MockedStatic<ModelManager> mm, String modelName,
                                        String fieldName, String columnName) {
        MetaField field = new MetaField();
        ReflectionTestUtils.setField(field, "modelName", modelName);
        ReflectionTestUtils.setField(field, "fieldName", fieldName);
        ReflectionTestUtils.setField(field, "fieldType", FieldType.STRING);
        ReflectionTestUtils.setField(field, "columnName", columnName);
        mm.when(() -> ModelManager.existField(modelName, fieldName)).thenReturn(true);
        mm.when(() -> ModelManager.getModelField(modelName, fieldName)).thenReturn(field);
    }

    private static String orderByClause(SqlWrapper sqlWrapper) {
        Object clause = ReflectionTestUtils.getField(sqlWrapper, "orderByClause");
        return clause == null ? "" : clause.toString();
    }

    private static String joinClause(SqlWrapper sqlWrapper) {
        Object clause = ReflectionTestUtils.getField(sqlWrapper, "joinClause");
        return clause == null ? "" : clause.toString();
    }

    @SuppressWarnings("unused")
    private static Map<String, Set<String>> emptyAccessMap() {
        return new HashMap<>();
    }
}
