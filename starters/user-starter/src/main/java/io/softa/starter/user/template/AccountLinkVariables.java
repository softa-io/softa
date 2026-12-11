package io.softa.starter.user.template;

import io.swagger.v3.oas.annotations.media.Schema;

import io.softa.framework.base.annotation.TemplateVariableSet;

/**
 * What the {@code user.invitation} mail and SMS and the {@code user.password-reset} mail are filled
 * with: a link that opens the join page or the page that sets a new password, valid for a number of
 * days, and the two things a password sign-in to that company asks for besides the password.
 */
@TemplateVariableSet(name = "user.account-link", label = "Invitation / password reset link")
public record AccountLinkVariables(
        @Schema(title = "Link", description = "Opens the join page, or the page that sets a new password",
                example = "https://app.example.com/join?token=…")
        String link,
        @Schema(title = "Expiry (days)", description = "How long the link stays valid", example = "7")
        int expiryDays,
        @Schema(title = "Company name", description = "The company the account belongs to", example = "Acme Pte Ltd")
        String companyName,
        @Schema(title = "Employee name", example = "Alex Chen")
        String employeeName,
        @Schema(title = "Tenant code", description = "The company's code, asked for when signing in with a password",
                example = "ACME01")
        String tenantCode,
        @Schema(title = "User name", description = "The account's user name in that company, asked for when signing "
                + "in with a password; empty when the account has none", example = "E0042")
        String username) {
}
