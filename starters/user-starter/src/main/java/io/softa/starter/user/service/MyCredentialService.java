package io.softa.starter.user.service;

import io.softa.framework.base.exception.BusinessException;
import io.softa.starter.user.dto.MeCredentialRequests.ChangeResult;
import io.softa.starter.user.dto.MeCredentialRequests.NewValueCheck;
import io.softa.starter.user.dto.MeCredentialRequests.OtherTenants;
import io.softa.starter.user.dto.MyAccountSummary;

/**
 * The holder of the signed-in account changing its password, mobile or email.
 *
 * <p>Each step hands back a ticket the next step spends. A ticket names one step, one account and
 * ten minutes; it is useless for any other step, to any other account, or later.
 *
 * <p>Everything acts on the account signed in, and on that account alone: its password is its own,
 * and so are its mobile and email. The one way a change reaches another tenant is when the holder
 * asks for it while changing the mobile or email — and then only to accounts that held the old
 * value, and only after the old value was verified with a code in this same change. The password
 * proves this account; it says nothing about who holds the same number elsewhere.
 *
 * <p>Other devices signed into a changed account are signed out. The device the change was made
 * from stays signed in.
 */
public interface MyCredentialService {

    /** The mobile or the email of an account. */
    enum Contact {
        MOBILE, EMAIL;

        /** From {@code mobile} / {@code email}, any case; a blank is the mobile. */
        public static Contact of(String channel) {
            if (channel == null || channel.isBlank() || "mobile".equalsIgnoreCase(channel.trim())) {
                return MOBILE;
            }
            if ("email".equalsIgnoreCase(channel.trim())) {
                return EMAIL;
            }
            throw new BusinessException("Choose mobile or email.");
        }
    }

    /** The account half of the "Me" header. */
    MyAccountSummary summary();

    /** Send a code to the account's own mobile or email. */
    void sendCurrentCode(Contact contact);

    /**
     * Check the code sent to the account's mobile or email.
     *
     * @return a ticket for {@link #changePassword}
     */
    String verifyCodeForPassword(Contact contact, String code);

    /**
     * A ticket for {@link #changePassword}, for an account that has just joined: the join's last screen
     * offers to set its first password, with no code asked for. Its holder is on that screen, so no
     * notice that the password changed goes out for it; the security log records it all the same.
     *
     * @return null when the account may hold no password of its own, or already has one
     */
    String passwordTicketAfterJoin(Long accountId);

    /**
     * Set a new password with the ticket {@link #verifyCodeForPassword} or
     * {@link #passwordTicketAfterJoin} handed out.
     */
    void changePassword(String ticket, String newPassword);

    /**
     * Prove it is the holder before replacing or adding the mobile or the email.
     *
     * <p>Replacing: the code sent to the current value, or the password — which counts toward the
     * same lock as signing in, and cannot be used while that lock holds. An account with no password
     * proves with the code.
     *
     * <p>Adding (the account has none yet): the password, or the code sent to the account's OTHER
     * contact — adding a mobile, its email. A session alone is not enough: a contact added to it is a
     * way in that outlives the session, so a stolen or forgotten-open one must not be able to add it.
     *
     * @param method  {@code code} or {@code password}
     * @param channel the contact the code was sent to; null means {@code contact} itself, or, when
     *                adding, the other one
     * @return a ticket for {@link #checkNew}
     */
    String verifyCurrent(Contact contact, String method, String code, String password, Contact channel);

    /**
     * Name the new mobile or email and send it a code. Refused when it is the current one, or
     * another account's in this tenant.
     *
     * @param ticket from {@link #verifyCurrent}, adding or replacing
     * @return the ticket for the steps that follow, and whether — and how — the change can be
     *         carried to other tenants
     */
    NewValueCheck checkNew(Contact contact, String ticket, String newValue);

    /** Send the new value another code; the ticket stays the same. */
    void resendNewCode(Contact contact, String ticket);

    /**
     * Send a code to the OLD value: for a holder who proved themselves with the password and wants
     * the change carried to other tenants.
     */
    void sendOldCode(Contact contact, String ticket);

    /**
     * Check the code sent to the old value. The ticket then allows the change to be carried to
     * other tenants.
     *
     * @return the other tenants holding the old value
     */
    OtherTenants verifyOld(Contact contact, String ticket, String code);

    /**
     * Check the code sent to the new value and put it on the account. The account alone: an
     * employee record's own copy of a mobile or an email is not written.
     *
     * <p>With {@code sync}, the joined accounts in other tenants that hold the old value are then
     * changed too, one tenant at a time and each in a transaction of its own: one that cannot take
     * the new value — it is another account's there, or the change fails there — is left
     * as it was and named in the answer; the others are not held back by it. The account signed in
     * is changed first and alone: if that fails, nothing is changed anywhere.
     *
     * @param sync carry the change to other tenants; needs the old value verified with a code
     */
    ChangeResult confirm(Contact contact, String ticket, String code, boolean sync);
}
