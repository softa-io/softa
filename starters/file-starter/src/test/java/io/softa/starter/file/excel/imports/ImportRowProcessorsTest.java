package io.softa.starter.file.excel.imports;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.softa.framework.base.exception.IllegalArgumentException;
import io.softa.starter.file.dto.ImportTemplateDTO;
import io.softa.starter.file.enums.ImportRule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What the application's processors say about one model's import: the settings the import dialog is
 * told, the rule the history records, and who writes.
 */
class ImportRowProcessorsTest {

    private static ImportRowProcessor serving(String model, ImportSettings settings, boolean writes) {
        return new ImportRowProcessor() {
            @Override
            public boolean supports(String modelName) {
                return model.equals(modelName);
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
    void twoProcessorsFixingDifferentSettingsAreRefused() {
        ImportRowProcessors processors = new ImportRowProcessors(List.of(
                serving("ClockImport", new ImportSettings(ImportRule.CREATE_OR_UPDATE, List.of("a")), false),
                serving("ClockImport", new ImportSettings(ImportRule.ONLY_CREATE, List.of()), false)));

        assertThatThrownBy(() -> processors.settingsOf("ClockImport")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void twoProcessorsAgreeingOnTheSettingsAreFine() {
        ImportSettings settings = new ImportSettings(ImportRule.CREATE_OR_UPDATE, List.of("a"));
        ImportRowProcessors processors = new ImportRowProcessors(List.of(
                serving("ClockImport", settings, false),
                serving("ClockImport", new ImportSettings(ImportRule.CREATE_OR_UPDATE, List.of("a")), false)));

        assertThat(processors.settingsOf("ClockImport")).isEqualTo(settings);
    }

    @Test
    void twoProcessorsBothWritingAreRefused() {
        ImportRowProcessors processors = new ImportRowProcessors(List.of(
                serving("ClockImport", null, true),
                serving("ClockImport", null, true)));

        assertThatThrownBy(() -> processors.writesRows("ClockImport")).isInstanceOf(IllegalArgumentException.class);
    }
}
