package io.softa.starter.file.excel.imports;

import java.util.*;
import ch.qos.logback.core.read.ListAppender;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.Logger;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.exception.IllegalArgumentException;
import io.softa.framework.orm.constant.FileConstant;
import io.softa.framework.orm.enums.FieldType;
import io.softa.framework.orm.meta.MetaField;
import io.softa.framework.orm.meta.ModelManager;
import io.softa.framework.orm.service.ModelService;
import io.softa.starter.file.dto.ImportFieldDTO;
import io.softa.framework.web.filter.context.CompanyCountryResolver;
import io.softa.framework.orm.meta.MetaModel;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.base.enums.Operator;
import io.softa.framework.base.exception.ValidationException;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RelationLookupResolverTest {

    @Test
    void detectLookupGroupsSupportsToOneAndToManyRootFields() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            setupModelManager(mm);
            RelationLookupResolver resolver = createResolver();

            List<RelationLookupResolver.LookupGroup> groups = resolver.detectLookupGroups(
                    "TestOrder", List.of(importField("deptId.code", null), importField("roleIds.code", null)));

            assertEquals(2, groups.size());
            assertFalse(groups.getFirst().toMany());
            assertTrue(groups.get(1).toMany());
        }
    }

    @Test
    void detectLookupGroupsRejectsNonRelationRootField() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            setupModelManager(mm);
            RelationLookupResolver resolver = createResolver();

            assertThrows(IllegalArgumentException.class,
                    () -> resolver.detectLookupGroups("TestOrder", List.of(importField("status.code", null))));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void resolveRowsToOneWritesBackFkId() {
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup(
                "deptId", "Department", List.of("code"), List.of("deptId.code"), true, false, false, null);
        Map<String, Object> row = new LinkedHashMap<>(Map.of("deptId.code", "D001"));

        ModelService<Long> typedService = (ModelService<Long>) getModelService(resolver);
        when(typedService.getIdsByBusinessKeys(eq("Department"), eq(List.of("code")), anyCollection(), any()))
                .thenReturn(Map.of(List.of("D001"), 100L));

        resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true);

        assertEquals(100L, row.get("deptId"));
        assertFalse(row.containsKey("deptId.code"));
    }

    /**
     * A cell with a stray space still names the row it names.
     *
     * <p>Spreadsheet cells carry them constantly — pasted from another sheet, typed with a trailing
     * space, copied out of a UI. The lookup matched the raw cell, so " E1000100" found nothing and the
     * row was rejected with a message that printed the value back WITH the space in it: invisible in
     * Excel, invisible in a terminal, invisible in a browser. The reader sees the code they typed,
     * sees it in the employee list, and has no way to tell the two apart.
     *
     * <p>The to-many path in this same class has trimmed all along, which is what made the difference
     * so hard to see: the same file could resolve a multi-value column and fail a single-value one.
     */
    @Test
    @SuppressWarnings("unchecked")
    void resolveRowsToOneTrimsTheCellBeforeMatching() {
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup(
                "employeeId", "Employee", List.of("code", "fullName"),
                List.of("employeeId.code", "employeeId.fullName"), true, false, false, null);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("employeeId.code", " E1000100");
        row.put("employeeId.fullName", "Chan Wei Lun ");

        ModelService<Long> typedService = (ModelService<Long>) getModelService(resolver);
        when(typedService.getIdsByBusinessKeys(eq("Employee"), eq(List.of("code", "fullName")), anyCollection(), any()))
                .thenReturn(Map.of(List.of("E1000100", "Chan Wei Lun"), 900L));

        resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true);

        assertEquals(900L, row.get("employeeId"));
        assertNull(row.get(FileConstant.FAILED_REASON));
    }

    @Test
    @SuppressWarnings("unchecked")
    void resolveRowsOneToOneFoldsIntoNestedValueObject() {
        // A OneToOne root owns its sub-record, so the dotted columns are its content, not a business
        // key: they are folded into a nested map the ORM cascade writes inline. Blank cells are left
        // out so "blank means keep the existing value" holds on update.
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup(
                "profileId", "Profile", List.of("nickname", "gender"),
                List.of("profileId.nickname", "profileId.gender"), true, false, true, null);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("profileId.nickname", "Amy");
        row.put("profileId.gender", "  ");

        resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true);

        assertEquals(Map.of("nickname", "Amy"), row.get("profileId"));
        assertFalse(row.containsKey("profileId.nickname"));
        assertFalse(row.containsKey("profileId.gender"));
        // No lookup is issued for a OneToOne group — nothing to search for.
        verifyNoInteractions(getModelService(resolver));
    }

    @Test
    void resolveRowsOneToOneAllBlankStillYieldsEmptyObject() {
        // The sub-record belongs to the main row: a create must still produce one (the owning FK is
        // typically required), and an update relinks the existing sub-row without touching a field.
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup(
                "profileId", "Profile", List.of("nickname"), List.of("profileId.nickname"),
                true, false, true, null);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("profileId.nickname", "");

        resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true);

        assertEquals(Map.of(), row.get("profileId"));
        assertFalse(row.containsKey("profileId.nickname"));
    }

    @Test
    void resolveRowsToOneIgnoreEmptyFalseWritesNull() {
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup(
                "deptId", "Department", List.of("code"), List.of("deptId.code"), false, false, false, null);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("deptId.code", "");

        resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true);

        assertTrue(row.containsKey("deptId"));
        assertNull(row.get("deptId"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void resolveRowsToManyWritesBackIdList() {
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup(
                "roleIds", "Role", List.of("code"), List.of("roleIds.code"), true, true, false, null);
        Map<String, Object> row = new LinkedHashMap<>(Map.of("roleIds.code", "ADMIN,USER"));

        ModelService<Long> typedService = (ModelService<Long>) getModelService(resolver);
        when(typedService.getIdsByBusinessKeys(eq("Role"), eq(List.of("code")), anyCollection(), any()))
                .thenReturn(Map.of(List.of("ADMIN"), 11L, List.of("USER"), 12L));

        resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true);

        assertEquals(List.of(11L, 12L), row.get("roleIds"));
        assertFalse(row.containsKey("roleIds.code"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void resolveRowsToManyByNameWritesBackIdList() {
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup(
                "roleIds", "Role", List.of("name"), List.of("roleIds.name"), true, true, false, null);
        Map<String, Object> row = new LinkedHashMap<>(Map.of("roleIds.name", "Admin,User"));

        ModelService<Long> typedService = (ModelService<Long>) getModelService(resolver);
        when(typedService.getIdsByBusinessKeys(eq("Role"), eq(List.of("name")), anyCollection(), any()))
                .thenReturn(Map.of(List.of("Admin"), 21L, List.of("User"), 22L));

        resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true);

        assertEquals(List.of(21L, 22L), row.get("roleIds"));
        assertFalse(row.containsKey("roleIds.name"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void resolveRowsToManyByCompositeBusinessKeysWritesBackIdList() {
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup(
                "roleIds", "Role", List.of("code", "name"), List.of("roleIds.code", "roleIds.name"), true, true, false, null);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("roleIds.code", "ADMIN,USER");
        row.put("roleIds.name", "Admin,User");

        ModelService<Long> typedService = (ModelService<Long>) getModelService(resolver);
        when(typedService.getIdsByBusinessKeys(eq("Role"), eq(List.of("code", "name")), anyCollection(), any()))
                .thenReturn(Map.of(List.of("ADMIN", "Admin"), 31L, List.of("USER", "User"), 32L));

        resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true);

        assertEquals(List.of(31L, 32L), row.get("roleIds"));
        assertFalse(row.containsKey("roleIds.code"));
        assertFalse(row.containsKey("roleIds.name"));
    }



    @Test
    @SuppressWarnings("unchecked")
    void aMultiColumnLookupSaysTheColumnsHaveToAgree() {
        // The employee child templates name the employee twice — by code and by name — so that a
        // mistyped code is caught by the name beside it. The columns are ANDed, so catching one looks
        // like "cannot find" over two values the reader knows both exist. Saying nothing more turns a
        // working check into an apparent bug report.
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup(
                "employeeId", "Employee", List.of("code", "fullName"),
                List.of("employeeId.code", "employeeId.fullName"), true, false, false, null);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("employeeId.code", "E1000123");
        row.put("employeeId.fullName", "Someone Else");

        ModelService<Long> typedService = (ModelService<Long>) getModelService(resolver);
        when(typedService.getIdsByBusinessKeys(eq("Employee"), eq(List.of("code", "fullName")),
                anyCollection(), any())).thenReturn(Map.of());

        resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true);

        String reason = row.get(FileConstant.FAILED_REASON).toString();
        assertTrue(reason.contains("code=E1000123"), reason);
        assertTrue(reason.contains("fullName=Someone Else"), reason);
        assertTrue(reason.contains("must all describe the same Employee"), reason);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aSingleColumnLookupSaysNothingExtra() {
        // One column matching nothing needs no explanation, and every template that has ever used one
        // reads the message as it is today.
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup(
                "deptId", "Department", List.of("code"), List.of("deptId.code"), true, false, false, null);
        Map<String, Object> row = new LinkedHashMap<>(Map.of("deptId.code", "D999"));

        ModelService<Long> typedService = (ModelService<Long>) getModelService(resolver);
        when(typedService.getIdsByBusinessKeys(eq("Department"), eq(List.of("code")), anyCollection(), any()))
                .thenReturn(Map.of());

        resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true);

        assertEquals("Department not found: D999", row.get(FileConstant.FAILED_REASON));
    }

    /**
     * A miss is named the way the sheet's reader knows the column — by the relation's label — rather
     * than by the model behind it and the field it was matched on.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aMissIsNamedByTheRelationsLabel() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            MetaField ipaPosition = metaField("Employee", "ipaPositionId", FieldType.MANY_TO_ONE, "IpaPosition");
            ReflectionTestUtils.setField(ipaPosition, "label", "IPA Position");
            mm.when(() -> ModelManager.getModelFieldOrNull("Employee", "ipaPositionId")).thenReturn(ipaPosition);
            RelationLookupResolver resolver = createResolver();
            var group = new RelationLookupResolver.LookupGroup("ipaPositionId", "IpaPosition", List.of("name"),
                    List.of("ipaPositionId.name"), true, false, false, null);
            Map<String, Object> row = new LinkedHashMap<>(Map.of("ipaPositionId.name", "Bar Bender"));
            ModelService<Long> typedService = (ModelService<Long>) getModelService(resolver);
            when(typedService.getIdsByBusinessKeys(eq("IpaPosition"), eq(List.of("name")), anyCollection(), any()))
                    .thenReturn(Map.of());

            resolver.resolveRows("Employee", new ArrayList<>(List.of(row)), List.of(group), true);

            assertEquals("IPA Position not found: Bar Bender", row.get(FileConstant.FAILED_REASON));
        }
    }

    /** Several columns taken together still say which values were taken together, and why that failed. */
    @Test
    @SuppressWarnings("unchecked")
    void aMissOnSeveralColumnsNamesEachAndSaysTheyMustAgree() {
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup("deptId", "Department", List.of("code", "name"),
                List.of("deptId.code", "deptId.name"), true, false, false, null);
        Map<String, Object> row = new LinkedHashMap<>(Map.of("deptId.code", "D1", "deptId.name", "Sales"));
        ModelService<Long> typedService = (ModelService<Long>) getModelService(resolver);
        when(typedService.getIdsByBusinessKeys(eq("Department"), eq(List.of("code", "name")), anyCollection(), any()))
                .thenReturn(Map.of());

        resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true);

        assertEquals("Department not found: code=D1, name=Sales — these must all describe the same Department; "
                + "no one record matches them together.", row.get(FileConstant.FAILED_REASON));
    }

    @Test
    @SuppressWarnings("unchecked")
    void resolveRowsToManyMarksFailedWhenCodeNotFound() {
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup(
                "roleIds", "Role", List.of("code"), List.of("roleIds.code"), true, true, false, null);
        Map<String, Object> row = new LinkedHashMap<>(Map.of("roleIds.code", "ADMIN,UNKNOWN"));

        ModelService<Long> typedService = (ModelService<Long>) getModelService(resolver);
        when(typedService.getIdsByBusinessKeys(eq("Role"), eq(List.of("code")), anyCollection(), any()))
                .thenReturn(Map.of(List.of("ADMIN"), 11L));

        resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true);

        assertTrue(row.containsKey(FileConstant.FAILED_REASON));
        assertTrue(row.get(FileConstant.FAILED_REASON).toString().contains("Role not found: UNKNOWN"));
        assertFalse(row.containsKey("roleIds"));
    }

    /** A to-many column and a nested relation column are named by their own field's label too, like a to-one. */
    @Test
    @SuppressWarnings("unchecked")
    void everyKindOfRelationColumnIsNamedByItsLabel() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            MetaField roles = metaField("Employee", "roleIds", FieldType.MANY_TO_MANY, "Role");
            ReflectionTestUtils.setField(roles, "label", "Access Roles");
            mm.when(() -> ModelManager.getModelFieldOrNull("Employee", "roleIds")).thenReturn(roles);
            MetaField idType = metaField("Profile", "idType", FieldType.MANY_TO_ONE, "IdType");
            ReflectionTestUtils.setField(idType, "label", "ID Type");
            mm.when(() -> ModelManager.getModelFieldOrNull("Profile", "idType")).thenReturn(idType);
            RelationLookupResolver resolver = createResolver();
            var toMany = new RelationLookupResolver.LookupGroup(
                    "roleIds", "Role", List.of("code"), List.of("roleIds.code"), true, true, false, null);
            Map<String, Object> roleRow = new LinkedHashMap<>(Map.of("roleIds.code", "UNKNOWN"));
            Map<String, Object> idTypeRow = new LinkedHashMap<>(Map.of("profileId.idType.name", "Passport"));
            ModelService<Long> typedService = (ModelService<Long>) getModelService(resolver);
            when(typedService.getIdsByBusinessKeys(any(), any(), anyCollection(), any())).thenReturn(Map.of());

            resolver.resolveRows("Employee", new ArrayList<>(List.of(roleRow)), List.of(toMany), true);
            resolver.resolveRows("Employee", new ArrayList<>(List.of(idTypeRow)), List.of(nestedGroup()), true);

            assertEquals("Access Roles not found: UNKNOWN", roleRow.get(FileConstant.FAILED_REASON));
            assertEquals("ID Type not found: Passport", idTypeRow.get(FileConstant.FAILED_REASON));
        }
    }

    @Test
    void resolveRowsToManyIgnoreEmptyFalseWritesEmptyList() {
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup(
                "roleIds", "Role", List.of("code"), List.of("roleIds.code"), false, true, false, null);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("roleIds.code", "");

        resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true);

        assertEquals(Collections.emptyList(), row.get("roleIds"));
        assertFalse(row.containsKey("roleIds.code"));
    }

    @Test
    void resolveRowsToManyIgnoreEmptyFalseWithNameWritesEmptyList() {
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup(
                "roleIds", "Role", List.of("name"), List.of("roleIds.name"), false, true, false, null);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("roleIds.name", "");

        resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true);

        assertEquals(Collections.emptyList(), row.get("roleIds"));
        assertFalse(row.containsKey("roleIds.name"));
    }

    @Test
    void detectLookupGroupsCarriesTheRelationFieldsOwnFilters() {
        // The lookup has to be narrowed to the domain the FK field declares. Department.orgType points
        // at TenantOptionItem and names its option set in `filters`; itemCode is unique inside one set,
        // not across the table, so a lookup that ignores the filter can resolve another set's row — or
        // find two and fail the whole import as a duplicate business key.
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            MetaField orgType = metaField("Department", "orgType", FieldType.MANY_TO_ONE, "TenantOptionItem");
            ReflectionTestUtils.setField(orgType, "filters", "[\"optionSetCode\", \"=\", \"OrganizationType\"]");
            mm.when(() -> ModelManager.existField("Department", "orgType")).thenReturn(true);
            mm.when(() -> ModelManager.getModelField("Department", "orgType")).thenReturn(orgType);
            RelationLookupResolver resolver = createResolver();

            List<RelationLookupResolver.LookupGroup> groups = resolver.detectLookupGroups(
                    "Department", List.of(importField("orgType.itemCode", null)));

            assertEquals(1, groups.size());
            assertNotNull(groups.getFirst().relationFilters());
            assertTrue(groups.getFirst().relationFilters().toString().contains("OrganizationType"));
        }
    }

    @Test
    void detectLookupGroupsLeavesFiltersNullWhenTheFieldDeclaresNone() {
        // The common case — a plain FK with no domain to narrow to. Null, not an empty Filters, so the
        // lookup keeps its single unfiltered query shape.
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            setupModelManager(mm);
            RelationLookupResolver resolver = createResolver();

            List<RelationLookupResolver.LookupGroup> groups = resolver.detectLookupGroups(
                    "TestOrder", List.of(importField("deptId.code", null)));

            assertNull(groups.getFirst().relationFilters());
        }
    }

    // ------------------------------------------------- nested relation lookup (3 segments)

    @Test
    void detectLookupGroupsAcceptsAThreeSegmentPathThroughAOneToOne() {
        // The sub-record's own relations were unreachable by anything readable: two segments stop at
        // the relation and the cell must hold the foreign key itself. The third segment names the
        // field to look the target up by.
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            setupModelManager(mm);
            RelationLookupResolver resolver = createResolver();

            List<RelationLookupResolver.LookupGroup> groups = resolver.detectLookupGroups(
                    "Employee",
                    List.of(importField("profileId.notes", null), importField("profileId.idType.name", null)));

            assertEquals(1, groups.size());
            RelationLookupResolver.LookupGroup group = groups.getFirst();
            assertTrue(group.oneToOne());
            assertEquals(1, group.nestedLookups().size());
            RelationLookupResolver.NestedLookup nested = group.nestedLookups().getFirst();
            assertEquals("idType", nested.nestedField());
            assertEquals("IdType", nested.relatedModel());
            assertEquals("name", nested.lookupField());
            assertEquals("profileId.idType.name", nested.dottedPath());
        }
    }

    @Test
    void detectLookupGroupsRejectsThreeSegmentsThroughAManyToOne() {
        // Through a many-to-one the two segments already are the business key of some other row; a
        // third would change what the column means, not extend it.
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            setupModelManager(mm);
            RelationLookupResolver resolver = createResolver();

            assertThrows(IllegalArgumentException.class, () -> resolver.detectLookupGroups(
                    "TestOrder", List.of(importField("deptId.company.name", null))));
        }
    }

    @Test
    void detectLookupGroupsRejectsALeafThatIsItselfARelation() {
        // The leaf is what the cell carries, and a relation cannot be typed into a cell.
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            setupModelManager(mm);
            RelationLookupResolver resolver = createResolver();

            assertThrows(IllegalArgumentException.class, () -> resolver.detectLookupGroups(
                    "Employee", List.of(importField("profileId.idType.country", null))));
        }
    }

    @Test
    void detectLookupGroupsRejectsTheSameNestedFieldAddressedTwice() {
        // profileId.idType holds the raw foreign key, profileId.idType.name resolves one — both write
        // the same nested field, and one of them would silently win.
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            setupModelManager(mm);
            RelationLookupResolver resolver = createResolver();

            assertThrows(IllegalArgumentException.class, () -> resolver.detectLookupGroups(
                    "Employee",
                    List.of(importField("profileId.idType", null), importField("profileId.idType.name", null))));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void resolveRowsLooksUpANestedRelationByItsNameInOneQuery() {
        RelationLookupResolver resolver = createResolver();
        var group = nestedGroup();
        List<Map<String, Object>> rows = new ArrayList<>(List.of(
                new LinkedHashMap<>(Map.of("profileId.notes", "n1", "profileId.idType.name", "NRIC")),
                new LinkedHashMap<>(Map.of("profileId.idType.name", "FIN"))));

        ModelService<Long> typedService = (ModelService<Long>) getModelService(resolver);
        when(typedService.getIdsByBusinessKeys(eq("IdType"), eq(List.of("name")), anyCollection(), any()))
                .thenAnswer(inv -> Map.of(List.of("NRIC"), "SG_NRIC", List.of("FIN"), "SG_FIN"));

        resolver.resolveRows(rows, List.of(group), true);

        assertEquals(Map.of("notes", "n1", "idType", "SG_NRIC"), rows.get(0).get("profileId"));
        assertEquals(Map.of("idType", "SG_FIN"), rows.get(1).get("profileId"));
        assertFalse(rows.get(0).containsKey("profileId.idType.name"));
        // One query for the whole sheet, not one per row — the same bargain every lookup strikes.
        verify(typedService, times(1))
                .getIdsByBusinessKeys(eq("IdType"), eq(List.of("name")), anyCollection(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void resolveRowsMarksTheRowWhenTheNestedNameMatchesNothing() {
        // A typo must not become a blank foreign key on the sub-record: the row fails and says which
        // value matched nothing, the same contract as every other lookup column.
        RelationLookupResolver resolver = createResolver();
        var group = nestedGroup();
        List<Map<String, Object>> rows = new ArrayList<>(List.of(
                new LinkedHashMap<>(Map.of("profileId.idType.name", "NRIIC"))));

        ModelService<Long> typedService = (ModelService<Long>) getModelService(resolver);
        when(typedService.getIdsByBusinessKeys(eq("IdType"), eq(List.of("name")), anyCollection(), any()))
                .thenAnswer(inv -> Map.of());

        resolver.resolveRows(rows, List.of(group), true);

        assertTrue(rows.getFirst().get(FileConstant.FAILED_REASON).toString()
                .contains("IdType not found: NRIIC"));
        assertFalse(rows.getFirst().containsKey("profileId.idType.name"));
    }

    @Test
    void resolveRowsLeavesANestedRelationAloneWhenBlank() {
        // Blank keeps the existing value, exactly like every other nested column — an update that
        // does not mention the id type must not clear it.
        RelationLookupResolver resolver = createResolver();
        var group = nestedGroup();
        List<Map<String, Object>> rows = new ArrayList<>(List.of(
                new LinkedHashMap<>(Map.of("profileId.notes", "n1", "profileId.idType.name", " "))));

        resolver.resolveRows(rows, List.of(group), true);

        assertEquals(Map.of("notes", "n1"), rows.getFirst().get("profileId"));
        verifyNoInteractions(getModelService(resolver));
    }


    // ---- country-partitioned targets resolve in the row's own country -------------------------

    /**
     * "Full Time" is a different Employment Type in Singapore and in New Zealand. One file carrying both
     * countries' employees must resolve each row in the country of the company that row names — not in
     * the importer's countries, where the same name matches twice and fails as a duplicate key.
     */
    @Test
    @SuppressWarnings("unchecked")
    void resolvesAPartitionedTargetPerRowCountry() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            partitionedSetup(mm);
            RelationLookupResolver resolver = createResolver();
            CompanyCountryResolver countries = mock(CompanyCountryResolver.class);
            when(countries.resolveCountry(1L)).thenReturn("SG");
            when(countries.resolveCountry(2L)).thenReturn("NZ");
            ReflectionTestUtils.setField(resolver, "companyCountryResolver", countries);
            ModelService<Long> models = (ModelService<Long>) getModelService(resolver);
            when(models.getIdsByBusinessKeys(eq("EmploymentType"), eq(List.of("name")), anyCollection(), any()))
                    .thenAnswer(invocation -> {
                        Filters scope = invocation.getArgument(3);
                        String text = String.valueOf(scope);
                        return text.contains("\"SG\"") ? Map.of(List.<Object>of("Full Time"), 101L)
                                : Map.of(List.<Object>of("Full Time"), 202L);
                    });

            var group = new RelationLookupResolver.LookupGroup("employmentType", "EmploymentType",
                    List.of("name"), List.of("employmentType.name"), true, false, false, null);
            Map<String, Object> sgRow = new LinkedHashMap<>(Map.of("legalEntityId", 1L, "employmentType.name", "Full Time"));
            Map<String, Object> nzRow = new LinkedHashMap<>(Map.of("legalEntityId", 2L, "employmentType.name", "Full Time"));

            resolver.resolveRows("Employee", new ArrayList<>(List.of(sgRow, nzRow)), List.of(group), true);

            assertEquals(101L, sgRow.get("employmentType"));
            assertEquals(202L, nzRow.get("employmentType"));
            // One query per country, each bounded to that country on top of the field's own filters.
            ArgumentCaptor<Filters> scopes = ArgumentCaptor.forClass(Filters.class);
            verify(models, times(2)).getIdsByBusinessKeys(eq("EmploymentType"), eq(List.of("name")), anyCollection(), scopes.capture());
            assertTrue(scopes.getAllValues().stream().map(String::valueOf).anyMatch(t -> t.contains("[\"country\",\"=\",\"SG\"]")));
            assertTrue(scopes.getAllValues().stream().map(String::valueOf).anyMatch(t -> t.contains("[\"country\",\"=\",\"NZ\"]")));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void theCompanyGroupResolvesFirstWhateverTheColumnOrder() {
        // The company itself may arrive as a lookup (legalEntityId.name). It has to be written back
        // before the partitioned lookup reads it, so the order is decided here, not by the template.
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            partitionedSetup(mm);
            RelationLookupResolver resolver = createResolver();
            CompanyCountryResolver countries = mock(CompanyCountryResolver.class);
            when(countries.resolveCountry(1L)).thenReturn("SG");
            ReflectionTestUtils.setField(resolver, "companyCountryResolver", countries);
            ModelService<Long> models = (ModelService<Long>) getModelService(resolver);
            when(models.getIdsByBusinessKeys(eq("Company"), eq(List.of("name")), anyCollection(), any()))
                    .thenReturn(Map.of(List.<Object>of("Zingkey SG"), 1L));
            when(models.getIdsByBusinessKeys(eq("EmploymentType"), eq(List.of("name")), anyCollection(), any()))
                    .thenReturn(Map.of(List.<Object>of("Full Time"), 101L));

            var typeGroup = new RelationLookupResolver.LookupGroup("employmentType", "EmploymentType",
                    List.of("name"), List.of("employmentType.name"), true, false, false, null);
            var companyGroup = new RelationLookupResolver.LookupGroup("legalEntityId", "Company",
                    List.of("name"), List.of("legalEntityId.name"), true, false, false, null);
            Map<String, Object> row = new LinkedHashMap<>(Map.of("legalEntityId.name", "Zingkey SG", "employmentType.name", "Full Time"));

            // Type group listed first on purpose.
            resolver.resolveRows("Employee", new ArrayList<>(List.of(row)), List.of(typeGroup, companyGroup), true);

            assertEquals(1L, row.get("legalEntityId"));
            assertEquals(101L, row.get("employmentType"));
            verify(countries).resolveCountry(1L);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void aRowNamingNoCompanyResolvesUnbucketedAsBefore() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            partitionedSetup(mm);
            RelationLookupResolver resolver = createResolver();
            ReflectionTestUtils.setField(resolver, "companyCountryResolver", mock(CompanyCountryResolver.class));
            ModelService<Long> models = (ModelService<Long>) getModelService(resolver);
            when(models.getIdsByBusinessKeys(eq("EmploymentType"), eq(List.of("name")), anyCollection(), any()))
                    .thenReturn(Map.of(List.<Object>of("Full Time"), 101L));
            var group = new RelationLookupResolver.LookupGroup("employmentType", "EmploymentType",
                    List.of("name"), List.of("employmentType.name"), true, false, false, null);
            Map<String, Object> row = new LinkedHashMap<>(Map.of("employmentType.name", "Full Time"));

            resolver.resolveRows("Employee", new ArrayList<>(List.of(row)), List.of(group), true);

            assertEquals(101L, row.get("employmentType"));
            // No country bound: the caller's own set (MultiCountryScope) is the domain, as before.
            ArgumentCaptor<Filters> scope = ArgumentCaptor.forClass(Filters.class);
            verify(models).getIdsByBusinessKeys(eq("EmploymentType"), eq(List.of("name")), anyCollection(), scope.capture());
            assertTrue(Filters.isEmpty(scope.getValue()), String.valueOf(scope.getValue()));
        }
    }

    /**
     * An update through a Singapore template that leaves the company column blank still means
     * Singapore's values. Looked up across the importer's countries, a name both countries carry
     * ("Chinese" is a Race in Singapore and in New Zealand) matched twice and failed the whole file.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aRowNamingNoCompanyResolvesInTheTemplatesCountry() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            partitionedSetup(mm);
            RelationLookupResolver resolver = createResolver();
            ReflectionTestUtils.setField(resolver, "companyCountryResolver", mock(CompanyCountryResolver.class));
            ModelService<Long> models = (ModelService<Long>) getModelService(resolver);
            when(models.getIdsByBusinessKeys(eq("EmploymentType"), eq(List.of("name")), anyCollection(), any()))
                    .thenReturn(Map.of(List.<Object>of("Full Time"), 101L));
            var group = new RelationLookupResolver.LookupGroup("employmentType", "EmploymentType",
                    List.of("name"), List.of("employmentType.name"), true, false, false, null);
            Map<String, Object> row = new LinkedHashMap<>(Map.of("employmentType.name", "Full Time"));

            resolver.resolveRows("Employee", "SG", new ArrayList<>(List.of(row)), List.of(group), true);

            assertEquals(101L, row.get("employmentType"));
            ArgumentCaptor<Filters> scope = ArgumentCaptor.forClass(Filters.class);
            verify(models).getIdsByBusinessKeys(eq("EmploymentType"), eq(List.of("name")), anyCollection(), scope.capture());
            assertTrue(String.valueOf(scope.getValue()).contains("[\"country\",\"=\",\"SG\"]"),
                    String.valueOf(scope.getValue()));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void theRowsOwnCompanyWinsOverTheTemplatesCountry() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            partitionedSetup(mm);
            RelationLookupResolver resolver = createResolver();
            CompanyCountryResolver countries = mock(CompanyCountryResolver.class);
            when(countries.resolveCountry(2L)).thenReturn("NZ");
            ReflectionTestUtils.setField(resolver, "companyCountryResolver", countries);
            ModelService<Long> models = (ModelService<Long>) getModelService(resolver);
            when(models.getIdsByBusinessKeys(eq("EmploymentType"), eq(List.of("name")), anyCollection(), any()))
                    .thenReturn(Map.of(List.<Object>of("Full Time"), 202L));
            var group = new RelationLookupResolver.LookupGroup("employmentType", "EmploymentType",
                    List.of("name"), List.of("employmentType.name"), true, false, false, null);
            Map<String, Object> row = new LinkedHashMap<>(Map.of("legalEntityId", 2L, "employmentType.name", "Full Time"));

            resolver.resolveRows("Employee", "SG", new ArrayList<>(List.of(row)), List.of(group), true);

            ArgumentCaptor<Filters> scope = ArgumentCaptor.forClass(Filters.class);
            verify(models).getIdsByBusinessKeys(eq("EmploymentType"), eq(List.of("name")), anyCollection(), scope.capture());
            assertTrue(String.valueOf(scope.getValue()).contains("[\"country\",\"=\",\"NZ\"]"),
                    String.valueOf(scope.getValue()));
        }
    }

    @Test
    void aTemplateWithoutACompanyColumnIsFlaggedForPartitionedLookups() {
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            partitionedSetup(mm);
            RelationLookupResolver resolver = createResolver();
            var group = new RelationLookupResolver.LookupGroup("employmentType", "EmploymentType",
                    List.of("name"), List.of("employmentType.name"), true, false, false, null);

            assertEquals(List.of("employmentType.name"), resolver.partitionedLookupsWithoutCompanyColumn(
                    "Employee", List.of(importField("employmentType.name", null), importField("code", null)), List.of(group)));
            assertTrue(resolver.partitionedLookupsWithoutCompanyColumn(
                    "Employee", List.of(importField("employmentType.name", null), importField("legalEntityId", null)), List.of(group)).isEmpty());
            assertTrue(resolver.partitionedLookupsWithoutCompanyColumn(
                    "Employee", List.of(importField("employmentType.name", null), importField("legalEntityId.name", null)), List.of(group)).isEmpty());
        }
    }

    /** Employee → legalEntityId (M2O Company) and employmentType (M2O EmploymentType, multiCountry). */
    private void partitionedSetup(MockedStatic<ModelManager> mm) {
        MetaField legalEntity = metaField("Employee", "legalEntityId", FieldType.MANY_TO_ONE, "Company");
        MetaField type = metaField("Employee", "employmentType", FieldType.MANY_TO_ONE, "EmploymentType");
        MetaModel employmentType = new MetaModel();
        ReflectionTestUtils.setField(employmentType, "multiCountry", true);
        MetaModel company = new MetaModel();
        mm.when(() -> ModelManager.existModel("Employee")).thenReturn(true);
        mm.when(() -> ModelManager.existModel("EmploymentType")).thenReturn(true);
        mm.when(() -> ModelManager.existModel("Company")).thenReturn(true);
        mm.when(() -> ModelManager.getModelFields("Employee")).thenReturn(List.of(legalEntity, type));
        mm.when(() -> ModelManager.getModel("EmploymentType")).thenReturn(employmentType);
        mm.when(() -> ModelManager.getModel("Company")).thenReturn(company);
    }

    private RelationLookupResolver.LookupGroup nestedGroup() {
        return new RelationLookupResolver.LookupGroup(
                "profileId", "Profile", List.of("notes", "idType.name"),
                List.of("profileId.notes", "profileId.idType.name"), true, false, true, null,
                List.of(new RelationLookupResolver.NestedLookup(
                        "idType", "IdType", "name", "profileId.idType.name", null)));
    }

    private static final String OUTSIDE_GRANT = " is outside the companies your role is granted."
            + " Choose one of those, or ask an administrator to grant your role this company.";

    /**
     * A company the importer's roles are not granted is not "not found": it exists, and the row says so.
     *
     * <p>The lookup reads as the importer, so a company outside their grant came back as absent and the
     * row read "Company not found: Zingkey Pte Ltd" — a name spelled right, reported as a typo. Read
     * again past row scope, it is found, and the row gets the grant sentence the write would give.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aCompanyOutsideTheGrantIsReportedAsOutsideItNotAsMissing() {
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup(
                "legalEntityId", "Company", List.of("name"), List.of("legalEntityId.name"), true, false, false, null);
        Map<String, Object> row = new LinkedHashMap<>(Map.of("legalEntityId.name", "Zingkey Pte Ltd"));

        ModelService<Long> models = (ModelService<Long>) getModelService(resolver);
        boolean[] skippedOnFirst = {true};
        when(models.getIdsByBusinessKeys(eq("Company"), eq(List.of("name")), anyCollection(), any()))
                .thenAnswer(inv -> {
                    skippedOnFirst[0] = ContextHolder.getContext().isSkipPermissionCheck();
                    return Map.of();   // the importer's read: outside their grant
                });
        boolean[] skippedOnRetry = {false};
        when(models.searchList(eq("Company"), any(FlexQuery.class))).thenAnswer(inv -> {
            skippedOnRetry[0] = ContextHolder.getContext().isSkipPermissionCheck();
            return List.of(Map.of("id", 7L, "name", "Zingkey Pte Ltd"));
        });

        try (MockedStatic<ModelManager> mm = companyFields(Map.of("name", FieldType.STRING))) {
            ContextHolder.runWith(new Context(), () ->
                    resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true));
        }

        String reason = String.valueOf(row.get(FileConstant.FAILED_REASON));
        assertTrue(reason.endsWith(": \"Zingkey Pte Ltd\"" + OUTSIDE_GRANT), reason);
        assertFalse(reason.contains("not found"), reason);
        assertFalse(skippedOnFirst[0]);
        assertTrue(skippedOnRetry[0]);
        verify(models, times(1)).getIdsByBusinessKeys(eq("Company"), eq(List.of("name")), anyCollection(), any());
        verify(models, times(1)).searchList(eq("Company"), any(FlexQuery.class));
        // Rejected, not resolved: the id read past the grant is never written into the row.
        assertNull(row.get("legalEntityId"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aRewrittenCompanyOutsideTheGrantIsNamedAsTyped() {
        RelationLookupResolver resolver = createResolver();
        ReflectionTestUtils.setField(resolver, "valueAdapters", List.of(mapping(Map.of(
                "null", Map.of(List.<Object>of("ZINGKEY"), List.<Object>of("Zingkey Pte Ltd"))), new HashMap<>())));
        var group = new RelationLookupResolver.LookupGroup(
                "legalEntityId", "Company", List.of("name"), List.of("legalEntityId.name"), true, false, false, null);
        Map<String, Object> row = new LinkedHashMap<>(Map.of("legalEntityId.name", "ZINGKEY"));
        ModelService<Long> models = (ModelService<Long>) getModelService(resolver);
        when(models.getIdsByBusinessKeys(eq("Company"), eq(List.of("name")), anyCollection(), any())).thenReturn(Map.of());
        when(models.searchList(eq("Company"), any(FlexQuery.class)))
                .thenReturn(List.of(Map.of("id", 7L, "name", "Zingkey Pte Ltd")));

        try (MockedStatic<ModelManager> mm = companyFields(Map.of("name", FieldType.STRING))) {
            ContextHolder.runWith(new Context(), () ->
                    resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true));
        }

        String reason = String.valueOf(row.get(FileConstant.FAILED_REASON));
        assertTrue(reason.endsWith(": \"ZINGKEY\"" + OUTSIDE_GRANT), reason);
    }

    /**
     * One file, three rows: a company in the grant, one outside it, one that does not exist. Each gets
     * its own outcome, and the second read asks only for the two the importer's read missed.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aMixedBatchGivesEachRowItsOwnOutcomeAndLooksUpOnlyTheMissedKeysAgain() {
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup(
                "legalEntityId", "Company", List.of("name"), List.of("legalEntityId.name"), true, false, false, null);
        Map<String, Object> visible = new LinkedHashMap<>(Map.of("legalEntityId.name", "Granted Pte Ltd"));
        Map<String, Object> outside = new LinkedHashMap<>(Map.of("legalEntityId.name", "Other Pte Ltd"));
        Map<String, Object> absent = new LinkedHashMap<>(Map.of("legalEntityId.name", "No Such Pte Ltd"));

        ModelService<Long> models = (ModelService<Long>) getModelService(resolver);
        when(models.getIdsByBusinessKeys(eq("Company"), eq(List.of("name")), anyCollection(), any()))
                .thenReturn(Map.of(List.<Object>of("Granted Pte Ltd"), 1L));
        ArgumentCaptor<FlexQuery> query = ArgumentCaptor.forClass(FlexQuery.class);
        when(models.searchList(eq("Company"), query.capture()))
                .thenReturn(List.of(Map.of("id", 2L, "name", "Other Pte Ltd")));

        try (MockedStatic<ModelManager> mm = companyFields(Map.of("name", FieldType.STRING))) {
            ContextHolder.runWith(new Context(), () -> resolver.resolveRows(
                    new ArrayList<>(List.of(visible, outside, absent)), List.of(group), true));
        }

        assertEquals(1L, visible.get("legalEntityId"));
        assertNull(visible.get(FileConstant.FAILED_REASON));
        assertTrue(String.valueOf(outside.get(FileConstant.FAILED_REASON))
                .endsWith(": \"Other Pte Ltd\"" + OUTSIDE_GRANT));
        assertNull(outside.get("legalEntityId"));
        assertTrue(String.valueOf(absent.get(FileConstant.FAILED_REASON)).contains(" not found: No Such Pte Ltd"));
        assertEquals(new Filters().in("name", List.of("Other Pte Ltd", "No Such Pte Ltd")),
                query.getValue().getFilters());
    }

    /**
     * Two companies outside the grant share the name a row gives. The second read only asks whether the
     * name matches anything, so the row is told it is outside the grant — the import does not fail as a
     * duplicate business key, and nothing says how many there are.
     */
    @Test
    @SuppressWarnings("unchecked")
    void twoSameNamedCompaniesOutsideTheGrantDoNotFailTheImport() {
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup(
                "legalEntityId", "Company", List.of("name"), List.of("legalEntityId.name"), true, false, false, null);
        Map<String, Object> row = new LinkedHashMap<>(Map.of("legalEntityId.name", "Twin Pte Ltd"));

        ModelService<Long> models = (ModelService<Long>) getModelService(resolver);
        when(models.getIdsByBusinessKeys(eq("Company"), eq(List.of("name")), anyCollection(), any()))
                .thenReturn(Map.of());
        when(models.searchList(eq("Company"), any(FlexQuery.class))).thenReturn(List.of(
                Map.of("id", 3L, "name", "Twin Pte Ltd"), Map.of("id", 4L, "name", "Twin Pte Ltd")));

        try (MockedStatic<ModelManager> mm = companyFields(Map.of("name", FieldType.STRING))) {
            ContextHolder.runWith(new Context(), () ->
                    resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true));
        }

        String reason = String.valueOf(row.get(FileConstant.FAILED_REASON));
        assertTrue(reason.endsWith(": \"Twin Pte Ltd\"" + OUTSIDE_GRANT), reason);
        assertFalse(reason.contains("duplicated"), reason);
    }

    /** Fail-fast imports throw on the first bad row; for a company outside the grant that is the grant sentence. */
    @Test
    @SuppressWarnings("unchecked")
    void failFastThrowsTheGrantSentence() {
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup(
                "legalEntityId", "Company", List.of("name"), List.of("legalEntityId.name"), true, false, false, null);
        Map<String, Object> row = new LinkedHashMap<>(Map.of("legalEntityId.name", "Zingkey Pte Ltd"));

        ModelService<Long> models = (ModelService<Long>) getModelService(resolver);
        when(models.getIdsByBusinessKeys(eq("Company"), eq(List.of("name")), anyCollection(), any()))
                .thenReturn(Map.of());
        when(models.searchList(eq("Company"), any(FlexQuery.class)))
                .thenReturn(List.of(Map.of("id", 7L, "name", "Zingkey Pte Ltd")));

        ValidationException thrown;
        try (MockedStatic<ModelManager> mm = companyFields(Map.of("name", FieldType.STRING))) {
            thrown = assertThrows(ValidationException.class, () -> ContextHolder.runWith(new Context(),
                    () -> resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), false)));
        }
        assertTrue(thrown.getMessage().endsWith(": \"Zingkey Pte Ltd\"" + OUTSIDE_GRANT), thrown.getMessage());
    }

    /**
     * The second read keeps the relation field's own filters: a company the field could never point at
     * is not one the row can be told is merely outside the grant.
     */
    @Test
    @SuppressWarnings("unchecked")
    void theSecondReadKeepsTheRelationFilters() {
        RelationLookupResolver resolver = createResolver();
        Filters relationFilters = Filters.of("active", Operator.EQUAL, true);
        var group = new RelationLookupResolver.LookupGroup(
                "legalEntityId", "Company", List.of("name"), List.of("legalEntityId.name"), true, false, false,
                relationFilters);
        Map<String, Object> row = new LinkedHashMap<>(Map.of("legalEntityId.name", "Zingkey Pte Ltd"));

        ModelService<Long> models = (ModelService<Long>) getModelService(resolver);
        when(models.getIdsByBusinessKeys(eq("Company"), eq(List.of("name")), anyCollection(), eq(relationFilters)))
                .thenReturn(Map.of());
        ArgumentCaptor<FlexQuery> query = ArgumentCaptor.forClass(FlexQuery.class);
        when(models.searchList(eq("Company"), query.capture())).thenReturn(List.of());

        try (MockedStatic<ModelManager> mm = companyFields(Map.of("name", FieldType.STRING))) {
            ContextHolder.runWith(new Context(), () ->
                    resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true));
        }

        assertEquals(Filters.and(new Filters().in("name", List.of("Zingkey Pte Ltd")), relationFilters),
                query.getValue().getFilters());
        assertTrue(String.valueOf(row.get(FileConstant.FAILED_REASON)).contains(" not found: Zingkey Pte Ltd"));
    }

    /** A key of several columns is looked up again as a tuple and matched back column by column. */
    @Test
    @SuppressWarnings("unchecked")
    void aMultiColumnKeyIsLookedUpAgainAsATuple() {
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup("legalEntityId", "Company", List.of("code", "name"),
                List.of("legalEntityId.code", "legalEntityId.name"), true, false, false, null);
        Map<String, Object> row = new LinkedHashMap<>(Map.of(
                "legalEntityId.code", "ZK", "legalEntityId.name", "Zingkey Pte Ltd"));

        ModelService<Long> models = (ModelService<Long>) getModelService(resolver);
        when(models.getIdsByBusinessKeys(eq("Company"), eq(List.of("code", "name")), anyCollection(), any()))
                .thenReturn(Map.of());
        ArgumentCaptor<FlexQuery> query = ArgumentCaptor.forClass(FlexQuery.class);
        when(models.searchList(eq("Company"), query.capture()))
                .thenReturn(List.of(Map.of("id", 7L, "code", "ZK", "name", "Zingkey Pte Ltd")));

        try (MockedStatic<ModelManager> mm = companyFields(Map.of("code", FieldType.STRING, "name", FieldType.STRING))) {
            ContextHolder.runWith(new Context(), () ->
                    resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true));
        }

        assertTrue(String.valueOf(row.get(FileConstant.FAILED_REASON))
                .endsWith(": \"ZK, Zingkey Pte Ltd\"" + OUTSIDE_GRANT), String.valueOf(row.get(FileConstant.FAILED_REASON)));
        assertEquals(new Filters().tupleIn(List.of("code", "name"), List.of(List.of("ZK", "Zingkey Pte Ltd"))),
                query.getValue().getFilters());
    }

    /**
     * A lookup on a column that is not a plain string is not read again: the cells would be compared as
     * typed text against a number column, which PostgreSQL refuses. Such a row keeps "not found".
     */
    @Test
    @SuppressWarnings("unchecked")
    void aCompanyLookedUpByANonStringColumnIsNotLookedUpAgain() {
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup(
                "legalEntityId", "Company", List.of("sequence"), List.of("legalEntityId.sequence"), true, false, false, null);
        Map<String, Object> row = new LinkedHashMap<>(Map.of("legalEntityId.sequence", "123"));

        ModelService<Long> models = (ModelService<Long>) getModelService(resolver);
        when(models.getIdsByBusinessKeys(eq("Company"), eq(List.of("sequence")), anyCollection(), any()))
                .thenReturn(Map.of());

        try (MockedStatic<ModelManager> mm = companyFields(Map.of("sequence", FieldType.INTEGER))) {
            ContextHolder.runWith(new Context(), () ->
                    resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true));
        }

        assertTrue(String.valueOf(row.get(FileConstant.FAILED_REASON)).contains(" not found: 123"));
        verify(models, Mockito.never()).searchList(any(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void aCompanyThatDoesNotExistIsStillNotFound() {
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup(
                "legalEntityId", "Company", List.of("name"), List.of("legalEntityId.name"), true, false, false, null);
        Map<String, Object> row = new LinkedHashMap<>(Map.of("legalEntityId.name", "No Such Pte Ltd"));

        ModelService<Long> models = (ModelService<Long>) getModelService(resolver);
        when(models.getIdsByBusinessKeys(eq("Company"), eq(List.of("name")), anyCollection(), any()))
                .thenReturn(Map.of());

        try (MockedStatic<ModelManager> mm = companyFields(Map.of("name", FieldType.STRING))) {
            ContextHolder.runWith(new Context(), () ->
                    resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true));
        }

        assertTrue(String.valueOf(row.get(FileConstant.FAILED_REASON)).contains(" not found: No Such Pte Ltd"));
    }

    /** Only companies are looked up again: whether another model's unreadable record exists is not the importer's to learn. */
    @Test
    @SuppressWarnings("unchecked")
    void aMissingRecordOfAnotherModelIsNotLookedUpAgain() {
        RelationLookupResolver resolver = createResolver();
        var group = new RelationLookupResolver.LookupGroup(
                "deptId", "Department", List.of("code"), List.of("deptId.code"), true, false, false, null);
        Map<String, Object> row = new LinkedHashMap<>(Map.of("deptId.code", "D999"));

        ModelService<Long> models = (ModelService<Long>) getModelService(resolver);
        when(models.getIdsByBusinessKeys(eq("Department"), eq(List.of("code")), anyCollection(), any()))
                .thenReturn(Map.of());

        resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true);

        assertEquals("Department not found: D999", row.get(FileConstant.FAILED_REASON));
        verify(models, times(1)).getIdsByBusinessKeys(eq("Department"), eq(List.of("code")), anyCollection(), any());
        verify(models, Mockito.never()).searchList(any(), any());
    }

    /** An adapter that knows a group by its number as well as its name, in any case; and refuses "Retired". */
    private static RelationLookupValueAdapter groupAdapter() {
        return new RelationLookupValueAdapter() {
            @Override
            public boolean supports(String relatedModel, List<String> lookupFields) {
                return "Group".equals(relatedModel) && List.of("name").equals(lookupFields);
            }

            @Override
            public Map<List<Object>, List<Object>> canonicalKeys(String relatedModel, List<String> lookupFields,
                                                                 String country, Collection<List<Object>> keys) {
                Map<List<Object>, List<Object>> out = new HashMap<>();
                for (List<Object> key : keys) {
                    String typed = String.valueOf(key.getFirst()).toLowerCase(Locale.ROOT);
                    if (typed.equals("2") || typed.equals("professionals")) {
                        out.put(key, List.of("Professionals"));
                    }
                }
                return out;
            }

            @Override
            public String notFoundMessage(String subject, List<Object> keyValues) {
                return subject + " not found.";
            }
        };
    }

    @Test
    @SuppressWarnings("unchecked")
    void anAdapterRewritesTheCellsItCanMapBeforeTheLookup() {
        RelationLookupResolver resolver = createResolver();
        ReflectionTestUtils.setField(resolver, "valueAdapters", List.of(groupAdapter()));
        var group = new RelationLookupResolver.LookupGroup(
                "groupId", "Group", List.of("name"), List.of("groupId.name"), true, false, false, null);
        Map<String, Object> byNumber = new LinkedHashMap<>(Map.of("groupId.name", " 2 "));
        Map<String, Object> byCase = new LinkedHashMap<>(Map.of("groupId.name", "PROFESSIONALS"));
        Map<String, Object> unknown = new LinkedHashMap<>(Map.of("groupId.name", "Retired"));

        ModelService<String> typedService = (ModelService<String>) getModelService(resolver);
        ArgumentCaptor<Collection<List<Object>>> asked = ArgumentCaptor.forClass(Collection.class);
        when(typedService.getIdsByBusinessKeys(eq("Group"), eq(List.of("name")), asked.capture(), any()))
                .thenReturn(Map.of(List.of("Professionals"), "G2"));

        resolver.resolveRows(new ArrayList<>(List.of(byNumber, byCase, unknown)), List.of(group), true);

        assertEquals("G2", byNumber.get("groupId"));
        assertEquals("G2", byCase.get("groupId"));
        assertNull(byNumber.get(FileConstant.FAILED_REASON));
        // Only stored values and the unmapped spelling reach the lookup.
        assertTrue(asked.getAllValues().stream().flatMap(Collection::stream)
                .allMatch(key -> key.equals(List.of("Professionals")) || key.equals(List.of("Retired"))));
        // A spelling the adapter leaves alone fails, in the adapter's words.
        assertEquals("Group not found.", unknown.get(FileConstant.FAILED_REASON));
        assertFalse(unknown.containsKey("groupId"));
    }

    /** An adapter serving every model with one mapping, remembering what each country was asked. */
    private static RelationLookupValueAdapter mapping(Map<String, Map<List<Object>, List<Object>>> byCountry,
                                                      Map<String, Collection<List<Object>>> asked) {
        return new RelationLookupValueAdapter() {
            @Override
            public boolean supports(String relatedModel, List<String> lookupFields) {
                return true;
            }

            @Override
            public Map<List<Object>, List<Object>> canonicalKeys(String relatedModel, List<String> lookupFields,
                                                                 String country, Collection<List<Object>> keys) {
                assertNull(asked.put(String.valueOf(country), List.copyOf(keys)), "asked once per country");
                return byCountry.get(String.valueOf(country));
            }
        };
    }

    @Test
    @SuppressWarnings("unchecked")
    void anAdapterIsAskedPerCountryOfAPartitionedTarget() {
        // "2" is one group in Singapore and another in New Zealand.
        try (MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class)) {
            partitionedSetup(mm);
            RelationLookupResolver resolver = createResolver();
            CompanyCountryResolver countries = mock(CompanyCountryResolver.class);
            when(countries.resolveCountry(1L)).thenReturn("SG");
            when(countries.resolveCountry(2L)).thenReturn("NZ");
            ReflectionTestUtils.setField(resolver, "companyCountryResolver", countries);
            Map<String, Collection<List<Object>>> asked = new HashMap<>();
            ReflectionTestUtils.setField(resolver, "valueAdapters", List.of(mapping(Map.of(
                    "SG", Map.of(List.<Object>of("2"), List.<Object>of("Professionals")),
                    "NZ", Map.of(List.<Object>of("2"), List.<Object>of("Technicians"))), asked)));
            ModelService<Long> models = (ModelService<Long>) getModelService(resolver);
            when(models.getIdsByBusinessKeys(eq("EmploymentType"), eq(List.of("name")), anyCollection(), any()))
                    .thenReturn(Map.of(List.<Object>of("Professionals"), 101L, List.<Object>of("Technicians"), 202L));
            var group = new RelationLookupResolver.LookupGroup("employmentType", "EmploymentType",
                    List.of("name"), List.of("employmentType.name"), true, false, false, null);
            Map<String, Object> sgRow = new LinkedHashMap<>(Map.of("legalEntityId", 1L, "employmentType.name", "2"));
            Map<String, Object> sgAgain = new LinkedHashMap<>(Map.of("legalEntityId", 1L, "employmentType.name", "2"));
            Map<String, Object> nzRow = new LinkedHashMap<>(Map.of("legalEntityId", 2L, "employmentType.name", "2"));

            resolver.resolveRows("Employee", new ArrayList<>(List.of(sgRow, nzRow, sgAgain)), List.of(group), true);

            assertEquals(101L, sgRow.get("employmentType"));
            assertEquals(101L, sgAgain.get("employmentType"));
            assertEquals(202L, nzRow.get("employmentType"));
            assertEquals(Map.of("SG", List.of(List.of("2")), "NZ", List.of(List.of("2"))), asked);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void aRewrittenValueStillNotFoundIsReportedAsTyped() {
        RelationLookupResolver resolver = createResolver();
        ReflectionTestUtils.setField(resolver, "valueAdapters", List.of(mapping(Map.of(
                "null", Map.of(List.<Object>of("2"), List.<Object>of("Professionals"))), new HashMap<>())));
        var group = new RelationLookupResolver.LookupGroup(
                "groupId", "Group", List.of("name"), List.of("groupId.name"), true, false, false, null);
        Map<String, Object> row = new LinkedHashMap<>(Map.of("groupId.name", "2"));
        when(((ModelService<String>) getModelService(resolver))
                .getIdsByBusinessKeys(eq("Group"), eq(List.of("name")), anyCollection(), any())).thenReturn(Map.of());

        resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true);

        assertEquals("Group not found: 2", row.get(FileConstant.FAILED_REASON));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aTupleThatDoesNotFitTheColumnsIsIgnored() {
        RelationLookupResolver resolver = createResolver();
        ReflectionTestUtils.setField(resolver, "valueAdapters", List.of(mapping(Map.of(
                "null", Map.of(List.<Object>of("Professionals"), List.<Object>of("Professionals", "2"))), new HashMap<>())));
        var group = new RelationLookupResolver.LookupGroup(
                "groupId", "Group", List.of("name"), List.of("groupId.name"), true, false, false, null);
        Map<String, Object> row = new LinkedHashMap<>(Map.of("groupId.name", "Professionals"));
        ArgumentCaptor<Collection<List<Object>>> looked = ArgumentCaptor.forClass(Collection.class);
        when(((ModelService<String>) getModelService(resolver))
                .getIdsByBusinessKeys(eq("Group"), eq(List.of("name")), looked.capture(), any()))
                .thenReturn(Map.of(List.<Object>of("Professionals"), "G2"));
        Logger logger = (Logger) LoggerFactory.getLogger(RelationLookupResolver.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true);
        } finally {
            logger.detachAppender(appender);
        }

        assertEquals("G2", row.get("groupId"));
        assertEquals(List.of(List.of("Professionals")), List.copyOf(looked.getValue()));
        assertTrue(appender.list.stream().map(ILoggingEvent::getFormattedMessage)
                .anyMatch(message -> message.contains("does not fit the columns [groupId.name]")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void aRowAlreadyFailedIsNotAskedAbout() {
        RelationLookupResolver resolver = createResolver();
        Map<String, Collection<List<Object>>> asked = new HashMap<>();
        ReflectionTestUtils.setField(resolver, "valueAdapters", List.of(mapping(Map.of("null", Map.of()), asked)));
        var group = new RelationLookupResolver.LookupGroup(
                "groupId", "Group", List.of("name"), List.of("groupId.name"), true, false, false, null);
        Map<String, Object> failed = new LinkedHashMap<>(Map.of("groupId.name", "9", FileConstant.FAILED_REASON, "Name is required"));
        Map<String, Object> row = new LinkedHashMap<>(Map.of("groupId.name", "Professionals"));
        when(((ModelService<String>) getModelService(resolver))
                .getIdsByBusinessKeys(eq("Group"), eq(List.of("name")), anyCollection(), any()))
                .thenReturn(Map.of(List.<Object>of("Professionals"), "G2"));

        resolver.resolveRows(new ArrayList<>(List.of(failed, row)), List.of(group), true);

        assertEquals(Map.of("null", List.of(List.of("Professionals"))), asked);
        assertEquals("Name is required", failed.get(FileConstant.FAILED_REASON));
    }

    @Test
    @SuppressWarnings("unchecked")
    void anAdapterForAnotherModelLeavesTheLookupAsItWas() {
        RelationLookupResolver resolver = createResolver();
        ReflectionTestUtils.setField(resolver, "valueAdapters", List.of(groupAdapter()));
        var group = new RelationLookupResolver.LookupGroup(
                "deptId", "Department", List.of("code"), List.of("deptId.code"), true, false, false, null);
        Map<String, Object> row = new LinkedHashMap<>(Map.of("deptId.code", "d001"));

        ModelService<Long> typedService = (ModelService<Long>) getModelService(resolver);
        when(typedService.getIdsByBusinessKeys(eq("Department"), eq(List.of("code")), anyCollection(), any()))
                .thenReturn(Map.of(List.of("D001"), 100L));

        resolver.resolveRows(new ArrayList<>(List.of(row)), List.of(group), true);

        assertFalse(row.containsKey("deptId"));
        assertTrue(String.valueOf(row.get(FileConstant.FAILED_REASON)).contains("not found: d001"));
    }

    private RelationLookupResolver createResolver() {
        RelationLookupResolver resolver = new RelationLookupResolver();
        ReflectionTestUtils.setField(resolver, "modelService", mock(ModelService.class));
        return resolver;
    }

    private ModelService<?> getModelService(RelationLookupResolver resolver) {
        return (ModelService<?>) ReflectionTestUtils.getField(resolver, "modelService");
    }

    private void setupModelManager(MockedStatic<ModelManager> mm) {
        mm.when(() -> ModelManager.existField("TestOrder", "deptId")).thenReturn(true);
        mm.when(() -> ModelManager.existField("TestOrder", "roleIds")).thenReturn(true);
        mm.when(() -> ModelManager.existField("TestOrder", "status")).thenReturn(true);

        mm.when(() -> ModelManager.getModelField("TestOrder", "deptId"))
                .thenReturn(metaField("TestOrder", "deptId", FieldType.MANY_TO_ONE, "Department"));
        mm.when(() -> ModelManager.getModelField("TestOrder", "roleIds"))
                .thenReturn(metaField("TestOrder", "roleIds", FieldType.MANY_TO_MANY, "Role"));
        mm.when(() -> ModelManager.getModelField("TestOrder", "status"))
                .thenReturn(metaField("TestOrder", "status", FieldType.OPTION, null));

        // Employee → profileId (its own 1:1 sub-record) → Profile → idType (M2O) → IdType
        mm.when(() -> ModelManager.existField("Employee", "profileId")).thenReturn(true);
        mm.when(() -> ModelManager.getModelField("Employee", "profileId"))
                .thenReturn(metaField("Employee", "profileId", FieldType.ONE_TO_ONE, "Profile"));
        mm.when(() -> ModelManager.existField("Profile", "idType")).thenReturn(true);
        mm.when(() -> ModelManager.getModelField("Profile", "idType"))
                .thenReturn(metaField("Profile", "idType", FieldType.MANY_TO_ONE, "IdType"));
        mm.when(() -> ModelManager.existField("Profile", "notes")).thenReturn(true);
        mm.when(() -> ModelManager.getModelField("Profile", "notes"))
                .thenReturn(metaField("Profile", "notes", FieldType.STRING, null));
        mm.when(() -> ModelManager.existField("IdType", "name")).thenReturn(true);
        mm.when(() -> ModelManager.getModelField("IdType", "name"))
                .thenReturn(metaField("IdType", "name", FieldType.STRING, null));
        mm.when(() -> ModelManager.existField("IdType", "country")).thenReturn(true);
        mm.when(() -> ModelManager.getModelField("IdType", "country"))
                .thenReturn(metaField("IdType", "country", FieldType.MANY_TO_ONE, "CountryRegion"));

        // Everything past deptId is deliberately VALID: the rejection test below must fail on the
        // root's field type alone, or removing that gate would surface as a different error and the
        // test could not tell the difference.
        mm.when(() -> ModelManager.existField("Department", "company")).thenReturn(true);
        mm.when(() -> ModelManager.getModelField("Department", "company"))
                .thenReturn(metaField("Department", "company", FieldType.MANY_TO_ONE, "LegalEntity"));
        mm.when(() -> ModelManager.existField("LegalEntity", "name")).thenReturn(true);
        mm.when(() -> ModelManager.getModelField("LegalEntity", "name"))
                .thenReturn(metaField("LegalEntity", "name", FieldType.STRING, null));
    }

    private ImportFieldDTO importField(String fieldName, Boolean ignoreEmpty) {
        ImportFieldDTO dto = new ImportFieldDTO();
        dto.setFieldName(fieldName);
        dto.setHeader(fieldName);
        dto.setIgnoreEmpty(ignoreEmpty);
        return dto;
    }

    /** Company metadata as far as the second lookup reads it: the type of each lookup column. */
    private MockedStatic<ModelManager> companyFields(Map<String, FieldType> types) {
        MockedStatic<ModelManager> mm = Mockito.mockStatic(ModelManager.class);
        types.forEach((field, type) -> mm.when(() -> ModelManager.getModelFieldOrNull("Company", field))
                .thenReturn(metaField("Company", field, type, null)));
        return mm;
    }

    private MetaField metaField(String modelName, String fieldName, FieldType fieldType, String relatedModel) {
        MetaField mf = new MetaField();
        ReflectionTestUtils.setField(mf, "modelName", modelName);
        ReflectionTestUtils.setField(mf, "fieldName", fieldName);
        ReflectionTestUtils.setField(mf, "fieldType", fieldType);
        ReflectionTestUtils.setField(mf, "label", fieldName);
        if (relatedModel != null) {
            ReflectionTestUtils.setField(mf, "relatedModel", relatedModel);
        }
        return mf;
    }
}
