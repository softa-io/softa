package io.softa.starter.user.service.impl;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.starter.user.dto.WorkContacts;
import io.softa.starter.user.entity.UserAccount;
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Off-boarding and re-hire — the two ends of one account's life.
 *
 * <p>Re-hire REUSES the row, so what off-boarding leaves on it is what the returning employee
 * inherits. Three things must therefore not survive a close, and each is asserted here: the
 * password (and its lock), the role grants, and the hold on the email and the mobile — which the
 * tenant gives to whoever it hires next.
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
            account.setClosedEmail(EMAIL);
            account.setClosedMobile(MOBILE);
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
        assertThat(account.getClosedEmail()).isEqualTo(EMAIL);
        assertThat(account.getClosedMobile()).isEqualTo(MOBILE);
        // The user name stays: it is the employee record's.
        assertThat(account.getUsername()).isEqualTo("E001");
        // Written with nulls kept — the default overload would drop the cleared columns.
        verify(accountService).updateOne(account, false);
    }

    @Test
    void offBoarding_clearsThePassword_andItsLockWithIt() {
        active();

        accountService.offBoard(ACCOUNT);

        // A re-hire revives this row and must not find the leaver's password waiting.
        verify(credentialService).clearPassword(ACCOUNT);
    }

    @Test
    void offBoarding_clearsRoleGrants_revokesLinks_andEndsEverySession() {
        UserAccount account = active();
        account.setRoles(List.of(9L));

        accountService.offBoard(ACCOUNT);

        verify(roleRelService).deleteByFilters(any(Filters.class));
        assertThat(account.getRoles()).isEmpty();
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
        assertThat(account.getClosedEmail()).isEqualTo(EMAIL);
        assertThat(account.getClosedMobile()).isEqualTo(MOBILE);
        verify(accountService, never()).updateOne(any(UserAccount.class), anyBoolean());
        verify(credentialService, never()).clearPassword(any());
    }

    // ── re-hire ──────────────────────────────────────────────────────

    @Test
    void reHiring_reopensTheAccountAsPending_withWhatItClosedWith_whenThereIsNoEmployeeRecord() {
        UserAccount account = closed();

        accountService.rehire(ACCOUNT);

        assertThat(account.getStatus()).isEqualTo(AccountStatus.PENDING);
        assertThat(account.getEmail()).isEqualTo(EMAIL);
        assertThat(account.getMobile()).isEqualTo(MOBILE);
        assertThat(account.getClosedEmail()).isNull();
        assertThat(account.getClosedMobile()).isNull();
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
        closed();

        accountService.rehire(ACCOUNT);

        verify(credentialService).clearPassword(ACCOUNT);
        verify(roleRelService).deleteByFilters(any(Filters.class));
        verify(sessionService).revokeAccount(ACCOUNT, SessionRevokeReason.ORG_UNAVAILABLE);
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
