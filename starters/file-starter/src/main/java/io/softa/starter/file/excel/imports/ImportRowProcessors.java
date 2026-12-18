package io.softa.starter.file.excel.imports;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;

import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;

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
 * The {@link ImportRowProcessor}s of the application, one per model.
 *
 * <p>One place answers the three questions every entry point asks about a model's import — which
 * processor runs, which settings are fixed, and whether the processor does the writing — so the service
 * that builds an import, the pipeline that runs it and the endpoint the import dialog reads all give the
 * same answer.
 *
 * <p>Built once, when the processors are wired: two bound to the same model, or one bound to none, stop
 * the application from starting, naming them. Settled by bean order instead, one of the two would
 * silently never run.
 */
@Component
public class ImportRowProcessors implements SmartInitializingSingleton {

    private Map<String, ImportRowProcessor> byModel = Map.of();

    public ImportRowProcessors() {
    }

    /** For tests and for an application wiring the processors itself. */
    public ImportRowProcessors(List<ImportRowProcessor> processors) {
        setProcessors(processors);
    }

    @Autowired(required = false)
    void setProcessors(List<ImportRowProcessor> processors) {
        Map<String, ImportRowProcessor> index = new HashMap<>();
        for (ImportRowProcessor processor : processors == null ? List.<ImportRowProcessor>of() : processors) {
            String modelName = processor.modelName();
            if (StringUtils.isBlank(modelName)) {
                throw new IllegalStateException(
                        "The import row processor " + nameOf(processor) + " is bound to no model.");
            }
            ImportRowProcessor bound = index.putIfAbsent(modelName, processor);
            if (bound != null) {
                throw new IllegalStateException("Two import row processors are bound to " + modelName + ": "
                        + nameOf(bound) + " and " + nameOf(processor) + ". A model has at most one.");
            }
            // A rule that matches rows needs a key to match them on, unless the processor writes them itself and
            // decides that on its own: without one every row would be created again.
            ImportSettings settings = processor.settingsFor(modelName);
            if (settings != null && !ImportRule.ONLY_CREATE.equals(settings.importRule())
                    && CollectionUtils.isEmpty(settings.uniqueConstraints()) && !processor.writesRows(modelName)) {
                throw new IllegalStateException("The import row processor " + nameOf(processor) + " fixes the rule "
                        + settings.importRule() + " for " + modelName + " with no key to match rows on.");
            }
        }
        this.byModel = Map.copyOf(index);
    }

    /**
     * Stop the application when a processor names a model it does not have: a misspelt name would bind the
     * processor to nothing, and the model it was written for would import without it. Asked once every
     * singleton exists — the metadata is loaded by one of them, not necessarily before this.
     */
    @Override
    public void afterSingletonsInstantiated() {
        byModel.forEach((modelName, processor) -> {
            if (!ModelManager.existModel(modelName)) {
                throw new IllegalStateException("The import row processor " + nameOf(processor)
                        + " is bound to " + modelName + ", which is not a model of this application.");
            }
        });
    }

    private static String nameOf(ImportRowProcessor processor) {
        return processor.getClass().getName();
    }

    /**
     * The processor bound to the model.
     *
     * @param modelName the model the import is mapped onto
     * @return the processor, or null for a model none is bound to
     */
    public ImportRowProcessor of(String modelName) {
        return modelName == null ? null : byModel.get(modelName);
    }

    /**
     * The settings fixed for the model's imports, or null when none are.
     *
     * @param modelName the model the import is mapped onto
     * @return the fixed settings, or null
     */
    public ImportSettings settingsOf(String modelName) {
        ImportRowProcessor processor = of(modelName);
        return processor == null ? null : processor.settingsFor(modelName);
    }

    /**
     * Whether the model's processor writes its import itself, so the pipeline writes nothing.
     *
     * @param modelName the model the import is mapped onto
     * @return true when a processor does the writing
     */
    public boolean writesRows(String modelName) {
        ImportRowProcessor processor = of(modelName);
        return processor != null && processor.writesRows(modelName);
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
        RequiredColumns columns = requiredColumns(importTemplateDTO);
        refuseMissing(importTemplateDTO, columns.missing(),
                "The import needs a column for each required field: {0}.",
                "You may not write {0}, which the import requires.");
        mark(importTemplateDTO, columns);
    }

    /**
     * Mark the columns the import will hold to as required, without refusing anything: for a template about to be
     * downloaded or exported with, so the sheet shows as required what the import will require.
     *
     * @param importTemplateDTO the template's columns
     */
    public void markRequiredColumns(ImportTemplateDTO importTemplateDTO) {
        if (!writesRows(importTemplateDTO.getModelName())) {
            return;
        }
        mark(importTemplateDTO, requiredColumns(importTemplateDTO));
    }

    /**
     * Refuse an import that leaves out a column of the unique key a processor fixes.
     *
     * <p>A key fixed by the processor is not the one the person picked from the columns they mapped: a file mapped
     * by hand can leave a key column out. Every row would then have no key — matched against nothing, so each one
     * created again rather than updated, and never caught as a duplicate of another row of the file.
     *
     * @param importTemplateDTO the import, its settings applied
     */
    public void holdToFixedKey(ImportTemplateDTO importTemplateDTO) {
        ImportSettings settings = settingsOf(importTemplateDTO.getModelName());
        if (settings == null || CollectionUtils.isEmpty(settings.uniqueConstraints())) {
            return;
        }
        List<ImportFieldDTO> importFields = Objects.requireNonNullElse(importTemplateDTO.getImportFields(),
                List.<ImportFieldDTO>of());
        List<String> missing = settings.uniqueConstraints().stream()
                .filter(key -> importFields.stream().noneMatch(column -> key.equals(rootOf(column))))
                .toList();
        refuseMissing(importTemplateDTO, missing,
                "The import needs a column for each field of its key: {0}.",
                "You may not write {0}, which is part of the key the import matches on.");
        // Required, so a file leaving the column out is refused by its header and a blank key fails its row.
        for (ImportFieldDTO column : importFields) {
            if (settings.uniqueConstraints().contains(rootOf(column))) {
                column.setRequired(true);
            }
        }
    }

    /**
     * Mark, on templates about to be listed, the columns their import will require: the model's required fields when
     * a processor writes the rows, and the fixed key's. The templates read are changed, not the ones stored.
     *
     * @param importTemplate the template as read, its columns loaded
     */
    public void markRequiredColumns(ImportTemplate importTemplate) {
        if (importTemplate.getImportFields() == null || of(importTemplate.getModelName()) == null) {
            return;
        }
        ImportTemplateDTO shape = new ImportTemplateDTO();
        shape.setModelName(importTemplate.getModelName());
        List<ImportFieldDTO> columns = importTemplate.getImportFields().stream().map(field -> {
            ImportFieldDTO column = new ImportFieldDTO();
            column.setFieldName(field.getFieldName());
            column.setRequired(field.getRequired());
            return column;
        }).toList();
        shape.setImportFields(columns);
        markRequiredColumns(shape);
        ImportSettings settings = settingsOf(importTemplate.getModelName());
        for (int i = 0; i < columns.size(); i++) {
            ImportFieldDTO column = columns.get(i);
            boolean keyColumn = settings != null && settings.uniqueConstraints() != null
                    && settings.uniqueConstraints().contains(rootOf(column));
            if (Boolean.TRUE.equals(column.getRequired()) || keyColumn) {
                importTemplate.getImportFields().get(i).setRequired(true);
            }
        }
    }

    /** The required fields of the import's model: the ones a column is marked for, and the ones no column fills. */
    private record RequiredColumns(List<String> required, List<String> subRecords, List<String> missing) {
    }

    private static RequiredColumns requiredColumns(ImportTemplateDTO importTemplateDTO) {
        List<String> required = new ArrayList<>();
        List<String> subRecords = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        List<ImportFieldDTO> importFields = Objects.requireNonNullElse(importTemplateDTO.getImportFields(),
                List.<ImportFieldDTO>of());
        for (MetaField field : ModelManager.getModelFields(importTemplateDTO.getModelName())) {
            if (!mustBeSupplied(field)) {
                continue;
            }
            (field.getFieldType() == FieldType.ONE_TO_ONE ? subRecords : required).add(field.getFieldName());
            if (importFields.stream().noneMatch(column -> field.getFieldName().equals(rootOf(column)))) {
                missing.add(field.getFieldName());
            }
        }
        return new RequiredColumns(required, subRecords, missing);
    }

    /**
     * Mark the columns of the required fields required. A relation stated by several columns — its code and its
     * name, say — is looked up by all of them together, as one composite key, so each of them is required: a key
     * with a part left blank matches nothing.
     */
    private static void mark(ImportTemplateDTO importTemplateDTO, RequiredColumns columns) {
        for (ImportFieldDTO column : Objects.requireNonNullElse(importTemplateDTO.getImportFields(),
                List.<ImportFieldDTO>of())) {
            if (columns.required().contains(rootOf(column)) || columns.subRecords().contains(column.getFieldName())) {
                column.setRequired(true);
            }
        }
    }

    /**
     * Refuse the import when fields it needs have no column, naming them by label. A field the file did carry but
     * the person may not write was withheld before this — told it is missing, they would add a column they already
     * have, so they are told it is theirs to write instead.
     */
    private static void refuseMissing(ImportTemplateDTO importTemplateDTO, List<String> missing, String missingMessage,
                                      String withheldMessage) {
        if (missing.isEmpty()) {
            return;
        }
        List<ImportFieldDTO> withheldFields = Objects.requireNonNullElse(importTemplateDTO.getWithheldFields(),
                List.<ImportFieldDTO>of());
        List<String> withheld = missing.stream()
                .filter(field -> withheldFields.stream().anyMatch(column -> field.equals(rootOf(column))))
                .toList();
        String modelName = importTemplateDTO.getModelName();
        if (!withheld.isEmpty()) {
            throw new ValidationException(withheldMessage, labelsOf(modelName, withheld));
        }
        throw new ValidationException(missingMessage, labelsOf(modelName, missing));
    }

    private static String labelsOf(String modelName, List<String> fieldNames) {
        return fieldNames.stream().map(fieldName -> {
            MetaField field = ModelManager.getModelFields(modelName).stream()
                    .filter(candidate -> fieldName.equals(candidate.getFieldName())).findFirst().orElse(null);
            return field == null || field.getLabel() == null ? fieldName : field.getLabel();
        }).collect(Collectors.joining(", "));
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
