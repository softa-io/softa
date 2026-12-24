package io.softa.starter.user.dto;

/**
 * What the /join landing page may show for a token, and why.
 *
 * <p>The landing check asks its questions IN ORDER and lands every refusal on the same "link expired"
 * screen. Collapsing them into one boolean would be enough for the UI but not for support: the
 * reason is what tells HR whether to re-send, to re-invite, or to tell the person they already
 * joined. So the reason travels even though the screen is shared.
 *
 * @param usable       whether the person may join
 * @param reason       why not, when {@code usable} is false
 * @param companyName  the inviting company
 * @param employeeName the invitee's name, shown on the confirm-join screen so they can spot a
 *                     mis-addressed invitation before accepting it
 * @param maskedEmail  the account's login email, masked; null when it has none
 * @param maskedMobile the account's login mobile, masked ("+65 912****567"); null when it has none, or
 *                     none a code can be texted to — it is not one the account can sign in with
 * @param rebind       whether this is an Unbind &amp; Re-invite link
 * @param setsPassword the account has no email and no mobile a code can be texted to: the page asks for
 *                     a password — the one way such an account signs in — before joining
 * @param tenantCode   the Org ID, with {@code username} what a password signs in with
 * @param username     the Employee ID; null when the account has none
 */
public record JoinEntry(boolean usable, Reason reason, String companyName, String employeeName,
                        String maskedEmail, String maskedMobile, boolean rebind, boolean setsPassword,
                        String tenantCode, String username) {

    /** Why a link cannot be used. Every one but {@link #NONE} renders as "this link has expired". */
    public enum Reason {
        /** Token unknown, or superseded by a re-send / revoke. */
        LINK_INVALID,
        /** Past its 7-day life. */
        LINK_EXPIRED,
        /** Already completed — the person joined, possibly on another device. */
        ALREADY_JOINED,
        /** The account was closed or frozen while the invitation was outstanding. */
        MEMBERSHIP_CLOSED,
        /**
         * The account has nothing to sign in with: no contact to send a code to, and no Employee ID
         * for a password — or it is one that may not join by password (an administrator's).
         */
        NO_SIGN_IN,
        /**
         * The link was copied by an administrator rather than sent to the account's own mobile or email, and
         * the account is one whose link may not be copied: a tenant administrator's, the platform's, a
         * consultant's. Sending the invitation gives it a link that joins.
         */
        COPIED_LINK_REFUSED,
        /** Usable. */
        NONE
    }

    public static JoinEntry rejected(Reason reason) {
        return new JoinEntry(false, reason, null, null, null, null, false, false, null, null);
    }

    /** Usable as it is: the account signs in with a code to one of these contacts from then on. */
    public static JoinEntry usable(String companyName, String employeeName, String maskedEmail, String maskedMobile,
            boolean rebind, String tenantCode, String username) {
        return new JoinEntry(true, Reason.NONE, companyName, employeeName, maskedEmail, maskedMobile, rebind,
                false, tenantCode, username);
    }

    /** Usable, by setting a password: the account has no contact a code can reach. */
    public static JoinEntry byPassword(String companyName, String employeeName, boolean rebind,
            String tenantCode, String username) {
        return new JoinEntry(true, Reason.NONE, companyName, employeeName, null, null, rebind,
                true, tenantCode, username);
    }
}
