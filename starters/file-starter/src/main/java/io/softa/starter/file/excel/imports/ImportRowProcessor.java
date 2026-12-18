package io.softa.starter.file.excel.imports;

import java.util.List;
import java.util.Map;

/**
 * A rule every import of a model goes through, whichever way the file arrives — by template, mapped by
 * hand in a dynamic import, synchronously or not, for real or as a validation run.
 *
 * <p>{@link CustomImportHandler} is named by a template or by an import wizard and runs only when one
 * names it. A dynamic import whose wizard names no handler runs none, and its rows are written as read.
 * For a model whose rows must never be written without its own checks, that is a way round them; this
 * hook closes it, the way {@code ExportRowProcessor} does for exports.
 *
 * <p>A processor is bound to one model ({@link #modelName}), and a model has at most one: the application
 * refuses to start with two bound to the same model, naming both. Once a model has a processor, a custom
 * handler a template or a wizard names for it is not run — the processor replaces it, so the same work
 * would otherwise be done twice. A model without a processor keeps running the handler it is given.
 *
 * <p>A processor may also take the write over. Some imports describe something other than a row of the
 * model they are mapped onto — a leave already approved elsewhere, to be filed, booked and approved
 * through the leave service rather than inserted. The model then only says which columns a file may
 * carry, and the processor writes where the data belongs: see {@link #writesRows}.
 *
 * <p>Same contract on the rows as {@link CustomImportHandler}: change values in place and fail a row by
 * putting {@link io.softa.framework.orm.constant.FileConstant#FAILED_REASON} on it; never add, remove,
 * reorder or replace row objects. A thrown exception fails the whole import; what a processor had already
 * committed by then stays, so one that writes answers for its own transactions.
 */
public interface ImportRowProcessor {

    /**
     * The model this processor is bound to: every import mapped onto it passes through this processor.
     *
     * @return the model name; never blank
     */
    String modelName();

    /**
     * The import rule and unique key every import of the model runs under, whatever its template or
     * wizard says; null to leave them to the template or the wizard.
     *
     * @param modelName the model this processor is bound to
     * @return the fixed settings, or null
     */
    default ImportSettings settingsFor(String modelName) {
        return null;
    }

    /**
     * Whether this processor writes the model's import itself, so the pipeline does not write the rows
     * into the model.
     *
     * <p>When true, the rows reaching {@link #process} unfailed are what the import counts as imported:
     * the processor writes them wherever they belong, and the pipeline writes nothing, runs no custom
     * handler's after-pass and does not look the rows up in the model's table. Every row is then judged
     * as one that creates, whatever the import rule: a blank required cell fails its row, and a file
     * leaving a required column out is refused. A field the model gives a default is not filled in by the
     * pipeline: the processor finds it blank and supplies the value.
     *
     * <p>A row naming a row of the file that has failed by then is failed before the processor runs. A row
     * the processor fails itself is its own to follow up: {@link InFileReferences#targetOf} tells which row
     * another names. {@link #afterImport} is not called: there is no write of the pipeline's to follow.
     *
     * @param modelName the model this processor is bound to
     * @return true when the processor does the writing
     */
    default boolean writesRows(String modelName) {
        return false;
    }

    /**
     * Process the rows of one import, after their values are converted, their relations looked up and
     * their duplicates within the file failed.
     *
     * @param modelName    the model the import is mapped onto
     * @param rows         the rows, in file order; the ones already failed carry their reason
     * @param env          the import's environment variables; may be null
     * @param validateOnly true for a validation run: check, but write nothing and start nothing
     */
    void process(String modelName, List<Map<String, Object>> rows, Map<String, Object> env, boolean validateOnly);

    /**
     * Called once after the pipeline has written the rows, on a real import only — the counterpart of
     * {@link CustomImportHandler#afterImportData}, for the work that needs the rows to exist: a record hung
     * off the new id, an account to open, a segment of history.
     *
     * <p>Not called on a validation run, when the write failed, when nothing was written, nor when this
     * processor writes the rows itself ({@link #writesRows}). The rows are committed by now: a failure here
     * is logged and does not undo the import, so an implementation should be idempotent and forgiving.
     *
     * @param created rows that matched nothing stored and were inserted, each carrying its new id
     * @param updated rows that matched a stored row and were written onto it, each carrying the stored id
     * @param env     the import's environment variables, the map {@link #process} was given; may be null
     */
    default void afterImport(List<Map<String, Object>> created, List<Map<String, Object>> updated,
                             Map<String, Object> env) {
    }
}
