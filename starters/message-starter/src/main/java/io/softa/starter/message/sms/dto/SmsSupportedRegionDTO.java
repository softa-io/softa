package io.softa.starter.message.sms.dto;

import java.util.List;
import java.util.Map;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A country SMS can be sent to now, and what can be sent there. Which provider serves it, at what
 * priority and with which settings is routing, and stays inside the platform.
 *
 * <p>A route alone sends nothing: a message goes out from the country's own template, and there is no
 * falling back to another country's. So a country lists its active templates, each with the variables
 * its text carries. A screen reads off it what it is about to promise: a verification code can be
 * texted where {@code user.verification-code} is listed, and an invitation by text gets someone in only
 * where the invitation's template carries its link — a country whose carriers block links has one
 * without.
 *
 * @param code     ISO 3166-1 alpha-2 code — the same value {@code /CountryRegion/listDialCodes} calls
 *                 {@code code}, so a dial-code picker can mark its rows by it
 * @param dialCode ITU-T E.164 dial code, digits only (no leading +); not unique across countries
 * @param templates the country's active templates: template code → the variables in its text
 */
@Schema(name = "SmsSupportedRegionDTO")
public record SmsSupportedRegionDTO(
        @Schema(description = "ISO 3166-1 alpha-2 code (SG/MY/...)") String code,
        @Schema(description = "ITU-T E.164 country dial code, digits only (no leading +)") String dialCode,
        @Schema(description = "The country's active SMS templates: template code → the variables in its text")
        Map<String, List<String>> templates) {

    public SmsSupportedRegionDTO {
        templates = templates == null ? Map.of() : Map.copyOf(templates);
    }

    /** A routed country with no template: nothing can be sent there from one. */
    public SmsSupportedRegionDTO(String code, String dialCode) {
        this(code, dialCode, Map.of());
    }

    /** Whether the country has an active template of this code. */
    public boolean has(String templateCode) {
        return templates.containsKey(templateCode);
    }

    /** Whether the country's template of this code carries {@code variable} in its text. */
    public boolean carries(String templateCode, String variable) {
        return templates.getOrDefault(templateCode, List.of()).contains(variable);
    }
}
