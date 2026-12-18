package io.softa.starter.user.service.impl;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.exception.BusinessException;
import io.softa.starter.message.service.MessageService;
import io.softa.starter.user.dto.InviteContacts;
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
import static org.mockito.Mockito.times;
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
    private final io.softa.starter.user.service.UserInvitationService invitationService =
            mock(io.softa.starter.user.service.UserInvitationService.class);
    private final UserAccountServiceImpl accountService = spy(new UserAccountServiceImpl());
    private final UserAccount account = new UserAccount();

    ContactSyncTest() {
        AccountServiceTestSupport.quiet(accountService);
        ReflectionTestUtils.setField(accountService, "messageService", messageService);
        ReflectionTestUtils.setField(accountService, "invitationService", invitationService);
        account.setId(ACCOUNT);
        account.setTenantId(1L);
        account.setEmail("old@acme.com");
        account.setMobile("+6591111111");
        doReturn(Optional.of(account)).when(accountService).getById(ACCOUNT);
        doReturn(true).when(accountService).updateOne(any(UserAccount.class), anyBoolean());
        doReturn(null).when(accountService).inviteContactsRefusal(eq(ACCOUNT), any());
    }

    @Test
    void theInvitationEmailFollowsTheRecord_silently_onlyBeforeJoining() {
        account.setStatus(AccountStatus.INVITED);
        accountService.syncInviteContacts(ACCOUNT, InviteContacts.email("new@acme.com"));
        assertThat(account.getEmail()).isEqualTo("new@acme.com");

        for (AccountStatus joined : new AccountStatus[] {AccountStatus.ACTIVE, AccountStatus.LOCKED,
                AccountStatus.FROZEN, AccountStatus.DEACTIVATED}) {
            account.setStatus(joined);
            accountService.syncInviteContacts(ACCOUNT, InviteContacts.email("newer@acme.com"));
            assertThat(account.getEmail()).isEqualTo("new@acme.com");
        }
        verifyNoInteractions(messageService);
    }

    @Test
    void theLinksStillOut_dieWithTheContactTheyWereSentTo() {
        // Mailed to old@acme.com; with the email cleared and no mobile a code reaches, the same link
        // would let its holder set a password and join.
        account.setStatus(AccountStatus.INVITED);
        accountService.syncInviteContacts(ACCOUNT, new InviteContacts(true, null, false, null));

        assertThat(account.getEmail()).isNull();
        verify(invitationService).revokeOutstandingLinks(ACCOUNT);
    }

    @Test
    void aSaveThatMovesNeither_revokesNothing() {
        account.setStatus(AccountStatus.INVITED);
        accountService.syncInviteContacts(ACCOUNT, new InviteContacts(true, "OLD@acme.com", true, "+65 9111 1111"));

        verifyNoInteractions(invitationService);
    }

    @Test
    void anInvitationEmailSomeoneElseHolds_isTaken() {
        account.setStatus(AccountStatus.PENDING);
        doReturn(UserAccountServiceImpl.EMAIL_USED)
                .when(accountService).inviteContactsRefusal(ACCOUNT, InviteContacts.email("taken@acme.com"));

        assertThatThrownBy(() -> accountService.syncInviteContacts(ACCOUNT, InviteContacts.email("taken@acme.com")))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo("EMAIL_TAKEN"));
        assertThat(account.getEmail()).isEqualTo("old@acme.com");
    }

    @Test
    void theInvitationEmail_isLeftAlone_whenOnlyItsCaseDiffers() {
        account.setStatus(AccountStatus.PENDING);

        accountService.syncInviteContacts(ACCOUNT, InviteContacts.email("OLD@acme.com"));

        verify(accountService, never()).updateOne(any(UserAccount.class), anyBoolean());
    }

    @Test
    void theInvitationMobileFollowsTheRecord_onlyBeforeJoining() {
        account.setStatus(AccountStatus.PENDING);
        accountService.syncInviteContacts(ACCOUNT, InviteContacts.mobile("+6592222222"));
        assertThat(account.getMobile()).isEqualTo("+6592222222");

        account.setStatus(AccountStatus.ACTIVE);
        accountService.syncInviteContacts(ACCOUNT, InviteContacts.mobile("+6593333333"));
        assertThat(account.getMobile()).isEqualTo("+6592222222");
    }

    @Test
    void theInvitationMobile_isLeftAlone_whenOnlyItsSpellingDiffers() {
        account.setStatus(AccountStatus.INVITED);

        accountService.syncInviteContacts(ACCOUNT, InviteContacts.mobile("+65 9111-1111"));

        assertThat(account.getMobile()).isEqualTo("+6591111111");
        verify(accountService, never()).updateOne(any(UserAccount.class), anyBoolean());
    }

    @Test
    void anEmailClearedAndAMobileFilledIn_goInOneWrite() {
        // An administrator's account must keep a contact: written one after the other, the cleared
        // email would leave it with neither for a moment and the save would be refused.
        account.setStatus(AccountStatus.INVITED);
        account.setMobile(null);

        accountService.syncInviteContacts(ACCOUNT, new InviteContacts(true, null, true, "+6592222222"));

        assertThat(account.getEmail()).isNull();
        assertThat(account.getMobile()).isEqualTo("+6592222222");
        verify(accountService, times(1)).updateOne(any(UserAccount.class), anyBoolean());
    }

    @Test
    void aRefusalThatIsNotAboutTheEmail_isThrownAsItReads_andNothingIsWritten() {
        account.setStatus(AccountStatus.PENDING);
        InviteContacts moved = InviteContacts.mobile("+6592222222");
        doReturn("Only a tenant administrator can change the mobile or email of a tenant administrator's account.")
                .when(accountService).inviteContactsRefusal(ACCOUNT, moved);

        assertThatThrownBy(() -> accountService.syncInviteContacts(ACCOUNT, moved))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Only a tenant administrator");
        assertThat(account.getMobile()).isEqualTo("+6591111111");
        verify(accountService, never()).updateOne(any(UserAccount.class), anyBoolean());
    }

    @Test
    void anEmailLookup_escapesLikeWildcards() {
        // Anonymous login screens reach this; "%@%" must not become a match-everything pattern.
        assertThat(UserAccountServiceImpl.likeLiteral("a_b%c@x.com")).isEqualTo("a\\_b\\%c@x.com");
    }
}
