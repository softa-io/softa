package io.softa.starter.file.excel.imports;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.softa.framework.base.exception.ValidationException;
import io.softa.framework.orm.constant.FileConstant;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.service.ModelService;
import io.softa.starter.file.dto.ImportDataDTO;
import io.softa.starter.file.dto.ImportFieldDTO;
import io.softa.starter.file.dto.ImportTemplateDTO;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Two rows of one sheet carrying the same unique key.
 *
 * <p>The database pre-check answers "does this already exist" and says nothing about the file itself,
 * so this was previously not checked at all. It is not a database problem: under
 * {@code CREATE_OR_UPDATE} the first row creates the record and the second updates it, and the sheet
 * quietly resolves to <b>last</b> wins — the opposite of what the templates specify. An operator who
 * pastes a corrected row above the original ends up with the original.
 */
class UniqueConstraintValidatorInFileTest {

    private final UniqueConstraintValidator validator = new UniqueConstraintValidator();

    @Test
    void theFirstRowWithAKeyWinsAndTheRestAreReturnedWithAReason() {
        List<Map<String, Object>> rows = rows(
                row("code", "ADR001", "line1", "first"),
                row("code", "ADR002", "line1", "other"),
                row("code", "ADR001", "line1", "second"));

        mark(List.of("code"), rows, true);

        assertThat(rows.get(0)).as("the first occurrence takes effect")
                .doesNotContainKey(FileConstant.FAILED_REASON);
        assertThat(rows.get(1)).as("a different key is untouched")
                .doesNotContainKey(FileConstant.FAILED_REASON);
        assertThat(rows.get(2).get(FileConstant.FAILED_REASON).toString())
                .as("and the operator is told why the row did not land")
                .isEqualTo("Row 2 already has ADR001 in this file; only the first one is imported.");
    }

    @Test
    void aBlankKeyIsNeverADuplicateOfAnother() {
        // A blank key is what a new record looks like — the child templates say so outright: "为空代表
        // 新增". Two new records are two records, not one record written twice.
        List<Map<String, Object>> rows = rows(
                row("code", "", "line1", "new one"),
                row("code", "", "line1", "new two"),
                row("code", null, "line1", "new three"));

        mark(List.of("code"), rows, true);

        assertThat(rows).allSatisfy(row ->
                assertThat(row).doesNotContainKey(FileConstant.FAILED_REASON));
    }

    @Test
    void aRowThatAlreadyFailedIsNotConsideredTheWinner() {
        // Otherwise a row rejected earlier in the pipeline would still claim the key, and the good row
        // below it would be dropped as its duplicate — losing both.
        Map<String, Object> broken = row("code", "ADR001", "line1", "bad");
        broken.put(FileConstant.FAILED_REASON, "Employee not found: E9");
        List<Map<String, Object>> rows = rows(broken, row("code", "ADR001", "line1", "good"));

        mark(List.of("code"), rows, true);

        assertThat(rows.get(1)).as("the surviving row keeps the key")
                .doesNotContainKey(FileConstant.FAILED_REASON);
    }

    @Test
    void allFieldsOfACompositeKeyHaveToMatch() {
        List<Map<String, Object>> rows = rows(
                row("employeeId", 1L, "type", "HOME"),
                row("employeeId", 1L, "type", "WORK"),
                row("employeeId", 2L, "type", "HOME"),
                row("employeeId", 1L, "type", "HOME"));

        mark(List.of("employeeId", "type"), rows, true);

        assertThat(rows.get(0)).doesNotContainKey(FileConstant.FAILED_REASON);
        assertThat(rows.get(1)).doesNotContainKey(FileConstant.FAILED_REASON);
        assertThat(rows.get(2)).doesNotContainKey(FileConstant.FAILED_REASON);
        assertThat(rows.get(3)).containsKey(FileConstant.FAILED_REASON);
    }

    @Test
    void aTemplateThatDeclaresNoUniqueKeyIsLeftAlone() {
        // Nothing identifies a record, so nothing can be said to repeat.
        List<Map<String, Object>> rows = rows(row("code", "ADR001"), row("code", "ADR001"));

        mark(List.of(), rows, true);

        assertThat(rows).allSatisfy(row ->
                assertThat(row).doesNotContainKey(FileConstant.FAILED_REASON));
    }

    @Test
    void withoutSkipExceptionTheWholeImportStops() {
        // Same bargain as every other check in this pipeline: skipException is the template author
        // saying whether one bad row costs the batch.
        List<Map<String, Object>> rows = rows(row("code", "ADR001"), row("code", "ADR001"));

        assertThatThrownBy(() -> mark(List.of("code"), rows, false))
                .isInstanceOf(ValidationException.class)
                .hasMessage("Row 2 already has ADR001 in this file; only the first one is imported.");
    }

    @Test
    void theReasonQuotesWhatTheCellsHoldNotTheResolvedKey() {
        // By now the employee is an id and the option a code; the reader has neither in their file.
        ImportTemplateDTO template = template(List.of("employeeId", "attendanceDate", "checkInType"),
                "employeeId.code", "checkInType", "attendanceDate", "checkInTime");
        ImportDataDTO data = new ImportDataDTO();
        data.setRows(rows(
                row("employeeId", 8L, "attendanceDate", "2026-12-18", "checkInType", "CheckIn"),
                row("employeeId", 9L, "attendanceDate", "2026-12-18", "checkInType", "CheckIn"),
                row("employeeId", 9L, "attendanceDate", "2026-12-18", "checkInType", "CheckIn")));
        data.setOriginalRows(rows(
                row("employeeId.code", "E8", "attendanceDate", "2026-12-18", "checkInType", "Check In"),
                row("employeeId.code", "E9", "attendanceDate", "2026-12-18", "checkInType", "Check In"),
                row("employeeId.code", " E9 ", "attendanceDate", "2026/12/18", "checkInType", "Check In")));

        validator.markInFileDuplicates(template, data, true);

        assertThat(data.getRows().get(2).get(FileConstant.FAILED_REASON))
                .isEqualTo("Row 3 already has E9 / 2026/12/18 / Check In in this file; only the first one is imported.");
    }

    @Test
    void aStoredDuplicateIsQuotedTheSameWay() {
        ModelService<?> modelService = mock(ModelService.class);
        when(modelService.searchList(anyString(), any(FlexQuery.class)))
                .thenReturn(List.of(row("employeeId", 9L, "type", "HOME")));
        ReflectionTestUtils.setField(validator, "modelService", modelService);
        ImportTemplateDTO template = template(List.of("employeeId", "type"), "employeeId.code");
        template.setModelName("Address");
        ImportDataDTO data = new ImportDataDTO();
        data.setRows(rows(row("employeeId", 9L, "type", "HOME"), row("employeeId", 8L, "type", "HOME")));
        data.setOriginalRows(rows(row("employeeId.code", "E9"), row("employeeId.code", "E8")));

        validator.validate(template, data, true);

        assertThat(data.getRows().get(0).get(FileConstant.FAILED_REASON))
                .as("a value no cell gives, a template default, shows as itself")
                .isEqualTo("A record with E9 / HOME already exists.");
        assertThat(data.getRows().get(1)).doesNotContainKey(FileConstant.FAILED_REASON);
    }

    /** The rows as read are the rows as given: what these cases ask is which row wins. */
    private void mark(List<String> uniqueConstraints, List<Map<String, Object>> rows, boolean skipException) {
        ImportDataDTO data = new ImportDataDTO();
        data.setRows(rows);
        data.setOriginalRows(rows);
        validator.markInFileDuplicates(template(uniqueConstraints, uniqueConstraints.toArray(String[]::new)), data,
                skipException);
    }

    private static ImportTemplateDTO template(List<String> uniqueConstraints, String... columns) {
        ImportTemplateDTO template = new ImportTemplateDTO();
        template.setUniqueConstraints(uniqueConstraints);
        for (String column : columns) {
            ImportFieldDTO field = new ImportFieldDTO();
            field.setFieldName(column);
            template.addImportField(field);
        }
        return template;
    }

    private static Map<String, Object> row(Object... keyValues) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            row.put((String) keyValues[i], keyValues[i + 1]);
        }
        return row;
    }

    @SafeVarargs
    private static List<Map<String, Object>> rows(Map<String, Object>... rows) {
        return new ArrayList<>(List.of(rows));
    }
}
