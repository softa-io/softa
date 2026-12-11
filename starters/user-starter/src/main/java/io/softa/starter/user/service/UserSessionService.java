package io.softa.starter.user.service;

import java.util.Optional;

import io.softa.framework.web.session.SessionRecord;
import io.softa.framework.web.session.SessionRevokeReason;

/**
 * Ending the sessions of an account from the account flows.
 *
 * <p>Every method that revokes runs AFTER the surrounding transaction commits (immediately when
 * there is none): a session revoked by a change that then rolled back would sign people out for
 * nothing.
 */
public interface UserSessionService {

    /** The session id the current request carries; null outside a request. */
    String currentSessionId();

    /** The session the current request carries, read without sliding it; empty outside a request. */
    Optional<SessionRecord> currentSession();

    /**
     * Record on the current session that a verification code has just proven {@code identifier} to
     * be its holder's — after they changed their mobile or email to it, so the session goes on
     * listing the tenants that value opens without being asked to verify it again.
     */
    void proveCurrent(String identifier);

    /** End every session of the account. */
    int revokeAccount(Long accountId, SessionRevokeReason reason);

    /**
     * End the account's sessions because its password or its sign-in contact changed, sparing one.
     * A sign-in step the account had already started — a single-use token waiting to be spent — stops
     * working as well (see {@link #credentialsChangedSince}).
     *
     * @param keepSessionId the session making the change, which stays; null ends them all
     */
    int revokeAccount(Long accountId, String keepSessionId, SessionRevokeReason reason);

    /**
     * End the sessions of every account of a person.
     *
     * @deprecated accounts are no longer linked into a person; goes with its last callers.
     */
    @Deprecated
    int revokePerson(Long profileId, String keepSessionId, SessionRevokeReason reason);

    /** Whether the account's password or sign-in contact changed at or after the given moment. */
    boolean credentialsChangedSince(Long accountId, long issuedAtMillis);
}
