package io.softa.framework.web.session;

/**
 * Issues the single-use sign-in token a client re-enters with after its organisation became
 * unavailable mid-session.
 *
 * <p>ORG_UNAVAILABLE ends the session for ONE organisation. When the session carried a mobile number
 * or an email address a verification code had proven, that proof still stands, and with this token the
 * client can list the other organisations registered with it and pick one instead of signing in again.
 * A session that proved only a password has nothing to re-enter with — the password opened that one
 * account — and gets no token: its client goes back to the login screen.
 * Optional: a deployment without a login module answers without a token too.
 */
public interface ReentryTokenIssuer {

    /**
     * @param session the session that just ended
     * @return the token, or null when none can be issued
     */
    String issueReentryToken(SessionRecord session);
}
