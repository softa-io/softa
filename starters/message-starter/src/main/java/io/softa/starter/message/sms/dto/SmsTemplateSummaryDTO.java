package io.softa.starter.message.sms.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import io.softa.starter.message.sms.entity.SmsTemplate;

/**
 * Light DTO for listing SMS templates: one entry per row, that is per code and country.
 */
@Data
@Schema(name = "SmsTemplateSummaryDTO")
public class SmsTemplateSummaryDTO {

    public static SmsTemplateSummaryDTO from(SmsTemplate template) {
        SmsTemplateSummaryDTO dto = new SmsTemplateSummaryDTO();
        dto.setId(template.getId());
        dto.setCode(template.getCode());
        dto.setRegionCode(template.getRegionCode());
        dto.setName(template.getName());
        dto.setDescription(template.getDescription());
        String content = template.getContent();
        dto.setContentPreview(content != null && content.length() > 100
                ? content.substring(0, 100) : content);
        return dto;
    }

    @Schema(description = "Template ID")
    private Long id;

    @Schema(description = "Template code")
    private String code;

    @Schema(description = "Country of this row (ISO 3166-1 alpha-2): a code has one row per country it is sent to")
    private String regionCode;

    @Schema(description = "Display name")
    private String name;

    @Schema(description = "Description")
    private String description;

    @Schema(description = "Content preview (first 100 characters)")
    private String contentPreview;
}
