package io.softa.starter.user.service.impl;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.orm.domain.Filters;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;

/**
 * Which accounts a mobile number opens is a question about EVERY tenant, asked from inside one.
 *
 * <p>Nothing here stubs the lookup: the query itself runs against a stand-in for the ORM that does
 * what the real one does — filters by the caller's tenant unless the context says cross-tenant.
 * {@code @CrossTenant} on a lookup is an aspect, and the account service calls its lookups on
 * itself, past the proxy; this is what catches the widening being left to the annotation. Through
 * that gap a session signed in to tenant B would be told its number opens nothing else, and a
 * change of mobile there would never offer to carry itself to tenant A.
 */
class AccountsAcrossTenantsTest {

    private static final Long TENANT_A = 1L;
    private static final Long TENANT_B = 2L;
    private static final String NUMBER = "+6591234567";

    private final UserAccountServiceImpl accountService = spy(new UserAccountServiceImpl());
    private final UserAccount atA = account(100L, TENANT_A);
    private final UserAccount atB = account(200L, TENANT_B);

    AccountsAcrossTenantsTest() {
        // The ORM's tenant filter, as the real one applies it.
        doAnswer(invocation -> {
            Context context = ContextHolder.getContext();
            return List.of(atA, atB).stream()
                    .filter(row -> context.isCrossTenant() || row.getTenantId().equals(context.getTenantId()))
                    .toList();
        }).when(accountService).searchList(any(Filters.class));
    }

    private static UserAccount account(Long id, Long tenantId) {
        UserAccount account = new UserAccount();
        account.setId(id);
        account.setTenantId(tenantId);
        account.setStatus(AccountStatus.ACTIVE);
        account.setMobile(NUMBER);
        return account;
    }

    private static void inTenantB(Runnable action) {
        Context context = new Context();
        context.setTenantId(TENANT_B);
        ContextHolder.runWith(context, action);
    }

    @Test
    void fromInsideOneTenant_theAccountsANumberOpensAreAllOfThem() {
        inTenantB(() -> assertThat(accountService.listRegisteredWith(NUMBER))
                .extracting(UserAccount::getId).containsExactlyInAnyOrder(100L, 200L));
    }

    @Test
    void fromInsideOneTenant_theSamePersonsAccountElsewhereIsFound() {
        inTenantB(() -> assertThat(accountService.listJoinedElsewhere(atB, NUMBER))
                .extracting(UserAccount::getId).containsExactly(100L));
    }

    @Test
    void theWideningEndsWithTheLookup() {
        inTenantB(() -> {
            accountService.listRegisteredWith(NUMBER);
            assertThat(ContextHolder.getContext().isCrossTenant()).isFalse();
        });
    }
}
