package io.softa.starter.file.excel.imports;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import io.softa.framework.base.exception.ValidationException;
import io.softa.framework.orm.enums.FieldType;
import io.softa.framework.orm.meta.MetaField;
import io.softa.framework.orm.meta.ModelManager;
import io.softa.starter.file.dto.ImportFieldDTO;
import io.softa.starter.file.dto.ImportTemplateDTO;
import io.softa.starter.file.entity.ImportTemplate;
import io.softa.starter.file.entity.ImportTemplateField;
import io.softa.starter.file.enums.ImportRule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * What the application's processors say about one model's import: the settings the import dialog is
 * told, the rule the history records, and who writes.
 */
class ImportRowProcessorsTest {

    private static ImportRowProcessor serving(String model, ImportSettings settings, boolean writes) {
        return new ImportRowProcessor() {
            @Override
            public String modelName() {
                return model;
            }

            @Override
            public ImportSettings settingsFor(String modelName) {
                return settings;
            }

            @Override
            public boolean writesRows(String modelName) {
                return writes;
            }

            @Override
            public void process(String modelName, List<Map<String, Object>> rows, Map<String, Object> env,
                                boolean validateOnly) {
            }
        };
    }

    @Test
    void aModelNoProcessorServesHasNoFixedSettings() {
        ImportRowProcessors processors = new ImportRowProcessors(List.of(
                serving("ClockImport", new ImportSettings(ImportRule.CREATE_OR_UPDATE, List.of("employeeId")), true)));

        assertThat(processors.settingsOf("Employee")).isNull();
        assertThat(processors.writesRows("Employee")).isFalse();
        assertThat(processors.importRuleOf("Employee", ImportRule.ONLY_UPDATE)).isEqualTo(ImportRule.ONLY_UPDATE);
    }

    @Test
    void anImportWithNoKeyIsStillFixed() {
        // Only Create matches on nothing; the settings are fixed all the same, and the dialog is told so.
        ImportRowProcessors processors = new ImportRowProcessors(List.of(
                serving("LeaveImport", new ImportSettings(ImportRule.ONLY_CREATE, null), true)));

        ImportSettings settings = processors.settingsOf("LeaveImport");
        assertThat(settings).isNotNull();
        assertThat(settings.importRule()).isEqualTo(ImportRule.ONLY_CREATE);
        assertThat(settings.uniqueConstraints()).isEmpty();
    }

    @Test
    void theFixedSettingsAreWrittenOntoTheImport() {
        ImportRowProcessors processors = new ImportRowProcessors(List.of(
                serving("ClockImport", new ImportSettings(ImportRule.CREATE_OR_UPDATE,
                        List.of("employeeId", "attendanceDate")), true)));
        ImportTemplateDTO dto = new ImportTemplateDTO();
        dto.setModelName("ClockImport");
        dto.setImportRule(ImportRule.ONLY_UPDATE);
        dto.setUniqueConstraints(List.of("code"));

        processors.applySettings(dto);

        assertThat(dto.getImportRule()).isEqualTo(ImportRule.CREATE_OR_UPDATE);
        assertThat(dto.getUniqueConstraints()).containsExactly("employeeId", "attendanceDate");
        assertThat(processors.importRuleOf("ClockImport", ImportRule.ONLY_UPDATE)).isEqualTo(ImportRule.CREATE_OR_UPDATE);
    }

    @Test
    void twoProcessorsBoundToOneModelStopTheApplication_namingBoth() {
        ImportRowProcessor first = serving("ClockImport", null, false);
        ImportRowProcessor second = serving("ClockImport", null, true);

        assertThatThrownBy(() -> new ImportRowProcessors(List.of(first, second)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ClockImport")
                .hasMessageContaining(first.getClass().getName())
                .hasMessageContaining(second.getClass().getName());
    }

    @Test
    void aProcessorBoundToNoModelStopsTheApplication() {
        assertThatThrownBy(() -> new ImportRowProcessors(List.of(serving(" ", null, false))))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void eachModelGetsItsOwnProcessor() {
        ImportRowProcessor clock = serving("ClockImport", null, true);
        ImportRowProcessor leave = serving("LeaveImport", null, false);
        ImportRowProcessors processors = new ImportRowProcessors(List.of(clock, leave));

        assertThat(processors.of("ClockImport")).isSameAs(clock);
        assertThat(processors.of("LeaveImport")).isSameAs(leave);
        assertThat(processors.of("Employee")).isNull();
        assertThat(processors.writesRows("ClockImport")).isTrue();
        assertThat(processors.writesRows("LeaveImport")).isFalse();
    }

    @Test
    void aTemplateSaysTheRuleItsImportRunsUnder() {
        ImportRowProcessors processors = new ImportRowProcessors(List.of(
                serving("ClockImport", new ImportSettings(ImportRule.ONLY_CREATE, List.of()), true)));
        ImportTemplate clock = template("ClockImport");
        ImportTemplate other = template("Department");

        processors.applySettings(clock);
        processors.applySettings(other);

        assertThat(clock.getImportRule()).isEqualTo(ImportRule.ONLY_CREATE);
        assertThat(clock.getUniqueConstraints()).isEmpty();
        assertThat(other.getImportRule()).isEqualTo(ImportRule.CREATE_OR_UPDATE);
        assertThat(other.getUniqueConstraints()).containsExactly("code");
    }

    private static ImportTemplate template(String model) {
        ImportTemplate template = new ImportTemplate();
        template.setModelName(model);
        template.setImportRule(ImportRule.CREATE_OR_UPDATE);
        template.setUniqueConstraints(List.of("code"));
        return template;
    }

    private static MetaField required(String name, FieldType type) {
        MetaField field = mock(MetaField.class);
        when(field.getFieldName()).thenReturn(name);
        when(field.getLabel()).thenReturn(name);
        when(field.getFieldType()).thenReturn(type);
        when(field.isRequired()).thenReturn(true);
        return field;
    }

    private static ImportFieldDTO column(String name) {
        ImportFieldDTO column = new ImportFieldDTO();
        column.setFieldName(name);
        return column;
    }

    @Test
    void aNumberTheSystemGivesIsNotAskedOfTheFile() {
        MetaField code = required("code", FieldType.STRING);
        when(code.isAutoSequence()).thenReturn(true);
        MetaField reason = required("reason", FieldType.STRING);
        ImportTemplateDTO dto = new ImportTemplateDTO();
        dto.setModelName("ClockImport");
        ImportFieldDTO reasonColumn = column("reason");
        ImportFieldDTO codeColumn = column("code");
        dto.setImportFields(List.of(reasonColumn, codeColumn));

        try (MockedStatic<ModelManager> models = mockStatic(ModelManager.class)) {
            models.when(() -> ModelManager.getModelFields("ClockImport")).thenReturn(List.of(code, reason));
            ImportRowProcessors processors = new ImportRowProcessors(List.of(serving("ClockImport", null, true)));
            processors.holdToRequiredColumns(dto);
            assertThat(reasonColumn.getRequired()).isTrue();
            assertThat(codeColumn.getRequired()).isNotEqualTo(Boolean.TRUE);

            dto.setImportFields(List.of(reasonColumn));
            assertThatCode(() -> processors.holdToRequiredColumns(dto)).doesNotThrowAnyException();
        }
    }

    @Test
    void aRequiredSubRecordDoesNotMakeEachOfItsColumnsRequired() {
        MetaField profile = required("profileId", FieldType.ONE_TO_ONE);
        MetaField employee = required("employeeId", FieldType.MANY_TO_ONE);
        ImportFieldDTO pass = column("profileId.passType.name");
        ImportFieldDTO gender = column("profileId.gender");
        ImportFieldDTO code = column("employeeId.code");
        ImportTemplateDTO dto = new ImportTemplateDTO();
        dto.setModelName("ClockImport");
        dto.setImportFields(List.of(pass, gender, code));

        try (MockedStatic<ModelManager> models = mockStatic(ModelManager.class)) {
            models.when(() -> ModelManager.getModelFields("ClockImport")).thenReturn(List.of(profile, employee));
            ImportRowProcessors processors = new ImportRowProcessors(List.of(serving("ClockImport", null, true)));
            processors.holdToRequiredColumns(dto);
            assertThat(code.getRequired()).isTrue();
            assertThat(pass.getRequired()).isNotEqualTo(Boolean.TRUE);
            assertThat(gender.getRequired()).isNotEqualTo(Boolean.TRUE);

            // A column naming the profile itself is the field the model requires.
            ImportFieldDTO whole = column("profileId");
            dto.setImportFields(List.of(whole, code));
            processors.holdToRequiredColumns(dto);
            assertThat(whole.getRequired()).isTrue();

            // Still a file has to say something of the profile.
            dto.setImportFields(List.of(code));
            assertThatThrownBy(() -> processors.holdToRequiredColumns(dto)).hasMessageContaining("profileId");
        }
    }

    @Test
    void aFileLeavingOutAColumnOfTheFixedKeyIsRefused() {
        MetaField code = required("code", FieldType.STRING);
        ImportRowProcessors processors = new ImportRowProcessors(List.of(serving("ClockImport",
                new ImportSettings(ImportRule.CREATE_OR_UPDATE, List.of("employeeId", "code")), false)));
        ImportTemplateDTO dto = new ImportTemplateDTO();
        dto.setModelName("ClockImport");

        try (MockedStatic<ModelManager> models = mockStatic(ModelManager.class)) {
            models.when(() -> ModelManager.getModelFields("ClockImport")).thenReturn(List.of(code));
            dto.setImportFields(List.of(column("employeeId.code")));
            assertThatThrownBy(() -> processors.holdToFixedKey(dto))
                    .isInstanceOf(ValidationException.class).hasMessageContaining("code");

            // A relation stated by a key of its own supplies the key field.
            dto.setImportFields(List.of(column("employeeId.code"), column("code")));
            assertThatCode(() -> processors.holdToFixedKey(dto)).doesNotThrowAnyException();
        }
    }

    @Test
    void aKeyColumnThePersonMayNotWriteIsSaidToBeTheirsToWrite() {
        ImportRowProcessors processors = new ImportRowProcessors(List.of(serving("ClockImport",
                new ImportSettings(ImportRule.CREATE_OR_UPDATE, List.of("code")), false)));
        ImportTemplateDTO dto = new ImportTemplateDTO();
        dto.setModelName("ClockImport");
        dto.setImportFields(List.of());
        dto.setWithheldFields(List.of(column("code")));

        try (MockedStatic<ModelManager> models = mockStatic(ModelManager.class)) {
            models.when(() -> ModelManager.getModelFields("ClockImport")).thenReturn(List.of());
            assertThatThrownBy(() -> processors.holdToFixedKey(dto)).hasMessageContaining("You may not write");
        }
    }

    @Test
    void noFixedKeyAsksNoColumn() {
        ImportRowProcessors processors = new ImportRowProcessors(List.of(serving("LeaveImport",
                new ImportSettings(ImportRule.ONLY_CREATE, List.of()), true)));
        ImportTemplateDTO dto = new ImportTemplateDTO();
        dto.setModelName("LeaveImport");
        dto.setImportFields(List.of());

        assertThatCode(() -> processors.holdToFixedKey(dto)).doesNotThrowAnyException();
    }

    @Test
    void aRequiredColumnThePersonMayNotWriteIsSaidToBeTheirsToWrite() {
        MetaField employee = required("employeeId", FieldType.MANY_TO_ONE);
        ImportTemplateDTO dto = new ImportTemplateDTO();
        dto.setModelName("ClockImport");
        dto.setImportFields(List.of());
        dto.setWithheldFields(List.of(column("employeeId.code")));

        try (MockedStatic<ModelManager> models = mockStatic(ModelManager.class)) {
            models.when(() -> ModelManager.getModelFields("ClockImport")).thenReturn(List.of(employee));
            ImportRowProcessors processors = new ImportRowProcessors(List.of(serving("ClockImport", null, true)));
            assertThatThrownBy(() -> processors.holdToRequiredColumns(dto))
                    .hasMessageContaining("You may not write").hasMessageContaining("employeeId");
        }
    }

    @Test
    void aTemplateMarksTheColumnsTheImportWillRequire_refusingNothing() {
        MetaField reason = required("reason", FieldType.STRING);
        MetaField date = required("startDate", FieldType.DATE);
        ImportFieldDTO reasonColumn = column("reason");
        ImportTemplateDTO dto = new ImportTemplateDTO();
        dto.setModelName("ClockImport");
        dto.setImportFields(List.of(reasonColumn));

        try (MockedStatic<ModelManager> models = mockStatic(ModelManager.class)) {
            models.when(() -> ModelManager.getModelFields("ClockImport")).thenReturn(List.of(reason, date));
            ImportRowProcessors processors = new ImportRowProcessors(List.of(serving("ClockImport", null, true)));
            // The template leaves out startDate: a download is not refused for it.
            assertThatCode(() -> processors.markRequiredColumns(dto)).doesNotThrowAnyException();
            assertThat(reasonColumn.getRequired()).isTrue();
        }
    }

    @Test
    void aProcessorMatchingRowsWithNoKeyStopsTheApplication_unlessItWritesThemItself() {
        assertThatThrownBy(() -> new ImportRowProcessors(List.of(
                serving("ClockImport", new ImportSettings(ImportRule.CREATE_OR_UPDATE, List.of()), false))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("no key");
        assertThatCode(() -> new ImportRowProcessors(List.of(
                serving("ClockImport", new ImportSettings(ImportRule.CREATE_OR_UPDATE, List.of()), true))))
                .doesNotThrowAnyException();
        assertThatCode(() -> new ImportRowProcessors(List.of(
                serving("LeaveImport", new ImportSettings(ImportRule.ONLY_CREATE, List.of()), false))))
                .doesNotThrowAnyException();
    }

    @Test
    void theFixedKeysColumnsAreRequired_soTheFileHeaderIsAskedForThem() {
        ImportRowProcessors processors = new ImportRowProcessors(List.of(serving("ClockImport",
                new ImportSettings(ImportRule.CREATE_OR_UPDATE, List.of("employeeId")), false)));
        ImportFieldDTO employee = column("employeeId.code");
        ImportFieldDTO remark = column("remark");
        ImportTemplateDTO dto = new ImportTemplateDTO();
        dto.setModelName("ClockImport");
        dto.setImportFields(List.of(employee, remark));

        processors.holdToFixedKey(dto);

        assertThat(employee.getRequired()).isTrue();
        assertThat(remark.getRequired()).isNotEqualTo(Boolean.TRUE);
    }

    @Test
    void aRequiredRelationStatedBySeveralColumnsAsksForEachOfThem() {
        MetaField employee = required("employeeId", FieldType.MANY_TO_ONE);
        ImportFieldDTO code = column("employeeId.code");
        ImportFieldDTO name = column("employeeId.name");
        ImportTemplateDTO dto = new ImportTemplateDTO();
        dto.setModelName("ClockImport");
        dto.setImportFields(List.of(code, name));

        try (MockedStatic<ModelManager> models = mockStatic(ModelManager.class)) {
            models.when(() -> ModelManager.getModelFields("ClockImport")).thenReturn(List.of(employee));
            new ImportRowProcessors(List.of(serving("ClockImport", null, true))).holdToRequiredColumns(dto);
        }

        // Looked up together as one key, so the key needs every part.
        assertThat(code.getRequired()).isTrue();
        assertThat(name.getRequired()).isTrue();
    }

    @Test
    void aListedTemplateShowsTheColumnsItsImportWillRequire() {
        MetaField date = required("startDate", FieldType.DATE);
        ImportTemplate template = template("ClockImport");
        ImportTemplateField dateField = new ImportTemplateField();
        dateField.setFieldName("startDate");
        ImportTemplateField remarkField = new ImportTemplateField();
        remarkField.setFieldName("remark");
        template.setImportFields(new ArrayList<>(List.of(dateField, remarkField)));

        try (MockedStatic<ModelManager> models = mockStatic(ModelManager.class)) {
            models.when(() -> ModelManager.getModelFields("ClockImport")).thenReturn(List.of(date));
            new ImportRowProcessors(List.of(serving("ClockImport", null, true))).markRequiredColumns(template);
        }

        assertThat(dateField.getRequired()).isTrue();
        assertThat(remarkField.getRequired()).isNotEqualTo(Boolean.TRUE);
    }

    @Test
    void aProcessorBoundToAModelTheApplicationLacksStopsIt_namingBoth() {
        ImportRowProcessor processor = serving("ClockImprot", null, true);
        ImportRowProcessors processors = new ImportRowProcessors(List.of(processor));

        try (MockedStatic<ModelManager> models = mockStatic(ModelManager.class)) {
            models.when(() -> ModelManager.existModel("ClockImprot")).thenReturn(false);
            assertThatThrownBy(processors::afterSingletonsInstantiated)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("ClockImprot").hasMessageContaining(processor.getClass().getName());

            models.when(() -> ModelManager.existModel("ClockImprot")).thenReturn(true);
            assertThatCode(processors::afterSingletonsInstantiated).doesNotThrowAnyException();
        }
    }
}
