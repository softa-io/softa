package io.softa.starter.file.support;

import java.io.Serializable;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.exception.PermissionException;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.meta.ModelManager;
import io.softa.framework.orm.service.FileService;
import io.softa.framework.orm.service.ModelService;
import io.softa.framework.orm.service.PermissionService;
import io.softa.starter.file.entity.DocumentTemplate;
import io.softa.starter.file.enums.DocumentTemplateType;
import io.softa.starter.file.enums.ImportRule;
import io.softa.starter.file.excel.export.support.ExportDataFetcher;
import io.softa.starter.file.excel.export.support.ImportTemplateExport;
import io.softa.starter.file.service.impl.DocumentTemplateServiceImpl;
import io.softa.starter.file.service.impl.ImportServiceImpl;
import io.softa.starter.file.vo.ImportWizard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * A model that turns the file module off ({@code @Model(enableImportExport = false)}) is refused at
 * every way into or out of a file — the export, the export for re-import and its listing, the import,
 * a document generated from a row — before any permission is asked. The permission check is no
 * guard here: the platform administrator passes it on its role, and an application without
 * permission-starter grants every export and import. A model left on goes on to that check as before.
 */
class ImportExportSwitchTest {

    private static final String OFF = "UserCredential";
    private static final String ON = "Employee";

    private MockedStatic<ModelManager> modelManager;
    private PermissionService permissionService;

    @BeforeEach
    void setUp() {
        modelManager = Mockito.mockStatic(ModelManager.class);
        modelManager.when(() -> ModelManager.existModel(anyString())).thenReturn(true);
        modelManager.when(() -> ModelManager.isImportExportEnabled(OFF)).thenReturn(false);
        modelManager.when(() -> ModelManager.isImportExportEnabled(ON)).thenReturn(true);
        // Grants everything, as it does for the platform administrator and in an app without permission-starter.
        permissionService = mock(PermissionService.class);
        when(permissionService.hasModelExportGrant(anyString())).thenReturn(true);
        when(permissionService.hasModelImportGrant(anyString())).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        modelManager.close();
    }

    @Test
    void anExportIsRefusedBeforeAnyPermissionIsAsked() {
        ExportDataFetcher fetcher = new ExportDataFetcher();
        ReflectionTestUtils.setField(fetcher, "permissionService", permissionService);

        assertThatThrownBy(() -> fetcher.assertMayExport(OFF))
                .isInstanceOf(PermissionException.class)
                .hasMessageContaining("cannot be exported");
        verifyNoInteractions(permissionService);

        fetcher.assertMayExport(ON);
        verify(permissionService).hasModelExportGrant(ON);
    }

    @Test
    void anImportIsRefusedBeforeTheFileIsUploaded() {
        ImportServiceImpl service = new ImportServiceImpl();
        FileService fileService = mock(FileService.class);
        ReflectionTestUtils.setField(service, "fileService", fileService);
        ReflectionTestUtils.setField(service, "permissionService", permissionService);
        ImportWizard wizard = new ImportWizard();
        wizard.setModelName(OFF);
        wizard.setFileName("credentials.xlsx");
        wizard.setImportRule(ImportRule.CREATE_OR_UPDATE);
        wizard.setFile(new MockMultipartFile("file", "credentials.xlsx", null, new byte[]{1}));

        assertThatThrownBy(() -> service.importByDynamic(wizard))
                .isInstanceOf(PermissionException.class)
                .hasMessageContaining("cannot be imported");
        verifyNoInteractions(permissionService);
        verify(fileService, never()).uploadFile(anyString(), any());
    }

    @Test
    void aFileForReimportIsNeitherOfferedNorMade() {
        ImportTemplateExport export = new ImportTemplateExport();
        ReflectionTestUtils.setField(export, "permissionService", permissionService);

        assertThat(export.listFor(OFF)).isEmpty();
        assertThatThrownBy(() -> export.export(OFF, 1L, new FlexQuery()))
                .isInstanceOf(PermissionException.class)
                .hasMessageContaining("cannot be exported");
        verifyNoInteractions(permissionService);
    }

    @Test
    void noDocumentIsGeneratedFromARow() {
        DocumentTemplateServiceImpl service = Mockito.spy(new DocumentTemplateServiceImpl());
        DocumentTemplate template = new DocumentTemplate();
        template.setId(1L);
        template.setModelName(OFF);
        template.setFileName("hashes");
        template.setTemplateType(DocumentTemplateType.RICH_TEXT);
        template.setHtmlTemplate("<p>{{ password }}</p>");
        doReturn(Optional.of(template)).when(service).getById(1L);
        @SuppressWarnings("unchecked")
        ModelService<Serializable> modelService = mock(ModelService.class);
        ReflectionTestUtils.setField(service, "modelService", modelService);

        assertThatThrownBy(() -> service.generateDocument(1L, 5L))
                .isInstanceOf(PermissionException.class)
                .hasMessageContaining("cannot be exported");
        verifyNoInteractions(modelService);
    }
}
