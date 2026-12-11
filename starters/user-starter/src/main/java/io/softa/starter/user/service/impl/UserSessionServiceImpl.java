package io.softa.starter.user.service.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import org.apache.commons.lang3.math.NumberUtils;

import io.softa.framework.orm.service.CacheService;
import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.framework.web.session.SessionStore;
import io.softa.starter.user.service.UserAccountService;
import io.softa.starter.user.service.UserSessionService;
import java.util.Optional;
import io.softa.framework.web.session.SessionRecord;

/**
 * Ends sessions for the account flows. Inside a transaction the sessions are ended once it commits:
 * ended before, they could be opened again in the moments the old password or binding still holds,
 * and a change that then rolled back would have signed people out for nothing.
 */
@Slf4j
@Service
public class UserSessionServiceImpl implements UserSessionService {

    /**
     * How long a person-wide revocation is remembered for the sign-in tokens it voids: longer than
     * any such token lives, so none issued before it can outlast the mark.
     */
    static final int CREDENTIAL_MARK_TTL_SECONDS = 15 * 60;

    @Autowired
    private SessionStore sessionStore;

    @Autowired
    private CacheService cacheService;

    /** @Lazy: the account service ends sessions through this one (Reset User, unbind). */
    @Autowired
    @Lazy
    private UserAccountService accountService;

    @Override
    public String currentSessionId() {
        if (!(RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes)) {
            return null;
        }
        return SessionStore.sessionIdOf(attributes.getRequest());
    }

    @Override
    public Optional<SessionRecord> currentSession() {
        String sessionId = this.currentSessionId();
        return sessionId == null ? Optional.empty() : sessionStore.peek(sessionId);
    }

    @Override
    public void proveCurrent(String identifier) {
        String sessionId = this.currentSessionId();
        if (sessionId != null && identifier != null) {
            sessionStore.prove(sessionId, identifier);
        }
    }

    @Override
    public int revokeAccount(Long accountId, SessionRevokeReason reason) {
        return afterCommit(() -> sessionStore.revokeAccount(accountId, null, reason));
    }

    @Override
    public int revokeAccount(Long accountId, String keepSessionId, SessionRevokeReason reason) {
        if (accountId == null) {
            return 0;
        }
        // Marked now, so a sign-in step racing this change is refused, and again after the commit, so
        // the mark covers the whole time a token issued before the change could still be spent.
        this.markCredentialsChanged(accountId);
        return afterCommit(() -> {
            this.markCredentialsChanged(accountId);
            return sessionStore.revokeAccount(accountId, keepSessionId, reason);
        });
    }

    @Override
    @Deprecated
    public int revokePerson(Long profileId, String keepSessionId, SessionRevokeReason reason) {
        if (profileId == null) {
            return 0;
        }
        java.util.List<Long> accountIds = accountService.listAccountIdsOf(profileId);
        accountIds.forEach(this::markCredentialsChanged);
        return afterCommit(() -> {
            accountIds.forEach(this::markCredentialsChanged);
            return sessionStore.revokeAccounts(accountIds, keepSessionId, reason);
        });
    }

    private void markCredentialsChanged(Long accountId) {
        cacheService.save(credentialMarkKey(accountId), String.valueOf(System.currentTimeMillis()),
                CREDENTIAL_MARK_TTL_SECONDS);
    }

    /**
     * Run a revocation now outside a transaction, or once the current one commits — then returning
     * 0, the count being unknown yet. A failure after commit is logged: the change it follows took
     * effect, and its caller has already been told so.
     */
    static int afterCommit(java.util.function.IntSupplier revoke) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return revoke.getAsInt();
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    revoke.getAsInt();
                } catch (RuntimeException e) {
                    log.error("Sessions not revoked after commit: {}", e.getMessage());
                }
            }
        });
        return 0;
    }

    @Override
    public boolean credentialsChangedSince(Long accountId, long issuedAtMillis) {
        if (accountId == null) {
            return false;
        }
        long changedAt = NumberUtils.toLong(cacheService.get(credentialMarkKey(accountId)), -1L);
        return changedAt >= issuedAtMillis;
    }

    private static String credentialMarkKey(Long accountId) {
        return "login:credentials-changed:account:" + accountId;
    }
}
