package io.softa.starter.user.template;

import io.swagger.v3.oas.annotations.media.Schema;

import io.softa.framework.base.annotation.TemplateVariableSet;

/**
 * What the {@code user.login-email-changed} mail and SMS are filled with: the notice of an account's
 * holder changing their email. It is mailed to the old address when they proved themselves with the
 * password alone, and texted to the account's mobile either way. Both addresses go in full — it is
 * the owner being told; a text need not print them.
 */
@TemplateVariableSet(name = "user.login-email-changed", label = "Login email changed")
public record LoginEmailChangedVariables(
        @Schema(title = "Old email", example = "alex@example.com")
        String oldEmail,
        @Schema(title = "New email", example = "alex.chen@example.com")
        String newEmail) {
}
