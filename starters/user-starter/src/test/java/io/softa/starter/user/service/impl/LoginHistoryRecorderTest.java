package io.softa.starter.user.service.impl;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.web.session.SessionRecord;
import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.framework.web.session.SessionRevokedEvent;
import io.softa.starter.user.entity.UserLoginHistory;
import io.softa.starter.user.enums.LoginChannel;
import io.softa.starter.user.enums.LoginDeviceType;
import io.softa.starter.user.enums.LoginEvent;
import io.softa.starter.user.enums.LoginMethod;
import io.softa.starter.user.enums.LoginStatus;
import io.softa.starter.user.service.UserLoginHistoryService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

/**
 * One event, one row: filed under the account and the tenant it is about, and under nobody when
 * the attempt named no account. Nothing is copied into the person's other tenants.
 */
class LoginHistoryRecorderTest {

    private final UserLoginHistoryService historyService = mock(UserLoginHistoryService.class);
    private final LoginHistoryRecorder recorder = new LoginHistoryRecorder();
    private final List<UserLoginHistory> rows = new ArrayList<>();
    /** The tenant each row was written in; null for a cross-tenant write. */
    private final List<Long> writtenIn = new ArrayList<>();

    LoginHistoryRecorderTest() {
        ReflectionTestUtils.setField(recorder, "historyService", historyService);
        doAnswer(inv -> {
            rows.add(inv.getArgument(0));
            Context context = ContextHolder.getContext();
            writtenIn.add(context.isCrossTenant() ? null : context.getTenantId());
            return null;
        }).when(historyService).record(any(UserLoginHistory.class));
    }

    @AfterEach
    void tearDown() {
        ClientRequests.clear();
    }

    @Test
    void aSignIn_isOneRow_inTheAccountsOwnTenant() {
        recorder.record(LoginEvent.LOGIN_SUCCESS, 100L, 1L, LoginChannel.MOBILE, LoginMethod.SMS_CODE, null);

        assertThat(rows).hasSize(1);
        UserLoginHistory row = rows.getFirst();
        assertThat(row.getUserId()).isEqualTo(100L);
        assertThat(row.getTenantId()).isEqualTo(1L);
        assertThat(row.getStatus()).isEqualTo(LoginStatus.SUCCESS);
        assertThat(row.getLoginMethod()).isEqualTo(LoginMethod.SMS_CODE);
        assertThat(row.getLoginDeviceType()).isEqualTo(LoginDeviceType.WEB_BROWSER);
        assertThat(writtenIn).containsExactly(1L);
    }

    @Test
    void aFailureThatNamedNoAccount_isThePlatformsRow() {
        recorder.record(LoginEvent.LOGIN_FAILED, null, null, LoginChannel.EMAIL, LoginMethod.EMAIL_CODE,
                "CODE_INCORRECT");

        UserLoginHistory row = rows.getFirst();
        assertThat(row.getUserId()).isNull();
        assertThat(row.getTenantId()).isNull();
        assertThat(row.getStatus()).isEqualTo(LoginStatus.INVALID);
        assertThat(row.getFailureReason()).isEqualTo("CODE_INCORRECT");
        assertThat(writtenIn).containsExactly((Long) null);
    }

    @Test
    void theRowIsWrittenInItsOwnTenant_whateverTenantTheCallerIsIn() {
        Context elsewhere = new Context();
        elsewhere.setTenantId(9L);

        ContextHolder.runWith(elsewhere,
                () -> recorder.record(LoginEvent.LOCKED, 100L, 1L, null, LoginMethod.PASSWORD, null));

        assertThat(writtenIn).containsExactly(1L);
    }

    @Test
    void aSwitch_isFiledUnderTheAccountArrivedAt_andNamesTheOneLeft() {
        ClientRequests.fromApp();

        recorder.recordSwitch(100L, 200L, 2L);

        UserLoginHistory row = rows.getFirst();
        assertThat(row.getEvent()).isEqualTo(LoginEvent.TENANT_SWITCHED);
        assertThat(row.getUserId()).isEqualTo(200L);
        assertThat(row.getFromAccountId()).isEqualTo(100L);
        assertThat(row.getLoginDeviceType()).isEqualTo(LoginDeviceType.MOBILE_APP);
        assertThat(writtenIn).containsExactly(2L);
    }

    @Test
    void anEndedSession_isRecordedFromTheSession_notFromWhoeverEndedIt() {
        SessionRecord session = new SessionRecord(100L, 1L, "PASSWORD", null, "android", "2.0.0", "Pixel", "15",
                LocalDateTime.now());

        recorder.onSessionRevoked(new SessionRevokedEvent("sid", session, SessionRevokeReason.PASSWORD_RESET));
        recorder.onSessionRevoked(new SessionRevokedEvent("sid", session, SessionRevokeReason.SWITCHED_TENANT));

        // The switch writes its own row; the revocation it causes writes none.
        assertThat(rows).hasSize(1);
        UserLoginHistory row = rows.getFirst();
        assertThat(row.getEvent()).isEqualTo(LoginEvent.KICKED);
        assertThat(row.getFailureReason()).isEqualTo("Password reset");
        assertThat(row.getPlatform()).isEqualTo("android");
        assertThat(row.getUserId()).isEqualTo(100L);
    }

    @Test
    void anAdministratorSignOut_notesWhichActionItWas() {
        SessionRecord session = new SessionRecord(100L, 1L, "PASSWORD", null, "android", "2.0.0", "Pixel", "15",
                LocalDateTime.now());

        recorder.onSessionRevoked(new SessionRevokedEvent("sid", session, SessionRevokeReason.RESET_USER));
        recorder.onSessionRevoked(new SessionRevokedEvent("sid", session, SessionRevokeReason.UNBOUND));

        assertThat(rows).extracting(UserLoginHistory::getEvent)
                .containsExactly(LoginEvent.RESET_USER, LoginEvent.RESET_USER);
        assertThat(rows).extracting(UserLoginHistory::getFailureReason)
                .containsExactly("Login contacts updated", "Unbound by administrator");
    }

    @Test
    void aRowThatCannotBeWritten_neverFailsTheSignIn() {
        doThrow(new IllegalStateException("db down")).when(historyService).record(any(UserLoginHistory.class));

        assertThatCode(() -> recorder.record(LoginEvent.LOGIN_SUCCESS, 100L, 1L, null, LoginMethod.PASSWORD, null))
                .doesNotThrowAnyException();
    }
}
