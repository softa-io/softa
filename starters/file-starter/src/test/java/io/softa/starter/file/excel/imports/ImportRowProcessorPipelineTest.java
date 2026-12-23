package io.softa.starter.file.excel.imports;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.exception.IllegalArgumentException;
import io.softa.framework.base.exception.ValidationException;
import io.softa.framework.orm.constant.FileConstant;
import io.softa.framework.orm.domain.CreateOrUpdateResult;
import io.softa.framework.orm.meta.MetaField;
import io.softa.framework.orm.meta.ModelManager;
import io.softa.framework.orm.service.ModelService;
import io.softa.starter.file.dto.ImportDataDTO;
import io.softa.starter.file.dto.ImportFieldDTO;
import io.softa.starter.file.dto.ImportTemplateDTO;
import io.softa.starter.file.enums.ImportRule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * An {@link ImportRowProcessor} runs on every import of the model it serves, whoever built the import.
 *
 * <p>The custom handler is named by a template or a wizard, and a dynamic import whose wizard names none
 * ran nothing, writing the rows as read. These pin the ways the processor closes that: it runs without
 * being named, its rule and key win over the wizard's, and when it does the writing the pipeline writes
 * nothing and judges every row as one that creates.
 */
class ImportRowProcessorPipelineTest {

    private static final String MODEL = "LeaveImport";

    /** A processor that records what it was shown and fails the rows whose code says so. */
    private static class RecordingProcessor implements ImportRowProcessor {
        final List<Boolean> validateOnlyCalls = new ArrayList<>();
        final List<List<String>> seenCodes = new ArrayList<>();
        final List<List<Map<String, Object>>> afterImports = new ArrayList<>();
        ImportSettings settings;
        boolean writes;

        @Override
        public String modelName() {
            return MODEL;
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
            validateOnlyCalls.add(validateOnly);
            seenCodes.add(rows.stream().map(row -> String.valueOf(row.get("code"))).toList());
            for (Map<String, Object> row : rows) {
                if (!row.containsKey(FileConstant.FAILED_REASON) && "BAD".equals(row.get("code"))) {
                    row.put(FileConstant.FAILED_REASON, "Refused by the processor");
                }
            }
        }

        @Override
        public void afterImport(List<Map<String, Object>> created, List<Map<String, Object>> updated,
                                Map<String, Object> env) {
            afterImports.add(created);
            afterImports.add(updated);
        }
    }

    @Test
    void aWizardLeavingOutAColumnOfTheFixedKeyIsRefusedBeforeAnyRowRuns() {
        RecordingProcessor processor = new RecordingProcessor();
        processor.settings = new ImportSettings(ImportRule.CREATE_OR_UPDATE, List.of("code"));
        Wired wired = wire(processor);

        try (MockedStatic<ModelManager> models = noRequiredFields()) {
            assertThatThrownBy(() -> wired.pipeline.importData(wizard(ImportRule.CREATE_OR_UPDATE, List.of()), data("A1")))
                    .hasMessageContaining("key");
        }
        assertThat(processor.validateOnlyCalls).isEmpty();
        verify(wired.persistence, never()).persist(any(), any());
    }

    @Test
    void aDynamicImportNamingNoHandlerStillRunsTheProcessor() {
        RecordingProcessor processor = new RecordingProcessor();
        Wired wired = wire(processor);
        ImportTemplateDTO wizard = wizard(ImportRule.CREATE_OR_UPDATE, List.of());

        ImportDataDTO data = data("A1", "BAD");
        wired.pipeline.importData(wizard, data);

        assertThat(processor.validateOnlyCalls).containsExactly(false);
        assertThat(data.getRows()).extracting(row -> row.get("code")).containsExactly("A1");
        assertThat(data.getFailedRows()).extracting(row -> row.get(FileConstant.FAILED_REASON))
                .containsExactly("Refused by the processor");
        verify(wired.persistence).persist(any(), any());
    }

    @Test
    void theFixedRuleAndKeyOverrideTheWizards() {
        RecordingProcessor processor = new RecordingProcessor();
        processor.settings = new ImportSettings(ImportRule.ONLY_CREATE, List.of("code"));
        Wired wired = wire(processor);
        ImportTemplateDTO wizard = wizard(ImportRule.ONLY_UPDATE, List.of("name"));
        wizard.setImportFields(new ArrayList<>(List.of(field("code"))));

        ImportDataDTO data = data("A1", "A1");
        wired.pipeline.importData(wizard, data);

        assertThat(wizard.getImportRule()).isEqualTo(ImportRule.ONLY_CREATE);
        assertThat(wizard.getUniqueConstraints()).containsExactly("code");
        // The in-file duplicate pass ran on the fixed key, not on the wizard's.
        assertThat(data.getFailedRows()).hasSize(1);
        assertThat(String.valueOf(data.getFailedRows().getFirst().get(FileConstant.FAILED_REASON)))
                .contains("already has A1 in this file");
    }

    @Test
    void aProcessorThatWritesLeavesThePipelineWritingNothing() {
        RecordingProcessor processor = new RecordingProcessor();
        processor.writes = true;
        processor.settings = new ImportSettings(ImportRule.ONLY_CREATE, List.of());
        Wired wired = wire(processor);

        ImportTemplateDTO wizard = wizard(ImportRule.CREATE_OR_UPDATE, List.of());
        ImportDataDTO data = data("A1", "BAD");
        try (MockedStatic<ModelManager> models = noRequiredFields()) {
            wired.pipeline.importData(wizard, data);
        }

        verify(wired.persistence, never()).persist(any(), any());
        // Neither the database pre-check nor the required-on-create lookup asked the model's table.
        verify(wired.modelService, never()).searchList(anyString(), any());
        verify(wired.modelService, never()).splitByExistence(anyString(), any(), any());
        // The rows it left unfailed are the imported ones.
        assertThat(data.getRows()).extracting(row -> row.get("code")).containsExactly("A1");
        assertThat(data.getFailedRows()).hasSize(1);
    }

    @Test
    void underAProcessorThatWritesABlankRequiredCellFailsItsRowWhateverTheRule() {
        RecordingProcessor processor = new RecordingProcessor();
        processor.writes = true;
        Wired wired = wire(processor);
        // No fixed settings: the wizard's Only Update would let every blank required cell through.
        ImportTemplateDTO wizard = wizard(ImportRule.ONLY_UPDATE, List.of("code"));
        wizard.setIgnoreEmpty(true);

        ImportDataDTO data = data("A1");
        RequiredOnCreateResolver.record(data.getRows().getFirst(), "Leave Type");
        try (MockedStatic<ModelManager> models = noRequiredFields()) {
            wired.pipeline.importData(wizard, data);
        }

        assertThat(data.getRows()).isEmpty();
        assertThat(data.getFailedRows().getFirst())
                .containsEntry(FileConstant.FAILED_REASON, "The field `Leave Type` is required");
        assertThat(processor.seenCodes).as("the processor is not handed a row already refused as a fact,"
                + " but sees it carry its reason").containsExactly(List.of("A1"));
    }

    @Test
    void aFileLeavingOutARequiredColumnIsRefusedWhenAProcessorWrites() {
        RecordingProcessor processor = new RecordingProcessor();
        processor.writes = true;
        Wired wired = wire(processor);
        ImportTemplateDTO wizard = wizard(ImportRule.CREATE_OR_UPDATE, List.of());
        wizard.setImportFields(new ArrayList<>(List.of(field("employeeId.code"))));

        MetaField employee = requiredField("employeeId", "Employee");
        MetaField leaveType = requiredField("leaveTypeId", "Leave Type");
        try (MockedStatic<ModelManager> models = mockStatic(ModelManager.class)) {
            models.when(() -> ModelManager.getModelFields(MODEL)).thenReturn(List.of(employee, leaveType));

            assertThatThrownBy(() -> wired.pipeline.importData(wizard, data("A1")))
                    .isInstanceOf(ValidationException.class)
                    .hasMessageContaining("Leave Type")
                    .hasMessageNotContaining("Employee,");
        }
        assertThat(processor.validateOnlyCalls).isEmpty();
    }

    @Test
    void aRequiredColumnTheWizardLeftOptionalIsCheckedAsRequiredWhenAProcessorWrites() {
        // The dialog marks a column required only when it matched it; a lookup column mapped by hand
        // arrives optional, and under ignoreEmpty its blank cell would be dropped without a word.
        RecordingProcessor processor = new RecordingProcessor();
        processor.writes = true;
        Wired wired = wire(processor);
        ImportTemplateDTO wizard = wizard(ImportRule.CREATE_OR_UPDATE, List.of());
        ImportFieldDTO employee = field("employeeId.code");
        employee.setRequired(false);
        ImportFieldDTO reason = field("reason");
        wizard.setImportFields(new ArrayList<>(List.of(employee, reason)));

        MetaField employeeField = requiredField("employeeId", "Employee");
        MetaField reasonField = mock(MetaField.class);
        when(reasonField.getFieldName()).thenReturn("reason");
        try (MockedStatic<ModelManager> models = mockStatic(ModelManager.class)) {
            models.when(() -> ModelManager.getModelFields(MODEL)).thenReturn(List.of(employeeField, reasonField));

            wired.pipeline.importData(wizard, data("A1"));
        }

        assertThat(employee.getRequired()).isTrue();
        assertThat(reason.getRequired()).as("an optional field stays as the wizard said").isNotEqualTo(Boolean.TRUE);
    }

    @Test
    void aValidationRunTellsTheProcessorAndWritesNothing() {
        RecordingProcessor processor = new RecordingProcessor();
        Wired wired = wire(processor);

        wired.pipeline.validateData(wizard(ImportRule.CREATE_OR_UPDATE, List.of()), data("A1"));

        assertThat(processor.validateOnlyCalls).containsExactly(true);
        verify(wired.persistence, never()).persist(any(), any());
    }

    @Test
    void aProcessorThrowingFailsTheWholeImport() {
        ImportRowProcessor throwing = new ImportRowProcessor() {
            @Override
            public String modelName() {
                return MODEL;
            }

            @Override
            public void process(String modelName, List<Map<String, Object>> rows, Map<String, Object> env,
                                boolean validateOnly) {
                throw new BusinessException("The leave service is unavailable.");
            }
        };
        Wired wired = wire(throwing);

        assertThatThrownBy(() -> wired.pipeline.importData(wizard(ImportRule.CREATE_OR_UPDATE, List.of()), data("A1")))
                .isInstanceOf(BusinessException.class);
        verify(wired.persistence, never()).persist(any(), any());
    }

    @Test
    void aProcessorRemovingARowBreaksTheContract() {
        ImportRowProcessor removing = new ImportRowProcessor() {
            @Override
            public String modelName() {
                return MODEL;
            }

            @Override
            public void process(String modelName, List<Map<String, Object>> rows, Map<String, Object> env,
                                boolean validateOnly) {
                rows.removeFirst();
            }
        };
        Wired wired = wire(removing);

        assertThatThrownBy(() -> wired.pipeline.importData(wizard(ImportRule.CREATE_OR_UPDATE, List.of()), data("A1", "A2")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aModelNoProcessorServesImportsAsBefore() {
        RecordingProcessor processor = new RecordingProcessor();
        Wired wired = wire(processor);
        ImportTemplateDTO wizard = wizard(ImportRule.ONLY_UPDATE, List.of("name"));
        wizard.setModelName("Department");

        wired.pipeline.importData(wizard, data("A1"));

        assertThat(processor.validateOnlyCalls).isEmpty();
        assertThat(wizard.getImportRule()).isEqualTo(ImportRule.ONLY_UPDATE);
        assertThat(wizard.getUniqueConstraints()).containsExactly("name");
        verify(wired.persistence).persist(any(), any());
    }

    @Test
    void afterThePipelineWritesTheProcessorIsHandedWhatWasWritten() {
        RecordingProcessor processor = new RecordingProcessor();
        Wired wired = wire(processor);
        Map<String, Object> inserted = new LinkedHashMap<>(Map.of("code", "A1", "id", 7L));
        Map<String, Object> matched = new LinkedHashMap<>(Map.of("code", "A2", "id", 8L));
        when(wired.persistence.persist(any(), any()))
                .thenReturn(new CreateOrUpdateResult(List.of(inserted), List.of(matched)));

        wired.pipeline.importData(wizard(ImportRule.CREATE_OR_UPDATE, List.of()), data("A1", "A2"));

        assertThat(processor.afterImports).containsExactly(List.of(inserted), List.of(matched));
    }

    @Test
    void afterImportIsNotCalledOnAValidationRunNorWhenNothingWasWritten() {
        RecordingProcessor processor = new RecordingProcessor();
        Wired wired = wire(processor);

        wired.pipeline.validateData(wizard(ImportRule.CREATE_OR_UPDATE, List.of()), data("A1"));
        wired.pipeline.importData(wizard(ImportRule.CREATE_OR_UPDATE, List.of()), data("A1"));

        assertThat(processor.afterImports).isEmpty();
    }

    @Test
    void afterImportIsNotCalledWhenTheProcessorWritesTheRowsItself() {
        RecordingProcessor processor = new RecordingProcessor();
        processor.writes = true;
        Wired wired = wire(processor);
        when(wired.persistence.persist(any(), any()))
                .thenReturn(new CreateOrUpdateResult(List.of(new LinkedHashMap<>(Map.of("id", 7L))), List.of()));

        try (MockedStatic<ModelManager> models = noRequiredFields()) {
            wired.pipeline.importData(wizard(ImportRule.CREATE_OR_UPDATE, List.of()), data("A1"));
        }

        assertThat(processor.afterImports).isEmpty();
        verify(wired.persistence, never()).persist(any(), any());
    }

    @Test
    void aFailingAfterImportDoesNotFailTheImport() {
        ImportRowProcessor failing = new ImportRowProcessor() {
            @Override
            public String modelName() {
                return MODEL;
            }

            @Override
            public void process(String modelName, List<Map<String, Object>> rows, Map<String, Object> env,
                                boolean validateOnly) {
            }

            @Override
            public void afterImport(List<Map<String, Object>> created, List<Map<String, Object>> updated,
                                    Map<String, Object> env) {
                throw new BusinessException("The account service is unavailable.");
            }
        };
        Wired wired = wire(failing);
        when(wired.persistence.persist(any(), any()))
                .thenReturn(new CreateOrUpdateResult(List.of(new LinkedHashMap<>(Map.of("id", 7L))), List.of()));

        assertThatCode(() -> wired.pipeline.importData(wizard(ImportRule.CREATE_OR_UPDATE, List.of()), data("A1")))
                .doesNotThrowAnyException();
    }

    @Test
    void aHandlerNamedForAModelWithAProcessorIsNotRun() {
        // The name resolves to no bean: had the pipeline looked it up, the import would have been refused.
        RecordingProcessor processor = new RecordingProcessor();
        Wired wired = wire(processor);
        ImportTemplateDTO wizard = wizard(ImportRule.CREATE_OR_UPDATE, List.of());
        wizard.setCustomHandler("employeeImportHandler");

        wired.pipeline.importData(wizard, data("A1"));
        wired.pipeline.validateData(wizard, data("A1"));

        assertThat(processor.validateOnlyCalls).containsExactly(false, true);
        verify(wired.persistence).persist(any(), any());
    }

    @Test
    void aRowMissingARequiredCellDoesNotHoldItsKeyAgainstAValidRow() {
        // Both rows carry code A1; the first left a required column blank, which the field handler noted.
        List<String> written = new ArrayList<>();
        Wired wired = wire(writerInto(written));
        ImportDataDTO data = data("A1", "A1");
        RequiredOnCreateResolver.record(data.getRows().getFirst(), "Check In Time");

        try (MockedStatic<ModelManager> models = noRequiredFields()) {
            wired.pipeline.importData(wizard(ImportRule.CREATE_OR_UPDATE, List.of("code")), data);
        }

        assertThat(written).containsExactly("A1");
        assertThat(data.getFailedRows()).extracting(row -> String.valueOf(row.get(FileConstant.FAILED_REASON)))
                .singleElement().asString().contains("Check In Time").doesNotContain("An earlier row");
    }

    @Test
    void whatAProcessorThatWritesSaysAboutARowReachesTheResultFile() {
        ImportRowProcessor warning = new ImportRowProcessor() {
            @Override
            public String modelName() {
                return MODEL;
            }

            @Override
            public boolean writesRows(String modelName) {
                return true;
            }

            @Override
            public void process(String modelName, List<Map<String, Object>> rows, Map<String, Object> env,
                                boolean validateOnly) {
                rows.getFirst().put(FileConstant.IMPORT_WARNING, "Written, but the balance went negative");
            }
        };
        Wired wired = wire(warning);
        ImportDataDTO data = data("A1");

        try (MockedStatic<ModelManager> models = noRequiredFields()) {
            wired.pipeline.importData(wizard(ImportRule.CREATE_OR_UPDATE, List.of()), data);
        }

        assertThat(data.getOriginalRows().getFirst().get(FileConstant.IMPORT_WARNING))
                .isEqualTo("Written, but the balance went negative");
    }

    @Test
    void aRowLeavingARequiredCellBlankHasFailedBeforeTheRelationsAreLookedUp() {
        // One relation stated by two columns is one key: looked up with a part blank, it fails the whole import.
        List<String> written = new ArrayList<>();
        Wired wired = wire(writerInto(written));
        ImportDataDTO data = data("A1", "A2");
        RequiredOnCreateResolver.record(data.getRows().getFirst(), "Employee Name");
        RelationLookupResolver lookups = mock(RelationLookupResolver.class);
        when(lookups.detectLookupGroups(any(), any())).thenReturn(List.of(new RelationLookupResolver.LookupGroup(
                "employeeId", "Employee", List.of("code", "name"), List.of("employeeId.code", "employeeId.name"),
                true, false, false, null)));
        List<Boolean> failedAtLookup = new ArrayList<>();
        when(lookups.resolveRows(any(), any(), any(), any(), anyBoolean())).thenAnswer(inv -> {
            List<Map<String, Object>> rows = inv.getArgument(2);
            rows.forEach(row -> failedAtLookup.add(row.containsKey(FileConstant.FAILED_REASON)));
            return new ArrayList<>();
        });
        ReflectionTestUtils.setField(wired.pipeline, "relationLookupResolver", lookups);

        try (MockedStatic<ModelManager> models = noRequiredFields()) {
            wired.pipeline.importData(wizard(ImportRule.CREATE_OR_UPDATE, List.of()), data);
        }

        assertThat(failedAtLookup).containsExactly(true, false);
        assertThat(written).containsExactly("A2");
    }

    /** Writes every row handed to it unfailed, except those coded REFUSED, which it fails. */
    private static ImportRowProcessor writerInto(List<String> written) {
        return new ImportRowProcessor() {
            @Override
            public String modelName() {
                return MODEL;
            }

            @Override
            public boolean writesRows(String modelName) {
                return true;
            }

            @Override
            public void process(String modelName, List<Map<String, Object>> rows, Map<String, Object> env,
                                boolean validateOnly) {
                for (Map<String, Object> row : rows) {
                    if ("REFUSED".equals(row.get("code"))) {
                        row.put(FileConstant.FAILED_REASON, "Refused by the writer");
                    } else if (!row.containsKey(FileConstant.FAILED_REASON)) {
                        written.add(String.valueOf(row.get("code")));
                    }
                }
            }
        };
    }

    /** The second row of the file names the first. */
    private static void secondRowNamesTheFirst(Wired wired, ImportDataDTO data) {
        RelationLookupResolver lookups = mock(RelationLookupResolver.class);
        when(lookups.detectLookupGroups(any(), any())).thenReturn(List.of(new RelationLookupResolver.LookupGroup(
                "parentId", MODEL, List.of("code"), List.of("parentId.code"), true, false, false, null)));
        Object first = data.getRows().getFirst().get("code");
        when(lookups.resolveRows(any(), any(), any(), any(), anyBoolean())).thenReturn(new ArrayList<>(List.of(
                new InFileReferences.Reference(data.getRows().get(1), "parentId", "Parent", List.of("code"),
                        List.of(first), data.getRows().getFirst()))));
        ReflectionTestUtils.setField(wired.pipeline, "relationLookupResolver", lookups);
    }

    @Test
    void aRowNamingAFailedRowIsFailedBeforeTheProcessorWritesIt() {
        // BAD was failed by a check before the processor: CHILD, naming it, must not reach the writer.
        List<String> written = new ArrayList<>();
        Wired wired = wire(writerInto(written));
        ImportDataDTO data = data("BAD", "CHILD", "A1");
        data.getRows().getFirst().put(FileConstant.FAILED_REASON, "Refused by the processor");
        secondRowNamesTheFirst(wired, data);

        try (MockedStatic<ModelManager> models = noRequiredFields()) {
            wired.pipeline.importData(wizard(ImportRule.CREATE_OR_UPDATE, List.of()), data);
        }

        assertThat(written).containsExactly("A1");
        assertThat(data.getFailedRows()).extracting(row -> row.get(FileConstant.FAILED_REASON)).containsExactly(
                "Refused by the processor", "Parent BAD is a row of this file that was not imported.");
    }

    @Test
    void aRowAlreadyWrittenIsNotFailedForNamingOneTheWriterRefused() {
        List<String> written = new ArrayList<>();
        Wired wired = wire(writerInto(written));
        ImportDataDTO data = data("REFUSED", "CHILD");
        secondRowNamesTheFirst(wired, data);

        try (MockedStatic<ModelManager> models = noRequiredFields()) {
            wired.pipeline.importData(wizard(ImportRule.CREATE_OR_UPDATE, List.of()), data);
        }

        assertThat(written).containsExactly("CHILD");
        assertThat(data.getRows()).extracting(row -> row.get("code")).containsExactly("CHILD");
        assertThat(data.getFailedRows()).hasSize(1);
    }

    @Test
    void aRowNamingAFailedRowStillFailsWhenThePipelineWrites() {
        Wired wired = wire(new RecordingProcessor());
        ImportDataDTO data = data("BAD", "CHILD");
        secondRowNamesTheFirst(wired, data);

        wired.pipeline.importData(wizard(ImportRule.CREATE_OR_UPDATE, List.of()), data);

        assertThat(data.getRows()).isEmpty();
        assertThat(data.getFailedRows()).hasSize(2);
    }

    // ----------------------------------------------------------------------------------------------

    private record Wired(ImportRowPipeline pipeline, ImportPersistenceService persistence,
                         ModelService<?> modelService) {
    }

    private static Wired wire(ImportRowProcessor... processors) {
        ImportRowPipeline pipeline = new ImportRowPipeline();
        ImportHandlerFactory handlerFactory = mock(ImportHandlerFactory.class);
        when(handlerFactory.createHandlers(any())).thenReturn(List.of());
        RelationLookupResolver lookupResolver = mock(RelationLookupResolver.class);
        when(lookupResolver.detectLookupGroups(any(), any())).thenReturn(List.of());
        ModelService<?> modelService = mock(ModelService.class);
        when(modelService.searchList(anyString(), any())).thenReturn(List.of());
        when(modelService.splitByExistence(anyString(), any(), any()))
                .thenAnswer(inv -> new CreateOrUpdateResult(List.of(), inv.getArgument(1)));
        UniqueConstraintValidator validator = new UniqueConstraintValidator();
        ReflectionTestUtils.setField(validator, "modelService", modelService);
        RequiredOnCreateResolver requiredResolver = new RequiredOnCreateResolver();
        ReflectionTestUtils.setField(requiredResolver, "modelService", modelService);
        ImportPersistenceService persistence = mock(ImportPersistenceService.class);
        when(persistence.persist(any(), any())).thenReturn(CreateOrUpdateResult.empty());

        ReflectionTestUtils.setField(pipeline, "importHandlerFactory", handlerFactory);
        ReflectionTestUtils.setField(pipeline, "relationLookupResolver", lookupResolver);
        ReflectionTestUtils.setField(pipeline, "uniqueConstraintValidator", validator);
        ReflectionTestUtils.setField(pipeline, "requiredOnCreateResolver", requiredResolver);
        ReflectionTestUtils.setField(pipeline, "importFailureCollector", new ImportFailureCollector());
        ReflectionTestUtils.setField(pipeline, "importPersistenceService", persistence);
        ReflectionTestUtils.setField(pipeline, "importRowProcessors", new ImportRowProcessors(List.of(processors)));
        return new Wired(pipeline, persistence, modelService);
    }

    private static ImportTemplateDTO wizard(ImportRule rule, List<String> uniqueConstraints) {
        ImportTemplateDTO wizard = new ImportTemplateDTO();
        wizard.setModelName(MODEL);
        wizard.setImportRule(rule);
        wizard.setUniqueConstraints(uniqueConstraints);
        wizard.setSkipException(true);
        wizard.setImportFields(new ArrayList<>());
        return wizard;
    }

    private static ImportDataDTO data(String... codes) {
        ImportDataDTO data = new ImportDataDTO();
        List<Map<String, Object>> rows = new ArrayList<>();
        List<Map<String, Object>> originals = new ArrayList<>();
        for (String code : codes) {
            rows.add(new LinkedHashMap<>(Map.of("code", code)));
            originals.add(new LinkedHashMap<>(Map.of("Code", code)));
        }
        data.setRows(rows);
        data.setOriginalRows(originals);
        return data;
    }

    private static ImportFieldDTO field(String fieldName) {
        ImportFieldDTO field = new ImportFieldDTO();
        field.setFieldName(fieldName);
        return field;
    }

    private static MetaField requiredField(String fieldName, String label) {
        MetaField field = mock(MetaField.class);
        when(field.getFieldName()).thenReturn(fieldName);
        when(field.getLabel()).thenReturn(label);
        when(field.isRequired()).thenReturn(true);
        return field;
    }

    private static MockedStatic<ModelManager> noRequiredFields() {
        MockedStatic<ModelManager> models = mockStatic(ModelManager.class);
        models.when(() -> ModelManager.getModelFields(MODEL)).thenReturn(List.of());
        return models;
    }
}
