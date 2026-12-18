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
 * @param userInfo          the account entered; null while a choice is pending
 * @param tenants           the accounts the proven mobile or email opens, when there is a choice
 * @param authToken         single-use; presented to {@code selectTenant}
 * @param signInRequired    nothing was signed in — the client shows its login page
 * @param sessionToken      the session, for an APP; a browser gets it as a cookie
 * @param autoEnterAccountId the account the client should enter without asking
 * @param noEnterableReason why {@code tenants} is empty
 * @param prefill           what the login page should have filled in after a join
 * @param proof             how this sign-in was proven; kept on the session it opens, never sent
 */
public record AuthenticationResult(UserInfo userInfo, List<AccountOption> tenants,
                                   String authToken, boolean signInRequired,
                                   String sessionToken, Long autoEnterAccountId,
                                   NoEnterableReason noEnterableReason, JoinPrefill prefill,
                                   @JsonIgnore Proof proof) {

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
     * @param channel    {@code mobile} or {@code email}: what the join was verified with; {@code password}
     *                   when the account had no contact to verify and the join set a password instead
     * @param value      that mobile number or email address; null after a join by password
     * @param tenantCode the code of the tenant just joined — with the user name, what a password
     *                   sign-in will ask for
     * @param username   the account's user name in that tenant; null when it has none
     * @param passwordTicket opens {@code /me/password/change} for the account just joined, so the last
     *                   screen of a join can offer to set a password without asking for a second
     *                   code; null after a join by password, and for an account that may hold none
     */
    public record JoinPrefill(String channel, String value, String tenantCode, String username,
                              String passwordTicket) {

        public JoinPrefill(String channel, String value, String tenantCode, String username) {
            this(channel, value, tenantCode, username, null);
        }

        public JoinPrefill withPasswordTicket(String ticket) {
            return new JoinPrefill(channel, value, tenantCode, username, ticket);
        }
    }

    public static AuthenticationResult resolved(UserInfo userInfo, Proof proof) {
        return new AuthenticationResult(userInfo, List.of(), null, false,
                null, userInfo == null ? null : userInfo.getUserId(), null, null, proof);
    }

    public static AuthenticationResult choicePending(List<AccountOption> tenants, String authToken,
                                                     NoEnterableReason noEnterableReason, Proof proof) {
        return new AuthenticationResult(null, List.copyOf(tenants), authToken, false,
                null, null, noEnterableReason, null, proof);
    }

    public AuthenticationResult withSessionToken(String token) {
        return new AuthenticationResult(userInfo, tenants, authToken, signInRequired,
                token, autoEnterAccountId, noEnterableReason, prefill, proof);
    }

    public AuthenticationResult withPrefill(JoinPrefill joinPrefill) {
        return new AuthenticationResult(userInfo, tenants, authToken, signInRequired,
                sessionToken, autoEnterAccountId, noEnterableReason, joinPrefill, proof);
    }

    /** Nothing was signed in: the client goes to its login page. */
    public static AuthenticationResult requireSignIn() {
        return new AuthenticationResult(null, List.of(), null, true, null, null, null, null, null);
    }

    @JsonProperty("resolved")
    public boolean isResolved() {
        return userInfo != null;
    }
}
