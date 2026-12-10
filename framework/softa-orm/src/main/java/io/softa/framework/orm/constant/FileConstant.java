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
     * Row key for what a custom import handler has to say about a row after it was written: the row was
     * imported, but something that follows from it did not go through. Read only from the after-pass;
     * the row counts as imported, and the result file shows it with this text.
     */
    String IMPORT_WARNING = "Import Warning";

    // The default value of the download URL expiration time in seconds, which is 300 seconds (5 minutes).
    int DEFAULT_DOWNLOAD_URL_EXPIRE = 300;
}
