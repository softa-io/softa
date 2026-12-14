package io.softa.starter.user.service;

import java.time.LocalDateTime;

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
     * one; and marks the password as no longer an initial one.
     */
    void setPassword(UserAccount account, String rawPassword);

    /**
     * Store a password generated for the account on an administrator's request. Like
     * {@link #setPassword}, except that it is marked initial — signing in with it leads to setting
     * one's own first — and that the strength rules are not applied: they are rules for a password a
     * person chooses, and this one is generated. It stops working for password sign-in at
     * {@code expiresAt}.
     */
    void setInitialPassword(UserAccount account, String rawPassword, LocalDateTime expiresAt);

    /**
     * Remove the account's password, lock and failure count: the account is closed, reopened for a
     * re-hire, or handed back to be joined again. It signs in with a verification code until a new
     * password is set.
     */
    void clearPassword(Long accountId);

    /** Whether password sign-in with this credential is locked right now. */
    boolean isPasswordLocked(UserCredential credential);

    /** Of these accounts, the ones whose password sign-in is locked right now. */
    Set<Long> findPasswordLockedAccounts(Collection<Long> accountIds);

    /** Of these accounts, the ones still on a password an administrator set. */
    Set<Long> findInitialPasswordAccounts(Collection<Long> accountIds);

    /**
     * Every account still on a password an administrator set, in the tenants the caller's read
     * reaches now — its own, or all of them inside a cross-tenant window. For the account list's
     * filter on that mark, which is not a column of the account.
     */
    Set<Long> findInitialPasswordAccounts();

    /** Of these accounts, the ones still on an initial password that has expired. */
    Set<Long> findExpiredInitialPasswordAccounts(Collection<Long> accountIds);

    /**
     * Every account still on an initial password that has expired, in the tenants the caller's read
     * reaches now. For the account list's filter on that mark, as {@link #findInitialPasswordAccounts()}.
     */
    Set<Long> findExpiredInitialPasswordAccounts();

    /**
     * Count a wrong password against the account, and lock it on the {@link #FAILURES_BEFORE_LOCK}-th
     * in a row. Committed whatever the caller's transaction does: the wrong password is reported by
     * throwing, and a lock rolled back with it would never hold.
     *
     * @return the consecutive failures so far, this one included
     */
    long recordPasswordFailure(UserCredential credential);

    /** End the account's lock. The failure count is left to {@link #clearPasswordFailures}. */
    void clearPasswordLock(Long accountId);

    /** Forget the account's run of wrong passwords. */
    void clearPasswordFailures(Long accountId);

    /**
     * Count a wrong password for a sign-in that names no account with a password — a tenant code or a
     * user name nobody has, or an account that has no password yet — in the same window, with the same
     * lock, as a real one. The countdown and the lock are part of the answer; a sign-in that never
     * counted down would confirm that nothing is there.
     *
     * @param loginKey the tenant code and user name as typed, in one string
     * @return the consecutive failures so far, this one included
     */
    long recordUnknownFailure(String loginKey);

    /** Whether {@link #recordUnknownFailure} has locked this sign-in. */
    boolean isUnknownLocked(String loginKey);
}
