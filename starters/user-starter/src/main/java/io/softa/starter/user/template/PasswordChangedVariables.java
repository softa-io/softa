package io.softa.starter.user.template;

import io.swagger.v3.oas.annotations.media.Schema;
import io.softa.framework.base.annotation.TemplateVariableSet;

/**
 * What the {@code user.password-changed} mail and SMS are filled with: the notice that an account's
 * password was set, changed or reset, sent to the account's contacts that did not prove the change.
 */
@TemplateVariableSet(name = "user.password-changed", label = "Password changed")
public record PasswordChangedVariables(
        @Schema(title = "Employee name", example = "Alex Chen")
        String employeeName,
        @Schema(title = "Company name", example = "Acme Pte Ltd")
        String companyName,
        @Schema(title = "Time", description = "When the password was changed, in the company's time zone, with its offset",
                example = "2026-11-18 14:30 (GMT+8)")
        String time) {
}
