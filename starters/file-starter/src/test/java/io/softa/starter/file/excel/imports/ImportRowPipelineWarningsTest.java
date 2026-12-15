package io.softa.starter.file.excel.imports;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.utils.SpringContextUtils;
import io.softa.framework.orm.constant.FileConstant;
import io.softa.framework.orm.service.ModelService;
import io.softa.starter.file.dto.ImportDataDTO;
import io.softa.starter.file.dto.ImportTemplateDTO;
import io.softa.starter.file.enums.ImportRule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;

/**
 * What a custom handler says about a row after it was written reaches that row of the result file. The
 * handler is given the written rows; the result file is made from the rows as read — other objects, kept
 * in step by position — so a mark left on the written row was lost, and the row read as a plain success.
 */
class ImportRowPipelineWarningsTest {

    private static Map<String, Object> row(String code) {
        Map<String, Object> row = new HashMap<>();
        row.put("code", code);
        return row;
    }

    /** As after the write: the written rows, and the rows as read, in step. */
    private static ImportDataDTO written(String... codes) {
        List<Map<String, Object>> rows = new ArrayList<>();
        List<Map<String, Object>> originals = new ArrayList<>();
        for (String code : codes) {
            rows.add(row(code));
            originals.add(row(code));
        }
        ImportDataDTO dto = new ImportDataDTO();
        dto.setRows(rows);
        dto.setOriginalRows(originals);
        dto.setSourceRows(new ArrayList<>(originals));
        return dto;
    }

    @Test
    void aWarningOnAWrittenRowReachesThatRowAsRead() {
        ImportDataDTO dto = written("E1", "E2");
        dto.getRows().get(1).put(FileConstant.IMPORT_WARNING, "The work pass was not recorded");

        ImportRowPipeline.carryWarnings(dto);

        assertThat(dto.getOriginalRows().get(0)).doesNotContainKey(FileConstant.IMPORT_WARNING);
        assertThat(dto.getOriginalRows().get(1)).containsEntry(FileConstant.IMPORT_WARNING, "The work pass was not recorded");
    }

    /** The row is in the database by then: failing it would have it imported a second time. */
    @Test
    void aFailedReasonFromTheAfterPassIsAWarning_notAFailure() {
        ImportDataDTO dto = written("E1");
        dto.getRows().get(0).put(FileConstant.FAILED_REASON, "Saved, but the login did not follow");
        dto.getRows().get(0).put(FileConstant.IMPORT_WARNING, "The work pass was not recorded");

        ImportRowPipeline.carryWarnings(dto);

        Map<String, Object> asRead = dto.getOriginalRows().get(0);
        assertThat(asRead).doesNotContainKey(FileConstant.FAILED_REASON);
        assertThat(asRead).containsEntry(FileConstant.IMPORT_WARNING,
                "The work pass was not recorded; Saved, but the login did not follow");
        assertThat(dto.getSourceRows().get(0)).isSameAs(asRead);
    }

    @Test
    void aBlankWarningIsNone() {
        ImportDataDTO dto = written("E1");
        dto.getRows().get(0).put(FileConstant.IMPORT_WARNING, "  ");

        ImportRowPipeline.carryWarnings(dto);

        assertThat(dto.getOriginalRows().get(0)).doesNotContainKey(FileConstant.IMPORT_WARNING);
    }

    // ── through the whole import: handler, write, after-pass, result rows ──

    private static final String HANDLER = "warningHandler";

    /** Writes rows, refusing {@code refused}: in a batch the whole batch, as the database would. */
    private static ModelService<?> storeRefusing(String refused) {
        ModelService<?> modelService = mock(ModelService.class);
        doAnswer(invocation -> {
            List<Map<String, Object>> rows = invocation.getArgument(1);
            if (rows.stream().anyMatch(row -> row.get("code").equals(refused))) {
                throw new IllegalStateException("refused " + refused);
            }
            rows.forEach(row -> row.put("id", "id-" + row.get("code")));
            return List.of();
        }).when(modelService).createList(eq("Employee"), anyList());
        return modelService;
    }

    private static ImportDataDTO importing(ModelService<?> modelService, CustomImportHandler handler, String... codes) {
        ImportPersistenceService persistence = new ImportPersistenceService();
        ReflectionTestUtils.setField(persistence, "modelService", modelService);
        ImportRowPipeline pipeline = new ImportRowPipeline();
        ReflectionTestUtils.setField(pipeline, "importHandlerFactory", mock(ImportHandlerFactory.class));
        ReflectionTestUtils.setField(pipeline, "relationLookupResolver", mock(RelationLookupResolver.class));
        ReflectionTestUtils.setField(pipeline, "uniqueConstraintValidator", mock(UniqueConstraintValidator.class));
        ReflectionTestUtils.setField(pipeline, "requiredOnCreateResolver", mock(RequiredOnCreateResolver.class));
        ReflectionTestUtils.setField(pipeline, "importFailureCollector", new ImportFailureCollector());
        ReflectionTestUtils.setField(pipeline, "importPersistenceService", persistence);
        ImportTemplateDTO template = new ImportTemplateDTO();
        template.setModelName("Employee");
        template.setImportRule(ImportRule.ONLY_CREATE);
        template.setSkipException(true);
        template.setCustomHandler(HANDLER);
        ImportDataDTO data = written(codes);
        data.setEnv(Map.of());
        try (MockedStatic<SpringContextUtils> spring = mockStatic(SpringContextUtils.class)) {
            spring.when(() -> SpringContextUtils.getBean(HANDLER, CustomImportHandler.class)).thenReturn(handler);
            pipeline.importData(template, data);
        }
        return data;
    }

    /** Says after the write that the login of {@code code} was not created. */
    private static CustomImportHandler warningOn(String code) {
        return new CustomImportHandler() {
            @Override
            public boolean supports(String modelName) {
                return true;
            }

            @Override
            public void handleImportData(List<Map<String, Object>> rows, Map<String, Object> env, boolean validateOnly) {
            }

            @Override
            public void afterImportData(List<Map<String, Object>> created, List<Map<String, Object>> updated,
                                        Map<String, Object> env) {
                created.stream().filter(row -> row.get("code").equals(code))
                        .forEach(row -> row.put(FileConstant.IMPORT_WARNING, "No login for " + row.get("id")));
            }
        };
    }

    @Test
    void anImportShowsWhatItsAfterPassSaid() {
        ImportDataDTO data = importing(storeRefusing(null), warningOn("E2"), "E1", "E2", "E3");

        assertThat(data.getSourceRows()).extracting(row -> row.get(FileConstant.IMPORT_WARNING))
                .containsExactly(null, "No login for id-E2", null);
        assertThat(data.getRows()).hasSize(3);
        assertThat(data.getFailedRows()).isNullOrEmpty();
    }

    /** A refused row leaves the written ones, so positions shift: the warning must still find its own row. */
    @Test
    void afterARowByRowRetryTheWarningIsStillOnItsOwnRow() {
        ImportDataDTO data = importing(storeRefusing("E1"), warningOn("E3"), "E1", "E2", "E3");

        assertThat(data.getSourceRows()).extracting(row -> row.get(FileConstant.IMPORT_WARNING))
                .containsExactly(null, null, "No login for id-E3");
        assertThat(data.getSourceRows()).extracting(row -> row.get(FileConstant.FAILED_REASON))
                .containsExactly("refused E1", null, null);
        assertThat(data.getFailedRows()).containsExactly(data.getSourceRows().get(0));
    }
}
