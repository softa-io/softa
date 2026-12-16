package io.softa.starter.user.dto;

import io.softa.starter.user.enums.AccountStatus;

/**
 * One account a password-reset code may set the password of, as the person picks it: a mobile or an
 * email may be the login of accounts in several organizations, each with a password of its own.
 *
 * @param tenantCode the organization's Org ID, sent back with the new password to name the account;
 *                   null where there are no tenants
 * @param tenantName the organization's name, to pick by; null where there are no tenants
 * @param username   the Employee ID the account signs in with beside this password, shown read-only on
 *                   the page that asks for the new one; null when the account has none
 * @param status     the account's status: {@code Active}, {@code Locked}, or {@code Frozen} — a frozen
 *                   account is listed, so its holder learns why it is missing, and cannot be picked
 * @param selectable whether the password can be reset here: anything but a frozen account
 */
public record ResettableAccount(String tenantCode, String tenantName, String username, AccountStatus status,
                                boolean selectable) {

    public ResettableAccount(String tenantCode, String tenantName, String username, AccountStatus status) {
        this(tenantCode, tenantName, username, status, status != AccountStatus.FROZEN);
    }
}
