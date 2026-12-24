package io.softa.starter.file.excel.imports;

import java.util.*;
import java.util.stream.Collectors;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.CollectionUtils;

import io.softa.framework.base.exception.ValidationException;
import io.softa.framework.base.i18n.I18n;
import io.softa.framework.orm.constant.FileConstant;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.service.ModelService;
import io.softa.starter.file.dto.ImportDataDTO;
import io.softa.starter.file.dto.ImportFieldDTO;
import io.softa.starter.file.dto.ImportTemplateDTO;

/**
 * Validates unique constraints for import rows against the database.
 *
 * <p>This validator is used in the ONLY_CREATE import rule to pre-check whether any of the imported rows
 * would violate unique constraints (i.e., duplicate records already exist in the database).
 *
 * <p>For each row, a query is built using the unique constraint fields to check existence in the database.
 * If a matching record is found, the row is marked with a {@link FileConstant#FAILED_REASON}.
 */
@Slf4j
@Component
public class UniqueConstraintValidator {

    /** The number the sheet shows beside the first row of data: the header takes row 1. */
    private static final int FIRST_DATA_ROW = 2;

    @Autowired
    private ModelService<?> modelService;

    /**
     * Validate unique constraints for the given rows against the database.
     * For each row, check if a record with the same unique constraint field values already exists.
     * If it exists, either mark the row with FAILED_REASON (when skipException=true)
     * or throw a ValidationException (when skipException=false).
     *
     * @param importTemplateDTO the import: its model, its unique key and its columns
     * @param importDataDTO the rows, and the same rows as read, for the reason to quote
     * @param skipException whether to skip exceptions and mark rows as failed
     */
    public void validate(ImportTemplateDTO importTemplateDTO, ImportDataDTO importDataDTO, boolean skipException) {
        String modelName = importTemplateDTO.getModelName();
        List<String> uniqueConstraints = importTemplateDTO.getUniqueConstraints();
        List<Map<String, Object>> rows = importDataDTO.getRows();
        if (CollectionUtils.isEmpty(uniqueConstraints) || CollectionUtils.isEmpty(rows)) {
            return;
        }
        // Collect distinct key combinations from all rows
        Map<List<Object>, List<Integer>> keyToRows = new LinkedHashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> row = rows.get(i);
            if (row.containsKey(FileConstant.FAILED_REASON)) {
                continue;
            }
            List<Object> keyValues = extractKeyValues(row, uniqueConstraints);
            if (keyValues == null) {
                // If any unique constraint field is null/empty, skip this row
                continue;
            }
            keyToRows.computeIfAbsent(keyValues, _ -> new ArrayList<>()).add(i);
        }
        if (keyToRows.isEmpty()) {
            return;
        }
        // Batch query the database using unique constraint fields
        Set<List<Object>> existingKeys = batchCheckExistence(modelName, uniqueConstraints, keyToRows.keySet());
        // Mark rows whose unique key already exists in the database
        for (List<Object> existingKey : existingKeys) {
            for (int i : keyToRows.getOrDefault(existingKey, List.of())) {
                markFailure(rows.get(i), I18n.get("A record with {0} already exists.",
                        keyAsWritten(importTemplateDTO, importDataDTO, i, existingKey)), skipException);
            }
        }
    }

    /**
     * Extract the unique constraint field values from a row.
     *
     * @param row the row data
     * @param uniqueConstraints the unique constraint field names
     * @return a list of field values, or null if any field value is null/empty
     */
    /**
     * Keeps only the first of any rows in this file that share a unique key.
     *
     * <p>The database check above answers "does this already exist"; it says nothing about the file
     * itself. Two rows carrying the same key are not a database problem at all — under
     * {@code CREATE_OR_UPDATE} the first creates the record and the second updates it, so the sheet
     * quietly resolves to <b>last</b> wins. An operator who pasted a corrected row above the original
     * gets the original.
     *
     * <p>First wins instead, and the rest come back in the failed-data file saying why. Silently
     * dropping them would leave the operator believing every line landed.
     *
     * <p>Rows whose key is blank are never duplicates of one another: a blank key is what a new record
     * looks like, and two new records are two records.
     *
     * <p>Runs for every import rule. {@code ONLY_CREATE} is the only one that checks the database, but
     * every rule can be handed the same row twice.
     *
     * <p>The reason names the first row by its number and the key by what the cells hold. The key itself is
     * the resolved one: an employee's id where the sheet has their code, an option's code where it has the
     * label — nothing the reader could find in their file.
     *
     * @param importTemplateDTO the import: the fields that identify a record, and its columns
     * @param importDataDTO the rows in sheet order — which is what decides who is first — and as read
     * @param skipException mark the later rows as failed, or fail the whole import
     */
    public void markInFileDuplicates(ImportTemplateDTO importTemplateDTO, ImportDataDTO importDataDTO,
                                     boolean skipException) {
        List<String> uniqueConstraints = importTemplateDTO.getUniqueConstraints();
        List<Map<String, Object>> rows = importDataDTO.getRows();
        if (CollectionUtils.isEmpty(uniqueConstraints) || CollectionUtils.isEmpty(rows)) {
            return;
        }
        Map<List<Object>, Integer> firstRows = new HashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            Map<String, Object> row = rows.get(i);
            if (row.containsKey(FileConstant.FAILED_REASON)) {
                continue;
            }
            List<Object> keyValues = extractKeyValues(row, uniqueConstraints);
            if (keyValues == null) {
                continue;
            }
            Integer first = firstRows.putIfAbsent(keyValues, i);
            if (first != null) {
                markFailure(row, I18n.get("Row {0} already has {1} in this file; only the first one is imported.",
                        first + FIRST_DATA_ROW, keyAsWritten(importTemplateDTO, importDataDTO, i, keyValues)),
                        skipException);
            }
        }
    }

    /** Fails one row, or the whole import, depending on what the template asked for. */
    private void markFailure(Map<String, Object> row, String message, boolean skipException) {
        if (!skipException) {
            throw new ValidationException(message);
        }
        String failedReason = row.containsKey(FileConstant.FAILED_REASON)
                ? row.get(FileConstant.FAILED_REASON) + "; " : "";
        row.put(FileConstant.FAILED_REASON, failedReason + message);
    }

    /**
     * A row's key as its cells hold it, {@code E001 / 2026-12-18 / Check In}: for each field of the key, what the
     * columns feeding it were read as — its own column, or the dotted ones it is looked up by. A field no cell
     * gives, one left to its default, shows the value it took.
     */
    private static String keyAsWritten(ImportTemplateDTO importTemplateDTO, ImportDataDTO importDataDTO, int index,
                                       List<Object> keyValues) {
        List<Map<String, Object>> asRead = importDataDTO.getOriginalRows();
        Map<String, Object> cells = asRead == null || index >= asRead.size() ? Map.of() : asRead.get(index);
        List<ImportFieldDTO> columns = importTemplateDTO.getImportFields() == null
                ? List.of() : importTemplateDTO.getImportFields();
        List<String> parts = new ArrayList<>(keyValues.size());
        for (int k = 0; k < keyValues.size(); k++) {
            String field = importTemplateDTO.getUniqueConstraints().get(k);
            String written = columns.stream().map(ImportFieldDTO::getFieldName)
                    .filter(column -> column != null && (column.equals(field) || column.startsWith(field + ".")))
                    .map(cells::get).filter(Objects::nonNull).map(cell -> cell.toString().trim())
                    .filter(cell -> !cell.isEmpty()).collect(Collectors.joining(" / "));
            parts.add(written.isEmpty() ? String.valueOf(keyValues.get(k)) : written);
        }
        return String.join(" / ", parts);
    }

    private List<Object> extractKeyValues(Map<String, Object> row, List<String> uniqueConstraints) {
        List<Object> values = new ArrayList<>(uniqueConstraints.size());
        for (String field : uniqueConstraints) {
            Object value = row.get(field);
            if (value == null || (value instanceof String s && s.isBlank())) {
                return null;
            }
            values.add(value);
        }
        return values;
    }

    /**
     * Batch check existence in the database for the given key combinations.
     * Uses IN query for single-field unique constraint, tupleIn for multi-field.
     *
     * @param modelName the model name
     * @param uniqueConstraints the unique constraint field names
     * @param keyCombinations the distinct key combinations to check
     * @return the set of key combinations that already exist in the database
     */
    private Set<List<Object>> batchCheckExistence(String modelName, List<String> uniqueConstraints,
                                                   Set<List<Object>> keyCombinations) {
        Set<List<Object>> existingKeys = new LinkedHashSet<>();
        if (uniqueConstraints.size() == 1) {
            // Single field: use IN query
            String field = uniqueConstraints.getFirst();
            List<Object> allValues = keyCombinations.stream()
                    .map(List::getFirst)
                    .toList();
            Filters filters = new Filters().in(field, allValues);
            List<String> fields = List.of(field);
            List<Map<String, Object>> existingRows = modelService.searchList(modelName,
                    new FlexQuery(fields, filters, null));
            for (Map<String, Object> existingRow : existingRows) {
                Object value = existingRow.get(field);
                if (value != null) {
                    existingKeys.add(List.of(value));
                }
            }
        } else {
            // Multiple fields: use tupleIn query
            List<List<Object>> tupleValues = new ArrayList<>(keyCombinations);
            Filters filters = new Filters().tupleIn(uniqueConstraints, tupleValues);
            List<Map<String, Object>> existingRows = modelService.searchList(modelName,
                    new FlexQuery(new ArrayList<>(uniqueConstraints), filters, null));
            for (Map<String, Object> existingRow : existingRows) {
                List<Object> key = new ArrayList<>(uniqueConstraints.size());
                for (String field : uniqueConstraints) {
                    key.add(existingRow.get(field));
                }
                existingKeys.add(key);
            }
        }
        return existingKeys;
    }
}
