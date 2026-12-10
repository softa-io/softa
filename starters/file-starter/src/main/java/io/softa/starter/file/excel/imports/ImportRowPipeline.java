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

    /**
     * Run the full import row pipeline:
     * 1. Standard field handlers (type conversion, validation, etc.)
     * 2. Relation lookup resolution (dotted-path fields -> FK ids)
     * 3. In-file duplicate suppression (first row with a given unique key wins)
     * 4. Unique constraint pre-check against the database (for ONLY_CREATE rule)
     * 5. Custom handler
     * 6. Failure collection (when skipException=true) or fail-fast (when skipException=false)
     * 7. Persistence — in layers when rows name other rows of the file, see {@link InFileReferences}
     * 8. Custom handler, again, for whatever needed the rows to exist
     */
    public void importData(ImportTemplateDTO importTemplateDTO, ImportDataDTO importDataDTO) {
        processRows(importTemplateDTO, importDataDTO, ImportMode.IMPORT);
        CreateOrUpdateResult written = importPersistenceService.persist(importTemplateDTO, importDataDTO);
        runAfterPersistence(importTemplateDTO.getCustomHandler(), written, importDataDTO.getEnv());
        carryWarnings(importDataDTO);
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
     * 5. Custom handler, then the references to other rows of the file are settled
     * 6. Failure collection
     */
    public void validateData(ImportTemplateDTO importTemplateDTO, ImportDataDTO importDataDTO) {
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
     * Common row processing pipeline shared by importData and validateData:
     * 1. Standard field handlers (type conversion, validation, etc.)
     * 2. Relation lookup resolution (dotted-path fields -> FK ids)
     * 3. In-file duplicate suppression (first row with a given unique key wins)
     * 4. Unique constraint pre-check against the database (for ONLY_CREATE rule)
     * 5. Custom handler, then the references to other rows of the file are settled
     * 6. Failure collection
     *
     * <p>Every step above runs in BOTH modes — the mode reaches only the custom handler, which is the
     * one step that can have side effects the pipeline cannot withhold on its behalf.
     */
    private void processRows(ImportTemplateDTO importTemplateDTO, ImportDataDTO importDataDTO,
                             ImportMode mode) {
        boolean skipException = Boolean.TRUE.equals(importTemplateDTO.getSkipException());
        List<BaseImportHandler> handlers = importHandlerFactory.createHandlers(importTemplateDTO);
        for (BaseImportHandler handler : handlers) {
            handler.handleRows(importDataDTO.getRows(), skipException);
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
        if (ImportRule.ONLY_CREATE.equals(importTemplateDTO.getImportRule())) {
            uniqueConstraintValidator.validate(importTemplateDTO.getModelName(),
                    importTemplateDTO.getUniqueConstraints(), importDataDTO.getRows(), skipException);
        }
        // Required columns left blank under ignoreEmpty fail only the rows that create a record. After
        // the lookups and the duplicate marking, so the key it matches on is the resolved one and a
        // duplicate is not looked up; before the custom handler, which never sees the transient note.
        requiredOnCreateResolver.resolve(importTemplateDTO, importDataDTO.getRows(), skipException);
        executeCustomHandler(importTemplateDTO.getCustomHandler(), importTemplateDTO.getModelName(), importDataDTO, mode);
        // Last, so a row a check above has refused takes the rows naming it down with it — in the
        // preview too, where nothing is written but the reader is owed the same answer.
        InFileReferences.settle(importDataDTO.getInFileReferences(), skipException);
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
