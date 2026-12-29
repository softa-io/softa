package io.softa.starter.file.excel.imports;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;

import io.softa.framework.base.i18n.I18n;
import io.softa.framework.web.handler.DuplicateKeyMessageResolver;
import io.softa.framework.web.handler.DuplicateKeyMessageResolver.DuplicateKeyMessage;

/**
 * What an import tells its reader when an exception stopped a row or the whole file.
 *
 * <p>An exception thrown on purpose already speaks to the reader and is passed on. One from the database
 * carries the statement, the table and column names and the stored values, so it is replaced: a repeated
 * unique value reads as the unique index's own message, the sentence a form save gets for the same
 * mistake, and anything else says only that the row could not be saved. What was replaced goes to the log.
 */
@Slf4j
public final class ImportErrorMessage {

    static final String DUPLICATE = "A record with a duplicate value already exists.";
    static final String INTEGRITY = "The operation violates a data integrity constraint.";
    static final String NOT_SAVED = "The data could not be saved.";

    private ImportErrorMessage() {}

    public static String of(Throwable ex) {
        DataAccessException databaseError = findDatabaseError(ex);
        if (databaseError == null) {
            return ex.getMessage();
        }
        String message = DuplicateKeyMessageResolver.resolve(databaseError)
                .map(DuplicateKeyMessage::userMessage)
                .orElse(null);
        if (message != null) {
            return message;
        }
        log.warn("An import was refused by the database", ex);
        if (databaseError instanceof DuplicateKeyException) {
            return I18n.get(DUPLICATE);
        }
        return I18n.get(databaseError instanceof DataIntegrityViolationException ? INTEGRITY : NOT_SAVED);
    }

    /**
     * The database's error when it is what {@code ex} says. An exception that wraps one but has a message of
     * its own was worded by whoever caught it, and keeps that message; {@code RuntimeException(cause)} has
     * none, its message being the cause's {@code toString()}.
     */
    private static DataAccessException findDatabaseError(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof DataAccessException databaseError) {
                return databaseError;
            }
            Throwable cause = t.getCause();
            if (cause == null || (t.getMessage() != null && !t.getMessage().contains(String.valueOf(cause.getMessage())))) {
                return null;
            }
        }
        return null;
    }
}
