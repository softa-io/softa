package io.softa.starter.user.service.impl;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.starter.user.dto.InviteContacts;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * When HR saves a work email on the record of someone who has not joined yet: refused when another
 * account of the same tenant has it, whatever that account's status. The same address on an account
 * of another tenant is another account, and no obstacle. A joined account does not take the record's
 * email, so it has nothing to refuse.
 *
 * <p>And when that someone is a tenant administrator: a new email or mobile is refused unless an
 * administrator is saving it. The invitation goes wherever the record points, so whoever may edit
 * the record would otherwise receive it and join as the administrator.
 */
class InviteContactsRefusalTest {

    private static final Long ACCOUNT = 100L;
    private static final Long ACME = 1L;
    private static final String EMAIL = "ada@acme.com";

    private final UserAccountServiceImpl accountService = spy(new UserAccountServiceImpl());
    private final AccountRows accounts = AccountRows.behind(accountService);
    private final UserAccount account = accounts.add(ACCOUNT, ACME, AccountStatus.INVITED, row -> { });
    private final AdministratorAccounts administrators = mock(AdministratorAccounts.class);

    InviteContactsRefusalTest() {
        ReflectionTestUtils.setField(accountService, "administrators", administrators);
    }

    private static final String NOT_AN_ADMINISTRATOR =
            "Only a tenant administrator can change the mobile or email of a tenant administrator's account.";

    @Test
    void anAdministratorsContacts_areRefusedToSomeoneWhoIsNotOne_emailOrMobile() {
        account.setEmail("admin@acme.com");
        account.setMobile("+6591111111");
        when(administrators.administratorRefusal(account, "change the mobile or email of"))
                .thenReturn(NOT_AN_ADMINISTRATOR);

        assertThat(accountService.inviteContactsRefusal(ACCOUNT, InviteContacts.email("hr@acme.com")))
                .isEqualTo(NOT_AN_ADMINISTRATOR);
        assertThat(accountService.inviteContactsRefusal(ACCOUNT, InviteContacts.mobile("+6592222222")))
                .isEqualTo(NOT_AN_ADMINISTRATOR);
        // Clearing one is a move too: the invitation then goes to the other alone.
        assertThat(accountService.inviteContactsRefusal(ACCOUNT, InviteContacts.email(null)))
                .isEqualTo(NOT_AN_ADMINISTRATOR);
    }

    @Test
    void aSaveThatChangesNeither_isNotAsked_whoeverSavesIt() {
        // An approval saving the whole record carries both unchanged.
        account.setEmail("admin@acme.com");
        account.setMobile("+6591111111");

        assertThat(accountService.inviteContactsRefusal(ACCOUNT,
                new InviteContacts(true, "Admin@Acme.com", true, "+65 9111 1111"))).isNull();
        verifyNoInteractions(administrators);
    }

    @Test
    void aJoinedAdministratorsAccount_doesNotFollowTheRecord_soNothingIsRefused() {
        account.setStatus(AccountStatus.ACTIVE);

        assertThat(accountService.inviteContactsRefusal(ACCOUNT, InviteContacts.mobile("+6592222222"))).isNull();
        verifyNoInteractions(administrators);
    }

    @Test
    void anotherTenantsAccountWithTheAddress_isNoObstacle() {
        accounts.add(200L, 2L, AccountStatus.ACTIVE, row -> row.setEmail(EMAIL));

        assertThat(accountService.inviteContactsRefusal(ACCOUNT, InviteContacts.email(EMAIL))).isNull();
    }

    @Test
    void anotherAccountOfThisTenantIsRefused_whateverItsStatus_andCaseAside() {
        UserAccount colleague = accounts.add(300L, ACME, AccountStatus.PENDING, row -> row.setEmail("Ada@Acme.com"));
        for (AccountStatus mine : new AccountStatus[] {AccountStatus.PENDING, AccountStatus.INVITED}) {
            for (AccountStatus theirs : new AccountStatus[] {AccountStatus.INVITED, AccountStatus.FROZEN}) {
                account.setStatus(mine);
                colleague.setStatus(theirs);
                assertThat(accountService.inviteContactsRefusal(ACCOUNT, InviteContacts.email(EMAIL)))
                        .isEqualTo(UserAccountServiceImpl.EMAIL_USED);
            }
        }
    }

    @Test
    void theAccountsOwnAddress_isNeverCountedAgainstIt() {
        account.setEmail(EMAIL);

        assertThat(accountService.inviteContactsRefusal(ACCOUNT, InviteContacts.email("ADA@acme.com"))).isNull();
    }

    @Test
    void whatAClosedColleagueLeftWith_isFree() {
        accounts.add(300L, ACME, AccountStatus.DEACTIVATED, row -> row.setPreviousEmail(EMAIL));

        assertThat(accountService.inviteContactsRefusal(ACCOUNT, InviteContacts.email(EMAIL))).isNull();
    }

    @Test
    void aJoinedOrClosedAccount_hasNothingToRefuse_itDoesNotTakeTheRecordsEmail() {
        accounts.add(300L, ACME, AccountStatus.ACTIVE, row -> row.setEmail(EMAIL));
        for (AccountStatus status : new AccountStatus[] {AccountStatus.ACTIVE, AccountStatus.FROZEN,
                AccountStatus.DEACTIVATED}) {
            account.setStatus(status);
            assertThat(accountService.inviteContactsRefusal(ACCOUNT, InviteContacts.email(EMAIL))).isNull();
        }
    }
}
