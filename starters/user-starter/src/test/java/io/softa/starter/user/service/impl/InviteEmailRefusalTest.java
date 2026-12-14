package io.softa.starter.user.service.impl;

import org.junit.jupiter.api.Test;

import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.spy;

/**
 * When HR saves a work email on the record of someone who has not joined yet: refused when another
 * account of the same tenant has it, whatever that account's status. The same address on an account
 * of another tenant is another account, and no obstacle. A joined account does not take the record's
 * email, so it has nothing to refuse.
 */
class InviteEmailRefusalTest {

    private static final Long ACCOUNT = 100L;
    private static final Long ACME = 1L;
    private static final String EMAIL = "ada@acme.com";

    private final UserAccountServiceImpl accountService = spy(new UserAccountServiceImpl());
    private final AccountRows accounts = AccountRows.behind(accountService);
    private final UserAccount account = accounts.add(ACCOUNT, ACME, AccountStatus.INVITED, row -> { });

    @Test
    void anotherTenantsAccountWithTheAddress_isNoObstacle() {
        accounts.add(200L, 2L, AccountStatus.ACTIVE, row -> row.setEmail(EMAIL));

        assertThat(accountService.inviteEmailRefusal(ACCOUNT, EMAIL)).isNull();
    }

    @Test
    void anotherAccountOfThisTenantIsRefused_whateverItsStatus_andCaseAside() {
        UserAccount colleague = accounts.add(300L, ACME, AccountStatus.PENDING, row -> row.setEmail("Ada@Acme.com"));
        for (AccountStatus mine : new AccountStatus[] {AccountStatus.PENDING, AccountStatus.INVITED}) {
            for (AccountStatus theirs : new AccountStatus[] {AccountStatus.INVITED, AccountStatus.FROZEN}) {
                account.setStatus(mine);
                colleague.setStatus(theirs);
                assertThat(accountService.inviteEmailRefusal(ACCOUNT, EMAIL))
                        .isEqualTo(UserAccountServiceImpl.EMAIL_USED);
            }
        }
    }

    @Test
    void theAccountsOwnAddress_isNeverCountedAgainstIt() {
        account.setEmail(EMAIL);

        assertThat(accountService.inviteEmailRefusal(ACCOUNT, "ADA@acme.com")).isNull();
    }

    @Test
    void whatAClosedColleagueLeftWith_isFree() {
        accounts.add(300L, ACME, AccountStatus.DEACTIVATED, row -> row.setClosedEmail(EMAIL));

        assertThat(accountService.inviteEmailRefusal(ACCOUNT, EMAIL)).isNull();
    }

    @Test
    void aJoinedOrClosedAccount_hasNothingToRefuse_itDoesNotTakeTheRecordsEmail() {
        accounts.add(300L, ACME, AccountStatus.ACTIVE, row -> row.setEmail(EMAIL));
        for (AccountStatus status : new AccountStatus[] {AccountStatus.ACTIVE, AccountStatus.FROZEN,
                AccountStatus.DEACTIVATED}) {
            account.setStatus(status);
            assertThat(accountService.inviteEmailRefusal(ACCOUNT, EMAIL)).isNull();
        }
    }
}
