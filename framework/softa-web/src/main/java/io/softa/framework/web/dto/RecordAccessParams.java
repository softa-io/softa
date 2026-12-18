package io.softa.framework.web.dto;

import java.io.Serializable;
import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * RecordAccessParams for the /getRecordAccess API.
 */
@Data
@Schema(name = "RecordAccessParams")
public class RecordAccessParams {

    @Schema(description = "Data IDs, number or string type.", type = "array", requiredMode = Schema.RequiredMode.REQUIRED)
    private List<Serializable> ids;

    @Schema(description = "Custom permission ids to answer for on each record: those whose holding roles reach it."
            + " Optional.", example = "[]")
    private List<String> permissions;

}
