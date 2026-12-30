package io.softa.starter.file.service.impl;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.domain.SubQueries;
import io.softa.framework.orm.meta.ModelManager;
import io.softa.framework.orm.service.PermissionService;
import io.softa.starter.file.controller.ImportTemplateController;
import io.softa.starter.file.dto.ImportTemplateDTO;
import io.softa.starter.file.entity.ImportTemplate;
import io.softa.starter.file.entity.ImportTemplateField;
import io.softa.starter.file.enums.ImportRule;
import io.softa.starter.file.excel.export.support.ExcelUploadService;
import io.softa.starter.file.excel.imports.ImportFieldAccess;
import io.softa.starter.file.excel.imports.ImportRowProcessor;
import io.softa.starter.file.excel.imports.ImportRowProcessors;
import io.softa.starter.file.excel.imports.ImportSettings;
import io.softa.starter.file.excel.imports.ImportTemplateWorkbook;
import io.softa.starter.file.service.ImportTemplateService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Where a processor fixes a model's import settings, the template dialog and the downloaded sheet go by
 * those: the rule decides which columns the caller may write and which values a dropdown offers.
 */
class ImportTemplateSaysTheFixedRuleTest {

    private static final ImportRowProcessors CREATES_ONLY = new ImportRowProcessors(List.of(new ImportRowProcessor() {
        @Override
        public String modelName() {
            return "ClockImport";
        }

        @Override
        public ImportSettings settingsFor(String modelName) {
            return new ImportSettings(ImportRule.ONLY_CREATE, List.of());
        }

        @Override
        public void process(String modelName, List<Map<String, Object>> rows, Map<String, Object> env,
                            boolean validateOnly) {
        }
    }));

    private final ImportTemplateService templates = mock(ImportTemplateService.class);
    private ImportTemplate stored;

    @BeforeEach
    void setUp() {
        ImportTemplateField field = new ImportTemplateField();
        field.setFieldName("code");
        stored = new ImportTemplate();
        stored.setId(7L);
        stored.setName("Clock events");
        stored.setModelName("ClockImport");
        stored.setImportRule(ImportRule.CREATE_OR_UPDATE);
        stored.setUniqueConstraints(List.of("code"));
        stored.setImportFields(List.of(field));
    }

    @Test
    void theDownloadedSheet() {
        when(templates.getById(any(), any(SubQueries.class))).thenReturn(Optional.of(stored));
        PermissionService permissions = mock(PermissionService.class);
        when(permissions.hasModelImportGrant(anyString())).thenReturn(true);
        ImportTemplateWorkbook workbook = mock(ImportTemplateWorkbook.class);
        ImportServiceImpl service = spy(new ImportServiceImpl());
        doReturn(new ImportTemplateDTO()).when(service).getImportTemplateDTO(any(), any());
        ReflectionTestUtils.setField(service, "importTemplateService", templates);
        ReflectionTestUtils.setField(service, "permissionService", permissions);
        ReflectionTestUtils.setField(service, "importTemplateWorkbook", workbook);
        ReflectionTestUtils.setField(service, "excelUploadService", mock(ExcelUploadService.class));
        ReflectionTestUtils.setField(service, "importRowProcessors", CREATES_ONLY);

        service.getTemplateFile(7L);

        ArgumentCaptor<ImportTemplate> drawn = ArgumentCaptor.forClass(ImportTemplate.class);
        verify(workbook).sheets(drawn.capture(), any(), any());
        assertThat(drawn.getValue().getImportRule()).isEqualTo(ImportRule.ONLY_CREATE);
    }

    @Test
    void theTemplateDialog() {
        when(templates.searchList(any(FlexQuery.class))).thenReturn(List.of(stored));
        ImportFieldAccess access = mock(ImportFieldAccess.class);
        when(access.withheld(anyString(), any(), anyList())).thenReturn(Set.of());
        PermissionService permissions = mock(PermissionService.class);
        when(permissions.hasModelImportGrant(anyString())).thenReturn(true);
        ImportTemplateController controller = new ImportTemplateController();
        ReflectionTestUtils.setField(controller, "permissionService", permissions);
        ReflectionTestUtils.setField(controller, "service", templates);
        ReflectionTestUtils.setField(controller, "importFieldAccess", access);
        ReflectionTestUtils.setField(controller, "importRowProcessors", CREATES_ONLY);

        List<ImportTemplate> listed;
        try (MockedStatic<ModelManager> models = mockStatic(ModelManager.class)) {
            listed = controller.listByModel("ClockImport").getData();
        }

        assertThat(listed).singleElement().satisfies(template -> {
            assertThat(template.getImportRule()).isEqualTo(ImportRule.ONLY_CREATE);
            assertThat(template.getUniqueConstraints()).isEmpty();
        });
        // Asked under the rule the import runs under, not the one stored on the template.
        verify(access).withheld(eq("ClockImport"), eq(ImportRule.ONLY_CREATE), anyList());
    }
}
