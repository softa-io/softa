package io.softa.starter.user.constant;

import io.softa.framework.base.exception.BusinessException;

/**
 * Stable error codes of the login, join and account flows, carried as {@code errorCode} on the error
 * response. Clients show their own copy per code instead of the server's message. The two session
 * codes every signed-in endpoint can answer with live in {@code SessionErrorCodes}.
 */
public final class AccountErrorCodes {

    /**
     * The mobile or email is not linked to any account. Written to the login history only: no
     * entry point reachable before sign-in returns it, because a distinct answer for "nobody's
     * number" lets anyone enumerate who is employed. Those entry points answer as for a real
     * number instead — "code sent", a wrong password, a wrong code.
     */
    public static final String ACCOUNT_NOT_FOUND = "ACCOUNT_NOT_FOUND";
    /** Wrong password; from the seventh failure {@code remainingAttempts} comes with it. */
    public static final String PASSWORD_INCORRECT = "PASSWORD_INCORRECT";
    /** Password login is locked; a verification code still works. */
    public static final String PASSWORD_LOCKED = "PASSWORD_LOCKED";
    /** Wrong verification code. */
    public static final String CODE_INCORRECT = "CODE_INCORRECT";
    /** The verification code expired, or none was sent. */
    public static final String CODE_EXPIRED = "CODE_EXPIRED";
    /** Five wrong tries: the code is dead, request a new one. */
    public static final String CODE_INVALIDATED = "CODE_INVALIDATED";
    /** Ten consecutive wrong tries: verification on this number / address is blocked for a while. */
    public static final String CODE_BLOCKED = "CODE_BLOCKED";
    /** Codes requested too often. */
    public static final String TOO_MANY_REQUESTS = "TOO_MANY_REQUESTS";
    /** The new mobile is already another account's in this tenant. */
    public static final String MOBILE_TAKEN = "MOBILE_TAKEN";
    /** The new mobile is the current one. */
    public static final String MOBILE_UNCHANGED = "MOBILE_UNCHANGED";
    /** The email is already another account's in this tenant (outside Deactivated accounts). */
    public static final String EMAIL_TAKEN = "EMAIL_TAKEN";
    /** The new email is the current one. */
    public static final String EMAIL_UNCHANGED = "EMAIL_UNCHANGED";
    /** Update Login Contacts: the account already has the mobile and the email the employee record holds. */
    public static final String CONTACTS_UNCHANGED = "CONTACTS_UNCHANGED";
    /**
     * The change was asked to be carried to other tenants, and the old mobile or email has not been
     * verified with a code in this change: verify it, or confirm without the other tenants.
     */
    public static final String SYNC_NEEDS_VERIFICATION = "SYNC_NEEDS_VERIFICATION";
    /** The invitation's account has been joined already. */
    public static final String ALREADY_JOINED = "ALREADY_JOINED";
    /**
     * Joining needs a code verified on this invitation again: the proof of the last one expired, or
     * the invitation's mobile or email changed since. The join page goes back to its code step.
     */
    public static final String JOIN_NEEDS_VERIFICATION = "JOIN_NEEDS_VERIFICATION";
    /** A step ticket of a self-service change (password, mobile, email) expired, was used, or is not this step's. */
    public static final String TICKET_EXPIRED = "TICKET_EXPIRED";
    /** The account has no mobile, so no code can be sent to it. */
    public static final String MOBILE_NOT_SET = "MOBILE_NOT_SET";
    /** The account has no email, so no code can be sent to it. */
    public static final String EMAIL_NOT_SET = "EMAIL_NOT_SET";
    /** A third party vouched for somebody no account here is linked to. */
    public static final String SOCIAL_NOT_LINKED = "SOCIAL_NOT_LINKED";
    /** A consultant tried to sign in on the APP; consultant accounts sign in on the web only. */
    public static final String CONSULTANT_APP_UNSUPPORTED = "CONSULTANT_APP_UNSUPPORTED";
    /** A platform account tried to sign in on the APP; platform accounts sign in on the web only. */
    public static final String PLATFORM_APP_UNSUPPORTED = "PLATFORM_APP_UNSUPPORTED";
    /**
     * Unbind &amp; Re-invite refused: the record's personal mobile and work email are both what the
     * last invitation went to, so re-inviting would reach the same wrong person again.
     */
    public static final String INVITATION_UNCHANGED = "INVITATION_UNCHANGED";
    /** Signed in, but not linked to any company: nothing to enter and nothing pending. */
    public static final String NO_COMPANY = "NO_COMPANY";
    /** Signed in, but holding nothing except invitations not accepted yet. */
    public static final String INVITATION_PENDING = "INVITATION_PENDING";
    /** A consultant whose authorizations have all ended: the platform, not a company, can extend them. */
    public static final String CONSULTANT_NO_ACCESS = "CONSULTANT_NO_ACCESS";
    /**
     * No SMS route serves the number's country, so a verification code cannot be texted to it;
     * {@code dialCode} comes with it. Decided from the country alone, before anyone is looked up.
     */
    public static final String SMS_UNAVAILABLE = "SMS_UNAVAILABLE";
    /** The single-use sign-in token expired or was already used. */
    public static final String AUTH_TOKEN_EXPIRED = "AUTH_TOKEN_EXPIRED";
    /**
     * Switching to another tenant needs a mobile number or an email address this session has proven
     * with a verification code, and it has proven none: it signed in with a password, which opens
     * one account. {@code errorDetails} names the account's own {@code mobile} and {@code email} a
     * code can be sent to, and {@code mobileReachable} — whether a text can reach that mobile.
     */
    public static final String SWITCH_NEEDS_VERIFICATION = "SWITCH_NEEDS_VERIFICATION";
    /** The account has neither a mobile number nor an email, so there is nothing to prove: it cannot switch. */
    public static final String SWITCH_UNAVAILABLE = "SWITCH_UNAVAILABLE";
    /** This password does not open the account: the account signs in with verification codes only. */
    public static final String PASSWORD_LOGIN_NOT_ALLOWED = "PASSWORD_LOGIN_NOT_ALLOWED";
    /**
     * The mobile or email a reset code proved names no account whose password can be reset here —
     * frozen out, closed, or with no user name. With {@link #PASSWORD_LOGIN_NOT_ALLOWED} and
     * {@link #INVITATION_PENDING}, the answers after which the reset has nowhere to go: the client
     * shows the message with a way back to signing in, where a wrong code leaves the person on the code.
     */
    public static final String PASSWORD_RESET_UNAVAILABLE = "PASSWORD_RESET_UNAVAILABLE";

    private AccountErrorCodes() {
    }

    /** A business refusal carrying one of these codes. */
    public static BusinessException refusal(String code, String message) {
        BusinessException e = new BusinessException(message);
        e.withErrorCode(code);
        return e;
    }
}
