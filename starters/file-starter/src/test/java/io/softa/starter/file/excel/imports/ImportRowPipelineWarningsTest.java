package io.softa.starter.file.excel.imports;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.softa.framework.orm.constant.FileConstant;
import io.softa.starter.file.dto.ImportDataDTO;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What a custom handler says about a row after it was written reaches that row of the result file. The
 * handler is given the written rows; the result file is made from the rows as read — other objects, kept
 * in step by position — so a mark left on the written row was lost, and the row read as a plain success.
 */
class ImportRowPipelineWarningsTest {

    private static Map<String, Object> row(String code) {
        Map<String, Object> row = new HashMap<>();
        row.put("code", code);
        return row;
    }

    /** As after the write: the written rows, and the rows as read, in step. */
    private static ImportDataDTO written(String... codes) {
        List<Map<String, Object>> rows = new ArrayList<>();
        List<Map<String, Object>> originals = new ArrayList<>();
        for (String code : codes) {
            rows.add(row(code));
            originals.add(row(code));
        }
        ImportDataDTO dto = new ImportDataDTO();
        dto.setRows(rows);
        dto.setOriginalRows(originals);
        dto.setSourceRows(new ArrayList<>(originals));
        return dto;
    }

    @Test
    void aWarningOnAWrittenRowReachesThatRowAsRead() {
        ImportDataDTO dto = written("E1", "E2");
        dto.getRows().get(1).put(FileConstant.IMPORT_WARNING, "The work pass was not recorded");

        ImportRowPipeline.carryWarnings(dto);

        assertThat(dto.getOriginalRows().get(0)).doesNotContainKey(FileConstant.IMPORT_WARNING);
        assertThat(dto.getOriginalRows().get(1)).containsEntry(FileConstant.IMPORT_WARNING, "The work pass was not recorded");
    }

    /** The row is in the database by then: failing it would have it imported a second time. */
    @Test
    void aFailedReasonFromTheAfterPassIsAWarning_notAFailure() {
        ImportDataDTO dto = written("E1");
        dto.getRows().get(0).put(FileConstant.FAILED_REASON, "Saved, but the login did not follow");
        dto.getRows().get(0).put(FileConstant.IMPORT_WARNING, "The work pass was not recorded");

        ImportRowPipeline.carryWarnings(dto);

        Map<String, Object> asRead = dto.getOriginalRows().get(0);
        assertThat(asRead).doesNotContainKey(FileConstant.FAILED_REASON);
        assertThat(asRead).containsEntry(FileConstant.IMPORT_WARNING,
                "The work pass was not recorded; Saved, but the login did not follow");
        assertThat(dto.getSourceRows().get(0)).isSameAs(asRead);
    }

    @Test
    void aBlankWarningIsNone() {
        ImportDataDTO dto = written("E1");
        dto.getRows().get(0).put(FileConstant.IMPORT_WARNING, "  ");

        ImportRowPipeline.carryWarnings(dto);

        assertThat(dto.getOriginalRows().get(0)).doesNotContainKey(FileConstant.IMPORT_WARNING);
    }
}
