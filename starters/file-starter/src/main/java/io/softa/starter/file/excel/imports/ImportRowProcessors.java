package io.softa.starter.file.excel.imports;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;

import io.softa.framework.base.exception.IllegalArgumentException;
import io.softa.framework.base.exception.ValidationException;
import io.softa.framework.orm.constant.ModelConstant;
import io.softa.framework.orm.enums.FieldType;
import io.softa.framework.orm.meta.MetaField;
import io.softa.framework.orm.meta.ModelManager;
import io.softa.starter.file.dto.ImportFieldDTO;
import io.softa.starter.file.dto.ImportTemplateDTO;
import io.softa.starter.file.entity.ImportTemplate;
import io.softa.starter.file.enums.ImportRule;

/**
 * The {@link ImportRowProcessor}s of the application, asked per model.
 *
 * <p>One place answers the three questions every entry point asks about a model's import — which
 * processors run, which settings are fixed, and whether a processor does the writing — so the service
 * that builds an import, the pipeline that runs it and the endpoint the import dialog reads all give the
 * same answer.
 */
@Component
public class ImportRowProcessors {

    @Autowired(required = false)
    private List<ImportRowProcessor> processors = List.of();

    public ImportRowProcessors() {
    }

    /** For tests and for an application wiring the processors itself. */
    public ImportRowProcessors(List<ImportRowProcessor> processors) {
        this.processors = processors == null ? List.of() : List.copyOf(processors);
    }

    /**
     * The processors serving imports of the model, in the order the application declares them, except that
     * one writing the rows itself comes last: a row another failed after it had written would be reported
     * failed with its data already in place.
     *
     * @param modelName the model the import is mapped onto
     * @return the processors; empty for a model none serves
     */
    public List<ImportRowProcessor> of(String modelName) {
        if (modelName == null || CollectionUtils.isEmpty(processors)) {
            return List.of();
        }
        return processors.stream().filter(processor -> processor.supports(modelName))
                .sorted(Comparator.comparing(processor -> processor.writesRows(modelName))).toList();
    }

    /**
     * The settings fixed for the model's imports, or null when none are.
     *
     * <p>Two processors fixing different settings for one model is a misconfiguration, refused rather
     * than settled by bean order: whichever won, the other's rows would be matched on a key it did not
     * ask for.
     *
     * @param modelName the model the import is mapped onto
     * @return the fixed settings, or null
     */
    public ImportSettings settingsOf(String modelName) {
        ImportSettings fixed = null;
        for (ImportRowProcessor processor : of(modelName)) {
            ImportSettings settings = processor.settingsFor(modelName);
            if (settings == null) {
                continue;
            }
            if (fixed != null && !fixed.equals(settings)) {
                throw new IllegalArgumentException(
                        "More than one import row processor fixes the import settings of {0}, differently.", modelName);
            }
            fixed = settings;
        }
        return fixed;
    }

    /**
     * Whether a processor writes the model's import itself, so the pipeline writes nothing.
     *
     * <p>Two processors both claiming the write is a misconfiguration: each would believe it alone
     * puts the rows where they belong.
     *
     * @param modelName the model the import is mapped onto
     * @return true when a processor does the writing
     */
    public boolean writesRows(String modelName) {
        long writers = of(modelName).stream().filter(processor -> processor.writesRows(modelName)).count();
        if (writers > 1) {
            throw new IllegalArgumentException(
                    "More than one import row processor writes the rows of {0}.", modelName);
        }
        return writers == 1;
    }

    /**
     * The import rule to run an import of the model under: the fixed one when a processor fixes it,
     * otherwise the one asked for.
     *
     * @param modelName the model the import is mapped onto
     * @param asked     the rule the template or the wizard names
     * @return the rule the import runs under
     */
    public ImportRule importRuleOf(String modelName, ImportRule asked) {
        ImportSettings settings = settingsOf(modelName);
        return settings == null ? asked : settings.importRule();
    }

    /**
     * Put the fixed settings onto an import about to run, over whatever its template or wizard said.
     *
     * @param importTemplateDTO the import
     */
    public void applySettings(ImportTemplateDTO importTemplateDTO) {
        ImportSettings settings = settingsOf(importTemplateDTO.getModelName());
        if (settings == null) {
            return;
        }
        importTemplateDTO.setImportRule(settings.importRule());
        importTemplateDTO.setUniqueConstraints(settings.uniqueConstraints());
    }

    /**
     * Put the fixed settings onto a template about to be listed, downloaded or exported with, so it says
     * the rule its import will run under. The template read is changed, not the one stored.
     *
     * @param importTemplate the template as read
     */
    public void applySettings(ImportTemplate importTemplate) {
        ImportSettings settings = settingsOf(importTemplate.getModelName());
        if (settings == null) {
            return;
        }
        importTemplate.setImportRule(settings.importRule());
        importTemplate.setUniqueConstraints(settings.uniqueConstraints());
    }

    /**
     * Hold an import a processor writes to the columns the model requires, as the ORM would on create.
     *
     * <p>The ORM refuses a create that leaves a required field empty, but a processor writing elsewhere
     * never gives it the chance. So, when a processor does the writing:
     * <ul>
     *   <li>a file leaving such a column out is refused, once for the file, as the header check refuses
     *       a template's missing required column: every row would fail the same way;</li>
     *   <li>each such column is marked required, whatever the template or the wizard says. A wizard marks
     *       a column required only as the dialog matched it, and under {@code ignoreEmpty} a blank cell of
     *       a column not marked required is dropped without a word — the row would reach the processor
     *       without the value.</li>
     * </ul>
     *
     * <p>A field counts when the model requires it and the import has to supply it: not the id, the
     * tenant, the audit or version fields, nor a read-only, computed, dynamic or auto-numbered field, nor
     * one the model gives a default. A column mapped through a relation ({@code employeeId.code}) supplies
     * its root. The columns of a one-to-one sub-record ({@code profileId.gender}) supply it as well, but
     * are not marked: that there must be a profile does not make every column of it mandatory.
     *
     * @param importTemplateDTO the import
     */
    public void holdToRequiredColumns(ImportTemplateDTO importTemplateDTO) {
        String modelName = importTemplateDTO.getModelName();
        if (!writesRows(modelName)) {
            return;
        }
        List<String> required = new ArrayList<>();
        List<String> subRecords = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        List<ImportFieldDTO> importFields = Objects.requireNonNullElse(importTemplateDTO.getImportFields(),
                List.<ImportFieldDTO>of());
        for (MetaField field : ModelManager.getModelFields(modelName)) {
            if (!mustBeSupplied(field)) {
                continue;
            }
            (field.getFieldType() == FieldType.ONE_TO_ONE ? subRecords : required).add(field.getFieldName());
            if (importFields.stream().noneMatch(column -> field.getFieldName().equals(rootOf(column)))) {
                missing.add(field.getLabel());
            }
        }
        if (!missing.isEmpty()) {
            throw new ValidationException(
                    "The import needs a column for each required field: {0}.", String.join(", ", missing));
        }
        for (ImportFieldDTO column : importFields) {
            if (required.contains(rootOf(column)) || subRecords.contains(column.getFieldName())) {
                column.setRequired(true);
            }
        }
    }

    /** The field a column writes: itself, or the relation a dotted lookup column ({@code employeeId.code}) fills. */
    private static String rootOf(ImportFieldDTO column) {
        String fieldName = column.getFieldName();
        if (fieldName == null) {
            return null;
        }
        int dot = fieldName.indexOf('.');
        return dot < 0 ? fieldName : fieldName.substring(0, dot);
    }

    private static boolean mustBeSupplied(MetaField field) {
        return field.isRequired()
                && !field.isReadonly()
                && !field.isComputed()
                && !field.isDynamic()
                && !field.isAutoSequence()
                && field.getDefaultValueObject() == null
                && !ModelConstant.RESERVED_KEYWORD.contains(field.getFieldName());
    }
}
