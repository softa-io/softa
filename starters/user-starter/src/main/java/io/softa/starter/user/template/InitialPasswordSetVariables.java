package io.softa.starter.user.template;

import io.swagger.v3.oas.annotations.media.Schema;

import io.softa.framework.base.annotation.TemplateVariableSet;

/**
 * What the {@code user.initial-password-set} mail and SMS are filled with: the notice sent to an
 * account's holder when an administrator sets an initial password for it. The password itself is
 * never in the notice — the administrator hands it over.
 */
@TemplateVariableSet(name = "user.initial-password-set", label = "Initial password set by an administrator")
public record InitialPasswordSetVariables(
        @Schema(title = "Employee name", example = "Alex Chen")
        String employeeName,
        @Schema(title = "Company name", example = "Acme Pte Ltd")
        String companyName,
        @Schema(title = "Time", description = "When the password was set, in the company's time zone",
                example = "2026-11-18 14:30")
        String time) {
}
