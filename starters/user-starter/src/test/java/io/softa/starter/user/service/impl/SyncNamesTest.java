package io.softa.starter.user.service.impl;

import org.junit.jupiter.api.Test;

import io.softa.framework.base.exception.BusinessException;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

/**
 * The user name and the name shown for an account are the employee record's: when the record's
 * number or name changes, the account follows — within its tenant, where a user name names one
 * account.
 */
class SyncNamesTest {

    private static final Long ACME = 1L;
    private static final Long BETA = 2L;

    private final UserAccountServiceImpl accountService = spy(new UserAccountServiceImpl());
    private final AccountRows accounts = AccountRows.behind(accountService);

    SyncNamesTest() {
        AccountServiceTestSupport.quiet(accountService);
    }

    private UserAccount account(Long id, Long tenantId, AccountStatus status, String username, String preferredName) {
        return accounts.add(id, tenantId, status, a -> {
            a.setUsername(username);
            a.setPreferredName(preferredName);
        });
    }

    @Test
    void aChangedNumberAndName_goOntoTheAccount() {
        UserAccount ada = account(100L, ACME, AccountStatus.ACTIVE, "E001", "Ada");

        accountService.syncNames(100L, " E777 ", "Ada Lovelace");

        assertThat(ada.getUsername()).isEqualTo("E777");
        assertThat(ada.getPreferredName()).isEqualTo("Ada Lovelace");
        verify(accountService).updateOne(ada, false);
    }

    @Test
    void aBlankOne_leavesWhatTheAccountHas() {
        UserAccount ada = account(100L, ACME, AccountStatus.ACTIVE, "E001", "Ada");

        accountService.syncNames(100L, null, "Ada Lovelace");

        assertThat(ada.getUsername()).isEqualTo("E001");
        assertThat(ada.getPreferredName()).isEqualTo("Ada Lovelace");
    }

    @Test
    void nothingChanged_writesNothing() {
        account(100L, ACME, AccountStatus.ACTIVE, "E001", "Ada");

        accountService.syncNames(100L, "E001", "Ada");

        verify(accountService, never()).updateOne(any(UserAccount.class), anyBoolean());
    }

    @Test
    void aUserNameAnotherAccountOfTheTenantHas_isRefused_closedOnesIncluded() {
        UserAccount ada = account(100L, ACME, AccountStatus.ACTIVE, "E001", "Ada");
        account(101L, ACME, AccountStatus.DEACTIVATED, "E002", "Bob");

        assertThatThrownBy(() -> accountService.syncNames(100L, "E002", null))
                .isInstanceOf(BusinessException.class)
                .hasMessage("User name already exists: E002");
        assertThat(ada.getUsername()).isEqualTo("E001");
    }

    @Test
    void theSameUserNameInAnotherTenant_isNoObstacle() {
        UserAccount ada = account(100L, ACME, AccountStatus.ACTIVE, "E001", "Ada");
        account(200L, BETA, AccountStatus.ACTIVE, "E002", "Bob");

        accountService.syncNames(100L, "E002", null);

        assertThat(ada.getUsername()).isEqualTo("E002");
    }

    @Test
    void aClosedAccount_followsItsRecordToo() {
        UserAccount gone = account(100L, ACME, AccountStatus.DEACTIVATED, "E001", "Ada");

        accountService.syncNames(100L, "E009", null);

        assertThat(gone.getUsername()).isEqualTo("E009");
    }

    @Test
    void aConsultantsAccount_isLeftAlone() {
        UserAccount adviser = accounts.add(500L, ACME, AccountStatus.ACTIVE, a -> {
            a.setConsultant(true);
            a.setPreferredName("Grace");
        });

        accountService.syncNames(500L, "E500", "Somebody Else");

        assertThat(adviser.getUsername()).isNull();
        assertThat(adviser.getPreferredName()).isEqualTo("Grace");
        verify(accountService, never()).updateOne(any(UserAccount.class), anyBoolean());
    }
}
