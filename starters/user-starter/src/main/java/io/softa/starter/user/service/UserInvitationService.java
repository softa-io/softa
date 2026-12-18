package io.softa.starter.user.service;

import io.softa.framework.orm.service.EntityService;
import io.softa.starter.user.dto.AccountLinkResult;
import io.softa.starter.user.dto.InvitationInfo;
import io.softa.starter.user.dto.JoinContacts;
import io.softa.starter.user.dto.JoinEntry;
import io.softa.starter.user.entity.UserInvitation;

/**
 * Issues + accepts password-set-by-email tokens (invitations + self-service resets). Generates a
 * high-entropy one-time token, stores only its SHA-256 hash, emails the raw token through message-starter's
 * {@code MessageService}, and on accept sets the password
 * (activating an INVITED account). Extends {@link EntityService} so the 明细 (records) are browsable
 * through the generic model APIs.
 */
public interface UserInvitationService extends EntityService<UserInvitation, Long> {

    /**
     * Revoke the outstanding invitation: kill the live link and put the account back to
     * {@link io.softa.starter.user.enums.AccountStatus#PENDING}, so it reads as "created,
     * not contacted" again and can be invited afresh.
     *
     * <p>Refuses once the account has a password: at that point the person has already
     * joined, and revoking would strand a working account in a pre-activation state.
     * Undoing THAT is off-boarding, not revocation.
     *
     * @param userId the account whose invitation is being withdrawn
     */
    void revokeInvitation(Long userId);

    /**
     * Invalidate every invitation link of this account that has not been used yet, leaving the
     * account's status alone. For an account being closed: its links must stop working with it.
     */
    void revokeOutstandingLinks(Long userId);

    /**
     * The /join entry check — whether this token may proceed to identity verification, and if not,
     * why (five conditions, asked in order).
     *
     * <p>Public: called before any session exists, by whoever opened the link.
     */
    JoinEntry inspectJoinToken(String rawToken);

    /**
     * Whether this token is an Unbind &amp; Re-invite link. The account exists already, so the
     * flow ends when the password is set: no confirm-join step.
     */
    boolean isRebindLink(String rawToken);

    /**
     * Resolves the PLAINTEXT address the invitation names, for the caller to send a code to.
     *
     * <p>Exists because the join page is shown MASKED contacts by design (a leaked link must not
     * hand out a working phone number), so it cannot call the plaintext send-code endpoints with an
     * address of its own. Making the invitee re-type their address instead would both worsen the
     * flow and turn the link into an address oracle for whoever holds it.
     *
     * <p>Server-internal: the returned value must never reach a response body. It re-runs the full
     * entry gate, because the invitation may have been revoked or re-sent since the page loaded and
     * the caller is about to send a message.
     *
     * @param channel {@code "email"} or {@code "mobile"}
     */
    String resolveJoinChannel(String rawToken, String channel);

    /**
     * Both PLAINTEXT addresses the invitation names, for callers that must compare rather than send.
     *
     * <p>Server-internal, same reasoning as {@link #resolveJoinChannel}. Also re-runs the entry
     * gate: every caller is about to act on the invitation's behalf.
     */
    JoinContacts resolveJoinContacts(String rawToken);

    /**
     * The account a usable invitation is for.
     *
     * <p>Server-internal, same reasoning as {@link #resolveJoinChannel}. Empty when the token is
     * not usable — callers that already passed the gate treat that as a race, not as "unbound".
     */
    java.util.Optional<io.softa.starter.user.entity.UserAccount> resolveJoinAccount(String rawToken);

    /**
     * Accept the invitation: the account becomes Active.
     *
     * <p>Joined with a code, nothing else happens to it: no password is set — the account signs in
     * with a verification code until its holder sets one — and nobody is looked up or linked: the
     * account is the invitation's, in the invitation's tenant. Joined by setting a password
     * ({@link JoinEntry#setsPassword}: no contact a code can reach), that password is set.
     *
     * <p>Repeating the call after it succeeded does nothing and does not fail.
     *
     * @param proof       the value verifyJoinCode returned; required to name this invitation, and spent
     *                    here on success. Not asked for when the link sets a password
     * @param newPassword the password a join without a code sets; only then
     */
    void confirmJoin(String rawToken, String proof, String newPassword);

    /**
     * Issue (or re-issue) an INVITE token for a user and email the set-password link. Any prior
     * PENDING token for the user is revoked so only the newest link works.
     *
     * <p>Refused with "Failed to send. Please try again." when none of the account's channels can
     * carry the invitation as things are configured now — no mail server, no SMS provider for the
     * number's country: nothing is written, so the account stays where it was and the screen does not
     * claim an invitation went out. What only delivery can find out (a provider rejecting the number,
     * a bounce) is not known here; it is on the send record.
     *
     * @param userId    the account to invite (must have an email)
     * @param invitedBy the inviter's userId (null if system-initiated)
     */
    void invite(Long userId, Long invitedBy);

    /**
     * {@link #invite} for a caller that must not fail on delivery: an account created as part of a
     * larger operation, such as provisioning a tenant's first admin, keeps the invitation even when no
     * channel can carry it yet, and the link is sent again with an ordinary invite once one can.
     */
    void inviteWithoutDeliveryCheck(Long userId, Long invitedBy);

    /**
     * A fresh link to a pending or invited account's invitation, for the administrator to pass on
     * themselves — nothing is sent. A pending account moves on to Invited, as sending would move it.
     *
     * <p>The link replaces the outstanding one, which stops working: only a hash of a link is kept, so
     * the one sent earlier cannot be read back. With an email, or a mobile a code can be texted to,
     * handing the link over gives nobody the account — the join page sends its code there, and joining
     * needs that code. With neither, the link alone joins, by setting a password
     * ({@link AccountLinkResult#setsPassword}); refused then when the account may not sign in with a
     * password (an administrator's, one that signs in with codes only) or has no Employee ID to sign
     * in with one.
     *
     * @param userId   the pending or invited account
     * @param issuedBy the administrator's userId
     */
    AccountLinkResult invitationLink(Long userId, Long issuedBy);

    /**
     * Reset Password: a link that sets the password of an account already in use, for the
     * administrator to pass on — nothing is sent, and nothing changes until the link is used: the
     * password in use keeps working. Using it is a password reset: every session of the account ends,
     * and its mobile and email are told. One link per account; it works once, for seven days, and
     * replaces any earlier one.
     *
     * <p>Only for an account no verification code reaches — no login email, and no mobile in a country
     * texts go to. Anyone else resets with a code (Forgot password) and needs no administrator; a link
     * handed over by somebody else is a way in that the code route never gives out. Checked again when
     * the link is opened and used: a contact a code reaches added since leaves it invalid.
     *
     * <p>Refused for the administrator's own account, one not joined yet (the invitation link is its
     * way in), a frozen or closed one, one that signs in with codes only, a tenant administrator's, one
     * with no Employee ID, and one a code reaches.
     */
    AccountLinkResult resetPasswordLink(Long userId, Long issuedBy);

    /**
     * Take an account back from the wrong person who joined it, and re-invite it.
     *
     * <p>The remedy for an account the wrong person joined: an invitation went to the wrong mobile,
     * somebody else accepted it, and they are now signed in as this employee. Editing the contact
     * does not undo that.
     *
     * <p>Four things happen together, and leaving any one out is a defect:
     *
     * <ol>
     *   <li><b>the wrong person is signed out</b> on every device, and what was theirs on the
     *       account goes with them — its password, its push devices;</li>
     *   <li><b>the account goes back to Invited</b> ({@code activationTime} cleared) — nobody is in
     *       it until the right person accepts;</li>
     *   <li><b>the corrected mobile and email are written</b>, read from the employee record,
     *       refusing an address another account of the tenant already holds rather than surfacing
     *       a constraint violation;</li>
     *   <li><b>a fresh REINVITE token is issued</b> and every outstanding one revoked, so the link
     *       the wrong person may still be holding stops working.</li>
     * </ol>
     *
     * <p>Role grants are deliberately KEPT: they were assigned to the position, and the position is
     * what this row represents. Off-boarding clears them because the position itself is closing;
     * unbinding is the opposite — the position stands and only its holder was wrong.
     *
     * <p>On a tenant administrator's account this is an administrator's to do
     * ({@code AdministratorAccounts.requireAdministratorFor}).
     *
     * @param reason required, at most 500 characters. Mandatory because this is the one operation
     *               that takes an account from its holder while the account keeps its authority, and
     *               "who did this and why" is the only thing a later review has to go on
     * @return whether the new invitation could be sent. False when the record's mobile is in a
     *         country no text reaches and there is no email: the account is unbound and its link is
     *         issued all the same, for the caller to copy and pass on
     */
    boolean unbindAndReinvite(Long userId, String reason, Long operatedBy);

    /**
     * Self-service forgot-password: mail a PASSWORD_RESET link for the account registered with this
     * email in the tenant the code names. Only that account's password is reset by the link.
     *
     * <p>Silently does nothing when the tenant code or the email is unknown there, when the account
     * has not joined, or when it is one that does not use a password (no account enumeration).
     */
    void forgotPassword(String tenantCode, String email);

    /**
     * Set a new password with a set-password link: a forgot-password one (its account still registered
     * with the address it was mailed to) or an administrator's ({@link #resetPasswordLink}). Validates the
     * link (PENDING, unexpired), sets that account's password, signs the account out everywhere, marks
     * the link ACCEPTED and tells the account's contacts. Public entry point — throws a generic
     * {@code BusinessException} on any invalid link.
     */
    void acceptToken(String rawToken, String newPassword);

    /** Validate a token for the public set-password page (returns validity + email, no leak of why). */
    InvitationInfo inspectToken(String rawToken);
}
