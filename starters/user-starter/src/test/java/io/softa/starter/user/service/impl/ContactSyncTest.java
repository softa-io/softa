package io.softa.starter.user.service.impl;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.exception.BusinessException;
import io.softa.starter.message.service.MessageService;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The employee record's Work Email and personal mobile follow onto the account only until it is
 * joined — where the invitation goes. After that they are the holder's to change, or HR's to reset,
 * and an edit of the record leaves the account alone.
 */
class ContactSyncTest {

    private static final Long ACCOUNT = 100L;

    private final MessageService messageService = mock(MessageService.class);
    private final UserAccountServiceImpl accountService = spy(new UserAccountServiceImpl());
    private final UserAccount account = new UserAccount();

    ContactSyncTest() {
        AccountServiceTestSupport.quiet(accountService);
        ReflectionTestUtils.setField(accountService, "messageService", messageService);
        account.setId(ACCOUNT);
        account.setTenantId(1L);
        account.setEmail("old@acme.com");
        account.setMobile("+6591111111");
        doReturn(Optional.of(account)).when(accountService).getById(ACCOUNT);
        doReturn(true).when(accountService).updateOne(any(UserAccount.class), anyBoolean());
        doReturn(null).when(accountService).inviteEmailRefusal(eq(ACCOUNT), any());
    }

    @Test
    void theInvitationEmailFollowsTheRecord_silently_onlyBeforeJoining() {
        account.setStatus(AccountStatus.INVITED);
        accountService.syncInviteEmail(ACCOUNT, "new@acme.com");
        assertThat(account.getEmail()).isEqualTo("new@acme.com");

        for (AccountStatus joined : new AccountStatus[] {AccountStatus.ACTIVE, AccountStatus.LOCKED,
                AccountStatus.FROZEN, AccountStatus.DEACTIVATED}) {
            account.setStatus(joined);
            accountService.syncInviteEmail(ACCOUNT, "newer@acme.com");
            assertThat(account.getEmail()).isEqualTo("new@acme.com");
        }
        verifyNoInteractions(messageService);
    }

    @Test
    void anInvitationEmailSomeoneElseHolds_isTaken() {
        account.setStatus(AccountStatus.PENDING);
        doReturn("That work email is already linked to another person's account.")
                .when(accountService).inviteEmailRefusal(ACCOUNT, "taken@acme.com");

        assertThatThrownBy(() -> accountService.syncInviteEmail(ACCOUNT, "taken@acme.com"))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("EMAIL_TAKEN"));
        assertThat(account.getEmail()).isEqualTo("old@acme.com");
    }

    @Test
    void theInvitationEmail_isLeftAlone_whenOnlyItsCaseDiffers() {
        account.setStatus(AccountStatus.PENDING);

        accountService.syncInviteEmail(ACCOUNT, "OLD@acme.com");

        verify(accountService, never()).updateOne(any(UserAccount.class), anyBoolean());
    }

    @Test
    void theInvitationMobileFollowsTheRecord_onlyBeforeJoining() {
        account.setStatus(AccountStatus.PENDING);
        accountService.syncInviteMobile(ACCOUNT, "+6592222222");
        assertThat(account.getMobile()).isEqualTo("+6592222222");

        account.setStatus(AccountStatus.ACTIVE);
        accountService.syncInviteMobile(ACCOUNT, "+6593333333");
        assertThat(account.getMobile()).isEqualTo("+6592222222");
    }

    @Test
    void theInvitationMobile_isLeftAlone_whenOnlyItsSpellingDiffers() {
        account.setStatus(AccountStatus.INVITED);

        accountService.syncInviteMobile(ACCOUNT, "+65 9111-1111");

        assertThat(account.getMobile()).isEqualTo("+6591111111");
        verify(accountService, never()).updateOne(any(UserAccount.class), anyBoolean());
    }

    @Test
    void anEmailLookup_escapesLikeWildcards() {
        // Anonymous login screens reach this; "%@%" must not become a match-everything pattern.
        assertThat(UserAccountServiceImpl.likeLiteral("a_b%c@x.com")).isEqualTo("a\\_b\\%c@x.com");
    }
}
