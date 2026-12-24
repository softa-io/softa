package io.softa.starter.file.excel.imports.handler;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.exception.ValidationException;
import io.softa.framework.orm.enums.FieldType;
import io.softa.framework.orm.meta.MetaField;
import io.softa.framework.orm.meta.MetaOptionItem;
import io.softa.framework.orm.meta.OptionManager;
import io.softa.starter.file.dto.ImportFieldDTO;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ImportHandlersTest {

    @AfterEach
    void tearDown() {
        optionSetMap().clear();
    }

    @Test
    void dateHandlerFormatsDateString() {
        DateHandler handler = new DateHandler(metaField(FieldType.DATE, "Start Date", "startDate", null), new ImportFieldDTO());

        assertEquals("2024-09-01", handler.handleValue("2024-9"));
    }

    @Test
    void dateHandlerRejectsInvalidDateString() {
        DateHandler handler = new DateHandler(metaField(FieldType.DATE, "Start Date", "startDate", null), new ImportFieldDTO());

        ValidationException failure =
                assertThrows(ValidationException.class, () -> handler.handleValue("invalid-date"));
        assertEquals("Start Date must be a date in yyyy-MM-dd format, e.g. 2026-12-18. The file has \"invalid-date\".",
                failure.getMessage());
    }

    @Test
    void dateTimeHandlerFormatsDateTimeString() {
        DateTimeHandler handler = new DateTimeHandler(metaField(FieldType.DATE_TIME, "Start Time", "startTime", null),
                new ImportFieldDTO());

        assertEquals("2024-09-05 01:30:00", handler.handleValue("2024-9-5 1:30"));
    }

    @Test
    void dateTimeHandlerRejectsInvalidDateTimeString() {
        DateTimeHandler handler = new DateTimeHandler(metaField(FieldType.DATE_TIME, "Start Time", "startTime", null),
                new ImportFieldDTO());

        ValidationException failure =
                assertThrows(ValidationException.class, () -> handler.handleValue("2024-13-40 25:61"));
        assertEquals("Start Time must be a date and time in yyyy-MM-dd HH:mm format, e.g. 2026-12-18 09:30. The file has \"2024-13-40 25:61\".",
                failure.getMessage());
    }

    @Test
    void timeHandlerFormatsTimeString() {
        TimeHandler handler = new TimeHandler(metaField(FieldType.TIME, "Clock In", "clockIn", null), new ImportFieldDTO());

        assertEquals("02:30:00", handler.handleValue("2:30"));
    }

    @Test
    void timeHandlerRejectsInvalidTimeString() {
        TimeHandler handler = new TimeHandler(metaField(FieldType.TIME, "Clock In", "clockIn", null), new ImportFieldDTO());

        ValidationException failure =
                assertThrows(ValidationException.class, () -> handler.handleValue("25:61"));
        assertEquals("Clock In must be a time in HH:mm format, e.g. 09:30. The file has \"25:61\".",
                failure.getMessage());
    }

    @Test
    void optionHandlerResolvesOptionNameToCode() {
        registerOptionSet("status_set", optionItem("OPEN", "Open"));
        OptionHandler handler = new OptionHandler(metaField(FieldType.OPTION, "Status", "status", "status_set"),
                new ImportFieldDTO());

        assertEquals("OPEN", handler.handleValue("Open"));
    }

    @Test
    void optionHandlerRejectsUnknownOption() {
        registerOptionSet("status_set", optionItem("OPEN", "Open"));
        OptionHandler handler = new OptionHandler(metaField(FieldType.OPTION, "Status", "status", "status_set"),
                new ImportFieldDTO());

        ValidationException failure =
                assertThrows(ValidationException.class, () -> handler.handleValue("Unknown"));
        assertEquals("Status must be Open. The file has \"Unknown\".",
                failure.getMessage());
    }

    @Test
    void anUnknownOptionIsAnsweredWithTheOnesTheColumnTakes() {
        registerOptionSet("side_set", optionItem("CheckIn", "Check In"), optionItem("CheckOut", "Check Out"),
                optionItem("Break", "Break"));
        OptionHandler handler = new OptionHandler(metaField(FieldType.OPTION, "Check In Type", "side", "side_set"),
                new ImportFieldDTO());

        ValidationException failure = assertThrows(ValidationException.class, () -> handler.handleValue(" In "));
        assertEquals("Check In Type must be Check In, Check Out or Break. The file has \"In\".", failure.getMessage());
    }

    @Test
    void aLongOptionListIsNotSpelledOut() {
        MetaOptionItem[] countries = java.util.stream.IntStream.rangeClosed(1, 11)
                .mapToObj(i -> optionItem("C" + i, "Country " + i)).toArray(MetaOptionItem[]::new);
        registerOptionSet("country_set", countries);
        OptionHandler handler = new OptionHandler(metaField(FieldType.OPTION, "Nationality", "nationality", "country_set"),
                new ImportFieldDTO());

        ValidationException failure = assertThrows(ValidationException.class, () -> handler.handleValue("Mars"));
        assertEquals("Nationality has no option \"Mars\". Choose one from this column's dropdown in the import template.", failure.getMessage());
    }

    @Test
    void multiOptionHandlerResolvesMixedCodesAndNames() {
        registerOptionSet("tag_set", optionItem("ACTIVE", "Active"), optionItem("PENDING", "Pending"));
        MultiOptionHandler handler = new MultiOptionHandler(metaField(FieldType.MULTI_OPTION, "Tags", "tags", "tag_set"),
                new ImportFieldDTO());

        assertEquals(List.of("ACTIVE", "PENDING"), handler.handleValue("ACTIVE,Pending"));
    }

    /**
     * {@code "Active, Pending"} — a comma AND a space, which is how people write a list.
     *
     * <p>Splitting on the comma alone leaves the space on the front of every value after the first,
     * and neither the code nor the label lookup matches it. What made this worth a test is the error
     * it produced: {@code does not exist item ` Pending`}, whose leading space is invisible in a
     * terminal and a browser alike — so it reads as "Pending does not exist" while Pending is sitting
     * right there in the dropdown, and nothing points at the space.
     */
    @Test
    void multiOptionHandlerAcceptsTheSpaceAfterTheComma() {
        registerOptionSet("tag_set", optionItem("ACTIVE", "Active"), optionItem("PENDING", "Pending"));
        MultiOptionHandler handler = new MultiOptionHandler(metaField(FieldType.MULTI_OPTION, "Tags", "tags", "tag_set"),
                new ImportFieldDTO());

        assertEquals(List.of("ACTIVE", "PENDING"), handler.handleValue("Active, Pending"));
    }

    /** A gap between two commas is spacing, not an item — and there is no item it could name. */
    @Test
    void multiOptionHandlerSkipsASegmentThatIsOnlySpacing() {
        registerOptionSet("tag_set", optionItem("ACTIVE", "Active"), optionItem("PENDING", "Pending"));
        MultiOptionHandler handler = new MultiOptionHandler(metaField(FieldType.MULTI_OPTION, "Tags", "tags", "tag_set"),
                new ImportFieldDTO());

        assertEquals(List.of("ACTIVE", "PENDING"), handler.handleValue("Active , , Pending"));
    }

    @Test
    void multiOptionHandlerRejectsUnknownOption() {
        registerOptionSet("tag_set", optionItem("ACTIVE", "Active"));
        MultiOptionHandler handler = new MultiOptionHandler(metaField(FieldType.MULTI_OPTION, "Tags", "tags", "tag_set"),
                new ImportFieldDTO());

        ValidationException failure =
                assertThrows(ValidationException.class, () -> handler.handleValue("Missing"));
        assertEquals("Tags can only contain Active. The file has \"Missing\".",
                failure.getMessage());
    }

    @Test
    void aBlankCellTakesTheTemplateDefaultRatherThanFailingRequired() {
        // The per-country Country column: metadata-required, and given a template default (SG / NZ)
        // precisely so the user leaves it blank. Default must win over the required check, or the
        // blank the default exists for is rejected.
        ImportFieldDTO dto = new ImportFieldDTO();
        dto.setRequired(true);
        dto.setDefaultValue("SG");
        DefaultHandler handler = new DefaultHandler(
                metaField(FieldType.MANY_TO_ONE, "Country", "country", null), dto);

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("country", "");
        handler.handleRow(row);

        assertEquals("SG", row.get("country"));
    }

    /**
     * A required cell reports the column the reader is looking at, not the sub-record behind it.
     *
     * <p>A dotted column is handled by its ROOT field's metadata, so every required column under one
     * sub-record used to report that root's label: five blank columns produced "The field `Employee
     * Profile` is required" five times, with nothing saying which five. The employee template has a
     * dozen such columns.
     */
    @Test
    void aRequiredCellNamesItsOwnColumn() {
        ImportFieldDTO dto = new ImportFieldDTO();
        dto.setRequired(true);
        dto.setHeader("Personal Email");
        DefaultHandler handler = new DefaultHandler(
                metaField(FieldType.ONE_TO_ONE, "Employee Profile", "employeeProfileId", null), dto);

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("employeeProfileId", "");

        ValidationException failure =
                assertThrows(ValidationException.class, () -> handler.handleRow(row));
        assertEquals("The field `Personal Email` is required",
                failure.getMessage().replace("{0}", "Personal Email"));
    }

    @Test
    void aBlankRequiredCellWithNoDefaultStillFails() {
        // No default means the blank is genuinely missing — requiredness still bites.
        ImportFieldDTO dto = new ImportFieldDTO();
        dto.setRequired(true);
        DefaultHandler handler = new DefaultHandler(
                metaField(FieldType.STRING, "Code", "code", null), dto);

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("code", "");
        assertThrows(ValidationException.class, () -> handler.handleRow(row));
    }

    @Test
    void aBlankOptionalCellWithNoDefaultIsDroppedWhenIgnoreEmpty() {
        // Absent from the row so create applies the model's own default rather than an empty string.
        ImportFieldDTO dto = new ImportFieldDTO();
        dto.setIgnoreEmpty(true);
        DefaultHandler handler = new DefaultHandler(
                metaField(FieldType.STRING, "Remark", "remark", null), dto);

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("remark", "");
        handler.handleRow(row);

        assertEquals(false, row.containsKey("remark"));
    }

    private MetaField metaField(FieldType fieldType, String label, String fieldName, String optionSetCode) {
        MetaField metaField = new MetaField();
        ReflectionTestUtils.setField(metaField, "fieldType", fieldType);
        ReflectionTestUtils.setField(metaField, "label", label);
        ReflectionTestUtils.setField(metaField, "fieldName", fieldName);
        ReflectionTestUtils.setField(metaField, "modelName", "demo.model");
        ReflectionTestUtils.setField(metaField, "optionSetCode", optionSetCode);
        return metaField;
    }

    private MetaOptionItem optionItem(String itemCode, String label) {
        MetaOptionItem metaOptionItem = new MetaOptionItem();
        ReflectionTestUtils.setField(metaOptionItem, "itemCode", itemCode);
        ReflectionTestUtils.setField(metaOptionItem, "label", label);
        return metaOptionItem;
    }

    private void registerOptionSet(String optionSetCode, MetaOptionItem... items) {
        Map<String, MetaOptionItem> optionItems = new LinkedHashMap<>();
        for (MetaOptionItem item : items) {
            optionItems.put(item.getItemCode(), item);
        }
        optionSetMap().put(optionSetCode, optionItems);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Map<String, MetaOptionItem>> optionSetMap() {
        return (Map<String, Map<String, MetaOptionItem>>) ReflectionTestUtils.getField(OptionManager.class,
                "META_OPTION_SET_MAP");
    }

    /**
     * Yes / No are what the export writes and what a person types; true / false are what the
     * option set stores. Both must come back in, in any casing — the handler used to lower-case
     * the cell before matching it against the labels, which are `Yes` / `No`, so the label half
     * of its advertised compatibility never matched and every exported boolean column failed.
     */
    @Test
    void booleanHandler_takesLabelAndItemCodeInAnyCasing() {
        registerOptionSet("BooleanValue", optionItem("true", "Yes"), optionItem("false", "No"));
        BooleanHandler handler = new BooleanHandler(metaField(FieldType.BOOLEAN, "Active", "active", null), new ImportFieldDTO());

        for (String yes : new String[] {"Yes", "yes", "YES", " Yes ", "true", "TRUE"}) {
            assertEquals(Boolean.TRUE, handler.handleValue(yes), yes);
        }
        for (String no : new String[] {"No", "no", "false", "False"}) {
            assertEquals(Boolean.FALSE, handler.handleValue(no), no);
        }
        assertThrows(ValidationException.class, () -> handler.handleValue("1"));
    }
}
