package io.softa.starter.file.support;

import java.io.Serializable;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.exception.PermissionException;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.domain.SubQueries;
import io.softa.framework.orm.enums.FieldType;
import io.softa.framework.orm.meta.MetaField;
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

    /** Employee reaches Department (on) and through it, or directly, the model turned off. */
    private void relations() {
        relation(ON, "id", FieldType.LONG, null);
        relation(ON, "deptId", FieldType.MANY_TO_ONE, "Department");
        relation("Department", "ownerId", FieldType.MANY_TO_ONE, OFF);
        relation(ON, "credentialId", FieldType.MANY_TO_ONE, OFF);
        MetaField credentials = relation(ON, "credentials", FieldType.ONE_TO_MANY, OFF);
        MetaField lines = relation(ON, "lines", FieldType.ONE_TO_MANY, "Department");
        relation(ON, "name", FieldType.STRING, null);
        relation("Department", "name", FieldType.STRING, null);
        relation(OFF, "password", FieldType.STRING, null);
        modelManager.when(() -> ModelManager.isImportExportEnabled("Department")).thenReturn(true);
        modelManager.when(() -> ModelManager.getModelFieldsWithType(ON, FieldType.ONE_TO_MANY))
                .thenReturn(Set.of(credentials, lines));
    }

    private MetaField relation(String model, String name, FieldType type, String related) {
        MetaField field = new MetaField();
        ReflectionTestUtils.setField(field, "fieldName", name);
        ReflectionTestUtils.setField(field, "fieldType", type);
        ReflectionTestUtils.setField(field, "relatedModel", related);
        modelManager.when(() -> ModelManager.existField(model, name)).thenReturn(true);
        modelManager.when(() -> ModelManager.getModelField(model, name)).thenReturn(field);
        return field;
    }

    @Test
    void aFieldThatReachesAModelTurnedOffIsRefused() {
        relations();
        for (String field : List.of("credentialId.password", "deptId.ownerId.password", "credentials")) {
            assertThatThrownBy(() -> ImportExportSwitch.assertFieldsExportable(ON, List.of("name", field)))
                    .as(field).isInstanceOf(PermissionException.class).hasMessageContaining(OFF);
        }
        // Its display name alone is what the page shows; an unknown path is left to the read to report.
        ImportExportSwitch.assertFieldsExportable(ON, List.of("name", "deptId.name", "credentialId", "lines", "gone.x"));
        ImportExportSwitch.assertFieldsExportable(ON, null);
    }

    @Test
    void anExportFieldThatReachesAModelTurnedOffIsRefusedBeforeAnyRowIsRead() {
        relations();
        ExportDataFetcher fetcher = new ExportDataFetcher();
        ModelService<?> modelService = mock(ModelService.class);
        ReflectionTestUtils.setField(fetcher, "permissionService", permissionService);
        ReflectionTestUtils.setField(fetcher, "modelService", modelService);
        FlexQuery query = new FlexQuery();
        query.setFields(List.of("name", "credentialId.password"));

        assertThatThrownBy(() -> fetcher.fetchRows(ON, null, query))
                .isInstanceOf(PermissionException.class)
                .hasMessageContaining("cannot be exported");
        verifyNoInteractions(modelService);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aDocumentLeavesOutASubTableTurnedOff() {
        relations();
        ModelService<Serializable> modelService = mock(ModelService.class);
        // Stop once the read is made: what it asked for is what is under test.
        when(modelService.getById(anyString(), any(), any(), any(SubQueries.class), any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> document("<p>{{ name }}</p>", modelService).generateDocument(1L, 5L))
                .hasMessageContaining("does not exist");
        ArgumentCaptor<SubQueries> read = ArgumentCaptor.forClass(SubQueries.class);
        verify(modelService).getById(anyString(), any(), any(), read.capture(), any());
        assertThat(read.getValue().contains("lines")).isTrue();
        assertThat(read.getValue().contains("credentials")).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void aDocumentNamingAFieldOfAModelTurnedOffIsRefused() {
        relations();
        ModelService<Serializable> modelService = mock(ModelService.class);

        assertThatThrownBy(() -> document("<p>{{ credentialId.password }}</p>", modelService).generateDocument(1L, 5L))
                .isInstanceOf(PermissionException.class)
                .hasMessageContaining("cannot be exported");
        verifyNoInteractions(modelService);
    }

    private static DocumentTemplateServiceImpl document(String html, ModelService<Serializable> modelService) {
        DocumentTemplateServiceImpl service = Mockito.spy(new DocumentTemplateServiceImpl());
        DocumentTemplate template = new DocumentTemplate();
        template.setId(1L);
        template.setModelName(ON);
        template.setFileName("letter");
        template.setTemplateType(DocumentTemplateType.RICH_TEXT);
        template.setHtmlTemplate(html);
        doReturn(Optional.of(template)).when(service).getById(1L);
        ReflectionTestUtils.setField(service, "modelService", modelService);
        return service;
    }
}
