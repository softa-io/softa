package io.softa.starter.user.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import io.softa.framework.base.enums.Language;
import io.softa.framework.base.enums.Timezone;
import io.softa.starter.user.enums.UserLayoutDensity;

/**
 * What a person may change about their own account in the tenant they are signed in to. The name is
 * not here: the application that owns the person's record writes it, and the person changes it with
 * a call of its own ({@code POST /me/preferredName}), so a save of the rest never blanks it.
 */
@Schema(name = "MyProfileDTO")
public record MyProfileDTO(
        @Schema(description = "Photo file id; null removes the photo") Long photoId,
        @Schema(description = "Interface language") Language language,
        @Schema(description = "Timezone dates and times are shown in") Timezone timezone,
        @Schema(description = "Layout density") UserLayoutDensity density) {
}
