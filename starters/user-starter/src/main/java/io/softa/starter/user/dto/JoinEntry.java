package io.softa.starter.user.dto;

/**
 * What the /join landing page may show for a token, and why.
 *
 * <p>The landing check asks five things IN ORDER and lands the first four on the same "link expired"
 * screen. Collapsing them into one boolean would be enough for the UI but not for support: the
 * reason is what tells HR whether to re-send, to re-invite, or to tell the person they already
 * joined. So the reason travels even though the screen is shared.
 *
 * @param usable       whether the person may proceed to identity verification
 * @param reason       why not, when {@code usable} is false
 * @param companyName  the inviting company, for the verification screen
 * @param employeeName the invitee's name, shown on the confirm-join screen so they can spot a
 *                     mis-addressed invitation before accepting it
 * @param maskedEmail  masked work email, or null when the invitation had none
 * @param maskedMobile masked work mobile, or null when the invitation had none
 * @param rebind       whether this is an Unbind &amp; Re-invite link: the account already exists, so
 *                     the flow is verify → set the login password → done, with no confirm-join step
 * @param mobileReachable whether a code can be texted to the invitation's mobile now: false when it
 *                     has none, or its country has no SMS route — the page then offers no "text me a
 *                     code", since the number is masked there and the person could not tell why
 *                     nothing arrives
 * @param setsPassword the account has no email and no mobile a code can be texted to: there is
 *                     nothing to verify, so the link alone joins, and the page asks for a password —
 *                     the one way such an account signs in — instead of a code
 * @param tenantCode   the Org ID that password signs in with; only with {@code setsPassword}
 * @param username     the Employee ID it signs in with; only with {@code setsPassword}
 */
public record JoinEntry(boolean usable, Reason reason, String companyName, String employeeName,
                        String maskedEmail, String maskedMobile, String dialCode, String countryName,
                        boolean rebind, boolean mobileReachable, boolean setsPassword, String tenantCode,
                        String username) {

    /** Why a link cannot be used. The first four all render as "this link has expired". */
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
        /** Usable. */
        NONE
    }

    public static JoinEntry rejected(Reason reason) {
        return new JoinEntry(false, reason, null, null, null, null, null, null, false, false, false, null, null);
    }

    /**
     * @param maskedMobile "+65 912****567" — the dial code, then the masked national number
     * @param dialCode     the mobile's country dial code, "+65"
     * @param countryName  that country's name, for the page to show beside it
     * @param rebind       an Unbind &amp; Re-invite link
     * @param mobileReachable whether a code can be texted to that mobile now
     */
    public static JoinEntry usable(String companyName, String employeeName,
            String maskedEmail, String maskedMobile, String dialCode, String countryName, boolean rebind,
            boolean mobileReachable) {
        return new JoinEntry(true, Reason.NONE, companyName, employeeName, maskedEmail, maskedMobile,
                dialCode, countryName, rebind, mobileReachable, false, null, null);
    }

    /** Usable, by setting a password: the account has no contact a code can reach. */
    public static JoinEntry byPassword(String companyName, String employeeName, boolean rebind,
            String tenantCode, String username) {
        return new JoinEntry(true, Reason.NONE, companyName, employeeName, null, null, null, null, rebind,
                false, true, tenantCode, username);
    }
}
