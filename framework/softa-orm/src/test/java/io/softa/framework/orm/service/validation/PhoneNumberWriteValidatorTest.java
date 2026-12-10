package io.softa.framework.orm.service.validation;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import io.softa.framework.base.utils.PhoneUtils;
import io.softa.framework.orm.enums.AccessType;
import io.softa.framework.orm.enums.WidgetType;
import io.softa.framework.orm.meta.FieldConstraints;
import io.softa.framework.orm.meta.MetaField;
import io.softa.framework.orm.meta.MetaModel;
import io.softa.framework.orm.meta.ModelManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/** A number entered into a phone field is held to the digits of its country, whichever model the field is on. */
class PhoneNumberWriteValidatorTest {

    private static final String WRONG = "+656580117034";

    private final PhoneNumberWriteValidator validator = new PhoneNumberWriteValidator();
    private MockedStatic<ModelManager> models;

    @BeforeEach
    void setUp() {
        models = mockStatic(ModelManager.class);
        MetaModel contact = mock(MetaModel.class);
        when(contact.getLabel()).thenReturn("Emergency Contact");
        // Built first: a mock stubbed inside thenReturn would leave the outer stubbing unfinished.
        List<MetaField> entered = List.of(phone("phone", PhoneUtils.E164), phone("copy", null), phone("hotline", "^\\+\\d+$"));
        List<MetaField> copies = List.of(phone("copy", null));
        models.when(() -> ModelManager.existModel("Contact")).thenReturn(true);
        models.when(() -> ModelManager.getModel("Contact")).thenReturn(contact);
        models.when(() -> ModelManager.getModelFields("Contact")).thenReturn(entered);
        models.when(() -> ModelManager.existModel("Copies")).thenReturn(true);
        models.when(() -> ModelManager.getModelFields("Copies")).thenReturn(copies);
    }

    @AfterEach
    void tearDown() {
        models.close();
    }

    private static MetaField phone(String name, String pattern) {
        MetaField field = mock(MetaField.class);
        when(field.getModelName()).thenReturn("Contact");
        when(field.getFieldName()).thenReturn(name);
        when(field.getLabel()).thenReturn("Phone Number");
        when(field.getWidgetType()).thenReturn(WidgetType.PHONE);
        when(field.getConstraints()).thenReturn(
                pattern == null ? null : new FieldConstraints(null, null, pattern, null, null, null, null));
        return field;
    }

    private static Map<String, Object> row(String field, Object value) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", 7L);
        row.put(field, value);
        return row;
    }

    private WriteContext create(String field, Object value) {
        WriteContext ctx = WriteContext.of("Contact", AccessType.CREATE, row(field, value), null);
        validator.validateCreate(ctx);
        return ctx;
    }

    @Test
    void aCallingCodeTypedTwiceIsRefused_andTheNumberNamed() {
        WriteContext ctx = create("phone", "+65 6580 117034");

        assertEquals(1, ctx.errors().size());
        assertTrue(ctx.errors().getFirst().toString().contains("Phone Number (Emergency Contact) has the wrong number of "
                + "digits for its country. Check that the country code is not entered twice."), ctx.errors().toString());
    }

    @Test
    void anotherWrongLengthIsRefusedWithoutThatHint() {
        WriteContext ctx = create("phone", "+659123456789");

        assertTrue(ctx.hasErrors());
        assertFalse(ctx.errors().toString().contains("twice"));
    }

    @Test
    void aMobileAnEmptyValueAndWhatThePatternRefusesPass() {
        assertFalse(create("phone", "+6580117034").hasErrors());
        assertFalse(create("phone", null).hasErrors());
        assertFalse(create("phone", "").hasErrors());
        assertFalse(create("phone", "6580117034").hasErrors());
    }

    @Test
    void aFieldWithoutTheE164PatternIsNotJudged() {
        assertFalse(create("copy", WRONG).hasErrors());
        assertFalse(create("hotline", "+6518001234567").hasErrors());
        assertTrue(validator.supports("Contact"));
        assertFalse(validator.supports("Copies"));
        assertFalse(validator.supports("Unknown"));
    }

    @Test
    void aStoredNumberSentBackOrLeftOutDoesNotStopTheEdit() {
        WriteContext echoed = WriteContext.of("Contact", AccessType.UPDATE, row("phone", WRONG), row("phone", WRONG));
        validator.validateUpdate(echoed);
        assertFalse(echoed.hasErrors());

        WriteContext leftOut = WriteContext.of("Contact", AccessType.UPDATE, row("phone", WRONG), Map.of("id", 7L),
                row("phone", WRONG));
        validator.validateUpdate(leftOut);
        assertFalse(leftOut.hasErrors());
    }

    @Test
    void aStoredWrongNumberChangedToAnotherWrongOneIsRefused() {
        WriteContext ctx = WriteContext.of("Contact", AccessType.UPDATE, row("phone", "+656580117035"), row("phone", WRONG));
        validator.validateUpdate(ctx);
        assertTrue(ctx.hasErrors());
    }
}
