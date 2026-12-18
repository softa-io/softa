package io.softa.starter.user.service.impl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.framework.web.session.SessionStore;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Inside a transaction, sessions end once it commits: ended before, they could be opened again while
 * the old password or binding still holds, and a rollback would have signed people out for nothing.
 */
class UserSessionServiceAfterCommitTest {

    private final SessionStore store = mock(SessionStore.class);
    private final UserSessionServiceImpl service = new UserSessionServiceImpl();

    UserSessionServiceAfterCommitTest() {
        ReflectionTestUtils.setField(service, "sessionStore", store);
    }

    @AfterEach
    void clear() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private static void commit() {
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
    }

    @Test
    void outsideATransaction_sessionsEndAtOnce() {
        service.revokeAccount(100L, SessionRevokeReason.ORG_UNAVAILABLE);

        verify(store).revokeAccount(100L, null, SessionRevokeReason.ORG_UNAVAILABLE);
    }

    @Test
    void insideATransaction_sessionsEndOnlyOnCommit() {
        TransactionSynchronizationManager.initSynchronization();

        service.revokeAccount(100L, SessionRevokeReason.UNBOUND);
        service.revokeAccount(200L, "keep", SessionRevokeReason.PASSWORD_RESET);
        verify(store, never()).revokeAccount(any(), any(), any());

        commit();
        verify(store).revokeAccount(100L, null, SessionRevokeReason.UNBOUND);
        verify(store).revokeAccount(200L, "keep", SessionRevokeReason.PASSWORD_RESET);
    }

    @Test
    void aFailureAfterCommit_isLogged_notThrownIntoTheCommit() {
        TransactionSynchronizationManager.initSynchronization();
        doThrow(new IllegalStateException("redis down")).when(store).revokeAccount(any(), isNull(), any());
        service.revokeAccount(100L, SessionRevokeReason.ORG_UNAVAILABLE);

        assertThatCode(UserSessionServiceAfterCommitTest::commit).doesNotThrowAnyException();
    }
}
