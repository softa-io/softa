package io.softa.starter.user.service.impl;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.exception.BusinessException;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

/**
 * An account's email or mobile edited on the account form.
 *
 * <p>Until the account is joined they are where the invitation goes, and the form may correct them.
 * After that they are what its holder signs in with: the email follows the employee record, the
 * mobile is the holder's to change (or HR's, with Update Login Contacts), and a value typed into a form must not move
 * either — a code sent to it would open the account.
 */
class AccountContactEditTest {

    private static final Long ACCOUNT = 100L;

    private final UserAccountServiceImpl accountService = spy(new UserAccountServiceImpl());
    private final AccountRows accounts = AccountRows.behind(accountService);
    private final AdministratorAccounts administrators = mock(AdministratorAccounts.class);
    private final io.softa.starter.user.service.UserInvitationService invitationService =
            mock(io.softa.starter.user.service.UserInvitationService.class);

    AccountContactEditTest() {
        ReflectionTestUtils.setField(accountService, "administrators", administrators);
        ReflectionTestUtils.setField(accountService, "invitationService", invitationService);
    }

    private UserAccount given(AccountStatus status, String email, String mobile) {
        return accounts.add(ACCOUNT, 1L, status, account -> {
            account.setEmail(email);
            account.setMobile(mobile);
        });
    }

    private static Map<String, Object> patch(Object... kv) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", ACCOUNT);
        for (int i = 0; i < kv.length; i += 2) {
            row.put((String) kv[i], kv[i + 1]);
        }
        return row;
    }

    /** Runs the edit; true when the write itself was reached. */
    private boolean edit(Map<String, Object> row) {
        AtomicBoolean written = new AtomicBoolean();
        accountService.updateKeepingJoinedContacts(List.of(row), () -> {
            written.set(true);
            return true;
        });
        return written.get();
    }

    @Test
    void anAccountNobodyHasJoinedYet_takesTheEdit() {
        for (AccountStatus notYet : List.of(AccountStatus.PENDING, AccountStatus.INVITED)) {
            UserAccount account = given(notYet, "old@acme.com", "+6590000001");

            assertThat(edit(patch("email", "new@acme.com", "mobile", "+6590000009"))).isTrue();

            // The guard only decides; the write is the caller's.
            assertThat(account.getEmail()).isEqualTo("old@acme.com");
        }
    }

    @Test
    void anEditedEmail_isWrittenInLowercase_soTheUniqueIndexSeesTheSameMailboxInAnyCase() {
        given(AccountStatus.PENDING, "old@acme.com", null);
        Map<String, Object> row = patch("email", "  Ada.Lovelace@ACME.com ");

        assertThat(edit(row)).isTrue();

        assertThat(row.get("email")).isEqualTo("ada.lovelace@acme.com");
    }

    @Test
    void aJoinedAccountsEmail_isNotTheFormsToChange() {
        for (AccountStatus joined : List.of(AccountStatus.ACTIVE, AccountStatus.LOCKED, AccountStatus.FROZEN)) {
            given(joined, "old@acme.com", null);

            assertThatThrownBy(() -> edit(patch("email", "new@acme.com")))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage(UserAccountServiceImpl.RESET_INSTEAD);
        }
    }

    @Test
    void aJoinedAccountsMobile_isNotTheFormsToChange_norToClear() {
        given(AccountStatus.ACTIVE, null, "+6590000001");

        assertThatThrownBy(() -> edit(patch("mobile", "+6590000009")))
                .isInstanceOf(BusinessException.class).hasMessage(UserAccountServiceImpl.RESET_INSTEAD);
        assertThatThrownBy(() -> edit(patch("mobile", null)))
                .isInstanceOf(BusinessException.class).hasMessage(UserAccountServiceImpl.RESET_INSTEAD);
    }

    @Test
    void aJoinedAccountSavedWithItsContactsUnchanged_isNotRefused() {
        // The form posts every field; the same address in another case, or the same number typed
        // with spaces, is not a change.
        given(AccountStatus.ACTIVE, "old@acme.com", "+6590000001");

        assertThat(edit(patch("email", " OLD@acme.com", "mobile", "+65 9000 0001", "preferredName", "Ann"))).isTrue();
    }

    @Test
    void aRowNotTouchingContacts_isWrittenWithoutLookingAnythingUp() {
        assertThat(edit(patch("preferredName", "Ann"))).isTrue();
        verify(accountService, never()).getById(any());
    }

    @Test
    void anAdministratorsAccountNobodyHasJoinedYet_takesTheEditOnlyFromAnAdministrator() {
        // The invitation goes wherever these point.
        UserAccount account = given(AccountStatus.INVITED, "admin@acme.com", null);
        doThrow(new BusinessException(
                "Only a tenant administrator can change the mobile or email of a tenant administrator's account."))
                .when(administrators).requireAdministratorFor(account, "change the mobile or email of");

        assertThatThrownBy(() -> edit(patch("email", "hr@acme.com")))
                .isInstanceOf(BusinessException.class).hasMessageContaining("Only a tenant administrator");
        // Saved with its contacts as they are, it is anybody's who may edit the form.
        assertThat(edit(patch("email", "Admin@acme.com", "preferredName", "Ann"))).isTrue();
    }

    @Test
    void movingANotJoinedAccountsContacts_killsTheLinksSentToTheOldOnes() {
        given(AccountStatus.INVITED, "old@acme.com", "+6590000001");

        assertThat(edit(patch("email", null))).isTrue();

        verify(invitationService).revokeOutstandingLinks(ACCOUNT);
    }

    @Test
    void anEditThatMovesNeither_revokesNothing() {
        given(AccountStatus.INVITED, "old@acme.com", "+6590000001");

        assertThat(edit(patch("email", "OLD@acme.com", "preferredName", "Ann"))).isTrue();

        verify(invitationService, never()).revokeOutstandingLinks(any());
    }

    @Test
    void anEditThatIsRefused_revokesNothing() {
        given(AccountStatus.ACTIVE, "old@acme.com", "+6590000001");

        assertThatThrownBy(() -> edit(patch("email", "new@acme.com"))).isInstanceOf(BusinessException.class);

        verify(invitationService, never()).revokeOutstandingLinks(any());
    }

    @Test
    void aRowNamingNoKnownAccount_isLeftToTheWriteToReject() {
        assertThat(edit(patch("email", "new@acme.com"))).isTrue();
    }
}
