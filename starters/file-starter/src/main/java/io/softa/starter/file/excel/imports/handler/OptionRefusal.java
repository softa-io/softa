package io.softa.starter.file.excel.imports.handler;

import java.util.List;
import org.apache.commons.lang3.StringUtils;

import io.softa.framework.base.exception.ValidationException;
import io.softa.framework.base.i18n.I18n;
import io.softa.framework.orm.meta.MetaOptionItem;
import io.softa.framework.orm.meta.OptionManager;

/**
 * The refusal of a cell whose value is not an option of its column, worded for whoever fills the sheet: what the
 * column takes, by the labels its dropdown offers, and what the cell holds.
 */
final class OptionRefusal {

    /** Longer than this, the options are not listed: a country list would bury the reason it is part of. */
    private static final int MAX_LISTED = 10;

    private OptionRefusal() {
    }

    /** For a column holding one option. */
    static ValidationException ofOne(String column, String optionSetCode, String value) {
        return of("{0} must be {1}. The file has \"{2}\".", column, optionSetCode, value);
    }

    /** For a column holding several, {@code value} being the one that is not an option. */
    static ValidationException ofSeveral(String column, String optionSetCode, String value) {
        return of("{0} can only contain {1}. The file has \"{2}\".", column, optionSetCode, value);
    }

    private static ValidationException of(String message, String column, String optionSetCode, String value) {
        List<String> labels = OptionManager.getMetaOptionItems(optionSetCode).stream()
                .map(MetaOptionItem::getLabel).filter(StringUtils::isNotBlank).distinct().toList();
        if (labels.isEmpty() || labels.size() > MAX_LISTED) {
            // The apostrophe is doubled for MessageFormat, which the message is put through.
            return new ValidationException(
                    "{0} has no option \"{1}\". Choose one from this column''s dropdown in the import template.", column, value);
        }
        return new ValidationException(message, column, either(labels), value);
    }

    /** {@code A}, {@code A or B}, {@code A, B or C}. */
    private static String either(List<String> labels) {
        if (labels.size() == 1) {
            return labels.getFirst();
        }
        return I18n.get("{0} or {1}", String.join(", ", labels.subList(0, labels.size() - 1)), labels.getLast());
    }
}
