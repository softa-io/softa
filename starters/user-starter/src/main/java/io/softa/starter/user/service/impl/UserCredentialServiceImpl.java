package io.softa.starter.user.service.impl;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.context.ContextUtils;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.security.HashUtils;
import io.softa.framework.base.security.PasswordUtils;
import io.softa.framework.base.utils.LambdaUtils;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.service.CacheService;
import io.softa.framework.orm.service.impl.EntityServiceImpl;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserCredential;
import io.softa.starter.user.service.UserCredentialService;

/**
 * {@link UserCredentialService} — an account's password, stored and verified here.
 *
 * <p>The rows are tenant data, read and written before any session exists as often as inside one.
 * So nothing here leans on the caller's context: a read by account id looks across tenants (the id
 * names one account, in one tenant, by itself), and a write runs in the account's own tenant.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserCredentialServiceImpl extends EntityServiceImpl<UserCredential, Long>
        implements UserCredentialService {

    private static final String PASSWORD = LambdaUtils.getAttributeName(UserCredential::getPassword);
    private static final String PASSWORD_SALT = LambdaUtils.getAttributeName(UserCredential::getPasswordSalt);
    private static final String PASSWORD_LOCKED_UNTIL =
            LambdaUtils.getAttributeName(UserCredential::getPasswordLockedUntil);
    private static final String INITIAL_PASSWORD =
            LambdaUtils.getAttributeName(UserCredential::getInitialPassword);
    private static final String INITIAL_PASSWORD_EXPIRES_AT =
            LambdaUtils.getAttributeName(UserCredential::getInitialPasswordExpiresAt);

    private final CacheService cacheService;

    private static String failureKey(Long accountId) {
        return "login:pwd-failures:account:" + accountId;
    }

    /** A read or write by id, whatever tenant the caller is in: the id already names the one row. */
    private static <T> T acrossTenants(Supplier<T> action) {
        Context context = ContextHolder.cloneContext();
        context.setCrossTenant(true);
        context.setSkipPermissionCheck(true);
        return ContextHolder.callWith(context, action::get);
    }

    @Override
    public Optional<UserCredential> findByAccount(Long accountId) {
        if (accountId == null) {
            return Optional.empty();
        }
        return acrossTenants(() -> this.searchOne(new Filters().eq(UserCredential::getAccountId, accountId)));
    }

    @Override
    public boolean hasPassword(Long accountId) {
        return this.findByAccount(accountId)
                .map(credential -> StringUtils.isNotBlank(credential.getPassword()))
                .orElse(false);
    }

    @Override
    public boolean matchesPassword(UserCredential credential, String rawPassword) {
        String stored = credential == null ? null : credential.getPassword();
        String legacySalt = credential == null ? null : credential.getPasswordSalt();
        // An empty hash never matches, and PasswordUtils.matches takes as long to say so as a real
        // check does — see the interface for why that time is spent.
        if (!PasswordUtils.matches(rawPassword, stored, legacySalt)) {
            return false;
        }
        if (PasswordUtils.needsRehash(stored)) {
            this.rehash(credential, rawPassword);
        }
        return true;
    }

    /**
     * Store a password that has just verified against an older kind of hash again in the current one.
     * There is no other moment to do it: the password is known only while its owner is typing it.
     *
     * <p>Written only while the row still holds the hash that was verified. A row read before its
     * password was changed elsewhere would otherwise carry a hash of the OLD password back over the
     * new one. Losing that race costs nothing: the row is left as the other write left it.
     */
    private void rehash(UserCredential credential, String rawPassword) {
        if (credential.getId() == null) {
            return;
        }
        String upgraded = PasswordUtils.hash(rawPassword);
        Map<String, Object> fields = new HashMap<>();
        fields.put(PASSWORD, upgraded);
        // The salt is inside the new hash; the column only served the old scheme.
        fields.put(PASSWORD_SALT, null);
        Filters stillTheVerifiedHash = new Filters().eq(UserCredential::getId, credential.getId())
                .eq(UserCredential::getPassword, credential.getPassword());
        int updated = acrossTenants(() -> modelService.updateByFilter(modelName, stillTheVerifiedHash, fields));
        if (updated > 0) {
            credential.setPassword(upgraded);
            credential.setPasswordSalt(null);
        }
    }

    @Override
    @Transactional
    public void setPassword(UserAccount account, String rawPassword) {
        this.store(account, rawPassword, null);
    }

    @Override
    @Transactional
    public void setInitialPassword(UserAccount account, String rawPassword, LocalDateTime expiresAt) {
        if (expiresAt == null) {
            throw new BusinessException("An initial password needs an expiry.");
        }
        this.store(account, rawPassword, expiresAt);
    }

    /** {@code initialExpiresAt} is null for a password its owner chose, and set for an initial one. */
    private void store(UserAccount account, String rawPassword, LocalDateTime initialExpiresAt) {
        boolean initial = initialExpiresAt != null;
        // No tenant is no error: a deployment without tenants has none, and the model layer adds no
        // tenant condition there.
        if (account == null || account.getId() == null) {
            throw new BusinessException("Account not found.");
        }
        // Enforced HERE rather than at each call site: every way a person sets a password lands in
        // this method, and a rule each caller must remember is a rule one of them eventually will not.
        // An initial password is generated, not chosen, and is not held to the rules for a choice.
        if (!initial) {
            PasswordPolicy.validate(rawPassword);
        } else if (StringUtils.isBlank(rawPassword)) {
            throw new BusinessException("An initial password is required.");
        }
        String hash = PasswordUtils.hash(rawPassword);
        UserCredential existing = this.findByAccount(account.getId()).orElse(null);
        // In the account's own tenant, whoever is asking: a reset has no session, an administrator
        // setting an initial password is in the right tenant already.
        ContextUtils.inTenantContext(account.getTenantId(), () -> {
            if (existing == null) {
                UserCredential credential = new UserCredential();
                credential.setTenantId(account.getTenantId());
                credential.setAccountId(account.getId());
                credential.setPassword(hash);
                credential.setInitialPassword(initial);
                credential.setInitialPasswordExpiresAt(initialExpiresAt);
                this.createOne(credential);
                return;
            }
            // A new password ends the lock: the guesses were against the old one, and leaving the
            // lock standing would mean someone who reset theirs still cannot use it.
            Map<String, Object> fields = new HashMap<>();
            fields.put("id", existing.getId());
            fields.put(PASSWORD, hash);
            fields.put(PASSWORD_SALT, null);
            fields.put(PASSWORD_LOCKED_UNTIL, null);
            fields.put(INITIAL_PASSWORD, initial);
            fields.put(INITIAL_PASSWORD_EXPIRES_AT, initialExpiresAt);
            modelService.updateOne(modelName, fields);
        });
        this.clearPasswordFailures(account.getId());
    }

    @Override
    @Transactional
    public void clearPassword(Long accountId) {
        if (accountId == null) {
            return;
        }
        acrossTenants(() -> this.deleteByFilters(new Filters().eq(UserCredential::getAccountId, accountId)));
        this.clearPasswordFailures(accountId);
    }

    @Override
    public boolean isPasswordLocked(UserCredential credential) {
        return credential != null && credential.getPasswordLockedUntil() != null
                && credential.getPasswordLockedUntil().isAfter(LocalDateTime.now());
    }

    @Override
    public Set<Long> findPasswordLockedAccounts(Collection<Long> accountIds) {
        // The clock stays in isPasswordLocked rather than becoming a second
        // `password_locked_until > now()` in SQL here: two spellings of one rule eventually disagree,
        // and the rows are bounded by the page the caller is rendering.
        return this.accountsWhere(accountIds, this::isPasswordLocked);
    }

    @Override
    public Set<Long> findInitialPasswordAccounts(Collection<Long> accountIds) {
        return this.accountsWhere(accountIds, credential -> Boolean.TRUE.equals(credential.getInitialPassword())
                && StringUtils.isNotBlank(credential.getPassword()));
    }

    @Override
    public Set<Long> findInitialPasswordAccounts() {
        return stillInitial().stream()
                .map(UserCredential::getAccountId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
    }

    @Override
    public Set<Long> findExpiredInitialPasswordAccounts(Collection<Long> accountIds) {
        LocalDateTime now = LocalDateTime.now();
        return this.accountsWhere(accountIds, credential -> initialPasswordExpired(credential, now));
    }

    @Override
    public Set<Long> findExpiredInitialPasswordAccounts() {
        // The clock in Java, not a second `expires_at <= now()` in SQL: one spelling of the rule, which
        // the sign-in refusal reads too. The rows are the credentials still on an initial password.
        LocalDateTime now = LocalDateTime.now();
        return stillInitial().stream()
                .filter(credential -> initialPasswordExpired(credential, now))
                .map(UserCredential::getAccountId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
    }

    /**
     * Whether the credential holds an initial password past its expiry: refused at password sign-in, and
     * shown as Expired on the account list. One without an expiry — set before expiry existed — never is.
     */
    static boolean initialPasswordExpired(UserCredential credential, LocalDateTime now) {
        return credential != null && Boolean.TRUE.equals(credential.getInitialPassword())
                && StringUtils.isNotBlank(credential.getPassword())
                && credential.getInitialPasswordExpiresAt() != null
                && !credential.getInitialPasswordExpiresAt().isAfter(now);
    }

    /** The credentials still on a password an administrator set, in the tenants the caller's read reaches. */
    private List<UserCredential> stillInitial() {
        // The caller's own tenant reach is kept: asked from the account list, whose read is already
        // in the window it should be in. Only the grant on this model is waived, as for the badges.
        Context context = ContextHolder.cloneContext();
        context.setSkipPermissionCheck(true);
        Filters stillInitial = new Filters().eq(UserCredential::getInitialPassword, true)
                .isSet(UserCredential::getPassword);
        return ContextHolder.callWith(context, () -> this.searchList(stillInitial));
    }

    /** The roster's badges: asked by roles granted the account list and nothing on this model. */
    private Set<Long> accountsWhere(Collection<Long> accountIds, Predicate<UserCredential> test) {
        List<Long> ids = accountIds == null ? List.of()
                : accountIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Set.of();
        }
        return acrossTenants(() -> this.searchList(new Filters().in(UserCredential::getAccountId, ids))).stream()
                .filter(test)
                .map(UserCredential::getAccountId)
                .collect(Collectors.toSet());
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public long recordPasswordFailure(UserCredential credential) {
        if (credential == null || credential.getId() == null || credential.getAccountId() == null) {
            return 0;
        }
        Long failures = cacheService.increment(failureKey(credential.getAccountId()), LOCK_MINUTES * 60L);
        if (failures == null) {
            return 0;
        }
        if (failures < FAILURES_BEFORE_LOCK) {
            return failures;
        }
        LocalDateTime lockedUntil = LocalDateTime.now().plusMinutes(LOCK_MINUTES);
        credential.setPasswordLockedUntil(lockedUntil);
        // The lock alone: a row read before its password changed elsewhere must not write the old
        // hash back with it.
        this.updateLock(credential.getId(), lockedUntil);
        // Counter cleared with the lock, so the next window starts fresh when it expires — otherwise
        // one wrong password after unlocking would immediately re-lock.
        this.clearPasswordFailures(credential.getAccountId());
        log.warn("Password login locked for {} minutes after {} consecutive failures (account {}).",
                LOCK_MINUTES, failures, credential.getAccountId());
        return failures;
    }

    @Override
    public void clearPasswordLock(Long accountId) {
        this.findByAccount(accountId)
                .filter(credential -> credential.getPasswordLockedUntil() != null)
                .ifPresent(credential -> this.updateLock(credential.getId(), null));
    }

    private void updateLock(Long credentialId, LocalDateTime lockedUntil) {
        // HashMap rather than Map.of: the value is null when the lock is cleared.
        Map<String, Object> fields = new HashMap<>();
        fields.put("id", credentialId);
        fields.put(PASSWORD_LOCKED_UNTIL, lockedUntil);
        acrossTenants(() -> modelService.updateOne(modelName, fields));
    }

    @Override
    public void clearPasswordFailures(Long accountId) {
        if (accountId != null) {
            cacheService.clear(failureKey(accountId));
        }
    }

    /*
     * What remains distinguishable BY DESIGN between a sign-in that names an account with a password
     * and one that does not, once the messages, counts and clocks agree:
     *
     *  - The storage medium. The real lock is persisted on the credential row so a cache flush cannot
     *    unlock it; this one lives only in the cache. A flush therefore frees these and not real ones
     *    — observable only by whoever can cause the flush.
     *  - Timing. Both branches look the tenant and the account up and spend one password hash (the
     *    hash is slow on purpose, ~70 ms; matchesPassword(null, …) spends it for nobody). What is left
     *    is that the real branch writes a row on the tenth failure and this one saves a cache key:
     *    sub-millisecond, below what the network jitter of an anonymous form exposes.
     */
    @Override
    public long recordUnknownFailure(String loginKey) {
        if (StringUtils.isBlank(loginKey)) {
            return 0;
        }
        // Same window as the real counter, so the two branches age identically.
        String digest = unknownDigest(loginKey);
        Long failures = cacheService.increment(unknownFailureKey(digest), LOCK_MINUTES * 60L);
        if (failures == null) {
            return 0;
        }
        if (failures >= FAILURES_BEFORE_LOCK) {
            // Mirror recordPasswordFailure exactly: a lock that runs LOCK_MINUTES from THIS failure,
            // and a counter reset so the next window starts fresh. Letting the counter stand in for
            // the lock does not work — its TTL runs from the first failure, the real lock from the
            // tenth, and between those two expiries the branches give different answers.
            cacheService.save(unknownLockKey(digest), "1", LOCK_MINUTES * 60);
            cacheService.clear(unknownFailureKey(digest));
        }
        return failures;
    }

    @Override
    public boolean isUnknownLocked(String loginKey) {
        return StringUtils.isNotBlank(loginKey) && cacheService.hasKey(unknownLockKey(unknownDigest(loginKey)));
    }

    private static String unknownFailureKey(String digest) {
        return "login:pwd-failures:unknown:" + digest;
    }

    private static String unknownLockKey(String digest) {
        return "login:pwd-lock:unknown:" + digest;
    }

    private static String unknownDigest(String loginKey) {
        // Hashed rather than stored: the key would otherwise be a list of everything ever guessed at
        // the login form.
        return HashUtils.sha256Hex(loginKey);
    }
}
