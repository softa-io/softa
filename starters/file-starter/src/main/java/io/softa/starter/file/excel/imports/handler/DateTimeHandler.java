package io.softa.starter.file.excel.imports.handler;

import org.apache.commons.lang3.StringUtils;

import io.softa.framework.base.exception.ValidationException;
import io.softa.framework.base.utils.DateUtils;
import io.softa.framework.orm.meta.MetaField;
import io.softa.starter.file.dto.ImportFieldDTO;

/**
 * DateTimeHandler
 * Compatible with the following datetime formats:
 *      YYYY-MM-DD , 2024-09-15, 2024-9-5
 *      YYYY-MM-DD HH:MM, 2024-09-15 12:30, 2024-9-5 1:30
 *      YYYY-MM-DD HH:MM:SS
 *      YYYY/MM/DD HH:MM:SS
 *      YYYY_MM_DD HH:MM:SS
 *      YYYY.MM.DD HH:MM:SS
 */
public class DateTimeHandler extends BaseImportHandler {

    public DateTimeHandler(MetaField metaField, ImportFieldDTO importFieldDTO) {
        super(metaField, importFieldDTO);
    }

    /**
     * Handle the value of the datetime field
     * @param value The value
     * @return The handled value
     */
    public Object handleValue(Object value) {
        if (value instanceof String datetimeStr && StringUtils.isNotBlank(datetimeStr)) {
            return this.handleDateTimeString(datetimeStr.trim());
        }
        return value;
    }

    /**
     * Handle the datetime string
     * @param datetimeStr The datetime string
     * @return The handled datetime string
     */
    private String handleDateTimeString(String datetimeStr) {
        String[] datetimeArray = datetimeStr.toLowerCase().split(" ", 2);
        String dateStr = DateUtils.formatAndValidateDate(datetimeArray[0]);
        String timeStr = datetimeArray.length > 1 ? DateUtils.formatAndValidateTime(datetimeArray[1]) : "00:00:00";
        if (dateStr == null || timeStr == null) {
            throw new ValidationException(
                    "{0} must be a date and time in yyyy-MM-dd HH:mm format, e.g. 2026-12-18 09:30. The file has \"{1}\".",
                    label, datetimeStr);
        }
        return dateStr + " " + timeStr;
    }

}
