package io.softa.framework.orm.service.validation;

import java.util.List;
import java.util.Map;
import org.apache.commons.lang3.StringUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import io.softa.framework.base.utils.PhoneUtils;
import io.softa.framework.orm.enums.WidgetType;
import io.softa.framework.orm.meta.MetaField;
import io.softa.framework.orm.meta.ModelManager;

/**
 * A phone number entered into a field has as many digits as a mobile or a landline of its country
 * ({@link PhoneUtils#hasDigitsOfItsCountry}), which the field's pattern, a plus and 7 to 15 digits, cannot say.
 *
 * <p>The fields are those that declare both the {@code PHONE} widget and {@code pattern = PhoneUtils.E164}: the ones a
 * number is entered into. A field with the widget alone is not judged — a copy of a number held elsewhere, which must
 * still copy one stored before this rule, or a hotline, whose toll-free number has its own length.
 *
 * <p>Only a number the write changes is judged: one stored before this rule does not stop an edit of something else.
 * System writes are judged too, as most numbers people enter reach their field through one.
 */
@Component
@Order(150)
public class PhoneNumberWriteValidator implements ModelWriteValidator {

    @Override
    public boolean supports(String modelName) {
        return !enteredPhones(modelName).isEmpty();
    }

    @Override
    public void validateCreate(WriteContext ctx) {
        judge(ctx, Map.of());
    }

    @Override
    public void validateUpdate(WriteContext ctx) {
        judge(ctx, ctx.originalRow() == null ? Map.of() : ctx.originalRow());
    }

    private static void judge(WriteContext ctx, Map<String, Object> stored) {
        for (MetaField field : enteredPhones(ctx.modelName())) {
            String name = field.getFieldName();
            String number = canonical(ctx.patch().get(name));
            // Not E.164: the field's own pattern says so.
            if (!PhoneUtils.isE164(number) || number.equals(canonical(stored.get(name)))
                    || PhoneUtils.hasDigitsOfItsCountry(number)) {
                continue;
            }
            ctx.reject(name, subjectOf(field) + " has the wrong number of digits for its country."
                    + (PhoneUtils.repeatsCallingCode(number) ? " Check that the country code is not entered twice." : ""));
        }
    }

    private static @Nullable String canonical(@Nullable Object value) {
        return value == null ? null : PhoneUtils.canonical(value.toString().trim());
    }

    /**
     * The number by its label and its model's: one save may write several models' numbers — a person's own, their
     * emergency contact's — and a page shows the sentence without the field it is about.
     */
    private static String subjectOf(MetaField field) {
        String label = StringUtils.defaultIfBlank(field.getLabel(), field.getFieldName());
        String model = ModelManager.getModel(field.getModelName()).getLabel();
        return StringUtils.isBlank(model) ? label : label + " (" + model + ")";
    }

    private static List<MetaField> enteredPhones(String modelName) {
        if (!ModelManager.existModel(modelName)) {
            return List.of();
        }
        return ModelManager.getModelFields(modelName).stream()
                .filter(field -> WidgetType.PHONE.equals(field.getWidgetType()) && field.getConstraints() != null
                        && PhoneUtils.E164.equals(field.getConstraints().pattern()))
                .toList();
    }
}
