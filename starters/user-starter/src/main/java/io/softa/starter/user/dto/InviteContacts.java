package io.softa.starter.user.dto;

/**
 * What an employee record's save carries onto the account that follows it while nobody has joined
 * it: the Work Email, the personal mobile, or both. A value that was sent as empty clears the
 * account's; one that was not sent leaves it as it is.
 *
 * @param emailSent  whether the save carried the Work Email
 * @param email      the Work Email it carried, null when cleared
 * @param mobileSent whether the save carried the personal mobile
 * @param mobile     the personal mobile it carried, null when cleared
 */
public record InviteContacts(boolean emailSent, String email, boolean mobileSent, String mobile) {

    public static InviteContacts email(String email) {
        return new InviteContacts(true, email, false, null);
    }

    public static InviteContacts mobile(String mobile) {
        return new InviteContacts(false, null, true, mobile);
    }
}
