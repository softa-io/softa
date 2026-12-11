package io.softa.starter.user.template;

import io.swagger.v3.oas.annotations.media.Schema;

import io.softa.framework.base.annotation.TemplateVariableSet;

/**
 * What the {@code user.login-email-changed} mail is filled with: the notice sent to the old address
 * after an account's holder changed their email having proved themselves with the password alone.
 * Both addresses go in full — it is the owner being told.
 */
@TemplateVariableSet(name = "user.login-email-changed", label = "Login email changed")
public record LoginEmailChangedVariables(
        @Schema(title = "Old email", example = "alex@example.com")
        String oldEmail,
        @Schema(title = "New email", example = "alex.chen@example.com")
        String newEmail) {
}
