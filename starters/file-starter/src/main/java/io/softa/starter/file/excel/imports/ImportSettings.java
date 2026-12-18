package io.softa.starter.file.excel.imports;

import java.util.List;

import io.softa.starter.file.enums.ImportRule;

/**
 * The import rule and unique key an {@link ImportRowProcessor} fixes for the model it serves.
 *
 * <p>Fixed, they override what a template or an import wizard says, so a person mapping a file by hand
 * cannot change how its rows are matched. The import dialog reads them to show the two settings as set
 * by the import rather than as choices.
 *
 * @param importRule        the rule the import runs under
 * @param uniqueConstraints the fields a row is matched on, an empty list for an import that matches
 *                          nothing; never null
 */
public record ImportSettings(ImportRule importRule, List<String> uniqueConstraints) {

    public ImportSettings {
        if (importRule == null) {
            throw new IllegalArgumentException("The import rule of fixed import settings must be given.");
        }
        uniqueConstraints = uniqueConstraints == null ? List.of() : List.copyOf(uniqueConstraints);
    }
}
