package io.softa.starter.user.dto;

import java.time.LocalDateTime;

/**
 * A link an administrator copies to pass on themselves — an invitation, or a link that sets the
 * password of an account already in use — with what the message carrying it needs to say.
 *
 * @param link         the link; it works once, until {@code expiresAt}, and every earlier one of the
 *                     account's has stopped working
 * @param expiresAt    when it stops working
 * @param employeeName who it is for, as notices greet them
 * @param tenantName   the organization's name
 * @param tenantCode   the Org ID a password sign-in asks for
 * @param username     the Employee ID a password sign-in asks for; null when the account has none
 * @param setsPassword the link alone lets its holder set the password and sign in — no code is
 *                     asked for: the account has no email and no mobile a code can be texted to, or
 *                     it is an administrator's password link. Passed on with the Org ID and the
 *                     Employee ID, which are what that password signs in with
 */
public record AccountLinkResult(String link, LocalDateTime expiresAt, String employeeName, String tenantName,
                                String tenantCode, String username, boolean setsPassword) {
}
