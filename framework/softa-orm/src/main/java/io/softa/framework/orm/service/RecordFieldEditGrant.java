package io.softa.framework.orm.service;

import java.io.Serializable;

/**
 * Lets the current user write one field of one record their own permissions on the model do not let them change — an
 * approval step that has its approver edit the field, say. Asked where such a write is prepared on its own, ahead of
 * the action that saves it: a file uploaded to a field, before the approval writes it back.
 *
 * <p>Asked only once the user's own permissions refused, so an implementation never judges those. Any one that grants
 * is enough; with none, the user's permissions decide alone.
 */
public interface RecordFieldEditGrant {

    /**
     * @param modelName the record's model
     * @param rowId     the record's id
     * @param fieldName the field to be written
     * @return whether the current user may write it now
     */
    boolean grants(String modelName, Serializable rowId, String fieldName);
}
