package io.softa.starter.file.excel.imports;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.util.CollectionUtils;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import io.softa.framework.base.exception.IllegalArgumentException;
import io.softa.framework.base.utils.SpringContextUtils;
import io.softa.framework.base.utils.StringTools;
import io.softa.framework.orm.constant.FileConstant;
import io.softa.framework.orm.domain.CreateOrUpdateResult;
import io.softa.starter.file.dto.ImportDataDTO;
import io.softa.starter.file.dto.ImportTemplateDTO;
import io.softa.starter.file.enums.ImportMode;
import io.softa.starter.file.enums.ImportRule;
import io.softa.starter.file.excel.imports.handler.BaseImportHandler;

@Slf4j
@Component
public class ImportRowPipeline {

    @Autowired
    private ImportHandlerFactory importHandlerFactory;

    @Autowired
    private RelationLookupResolver relationLookupResolver;

    @Autowired
    private ImportFailureCollector importFailureCollector;

    @Autowired
    private ImportPersistenceService importPersistenceService;

    @Autowired
    private UniqueConstraintValidator uniqueConstraintValidator;

    @Autowired
    private RequiredOnCreateResolver requiredOnCreateResolver;

    /** Empty until wired, so a pipeline built by hand runs as one with no processors. */
    @Autowired
    private ImportRowProcessors importRowProcessors = new ImportRowProcessors(List.of());

    /**
     * Run the full import row pipeline:
     * 1. Standard field handlers (type conversion, validation, etc.)
     * 2. Relation lookup resolution (dotted-path fields -> FK ids)
     * 3. In-file duplicate suppression (first row with a given unique key wins)
     * 4. Unique constraint pre-check against the database (for ONLY_CREATE rule)
     * 5. The model's {@link ImportRowProcessor}, or, for a model without one, the custom handler named
     * 6. Failure collection (when skipException=true) or fail-fast (when skipException=false)
     * 7. Persistence — in layers when rows name other rows of the file, see {@link InFileReferences}
     * 8. The processor's {@link ImportRowProcessor#afterImport}, or the custom handler again, for whatever
     *    needed the rows to exist
     *
     * <p>Steps 7 and 8 are skipped when the processor writes the model's rows itself
     * ({@link ImportRowProcessor#writesRows}): the rows it left unfailed are the ones imported.
     */
    public void importData(ImportTemplateDTO importTemplateDTO, ImportDataDTO importDataDTO) {
        prepare(importTemplateDTO);
        processRows(importTemplateDTO, importDataDTO, ImportMode.IMPORT);
        String modelName = importTemplateDTO.getModelName();
        ImportRowProcessor processor = importRowProcessors.of(modelName);
        // Nothing to write, and so no after-pass, when the processor did the writing. Not an early return: what
        // else follows the write — marks on the rows carried to the result file — is owed to those rows too.
        boolean processorWrote = processor != null && processor.writesRows(modelName);
        CreateOrUpdateResult written = processorWrote ? CreateOrUpdateResult.empty()
                : importPersistenceService.persist(importTemplateDTO, importDataDTO);
        if (processor == null) {
            runAfterPersistence(importTemplateDTO.getCustomHandler(), written, importDataDTO.getEnv());
        } else if (!processorWrote) {
            runProcessorAfterImport(processor, written, importDataDTO.getEnv());
        }
        // Whoever wrote the rows — the pipeline, or the processor — what was said about each goes to the result file.
        carryWarnings(importDataDTO);
    }

    /**
     * The processor's pass after the pipeline wrote the rows, as {@link #runAfterPersistence} is a custom
     * handler's: only the rows written, the two sides apart, and a failure logged rather than reported — the
     * rows are committed, so the import has succeeded whatever happens here.
     *
     * <p>Package-private for the test that pins it.
     */
    void runProcessorAfterImport(ImportRowProcessor processor, CreateOrUpdateResult written, Map<String, Object> env) {
        if (CollectionUtils.isEmpty(written.created()) && CollectionUtils.isEmpty(written.updated())) {
            return;
        }
        try {
            processor.afterImport(written.created(), written.updated(), env);
        } catch (RuntimeException e) {
            log.warn("Import after-pass of processor {} failed; the {} inserted and {} updated rows stay "
                    + "committed.", processor.getClass().getSimpleName(), written.created().size(),
                    written.updated().size(), e);
        }
    }

    /**
     * Put what the after-pass said about each written row onto that row of the result file.
     *
     * <p>The after-pass is handed the written rows, and the result file is made from the rows as read —
     * different objects, matched by position: after the write, {@code rows} and {@code originalRows} hold
     * the same rows in the same order, and each of {@code originalRows} is the row the result file lists.
     * Without this, anything the after-pass marked was lost: the result file showed the row as a plain
     * success.
     *
     * <p>A Failed Reason set in the after-pass is carried the same way, as a warning: the row is written
     * by then, and calling it failed would have it imported a second time.
     *
     * <p>Package-private for its test.
     */
    static void carryWarnings(ImportDataDTO importDataDTO) {
        List<Map<String, Object>> rows = importDataDTO.getRows();
        List<Map<String, Object>> originalRows = importDataDTO.getOriginalRows();
        if (rows == null || originalRows == null) {
            return;
        }
        for (int i = 0; i < Math.min(rows.size(), originalRows.size()); i++) {
            Map<String, Object> row = rows.get(i);
            String warning = joined(row.get(FileConstant.IMPORT_WARNING), row.remove(FileConstant.FAILED_REASON));
            if (warning != null) {
                originalRows.get(i).put(FileConstant.IMPORT_WARNING, warning);
            }
        }
    }

    private static String joined(Object first, Object second) {
        String a = first == null ? "" : first.toString().trim();
        String b = second == null ? "" : second.toString().trim();
        String text = a.isEmpty() ? b : b.isEmpty() ? a : a + "; " + b;
        return text.isEmpty() ? null : text;
    }

    /**
     * The custom handler's second pass, after the rows exist.
     *
     * <p>Step 5 runs before persistence, so anything keyed on the new id had nowhere to go. A
     * handler could not defer it either — the only transaction in an import is the one inside the
     * persistence call, which begins after step 5 has returned, so a synchronisation registered
     * there is registered against nothing and silently skipped.
     *
     * <p>Only the rows that were written are handed over, and the two sides are kept apart: the
     * write is the last place that knows which row was inserted and which was matched, and a
     * handler whose work belongs to one of them cannot tell afterwards. A failed row appears in
     * neither list, so a handler is never asked to finish a row that was not written.
     *
     * <p>Package-private for the test that pins what a failure here does to the import's outcome.
     */
    void runAfterPersistence(String handlerName, CreateOrUpdateResult written, Map<String, Object> env) {
        if (StringUtils.isBlank(handlerName)
                || (CollectionUtils.isEmpty(written.created()) && CollectionUtils.isEmpty(written.updated()))) {
            return;
        }
        try {
            CustomImportHandler handler = SpringContextUtils.getBean(handlerName, CustomImportHandler.class);
            handler.afterImportData(written.created(), written.updated(), env);
        } catch (RuntimeException e) {
            // The rows are committed by now, so the import has succeeded whatever happens here.
            // Let this escape and the history records FAILURE, the statistics and the failed-rows file
            // are skipped, and the person retries an import that already landed — duplicating what
            // was inserted and re-applying what was updated. The contract says a failure here does
            // not undo the import; this is what keeps the outcome saying so too.
            log.warn("Import after-pass of handler {} failed; the {} inserted and {} updated rows stay "
                    + "committed.", handlerName, written.created().size(), written.updated().size(), e);
        }
    }

    /**
     * Run the validation-only pipeline (no persistence).
     * Forces skipException=true so all row errors are collected for complete user feedback.
     *
     * 1. Standard field handlers (type conversion, validation, etc.)
     * 2. Relation lookup resolution (dotted-path fields -> FK ids)
     * 3. In-file duplicate suppression (first row with a given unique key wins)
     * 4. Unique constraint pre-check against the database (for ONLY_CREATE rule)
     * 5. The model's {@link ImportRowProcessor}, or the custom handler for a model without one, then the
     *    references to other rows of the file are settled
     * 6. Failure collection
     */
    public void validateData(ImportTemplateDTO importTemplateDTO, ImportDataDTO importDataDTO) {
        prepare(importTemplateDTO);
        // Force skipException=true in validation mode to collect all errors
        Boolean originalSkipException = importTemplateDTO.getSkipException();
        try {
            importTemplateDTO.setSkipException(true);
            processRows(importTemplateDTO, importDataDTO, ImportMode.VALIDATE_ONLY);
        } finally {
            importTemplateDTO.setSkipException(originalSkipException);
        }
    }

    /**
     * What the model's processors fix about an import, settled before any row is processed: their import
     * rule and unique key over the template's or the wizard's, and, when one writes the rows itself, every
     * column the model requires present and checked.
     *
     * <p>The service building an import applies the settings already; applied here again because this
     * is the one door every import passes, whoever built it.
     */
    private void prepare(ImportTemplateDTO importTemplateDTO) {
        importRowProcessors.applySettings(importTemplateDTO);
        importRowProcessors.holdToFixedKey(importTemplateDTO);
        importRowProcessors.holdToRequiredColumns(importTemplateDTO);
    }

    /**
     * Common row processing pipeline shared by importData and validateData:
     * 1. Standard field handlers (type conversion, validation, etc.)
     * 2. Relation lookup resolution (dotted-path fields -> FK ids); when a processor writes the rows, blank
     *    required columns are settled just before it
     * 3. In-file duplicate suppression (first row with a given unique key wins)
     * 4. Unique constraint pre-check against the database (for ONLY_CREATE rule)
     * 5. The model's {@link ImportRowProcessor} — or, for a model without one, the custom handler named —
     *    then the references to other rows of the file are settled
     * 6. Failure collection
     *
     * <p>Every step above runs in BOTH modes — the mode reaches only the processor or the custom handler,
     * the one step that can have side effects the pipeline cannot withhold on its behalf.
     */
    private void processRows(ImportTemplateDTO importTemplateDTO, ImportDataDTO importDataDTO,
                             ImportMode mode) {
        boolean skipException = Boolean.TRUE.equals(importTemplateDTO.getSkipException());
        // A processor writing the rows itself keeps none of them in the model's table: looking them up
        // there finds nothing, and every row creates.
        boolean processorWrites = importRowProcessors.writesRows(importTemplateDTO.getModelName());
        List<BaseImportHandler> handlers = importHandlerFactory.createHandlers(importTemplateDTO);
        for (BaseImportHandler handler : handlers) {
            handler.handleRows(importDataDTO.getRows(), skipException);
        }
        // When a processor writes the rows, every row creates, so a blank required column fails its row without
        // asking the database. Settled before the relation lookups, which skip a failed row: several columns of
        // one relation are looked up as one key, and a key with a part blank would fail the whole import. Before
        // the duplicate pass too: a row failing anyway must not hold its key against a later, valid row.
        // Otherwise it is settled below, as it always was, once a row that updates can be told.
        if (processorWrites) {
            requiredOnCreateResolver.resolve(importTemplateDTO, importDataDTO.getRows(), skipException, true);
        }
        // Resolve relation lookup fields (e.g. deptId.code -> deptId)
        List<RelationLookupResolver.LookupGroup> lookupGroups =
                relationLookupResolver.detectLookupGroups(importTemplateDTO.getModelName(), importTemplateDTO.getImportFields());
        if (!lookupGroups.isEmpty()) {
            List<InFileReferences.Reference> inFile = relationLookupResolver.resolveRows(
                    importTemplateDTO.getModelName(), importTemplateDTO.getCountry(), importDataDTO.getRows(),
                    lookupGroups, skipException);
            importDataDTO.setInFileReferences(inFile == null ? new ArrayList<>() : inFile);
        }
        // Keep only the first of any rows in this file sharing a unique key. Before the database
        // check, so that only sees first occurrences; after the lookup resolution, because a unique
        // key can be a foreign key that step is what produces. Runs for every rule — any of them can
        // be handed the same row twice.
        uniqueConstraintValidator.markInFileDuplicates(importTemplateDTO.getUniqueConstraints(),
                importDataDTO.getRows(), skipException);
        // Pre-check unique constraints against the database for ONLY_CREATE rule
        if (ImportRule.ONLY_CREATE.equals(importTemplateDTO.getImportRule()) && !processorWrites) {
            uniqueConstraintValidator.validate(importTemplateDTO.getModelName(),
                    importTemplateDTO.getUniqueConstraints(), importDataDTO.getRows(), skipException);
        }
        // Required columns left blank under ignoreEmpty fail only the rows that create a record. After
        // the lookups and the duplicate marking, so the key it matches on is the resolved one and a
        // duplicate is not looked up; before the custom handler, which never sees the transient note.
        if (!processorWrites) {
            requiredOnCreateResolver.resolve(importTemplateDTO, importDataDTO.getRows(), skipException, false);
        }
        ImportRowProcessor processor = importRowProcessors.of(importTemplateDTO.getModelName());
        if (processor == null) {
            executeCustomHandler(importTemplateDTO.getCustomHandler(), importTemplateDTO.getModelName(), importDataDTO, mode);
        } else {
            if (StringUtils.isNotBlank(importTemplateDTO.getCustomHandler())) {
                // The processor replaces it: run both and the same work is done twice.
                log.warn("Import of {} names the custom handler {}, ignored: the model's import row processor {} "
                        + "serves it.", importTemplateDTO.getModelName(), importTemplateDTO.getCustomHandler(),
                        processor.getClass().getSimpleName());
            }
            executeRowProcessor(processor, importTemplateDTO.getModelName(), importDataDTO, mode, skipException);
        }
        if (!processorWrites) {
            // Last, so a row a check above has refused takes the rows naming it down with it — in the
            // preview too, where nothing is written but the reader is owed the same answer.
            InFileReferences.settle(importDataDTO.getInFileReferences(), skipException);
        }
        importFailureCollector.collect(importDataDTO);
    }

    private void executeCustomHandler(String handlerName, String modelName, ImportDataDTO importDataDTO,
                                      ImportMode mode) {
        if (StringUtils.isBlank(handlerName)) {
            return;
        }
        if (!StringTools.isBeanName(handlerName)) {
            throw new IllegalArgumentException("The name of custom import handler `{0}` is invalid.", handlerName);
        }
        try {
            CustomImportHandler handler = SpringContextUtils.getBean(handlerName, CustomImportHandler.class);
            if (!handler.supports(modelName)) {
                throw new IllegalArgumentException(
                        "The custom import handler `{0}` does not serve imports into {1}.", handlerName, modelName);
            }
            List<Map<String, Object>> rows = importDataDTO.getRows();
            int originalSize = rows.size();
            List<Integer> rowIdentitySnapshot = rows.stream().map(System::identityHashCode).toList();
            // The rows naming other rows of this file carry nothing in those fields yet; the handler
            // can ask InFileReferences.targetOf which row they name rather than read them as empty.
            InFileReferences.exposedTo(importDataDTO.getInFileReferences(),
                    () -> handler.handleImportData(rows, importDataDTO.getEnv(), mode.isValidateOnly()));
            validateCustomHandlerContract(handlerName, rows, originalSize, rowIdentitySnapshot);
        } catch (NoSuchBeanDefinitionException e) {
            throw new IllegalArgumentException("The custom import handler `{0}` is not found.", handlerName);
        }
    }

    /**
     * Run the model's processor under the same contract as a custom handler: rows changed in place, failed
     * by their Failed Reason, never added, removed or replaced.
     *
     * <p>When it writes the rows itself, the rows naming a failed row of the file are failed before it runs,
     * not after: failed once it had written, they would be reported failed with their data already in place,
     * and imported again.
     */
    private void executeRowProcessor(ImportRowProcessor processor, String modelName, ImportDataDTO importDataDTO,
                                     ImportMode mode, boolean skipException) {
        if (processor.writesRows(modelName)) {
            InFileReferences.settle(importDataDTO.getInFileReferences(), skipException);
        }
        List<Map<String, Object>> rows = importDataDTO.getRows();
        int originalSize = rows.size();
        List<Integer> rowIdentitySnapshot = rows.stream().map(System::identityHashCode).toList();
        InFileReferences.exposedTo(importDataDTO.getInFileReferences(),
                () -> processor.process(modelName, rows, importDataDTO.getEnv(), mode.isValidateOnly()));
        validateCustomHandlerContract(processor.getClass().getSimpleName(), rows, originalSize, rowIdentitySnapshot);
    }

    void validateCustomHandlerContract(String handlerName, List<Map<String, Object>> rows, int originalSize,
                                       List<Integer> rowIdentitySnapshot) {
        if (rows.size() != originalSize) {
            throw new IllegalArgumentException(
                    "The custom import handler `{0}` must not add or remove rows.", handlerName);
        }
        for (int i = 0; i < rows.size(); i++) {
            if (System.identityHashCode(rows.get(i)) != rowIdentitySnapshot.get(i)) {
                throw new IllegalArgumentException(
                        "The custom import handler `{0}` must not reorder or replace row objects.", handlerName);
            }
        }
    }
}
