package io.softa.starter.flow.entity;

import org.junit.jupiter.api.Test;

import io.softa.framework.orm.annotation.Field;
import io.softa.framework.orm.enums.FieldType;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** The approval fields every approved model inherits. */
class ApprovalModelTest {

    /** A plain number would be shown as the account's id: a relation is read back with the account's name. */
    @Test
    void theSubmitterReferencesTheAccountThatSubmitted() throws NoSuchFieldException {
        Field submitter = ApprovalModel.class.getDeclaredField(ApprovalModel.SUBMITTER_ID).getAnnotation(Field.class);

        assertArrayEquals(new FieldType[]{FieldType.MANY_TO_ONE}, submitter.fieldType());
        assertEquals("UserAccount", submitter.relatedModelName());
    }
}
