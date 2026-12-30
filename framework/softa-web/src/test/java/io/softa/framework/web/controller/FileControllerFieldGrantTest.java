package io.softa.framework.web.controller;

import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.exception.PermissionException;
import io.softa.framework.orm.dto.FileInfo;
import io.softa.framework.orm.enums.AccessType;
import io.softa.framework.orm.service.FileService;
import io.softa.framework.orm.service.PermissionService;
import io.softa.framework.orm.service.RecordFieldEditGrant;
import io.softa.framework.orm.utils.IdUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Who may upload a file to a field of an existing record: whoever may change the record, and whoever is let write
 * that field alone — an approver whose step has them attach a file holds no change scope on the record they approve.
 */
class FileControllerFieldGrantTest {

    private static final String MODEL = "ExpenseClaim";
    private static final Long ROW = 42L;

    private final FileService files = mock(FileService.class);
    private final PermissionService permissions = mock(PermissionService.class);
    private final RecordFieldEditGrant grant = mock(RecordFieldEditGrant.class);
    private final FileController controller = new FileController();
    private final MockMultipartFile receipt = new MockMultipartFile("file", "receipt.png", "image/png", new byte[]{1});
    /** The id type of the model comes from its metadata, which no test here loads. */
    private MockedStatic<IdUtils> ids;

    @BeforeEach
    void setUp() {
        ids = mockStatic(IdUtils.class);
        ids.when(() -> IdUtils.formatId(MODEL, ROW)).thenReturn(ROW);
        ReflectionTestUtils.setField(controller, "service", files);
        ReflectionTestUtils.setField(controller, "permissionService", permissions);
        ReflectionTestUtils.setField(controller, "fieldEditGrants", List.of(grant));
        when(files.uploadFile(any(), any(), any(), any())).thenReturn(new FileInfo());
        when(permissions.hasModelActionGrant(MODEL, AccessType.UPDATE)).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        ids.close();
    }

    private void outOfTheCallersScope() {
        doThrow(new PermissionException("Some ExpenseClaim ids are outside your UPDATE scope"))
                .when(permissions).checkIdAccess(any(), any(), any());
    }

    @Test
    void whoeverMayChangeTheRecord_uploads_andNoGrantIsAsked() {
        assertThat(controller.uploadFileToField(MODEL, ROW, "attachments", receipt).getData()).isNotNull();

        verifyNoInteractions(grant);
    }

    @Test
    void aGrantedField_takesAFile_ofARecordOutsideTheCallersScope() {
        outOfTheCallersScope();
        when(grant.grants(MODEL, ROW, "attachments")).thenReturn(true);

        controller.uploadFileToField(MODEL, ROW, "attachments", receipt);

        verify(files).uploadFile(MODEL, ROW, "attachments", receipt);
    }

    @Test
    void aGrantedField_takesAFile_fromACallerWhoMayChangeNoRecordOfTheModel() {
        when(permissions.hasModelActionGrant(MODEL, AccessType.UPDATE)).thenReturn(false);
        when(grant.grants(MODEL, ROW, "attachments")).thenReturn(true);

        controller.uploadFileToField(MODEL, ROW, "attachments", receipt);

        verify(files).uploadFile(MODEL, ROW, "attachments", receipt);
    }

    @Test
    void anotherFieldOfTheSameRecord_isRefusedAsBefore() {
        outOfTheCallersScope();
        when(grant.grants(MODEL, ROW, "attachments")).thenReturn(true);

        assertThatThrownBy(() -> controller.uploadFileToField(MODEL, ROW, "contract", receipt))
                .isInstanceOf(PermissionException.class).hasMessageContaining("outside your UPDATE scope");
        verify(files, never()).uploadFile(any(), any(), any(), any());
    }

    @Test
    void aFileForTheRowItself_isTheCallersOwnPermissionsAlone() {
        outOfTheCallersScope();

        assertThatThrownBy(() -> controller.uploadFileToRow(MODEL, ROW, receipt))
                .isInstanceOf(PermissionException.class);
        verifyNoInteractions(grant);
    }

    @Test
    void withNoGrantRegistered_theCallersOwnPermissionsDecideAlone() {
        ReflectionTestUtils.setField(controller, "fieldEditGrants", List.of());
        outOfTheCallersScope();

        assertThatThrownBy(() -> controller.uploadFileToField(MODEL, ROW, "attachments", receipt))
                .isInstanceOf(PermissionException.class);
    }
}
