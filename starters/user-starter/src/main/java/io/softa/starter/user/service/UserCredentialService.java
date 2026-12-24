package io.softa.starter.user.service;


import java.util.Collection;
import java.util.Optional;
import java.util.Set;

import io.softa.framework.orm.service.EntityService;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserCredential;

/**
 * An account's password — the one place it is stored, compared, counted and locked.
 *
 * <p>Every method names the account. A password belongs to one account in one tenant: a wrong one
 * counts against that account, a lock locks that account, and a change ends that account's sessions.
 * Nothing here reaches the same person's account in another tenant.
 *
 * <p>The methods work whatever tenant the caller is in, or none: sign-in and password reset run before
 * any session exists.
 */
public interface UserCredentialService extends EntityService<UserCredential, Long> {

    /** Consecutive wrong passwords that lock password sign-in. */
    int FAILURES_BEFORE_LOCK = 10;

    /** How long it stays locked, and how long a run of wrong passwords is remembered. */
    int LOCK_MINUTES = 30;

    /** The account's credential row: empty while the account has no password. */
    Optional<UserCredential> findByAccount(Long accountId);

    /** Whether the account has a password to sign in with. */
    boolean hasPassword(Long accountId);

    /**
     * Whether {@code rawPassword} is this credential's password. A null credential — no account, or an
     * account with no password — is never matched, and takes as long to refuse as a real check: the
     * hash is slow on purpose, and a refusal that skipped it would say by its timing that there was
     * nothing to check against.
     *
     * <p>A match against an older kind of hash stores the password again in the current one.
     */
    boolean matchesPassword(UserCredential credential, String rawPassword);

    /**
     * Store the account's own password, chosen by its owner. Enforces the strength rules here, so no
     * caller can forget them; ends any lock and any run of wrong passwords, which were against the old
     * one.
     */
    void setPassword(UserAccount account, String rawPassword);

    /**
     * Remove the account's password, lock and failure count: the account is reopened for a re-hire,
     * handed back to be joined again, or is a consultant's being closed. An employee's account keeps
     * its password while closed, for a termination undone. It signs in with a verification code until a new
     * password is set.
     */
    void clearPassword(Long accountId);

    /** Whether password sign-in with this credential is locked right now. */
    boolean isPasswordLocked(UserCredential credential);

    /** Of these accounts, the ones whose password sign-in is locked right now. */
    Set<Long> findPasswordLockedAccounts(Collection<Long> accountIds);

    /**
     * Count a password attempt against the account, BEFORE the password is compared: each count is atomic, so
     * attempts sent at the same moment each take their own place, and one past {@link #FAILURES_BEFORE_LOCK}
     * is refused without being compared. A right password then gives the run up with
     * {@link #clearPasswordFailures}; a wrong one on the {@link #FAILURES_BEFORE_LOCK}-th place calls
     * {@link #lockPassword}.
     *
     * @return the attempts in the run so far, this one included
     */
    long countPasswordAttempt(UserCredential credential);

    /**
     * Lock password sign-in for the account. Committed whatever the caller's transaction does: the wrong
     * password is reported by throwing, and a lock rolled back with it would never hold.
     *
     * @param failures the run that brought the lock on, for the log
     */
    void lockPassword(UserCredential credential, long failures);

    /** End the account's lock. The failure count is left to {@link #clearPasswordFailures}. */
    void clearPasswordLock(Long accountId);

    /** Forget the account's run of wrong passwords. */
    void clearPasswordFailures(Long accountId);

    /**
     * Count a password attempt for a sign-in that names no account with a password — a tenant code or a user
     * name nobody has, or an account that has no password yet — in the same window, with the same lock, as
     * {@link #countPasswordAttempt}, and at the same point. The countdown and the lock are part of the answer;
     * a sign-in that never counted down would confirm that nothing is there.
     *
     * @param loginKey the tenant code and user name as typed, in one string
     * @return the attempts in the run so far, this one included
     */
    long countUnknownAttempt(String loginKey);

    /** Lock such a sign-in, as {@link #lockPassword} locks a real one. */
    void lockUnknown(String loginKey);

    /** Whether {@link #lockUnknown} has locked this sign-in. */
    boolean isUnknownLocked(String loginKey);
}
