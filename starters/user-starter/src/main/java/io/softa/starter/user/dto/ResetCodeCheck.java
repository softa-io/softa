package io.softa.starter.user.dto;

/**
 * A password-reset code that checked out, and whose password it will set.
 *
 * @param username the user name the account signs in with beside this password, shown read-only on
 *                 the page that asks for the new one; null when the account has none
 */
public record ResetCodeCheck(String username) {
}
