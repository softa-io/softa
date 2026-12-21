package io.softa.starter.file.support;

import java.util.Collection;

import io.softa.framework.base.constant.BaseConstant;
import io.softa.framework.base.exception.PermissionException;
import io.softa.framework.orm.enums.FieldType;
import io.softa.framework.orm.meta.CascadeFieldWalker;
import io.softa.framework.orm.meta.MetaField;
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

    /**
     * Refuse fields that carry the rows of a model turned off into the file: a path such as
     * {@code deptId.code} reads the model each relation leads to, and a one-to-many or many-to-many
     * field reads its related model's rows. The exported model's own check names only that model; the
     * fields are named by the request or the template. A path the metadata cannot resolve is left to the
     * read, which reports it.
     *
     * @param modelName the model the fields are read on
     * @param fields    the fields read, null or empty for none
     */
    public static void assertFieldsExportable(String modelName, Collection<String> fields) {
        if (fields == null || fields.isEmpty() || modelName == null || !ModelManager.existModel(modelName)) {
            return;
        }
        CascadeFieldWalker.Visitor visitor = new CascadeFieldWalker.Visitor() {
            @Override
            public void onAdvance(int index, MetaField field, String nextModel) {
                assertExportable(nextModel);
            }
        };
        for (String field : fields) {
            if (field == null || field.isBlank()) {
                continue;
            }
            CascadeFieldWalker.Result result = CascadeFieldWalker.walk(
                    modelName, field, BaseConstant.CASCADE_LEVEL, true, visitor);
            if (result instanceof CascadeFieldWalker.Result.Ok ok && ok.leaf() != null
                    && FieldType.TO_MANY_TYPES.contains(ok.leaf().getFieldType())) {
                assertExportable(ok.leaf().getRelatedModel());
            }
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
