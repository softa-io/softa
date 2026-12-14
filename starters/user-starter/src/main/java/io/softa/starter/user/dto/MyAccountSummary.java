package io.softa.starter.user.dto;

import io.softa.starter.user.enums.AccountStatus;

/**
 * The account half of the "Me" header: what the account signed in here holds. The mobile and the
 * email are the holder's own and go in full, each beside its masked form: the page shows the masked
 * one — a screen is read over a shoulder — and the full one when its holder asks to see it. The
 * employee half (name, code, photo) belongs to whichever module keeps the employee record, and is
 * added there.
 *
 * @param mobile           the account's mobile, E.164; null when none
 * @param email            the account's email; null when none
 * @param maskedMobile     the mobile as the page shows it until asked, "+65 912****567"; null when none
 * @param maskedEmail      the email as the page shows it until asked; null when none
 * @param username         the user name password sign-in takes; null when none
 * @param tenantName       the tenant signed into
 * @param tenantCode       its code, as password sign-in takes it
 * @param accountStatus    the account's status
 * @param passwordAllowed  whether the account may have a password: false for the accounts that sign
 *                         in with verification codes only, and for one without a user name — the
 *                         screens then show no password row
 * @param hasPassword      whether a password is set
 * @param canSwitchTenant  whether to offer switching tenant: the session proved a mobile or an email
 *                         registered in another tenant too — or proved neither yet, and the account
 *                         has one to prove (the switch then asks for a code)
 */
public record MyAccountSummary(String mobile, String email, String maskedMobile, String maskedEmail,
                               String username, String tenantName, String tenantCode,
                               AccountStatus accountStatus, boolean passwordAllowed, boolean hasPassword,
                               boolean canSwitchTenant) {
}
