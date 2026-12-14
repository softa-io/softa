package io.softa.starter.user.dto;

import java.util.List;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;

import io.softa.framework.base.context.UserInfo;
import io.softa.starter.user.enums.LoginMethod;

/**
 * What a sign-in step leaves the client with: an account to enter ({@code userInfo}), or accounts
 * to choose from ({@code tenants}) and the single-use {@code authToken} the choice is made with.
 *
 * @param userInfo          the account entered; null while a choice or a password change is pending
 * @param tenants           the accounts the proven mobile or email opens, when there is a choice
 * @param mustSetPassword   the account's password is one an administrator set and has to be replaced
 *                          before the account is entered — whether the person signed in with it or
 *                          with a code; false for every other sign-in
 * @param authToken         single-use; presented to {@code selectTenant} or {@code setFirstPassword}
 * @param signInRequired    nothing was signed in — the client shows its login page
 * @param sessionToken      the session, for an APP; a browser gets it as a cookie
 * @param autoEnterAccountId the account the client should enter without asking
 * @param noEnterableReason why {@code tenants} is empty
 * @param prefill           what the login page should have filled in after a join
 * @param accountName       the account's name, for the page that asks for the new password; only
 *                          with {@code mustSetPassword}
 * @param accountUsername   the account's user name, shown on that page beside the tenant's code as
 *                          what the new password signs in with; only with {@code mustSetPassword}
 * @param proof             how this sign-in was proven; kept on the session it opens, never sent
 */
public record AuthenticationResult(UserInfo userInfo, List<AccountOption> tenants,
                                   boolean mustSetPassword, String authToken, boolean signInRequired,
                                   String sessionToken, Long autoEnterAccountId,
                                   NoEnterableReason noEnterableReason, JoinPrefill prefill,
                                   String accountName, String accountUsername, @JsonIgnore Proof proof) {

    /** Why a signed-in person has no account to enter. */
    public enum NoEnterableReason {
        /** Every account was frozen or closed. */
        DEACTIVATED,
        /** Only invitations not yet accepted. */
        NOT_JOINED
    }

    /**
     * How a sign-in was proven.
     *
     * @param method     the way in
     * @param identifier the mobile number or email address a verification code proved; null for a
     *                   password or a third-party sign-in, which prove one account and no identifier
     */
    public record Proof(LoginMethod method, String identifier) {
    }

    /**
     * What a join leaves for the pages after it.
     *
     * @param channel    {@code mobile} or {@code email}: what the join was verified with
     * @param value      that mobile number or email address
     * @param tenantCode the code of the tenant just joined — with the user name, what a password
     *                   sign-in will ask for
     * @param username   the account's user name in that tenant; null when it has none
     */
    public record JoinPrefill(String channel, String value, String tenantCode, String username) {
    }

    public static AuthenticationResult resolved(UserInfo userInfo, Proof proof) {
        return new AuthenticationResult(userInfo, List.of(), false, null, false,
                null, userInfo == null ? null : userInfo.getUserId(), null, null, null, null, proof);
    }

    public static AuthenticationResult choicePending(List<AccountOption> tenants, String authToken,
                                                     NoEnterableReason noEnterableReason, Proof proof) {
        return new AuthenticationResult(null, List.copyOf(tenants), false, authToken, false,
                null, null, noEnterableReason, null, null, null, proof);
    }

    /** The account's password is an administrator's: it is replaced before the account is entered. */
    public static AuthenticationResult passwordChangePending(AccountOption account, String accountName,
                                                             String accountUsername, String authToken,
                                                             Proof proof) {
        return new AuthenticationResult(null, List.of(account), true, authToken, false,
                null, account.accountId(), null, null, accountName, accountUsername, proof);
    }

    public AuthenticationResult withSessionToken(String token) {
        return new AuthenticationResult(userInfo, tenants, mustSetPassword, authToken, signInRequired,
                token, autoEnterAccountId, noEnterableReason, prefill, accountName, accountUsername, proof);
    }

    public AuthenticationResult withPrefill(JoinPrefill joinPrefill) {
        return new AuthenticationResult(userInfo, tenants, mustSetPassword, authToken, signInRequired,
                sessionToken, autoEnterAccountId, noEnterableReason, joinPrefill, accountName, accountUsername,
                proof);
    }

    /** Nothing was signed in: the client goes to its login page. */
    public static AuthenticationResult requireSignIn() {
        return new AuthenticationResult(null, List.of(), false, null, true, null, null, null, null, null, null,
                null);
    }

    @JsonProperty("resolved")
    public boolean isResolved() {
        return userInfo != null;
    }
}
