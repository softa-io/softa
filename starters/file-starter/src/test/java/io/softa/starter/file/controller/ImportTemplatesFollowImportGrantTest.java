package io.softa.starter.file.controller;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.meta.ModelManager;
import io.softa.framework.orm.service.PermissionService;
import io.softa.starter.file.entity.ImportTemplate;
import io.softa.starter.file.excel.imports.ImportFieldAccess;
import io.softa.starter.file.service.ImportTemplateService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * The import dialog of a page lists the templates of its model and of the model's child models. Each
 * model's import is a permission of its own, so the list holds only the templates the caller can download
 * and submit.
 */
class ImportTemplatesFollowImportGrantTest {

    private static final String HOST = "RecordImport";
    private static final String CHILD = "AllowanceImport";

    private final PermissionService permissions = mock(PermissionService.class);
    private final ImportTemplateController controller = new ImportTemplateController();

    private static ImportTemplate template(Long id, String modelName) {
        ImportTemplate template = new ImportTemplate();
        template.setId(id);
        template.setModelName(modelName);
        return template;
    }

    @BeforeEach
    void setUp() {
        ImportTemplateService templates = mock(ImportTemplateService.class);
        when(templates.searchList(any(FlexQuery.class)))
                .thenReturn(List.of(template(1L, HOST), template(2L, CHILD), template(3L, CHILD)));
        ReflectionTestUtils.setField(controller, "service", templates);
        ReflectionTestUtils.setField(controller, "importFieldAccess", mock(ImportFieldAccess.class));
        ReflectionTestUtils.setField(controller, "permissionService", permissions);
    }

    private List<Long> listed(Set<String> granted, Set<String> switchedOff) {
        granted.forEach(model -> when(permissions.hasModelImportGrant(model)).thenReturn(true));
        try (MockedStatic<ModelManager> models = mockStatic(ModelManager.class)) {
            models.when(() -> ModelManager.existModel(any())).thenReturn(true);
            models.when(() -> ModelManager.isImportExportEnabled(any()))
                    .thenAnswer(call -> !switchedOff.contains(call.<String>getArgument(0)));
            return controller.listByModel(HOST).getData().stream().map(ImportTemplate::getId).toList();
        }
    }

    @Test
    void aCallerOfThePagesOwnImportSeesOnlyItsTemplates() {
        assertThat(listed(Set.of(HOST), Set.of())).containsExactly(1L);
    }

    @Test
    void aCallerOfTheChildsImportSeesOnlyTheChildsTemplates() {
        assertThat(listed(Set.of(CHILD), Set.of())).containsExactly(2L, 3L);
    }

    @Test
    void aCallerOfBothSeesEveryTemplateInOrder() {
        assertThat(listed(Set.of(HOST, CHILD), Set.of())).containsExactly(1L, 2L, 3L);
    }

    @Test
    void aModelKeptOutOfFilesIsNotOfferedToAnybody() {
        assertThat(listed(Set.of(HOST, CHILD), Set.of(CHILD))).containsExactly(1L);
    }
}
