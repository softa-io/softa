package io.softa.framework.web.session;

/**
 * Why a session stopped working. Carried on {@link SessionRevokedEvent} so listeners (login
 * history, push-device clean-up) can tell an ordinary logout from a forced one.
 */
public enum SessionRevokeReason {
    /** The person logged out. */
    LOGOUT,
    /** The person switched to another tenant, which replaces the session. */
    SWITCHED_TENANT,
    /** The person left the tenant for the list of accounts. */
    LEFT_TENANT,
    /** The account became Frozen or Deactivated, or its tenant stopped being active. */
    ORG_UNAVAILABLE,
    /** Another device of the same account changed its password, mobile or email. */
    KICKED_BY_OTHER_DEVICE,
    /** The password was reset: through forgot-password, an invitation, or by an administrator. */
    PASSWORD_RESET,
    /** An administrator changed the email or mobile the person signs in with. */
    LOGIN_IDENTIFIER_CHANGED,
    /** HR ran Update Login Contacts on the person (named Reset User before 4.0.0). */
    RESET_USER,
    /** The account was handed back to be joined again: an Unbind & Re-invite, or a re-hire reopening it. */
    UNBOUND
}
