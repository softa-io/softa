package io.softa.starter.user.template;

import io.swagger.v3.oas.annotations.media.Schema;

import io.softa.framework.base.annotation.TemplateVariableSet;

/**
 * What the {@code user.enterprise-email-changed} mail and SMS are filled with: the notice sent when
 * an administrator replaces someone's login email (Update Login Contacts). The new address is masked — the old
 * address, where the mail goes, may no longer be the person's.
 */
@TemplateVariableSet(name = "user.enterprise-email-changed", label = "Enterprise email changed")
public record EnterpriseEmailChangedVariables(
        @Schema(title = "Employee name", example = "Alex Chen")
        String employeeName,
        @Schema(title = "Company name", example = "Acme Pte Ltd")
        String companyName,
        @Schema(title = "New email (masked)", example = "a***@example.com")
        String newEmail,
        @Schema(title = "Time", description = "When the change was made, in the company's time zone, with its offset",
                example = "2026-11-18 14:30 (GMT+8)")
        String time) {
}
