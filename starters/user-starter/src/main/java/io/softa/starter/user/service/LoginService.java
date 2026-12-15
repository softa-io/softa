package io.softa.starter.user.service;

import java.util.List;

import io.softa.framework.web.session.SessionRecord;
import io.softa.starter.user.dto.AuthenticationResult;
import io.softa.starter.user.dto.InvitationInfo;
import io.softa.starter.user.dto.JoinVerification;
import io.softa.starter.user.dto.AccountOption;
import io.softa.starter.user.dto.ResettableAccount;
import io.softa.starter.user.enums.LoginMethod;

/**
 * Signing in, and moving between tenants once signed in.
 *
 * <p>Every tenant's accounts are its own. There are two ways in, and they prove different things:
 * <ul>
 *   <li><b>A verification code</b> proves that a mobile number or an email address is in the
 *       caller's hands. It opens every account registered with that identifier, in any tenant —
 *       nothing else links those accounts.</li>
 *   <li><b>A password</b> is one account's. It is asked for with the tenant's code and the
 *       account's user name, and it opens that account only.</li>
 * </ul>
 * A session remembers the identifier it has proven. Switching tenant is allowed among the accounts
 * that identifier opens; a session that proved only a password proves an identifier first.
 */
public interface LoginService {

    // ── verification codes ───────────────────────────────────────────

    /** Send a sign-in code to an email address. Answers the same whether or not any account has it. */
    void sendEmailCode(String email);

    /**
     * Send a sign-in code to a mobile number. Answers the same whether or not any account has it;
     * refused, before anyone is looked up, when no SMS route serves the number's country.
     */
    void sendMobileCode(String mobile);

    /**
     * Sign in with a verification code: the accounts registered with the identifier, to enter or
     * to choose from.
     */
    AuthenticationResult authenticateByCode(String identifier, String code);

    // ── password ─────────────────────────────────────────────────────

    /**
     * Sign in to one account with its password.
     *
     * <p>An unknown tenant code, an unknown user name, an account with no password and a wrong
     * password are answered alike and take as long. A password an administrator set is right but
     * not enough: the result asks for it to be replaced first ({@code mustSetPassword}).
     */
    AuthenticationResult authenticateByPassword(String tenantCode, String username, String password);

    // ── third party ──────────────────────────────────────────────────

    /**
     * Sign in to the account a third party has vouched for — the one its identity is linked to
     * ({@code OAuth2Service}). Entered like the others: unless its password is still the one an
     * administrator set, and then the result asks for it to be replaced first ({@code mustSetPassword}),
     * as a code or the password itself would. No mobile or email was proven to this server.
     */
    AuthenticationResult authenticateByThirdParty(Long accountId, LoginMethod method);

    /**
     * Replace an administrator-set password with one's own, then enter the account. Accepts only the
     * token a result with {@code mustSetPassword} carried for that account — whichever way the person
     * proved who they are: the password itself, a code, or a session switching tenant. The account
     * is entered the way they signed in.
     */
    AuthenticationResult setFirstPassword(String authToken, String newPassword);

    /**
     * Check a password-reset code without spending it.
     *
     * @return the accounts registered with the identifier whose password the reset can set, in every
     * organization, most recently entered first; the person picks one, and its Org ID goes back with
     * the new password
     */
    List<ResettableAccount> checkResetCode(String identifier, String code);

    /**
     * Reset — or set for the first time — the password of the account registered with the
     * identifier in the tenant the Org ID names, one of those {@link #checkResetCode} listed. That
     * account's sessions end; the same person's accounts in other tenants are untouched.
     */
    void resetPasswordByCode(String tenantCode, String identifier, String code, String newPassword);

    /** Mail a reset link for the account registered with this email in the tenant the code names. */
    void forgetPassword(String tenantCode, String email);

    /** Set a new password with a reset link. */
    void resetPassword(String token, String newPassword);

    /** What a mailed link is for, for the page that opens it. */
    InvitationInfo inviteInfo(String token);

    // ── joining ──────────────────────────────────────────────────────

    /** Send a code to the invitation's own mobile or email. */
    void sendJoinCode(String rawToken, String channel);

    /** Verify the join code: the invitation's own mobile or email is in the caller's hands. */
    JoinVerification verifyJoinCode(String rawToken, String channel, String code);

    /**
     * Accept the invitation and enter the account it is for. The session is one of the identifier
     * the join code proved.
     */
    AuthenticationResult confirmJoin(String rawToken, String proof);

    // ── choosing and entering ────────────────────────────────────────

    /** The accounts the sign-in token's identifier opens. */
    List<AccountOption> listTenants(String authToken);

    /** Enter one of them; spends the token. */
    AuthenticationResult selectTenant(String authToken, Long accountId);

    /**
     * Open the session a resolved sign-in earned.
     *
     * @return the session id
     */
    String openSession(AuthenticationResult result);

    /**
     * Open a session for an account proven some other way (a third-party sign-in).
     *
     * @param provenIdentifier the mobile or email a code proved, or null
     */
    String openSession(Long accountId, LoginMethod method, String provenIdentifier);

    // ── moving between tenants, signed in ────────────────────────────

    /**
     * Whether the session's holder has somewhere to switch to, or a way to find out — what decides
     * if a client shows "Switch company" at all.
     *
     * <p>A session that proved a mobile or an email is answered exactly: that value opens another
     * account, or it does not. One that proved neither (a password sign-in) is offered the entry
     * when its account has a mobile or an email to verify — the other tenants are only looked up
     * once it has, so the entry cannot say in advance whether there are any.
     */
    boolean canSwitchTenant(SessionRecord session);

    /**
     * The accounts the session's proven identifier opens.
     *
     * @throws io.softa.framework.base.exception.BusinessException {@code SWITCH_NEEDS_VERIFICATION}
     *         when the session has proven no identifier; {@code SWITCH_UNAVAILABLE} when its account
     *         has none to prove
     */
    List<AccountOption> myTenants(SessionRecord session);

    /** Send a code to the session account's own mobile or email, to prove it before switching. */
    void sendSwitchCode(SessionRecord session, String channel);

    /**
     * Verify that code and record the identifier on the session, for as long as the sign-in lasts.
     *
     * @return the accounts it opens
     */
    List<AccountOption> verifySwitchCode(String sessionId, SessionRecord session, String channel, String code);

    /**
     * Move to another account the session's proven identifier opens. When that account still holds an
     * administrator-set password the result asks for it to be replaced first ({@code mustSetPassword})
     * and the session stays where it is.
     */
    AuthenticationResult switchTenant(SessionRecord session, Long accountId);

    /**
     * Leave the tenant for the tenant list. A session that has proven no identifier has no list to
     * go back to: the result asks for a sign-in.
     */
    AuthenticationResult leaveTenant(SessionRecord session);
}
