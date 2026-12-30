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
 * @param status     the account's status: {@code Active}, {@code Locked} or {@code Frozen}
 * @param selectable whether the password can be reset here. A frozen account and one whose organization
 *                   is not open cannot be picked; both are listed, so their holder learns where they went
 * @param unavailableReason why the organization cannot be entered; null when it can
 */
public record ResettableAccount(String tenantCode, String tenantName, String username, AccountStatus status,
                                boolean selectable, String unavailableReason) {

    public ResettableAccount(String tenantCode, String tenantName, String username, AccountStatus status,
                             String unavailableReason) {
        this(tenantCode, tenantName, username, status,
                status != AccountStatus.FROZEN && unavailableReason == null, unavailableReason);
    }
}
