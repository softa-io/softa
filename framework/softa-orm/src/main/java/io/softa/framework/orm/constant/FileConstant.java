package io.softa.framework.orm.constant;

/**
 * Constants for file processing.
 */
public interface FileConstant {

    // the default subfolder for the file storage.
    String DEFAULT_SUBFOLDER = "default";

    // Label for the failed data.
    String FAILED_DATA = "Failed Data";

    // Column name for the failed reason.
    String FAILED_REASON = "Failed Reason";

    /**
     * Row key for what an import has to say about a row it wrote: the row was imported, but something that
     * follows from it did not go through. Set by a custom import handler or an import row processor, in its
     * pass after the write, or by a processor that writes the rows itself as it processes them. Read on a
     * real import only, once the rows are written; the row counts as imported, and the result file shows it
     * with this text.
     */
    String IMPORT_WARNING = "Import Warning";

    // The default value of the download URL expiration time in seconds, which is 300 seconds (5 minutes).
    int DEFAULT_DOWNLOAD_URL_EXPIRE = 300;
}
