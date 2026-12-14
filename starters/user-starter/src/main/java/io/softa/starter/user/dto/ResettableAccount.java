package io.softa.starter.user.dto;

/**
 * One account a password-reset code may set the password of, as the person picks it: a mobile or an
 * email may be the login of accounts in several organizations, each with a password of its own.
 *
 * @param tenantCode the organization's Org ID, sent back with the new password to name the account;
 *                   null where there are no tenants
 * @param tenantName the organization's name, to pick by; null where there are no tenants
 * @param username   the Employee ID the account signs in with beside this password, shown read-only on
 *                   the page that asks for the new one; null when the account has none
 */
public record ResettableAccount(String tenantCode, String tenantName, String username) {
}
