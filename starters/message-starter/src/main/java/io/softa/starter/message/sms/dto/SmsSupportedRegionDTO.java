package io.softa.starter.message.sms.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * A country SMS can be sent to now. Country and dial code only: which provider serves it, at what
 * priority and with which settings is routing, and stays inside the platform.
 *
 * @param code     ISO 3166-1 alpha-2 code — the same value {@code /CountryRegion/listDialCodes} calls
 *                 {@code code}, so a dial-code picker can mark its rows by it
 * @param dialCode ITU-T E.164 dial code, digits only (no leading +); not unique across countries
 */
@Schema(name = "SmsSupportedRegionDTO")
public record SmsSupportedRegionDTO(
        @Schema(description = "ISO 3166-1 alpha-2 code (SG/MY/...)") String code,
        @Schema(description = "ITU-T E.164 country dial code, digits only (no leading +)") String dialCode) {
}
