package io.softa.starter.user.template;

import io.swagger.v3.oas.annotations.media.Schema;

import io.softa.framework.base.annotation.TemplateVariableSet;

/**
 * What the {@code user.reset-user} mail and SMS are filled with: the notice sent when an
 * administrator replaces someone's login mobile (Update Login Contacts). The new number is masked —
 * the old number, where the SMS goes, may be in a stranger's hands.
 */
@TemplateVariableSet(name = "user.reset-user", label = "Login mobile replaced by an administrator")
public record ResetUserVariables(
        @Schema(title = "Employee name", example = "Alex Chen")
        String employeeName,
        @Schema(title = "Company name", example = "Acme Pte Ltd")
        String companyName,
        @Schema(title = "New mobile (masked)", example = "+65 98** **32")
        String newMobile,
        @Schema(title = "Time", description = "When the reset was made, in the company's time zone, with its offset",
                example = "2026-11-18 14:30 (GMT+8)")
        String time) {
}
