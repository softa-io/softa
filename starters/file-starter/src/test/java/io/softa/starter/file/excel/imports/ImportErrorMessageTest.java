package io.softa.starter.file.excel.imports;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.orm.constant.FileConstant;
import io.softa.framework.orm.meta.MetaIndex;
import io.softa.framework.orm.meta.ModelManager;
import io.softa.framework.orm.service.ModelService;
import io.softa.starter.file.dto.ImportDataDTO;
import io.softa.starter.file.dto.ImportTemplateDTO;
import io.softa.starter.file.enums.ImportRule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/** A row the database refuses says so in words for the person who filled the sheet, never in SQL. */
class ImportErrorMessageTest {

    private static final String SQL = "INSERT INTO job_position (tenant_id, name) VALUES (?, ?)";
    private static final String NAME_TAKEN = "A job title with this name already exists.";

    private static DuplicateKeyException duplicate(String constraint) {
        SQLException cause = new SQLException("ERROR: duplicate key value violates unique constraint \"" + constraint
                + "\" Detail: Key (tenant_id, name)=(42, Administrator) already exists.", "23505");
        return new DuplicateKeyException("PreparedStatementCallback; SQL [" + SQL + "]; " + cause.getMessage(), cause);
    }

    private static MockedStatic<ModelManager> nameIndexKnown() {
        MetaIndex index = mock(MetaIndex.class);
        when(index.getMessage()).thenReturn(NAME_TAKEN);
        MockedStatic<ModelManager> models = mockStatic(ModelManager.class);
        models.when(() -> ModelManager.getIndex("uk_job_position_tenant_name")).thenReturn(index);
        return models;
    }

    @Test
    void aRepeatedUniqueValueReadsAsTheIndexSaysIt() {
        try (MockedStatic<ModelManager> ignored = nameIndexKnown()) {
            DuplicateKeyException refused = duplicate("uk_job_position_tenant_name");

            assertThat(ImportErrorMessage.of(refused)).isEqualTo(NAME_TAKEN);
            assertThat(ImportErrorMessage.of(new RuntimeException(refused))).isEqualTo(NAME_TAKEN);
        }
    }

    @Test
    void whatNoIndexExplainsIsSaidWithoutTheStatement() {
        try (MockedStatic<ModelManager> ignored = nameIndexKnown()) {
            assertThat(ImportErrorMessage.of(duplicate("uk_unknown"))).isEqualTo(ImportErrorMessage.DUPLICATE);
        }
        assertThat(ImportErrorMessage.of(new DataIntegrityViolationException(SQL)))
                .isEqualTo(ImportErrorMessage.INTEGRITY);
        assertThat(ImportErrorMessage.of(new BadSqlGrammarException("insert", SQL, new SQLException("no column"))))
                .isEqualTo(ImportErrorMessage.NOT_SAVED);
    }

    @Test
    void aMessageWrittenForTheReaderIsKept() {
        assertThat(ImportErrorMessage.of(new BusinessException("The month is locked."))).isEqualTo("The month is locked.");
        assertThat(ImportErrorMessage.of(new IllegalStateException("Pick another code.", duplicate("uk_unknown"))))
                .isEqualTo("Pick another code.");
    }

    @Test
    void theFailedRowCarriesIt() {
        ModelService<?> modelService = mock(ModelService.class);
        doThrow(duplicate("uk_job_position_tenant_name")).when(modelService).createList(eq("JobPosition"), anyList());
        ImportPersistenceService service = new ImportPersistenceService();
        ReflectionTestUtils.setField(service, "modelService", modelService);
        ImportTemplateDTO template = new ImportTemplateDTO();
        template.setModelName("JobPosition");
        template.setImportRule(ImportRule.ONLY_CREATE);
        template.setSkipException(true);
        ImportDataDTO data = new ImportDataDTO();
        data.setRows(new ArrayList<>(List.of(new HashMap<>(Map.of("name", "Administrator")))));
        data.setOriginalRows(new ArrayList<>(List.of(new HashMap<>(Map.of("name", "Administrator")))));

        try (MockedStatic<ModelManager> ignored = nameIndexKnown()) {
            service.persist(template, data);
        }

        assertThat(data.getRows()).isEmpty();
        assertThat(data.getFailedRows()).singleElement()
                .satisfies(row -> assertThat(row).containsEntry(FileConstant.FAILED_REASON, NAME_TAKEN));
    }
}
