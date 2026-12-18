package io.softa.starter.user.dto;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The work contacts an employee record currently holds.
 *
 * <p>The employee record is the single source of these, so Update Login Contacts and Unbind &amp;
 * Re-invite both read them from there rather than taking them from the caller — and both echo them
 * read-only first, because the way to change a number is to edit the record, not the account.
 *
 * @param email          the record's work email — what Update Login Contacts makes the account's email; null
 *                       when it has none
 * @param mobile         the record's work mobile, or null when it has none
 * @param personalMobile the record's personal mobile — what Update Login Contacts makes the account's mobile and
 *                       Unbind &amp; Re-invite invites on; null when not asked for or none
 * @param loginMobile    the mobile the account is signed in to with now; null when not asked
 *                       for, or the account has none
 * @param loginEmail     the email the account is signed in to with now; null when not asked for,
 *                       or the account has none
 */
@Schema(description = "The work contacts held by an account's employee record")
public record WorkContacts(String email, String mobile, String personalMobile, String loginMobile,
                           String loginEmail) {

    /** The work email and work mobile only. */
    public WorkContacts(String email, String mobile) {
        this(email, mobile, null, null, null);
    }

    /** Neither channel — an account with no employee record behind it, or a record with no contacts. */
    public static WorkContacts none() {
        return new WorkContacts(null, null);
    }

    /**
     * The same work contacts, with the record's personal mobile and the account's own mobile and
     * email alongside.
     */
    public WorkContacts withAccount(String personalMobile, String loginMobile, String loginEmail) {
        return new WorkContacts(email, mobile, personalMobile, loginMobile, loginEmail);
    }

    /** Whether there is anything to reach this person on. */
    public boolean any() {
        return email != null || mobile != null;
    }
}
