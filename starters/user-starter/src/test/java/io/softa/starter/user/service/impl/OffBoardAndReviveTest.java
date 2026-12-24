package io.softa.starter.user.service.impl;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.starter.user.dto.WorkContacts;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserRoleRel;
import io.softa.starter.user.entity.UserSecurityLog;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.SecurityAction;
import io.softa.starter.user.service.UserCredentialService;
import io.softa.starter.user.service.UserInvitationService;
import io.softa.starter.user.service.UserRoleRelService;
import io.softa.starter.user.service.UserSecurityLogService;
import io.softa.starter.user.service.UserSessionService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Off-boarding and re-hire — the two ends of one account's life.
 *
 * <p>A closed account is reopened two ways, and they must not be confused. Undoing the termination
 * gives it back as it was, so closing keeps the password, the roles and the status it had. A re-hire
 * REUSES the row for an invitation to be accepted, so it clears them. Either way closing lets go of
 * the email and the mobile, which the tenant gives to whoever it hires next.
 */
class OffBoardAndReviveTest {

    private static final Long ACME = 2L;
    private static final Long ACCOUNT = 100L;
    private static final String EMAIL = "alice@acme.com";
    private static final String MOBILE = "+8613800138000";

    private final UserAccountServiceImpl accountService = spy(new UserAccountServiceImpl());
    private final AccountRows accounts = AccountRows.behind(accountService);
    private final UserSecurityLogService securityLog = AccountServiceTestSupport.quiet(accountService);
    private final UserRoleRelService roleRelService = mock(UserRoleRelService.class);
    private final UserCredentialService credentialService;
    private final UserSessionService sessionService;
    private final UserInvitationService invitationService;

    OffBoardAndReviveTest() {
        ReflectionTestUtils.setField(accountService, "roleRelService", roleRelService);
        credentialService = (UserCredentialService) ReflectionTestUtils.getField(accountService, "credentialService");
        sessionService = (UserSessionService) ReflectionTestUtils.getField(accountService, "sessionService");
        invitationService = (UserInvitationService) ReflectionTestUtils.getField(accountService, "invitationService");
    }

    private UserAccount active() {
        return accounts.add(ACCOUNT, ACME, AccountStatus.ACTIVE, account -> {
            account.setUsername("E001");
            account.setPreferredName("Alice");
            account.setEmail(EMAIL);
            account.setMobile(MOBILE);
            account.setActivationTime(LocalDateTime.now());
        });
    }

    private UserAccount closed() {
        return accounts.add(ACCOUNT, ACME, AccountStatus.DEACTIVATED, account -> {
            account.setUsername("E001");
            account.setPreferredName("Alice");
            account.setPreviousEmail(EMAIL);
            account.setPreviousMobile(MOBILE);
            account.setActivationTime(LocalDateTime.now());
        });
    }

    // ── off-boarding ─────────────────────────────────────────────────

    @Test
    void offBoarding_closesTheAccount_andMovesItsEmailAndMobileAside() {
        UserAccount account = active();

        accountService.offBoard(ACCOUNT);

        assertThat(account.getStatus()).isEqualTo(AccountStatus.DEACTIVATED);
        // Neither holds anything any more: the next hire may be given the mailbox or the number,
        // and a code asked for with either no longer finds this account.
        assertThat(account.getEmail()).isNull();
        assertThat(account.getMobile()).isNull();
        // What the account list shows for a closed account, and what a re-hire falls back on.
        assertThat(account.getPreviousEmail()).isEqualTo(EMAIL);
        assertThat(account.getPreviousMobile()).isEqualTo(MOBILE);
        // The user name stays: it is the employee record's.
        assertThat(account.getUsername()).isEqualTo("E001");
        // Written with nulls kept — the default overload would drop the cleared columns.
        verify(accountService).updateOne(account, false);
    }

    @Test
    void offBoarding_keepsThePasswordAndTheRoles_butNotTheLock() {
        UserAccount account = active();
        account.setRoles(List.of(9L));

        accountService.offBoard(ACCOUNT);

        // Closed, it can be entered with neither; kept, a termination undone gives them back.
        verify(credentialService, never()).clearPassword(any());
        verify(roleRelService, never()).deleteByFilters(any(Filters.class));
        assertThat(account.getRoles()).containsExactly(9L);
        verify(credentialService).clearPasswordLock(ACCOUNT);
        verify(credentialService).clearPasswordFailures(ACCOUNT);
    }

    @Test
    void offBoarding_keepsTheStatusItHad_onTheAccountItself() {
        UserAccount account = active();
        account.setStatus(AccountStatus.FROZEN);

        accountService.offBoard(ACCOUNT);

        // In the same write as the close: the security log may fail without failing it.
        assertThat(account.getClosedStatus()).isEqualTo(AccountStatus.FROZEN);
    }

    @Test
    void offBoarding_aConsultant_clearsThePasswordAndTheRoles() {
        // Authorizing them again reopens the row with no step that would.
        UserAccount account = active();
        account.setConsultantId(77L);
        account.setRoles(List.of(9L));

        accountService.offBoard(ACCOUNT);

        verify(credentialService).clearPassword(ACCOUNT);
        verify(roleRelService).deleteByFilters(any(Filters.class));
        assertThat(account.getRoles()).isEmpty();
    }

    @Test
    void offBoarding_revokesLinks_andEndsEverySession() {
        active();

        accountService.offBoard(ACCOUNT);

        verify(invitationService).revokeOutstandingLinks(ACCOUNT);
        verify(sessionService).revokeAccount(ACCOUNT, SessionRevokeReason.ORG_UNAVAILABLE);
    }

    @Test
    void offBoarding_keepsTheOldEmailInTheSecurityLog_masked() {
        active();

        accountService.offBoard(ACCOUNT);

        ArgumentCaptor<UserSecurityLog> rows = ArgumentCaptor.forClass(UserSecurityLog.class);
        verify(securityLog, atLeastOnce()).record(rows.capture());
        UserSecurityLog cleared = rows.getAllValues().stream()
                .filter(row -> row.getAction() == SecurityAction.ENTERPRISE_EMAIL_CHANGED).findFirst().orElseThrow();
        assertThat(cleared.getOldValue()).isNotEqualTo(EMAIL).contains("@acme.com");
        assertThat(cleared.getReason()).isEqualTo("Deactivated");
    }

    @Test
    void offBoarding_isIdempotent() {
        UserAccount account = closed();

        accountService.offBoard(ACCOUNT);

        // An HR workflow may fire twice; the second time changes nothing — above all it does not
        // overwrite what the account closed with by the nulls it holds now.
        assertThat(account.getPreviousEmail()).isEqualTo(EMAIL);
        assertThat(account.getPreviousMobile()).isEqualTo(MOBILE);
        verify(accountService, never()).updateOne(any(UserAccount.class), anyBoolean());
        verify(credentialService, never()).clearPassword(any());
    }

    // ── the last administrator leaving ───────────────────────────────

    private List<String> warningsOfOffBoarding(boolean anotherHolder) {
        UserAccount account = active();
        UserRoleRel admin = new UserRoleRel();
        admin.setRoleId(500L);
        when(roleRelService.searchList(any(Filters.class))).thenReturn(List.of(admin));
        // Asked without the closed accounts left out, this one would still count as a holder.
        when(roleRelService.exist(any(Filters.class))).thenAnswer(call ->
                anotherHolder || !call.getArgument(0).toString().contains("userId.status"));
        Logger logger = (Logger) LoggerFactory.getLogger(UserAccountServiceImpl.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            accountService.offBoard(ACCOUNT);
        } finally {
            logger.detachAppender(appender);
        }
        assertThat(account.getStatus()).isEqualTo(AccountStatus.DEACTIVATED);
        return appender.list.stream().filter(event -> event.getLevel() == Level.WARN)
                .map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    void offBoarding_theLastAdministrator_closesTheAccount_andWarns() {
        assertThat(warningsOfOffBoarding(false)).singleElement().asString()
                .contains("last holder of administrator role 500", "tenant " + ACME);
    }

    @Test
    void offBoarding_anAdministratorAmongOthers_saysNothing() {
        assertThat(warningsOfOffBoarding(true)).isEmpty();
    }

    // ── undoing a termination ────────────────────────────────────────

    private UserAccount closedWith(AccountStatus status) {
        UserAccount account = closed();
        account.setClosedStatus(status);
        account.setRoles(List.of(9L));
        return account;
    }

    @Test
    void undone_theAccountIsAsItWas() {
        UserAccount account = active();
        account.setRoles(List.of(9L));
        LocalDateTime joined = account.getActivationTime();

        accountService.offBoard(ACCOUNT);
        assertThat(accountService.reinstate(ACCOUNT)).isTrue();

        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(account.getEmail()).isEqualTo(EMAIL);
        assertThat(account.getMobile()).isEqualTo(MOBILE);
        assertThat(account.getUsername()).isEqualTo("E001");
        assertThat(account.getActivationTime()).isEqualTo(joined);
        assertThat(account.getRoles()).containsExactly(9L);
        assertThat(account.getPreviousEmail()).isNull();
        assertThat(account.getPreviousMobile()).isNull();
        assertThat(account.getClosedStatus()).isNull();
        verify(credentialService, never()).clearPassword(any());
        verify(roleRelService, never()).deleteByFilters(any(Filters.class));
    }

    @Test
    void undone_aFrozenAccount_staysFrozen() {
        UserAccount account = closedWith(AccountStatus.FROZEN);

        accountService.reinstate(ACCOUNT);

        assertThat(account.getStatus()).isEqualTo(AccountStatus.FROZEN);
    }

    @ParameterizedTest
    @EnumSource(value = AccountStatus.class, names = {"PENDING", "INVITED"})
    void undone_anAccountNobodyJoined_awaitsAnInvitation(AccountStatus before) {
        UserAccount account = closedWith(before);

        accountService.reinstate(ACCOUNT);

        // An invited one too: closing revoked its link.
        assertThat(account.getStatus()).isEqualTo(AccountStatus.PENDING);
        assertThat(account.getRoles()).containsExactly(9L);
    }

    @Test
    void undone_anAccountClosedBeforeItsStatusWasKept_doesNotOpenByItself() {
        // Joined once, as its activation says — but perhaps frozen when it closed.
        UserAccount account = closedWith(null);

        assertThat(accountService.reinstate(ACCOUNT)).isTrue();

        assertThat(account.getStatus()).isEqualTo(AccountStatus.PENDING);
        assertThat(account.getActivationTime()).isNull();
        assertThat(account.getEmail()).isEqualTo(EMAIL);
        verify(credentialService).clearPassword(ACCOUNT);
    }

    @Test
    void undone_aContactAnotherAccountTook_staysTheirs_andTheOtherComesBack() {
        UserAccount account = closedWith(AccountStatus.ACTIVE);
        accounts.add(200L, ACME, AccountStatus.ACTIVE, other -> other.setMobile(MOBILE));

        assertThat(accountService.reinstate(ACCOUNT)).isTrue();

        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(account.getMobile()).isNull();
        assertThat(account.getEmail()).isEqualTo(EMAIL);
        // Not kept for another time: a later close without a mobile would otherwise restore this one.
        assertThat(account.getPreviousMobile()).isNull();
    }

    @Test
    void undone_aMobileNoCodeCanBeSentTo_isLeftBehind_ratherThanRefusingTheWrite() {
        UserAccount account = closedWith(AccountStatus.ACTIVE);
        account.setPreviousMobile("13800138000");

        assertThat(accountService.reinstate(ACCOUNT)).isTrue();

        assertThat(account.getMobile()).isNull();
        assertThat(account.getEmail()).isEqualTo(EMAIL);
        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
    }

    @Test
    void undone_aJoinedAccountNothingReaches_awaitsAnInvitation_unlessItSignsInWithAPassword() {
        UserAccount account = closedWith(AccountStatus.ACTIVE);
        accounts.add(200L, ACME, AccountStatus.ACTIVE, other -> {
            other.setMobile(MOBILE);
            other.setEmail(EMAIL);
        });

        assertThat(accountService.reinstate(ACCOUNT)).isTrue();

        // Active with no contact and no password, nobody could enter it and nothing would say so.
        assertThat(account.getStatus()).isEqualTo(AccountStatus.PENDING);
        assertThat(account.getActivationTime()).isNull();

        account.setStatus(AccountStatus.DEACTIVATED);
        account.setClosedStatus(AccountStatus.ACTIVE);
        when(credentialService.hasPassword(ACCOUNT)).thenReturn(true);

        accountService.reinstate(ACCOUNT);

        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
    }

    @Test
    void undone_anAccountAwaitingAnInvitation_takesTheContactsOnTheEmployeeRecord() {
        UserAccount account = closedWith(AccountStatus.PENDING);
        doReturn(new WorkContacts("alice.w@acme.com", null)).when(accountService).archiveWorkContacts(ACCOUNT);
        doReturn("+6591234567").when(accountService).archivePersonalMobile(ACCOUNT);

        accountService.reinstate(ACCOUNT);

        assertThat(account.getEmail()).isEqualTo("alice.w@acme.com");
        assertThat(account.getMobile()).isEqualTo("+6591234567");
    }

    @Test
    void undone_aJoinedAccount_keepsItsOwnContacts_whateverTheEmployeeRecordSays() {
        UserAccount account = closedWith(AccountStatus.ACTIVE);
        doReturn(new WorkContacts("alice.w@acme.com", null)).when(accountService).archiveWorkContacts(ACCOUNT);
        doReturn("+6591234567").when(accountService).archivePersonalMobile(ACCOUNT);

        accountService.reinstate(ACCOUNT);

        // They are what its holder signs in with.
        assertThat(account.getEmail()).isEqualTo(EMAIL);
        assertThat(account.getMobile()).isEqualTo(MOBILE);
    }

    @Test
    void undone_aContactInAnotherTenant_isNoObstacle() {
        UserAccount account = closedWith(AccountStatus.ACTIVE);
        accounts.add(200L, 3L, AccountStatus.ACTIVE, other -> other.setMobile(MOBILE));

        accountService.reinstate(ACCOUNT);

        assertThat(account.getMobile()).isEqualTo(MOBILE);
    }

    @Test
    void undone_isLoggedOnceWritten_andNotWhenTheWriteFails() {
        closedWith(AccountStatus.ACTIVE);
        doThrow(new IllegalStateException("refused")).doReturn(true)
                .when(accountService).updateOne(any(UserAccount.class), anyBoolean());

        assertThatThrownBy(() -> accountService.reinstate(ACCOUNT)).isInstanceOf(IllegalStateException.class);
        verify(securityLog, never()).record(any());
    }

    @Test
    void undone_theSecurityLogSaysWhatItReturnedTo() {
        closedWith(AccountStatus.ACTIVE);

        accountService.reinstate(ACCOUNT);

        ArgumentCaptor<UserSecurityLog> rows = ArgumentCaptor.forClass(UserSecurityLog.class);
        verify(securityLog, atLeastOnce()).record(rows.capture());
        UserSecurityLog back = rows.getAllValues().stream()
                .filter(row -> row.getAction() == SecurityAction.STATUS_CHANGED).findFirst().orElseThrow();
        assertThat(back.getOldValue()).isEqualTo("DEACTIVATED");
        assertThat(back.getNewValue()).isEqualTo("ACTIVE");
        assertThat(back.getReason()).isEqualTo(UserAccountServiceImpl.REINSTATED);
    }

    @Test
    void undoing_leavesAnOpenAccountAlone_andRefusesAConsultants() {
        UserAccount account = active();
        assertThat(accountService.reinstate(ACCOUNT)).isFalse();
        assertThat(accountService.reinstate(null)).isFalse();
        verify(accountService, never()).updateOne(any(UserAccount.class), anyBoolean());

        account.setStatus(AccountStatus.DEACTIVATED);
        account.setConsultantId(77L);
        assertThatThrownBy(() -> accountService.reinstate(ACCOUNT))
                .isInstanceOf(BusinessException.class).hasMessageContaining("authorizing the consultant again");
    }

    // ── re-hire ──────────────────────────────────────────────────────

    @Test
    void reHiring_reopensTheAccountAsPending_withWhatItClosedWith_whenThereIsNoEmployeeRecord() {
        UserAccount account = closed();

        accountService.rehire(ACCOUNT);

        assertThat(account.getStatus()).isEqualTo(AccountStatus.PENDING);
        assertThat(account.getEmail()).isEqualTo(EMAIL);
        assertThat(account.getMobile()).isEqualTo(MOBILE);
        assertThat(account.getPreviousEmail()).isNull();
        assertThat(account.getPreviousMobile()).isNull();
        // The previous stint's activation is gone: they accept a new invitation.
        assertThat(account.getActivationTime()).isNull();
        // And this stint starts now: the earlier one's invitations are told apart by it.
        assertThat(account.getReopenedTime()).isNotNull();
        // Its user name and its name are still the employee record's.
        assertThat(account.getUsername()).isEqualTo("E001");
        assertThat(account.getPreferredName()).isEqualTo("Alice");
        verify(accountService).updateOne(account, false);
    }

    @Test
    void reHiring_takesTheContactsOnTheEmployeeRecord_overWhatTheAccountClosedWith() {
        UserAccount account = closed();
        doReturn(new WorkContacts("alice.w@acme.com", null)).when(accountService).archiveWorkContacts(ACCOUNT);
        doReturn("+6591234567").when(accountService).archivePersonalMobile(ACCOUNT);

        accountService.rehire(ACCOUNT);

        assertThat(account.getEmail()).isEqualTo("alice.w@acme.com");
        assertThat(account.getMobile()).isEqualTo("+6591234567");
    }

    @Test
    void reHiring_leavesNothingOfThePreviousStint_toSignInWithOrToHold() {
        UserAccount account = closedWith(AccountStatus.ACTIVE);

        accountService.rehire(ACCOUNT);

        verify(credentialService).clearPassword(ACCOUNT);
        verify(roleRelService).deleteByFilters(any(Filters.class));
        verify(sessionService).revokeAccount(ACCOUNT, SessionRevokeReason.ORG_UNAVAILABLE);
        assertThat(account.getRoles()).isEmpty();
        assertThat(account.getClosedStatus()).isNull();
    }

    @Test
    void reHiring_isRefused_whenTheMailboxWasGivenToSomeoneElseMeanwhile() {
        UserAccount account = closed();
        accounts.add(200L, ACME, AccountStatus.ACTIVE, other -> other.setEmail(EMAIL));

        assertThatThrownBy(() -> accountService.rehire(ACCOUNT))
                .isInstanceOf(BusinessException.class).hasMessage(UserAccountServiceImpl.EMAIL_USED);

        assertThat(account.getStatus()).isEqualTo(AccountStatus.DEACTIVATED);
        verify(accountService, never()).updateOne(any(UserAccount.class), anyBoolean());
    }

    @Test
    void onlyAClosedAccount_canBeReHired() {
        active();

        assertThatThrownBy(() -> accountService.rehire(ACCOUNT))
                .isInstanceOf(BusinessException.class).hasMessageContaining("Only a closed account");
    }

    // ── reopening by id, with new details ───────────────────────────

    @Test
    void reopeningById_takesTheNewDetails_andKeepsTheUserNameWhenNoneIsGiven() {
        UserAccount account = closed();

        Optional<UserAccount> reopened = accountService.reviveAccount(ACCOUNT, null, "new@acme.com", "+6591234567", "Alice W");

        assertThat(reopened).containsSame(account);
        assertThat(account.getStatus()).isEqualTo(AccountStatus.PENDING);
        assertThat(account.getUsername()).isEqualTo("E001");
        assertThat(account.getEmail()).isEqualTo("new@acme.com");
        assertThat(account.getMobile()).isEqualTo("+6591234567");
        assertThat(account.getPreferredName()).isEqualTo("Alice W");
    }

    @Test
    void reopeningById_takesANewUserName_unlessAnotherAccountHasIt() {
        UserAccount account = closed();
        accounts.add(200L, ACME, AccountStatus.ACTIVE, other -> other.setUsername("E002"));

        assertThatThrownBy(() -> accountService.reviveAccount(ACCOUNT, "E002", null, MOBILE, null))
                .isInstanceOf(BusinessException.class).hasMessage("User name already exists: E002");

        accountService.reviveAccount(ACCOUNT, "E003", null, MOBILE, null);
        assertThat(account.getUsername()).isEqualTo("E003");
    }

    @Test
    void reopeningById_leavesAnAccountThatIsNotClosedAlone() {
        UserAccount account = active();

        assertThat(accountService.reviveAccount(ACCOUNT, null, "new@acme.com", null, null)).isEmpty();

        assertThat(account.getEmail()).isEqualTo(EMAIL);
        verify(accountService, times(0)).updateOne(any(UserAccount.class), anyBoolean());
    }
}
