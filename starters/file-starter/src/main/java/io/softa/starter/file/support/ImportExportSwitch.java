package io.softa.starter.file.support;

import io.softa.framework.base.exception.PermissionException;
import io.softa.framework.orm.meta.ModelManager;

/**
 * Refuses a file in or out of a model that turned the file module off
 * ({@code @Model(enableImportExport = false)}).
 *
 * <p>Asked before any permission, so it holds for everybody — the platform administrator, whose
 * permission check passes on its role, and an application without permission-starter, whose
 * {@code PermissionService} grants every export and import. A model that is not registered is left
 * to the request's own checks, which name it.
 */
public final class ImportExportSwitch {

    private ImportExportSwitch() {
    }

    /** Refuse an export of the model's rows, or a document generated from one of them. */
    public static void assertExportable(String modelName) {
        if (isOff(modelName)) {
            throw new PermissionException("{0} cannot be exported.", modelName);
        }
    }

    /** Refuse an import into the model. */
    public static void assertImportable(String modelName) {
        if (isOff(modelName)) {
            throw new PermissionException("{0} cannot be imported.", modelName);
        }
    }

    /** Whether the model is registered and turned the file module off. */
    public static boolean isOff(String modelName) {
        return modelName != null && ModelManager.existModel(modelName)
                && !ModelManager.isImportExportEnabled(modelName);
    }
}
