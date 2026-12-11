package io.softa.starter.user.service.impl;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.service.CacheService;
import io.softa.starter.user.entity.ConsultantAuthorization;
import io.softa.starter.user.entity.ConsultantProfile;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.service.ConsultantService;
import io.softa.starter.user.service.UserAccountService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.when;

/**
 * The gate's per-request question, and the minute of memory in front of it.
 *
 * <p>{@code stillAuthorized} runs on every request a consultant makes and costs three reads to
 * answer. What makes caching it safe is not the TTL on its own but the pairing: the two ways access
 * ends by somebody's decision — disabled, revoked — evict, so they bite on the next request, and the
 * TTL only ever delays the one that nobody triggers, a grant lapsing by the calendar.
 *
 * <p>So these tests are about that pairing. A cache that never evicted would satisfy the first case
 * and let a consultant removed during an incident keep working for another minute.
 */
class ConsultantEntryCacheTest {

    private static final Long ACCOUNT = 100L;
    private static final Long TENANT = 3L;

    private ConsultantAccessCheckerImpl checker;
    private UserAccountService accountService;
    private ConsultantService consultantService;
    private CacheService cacheService;

    @BeforeEach
    void setUp() {
        checker = new ConsultantAccessCheckerImpl();
        accountService = mock(UserAccountService.class);
        consultantService = mock(ConsultantService.class);
        cacheService = mock(CacheService.class);
        ReflectionTestUtils.setField(checker, "accountService", accountService);
        ReflectionTestUtils.setField(checker, "consultantService", consultantService);
        ReflectionTestUtils.setField(checker, "cacheService", cacheService);

        UserAccount account = new UserAccount();
        account.setId(ACCOUNT);
        account.setTenantId(TENANT);
        account.setConsultant(Boolean.TRUE);
        // Entry needs both sides: the customer's account active AND the platform's grant standing.
        account.setStatus(AccountStatus.ACTIVE);
        when(accountService.getById(ACCOUNT)).thenReturn(Optional.of(account));
        when(consultantService.canEnter(ACCOUNT, TENANT)).thenReturn(true);
    }

    @Test
    void aSuspendedMembershipIsRefusedWithoutAskingTheGrant() {
        // The customer's veto. Asked before the platform's grant and on its own — a tenant
        // administrator who suspends a consultant must not have to wait for the next login, and the
        // platform cannot un-suspend from its own console by extending the grant.
        UserAccount frozen = new UserAccount();
        frozen.setId(ACCOUNT);
        frozen.setTenantId(TENANT);
        frozen.setConsultant(Boolean.TRUE);
        frozen.setStatus(AccountStatus.FROZEN);
        when(accountService.getById(ACCOUNT)).thenReturn(Optional.of(frozen));

        assertThat(checker.stillAuthorized(ACCOUNT)).isFalse();
        verify(consultantService, never()).canEnter(anyLong(), anyLong());
    }

    @Test
    void aGrantThatNoLongerStandsIsRefusedEvenOnAnActiveAccount() {
        // The other half of the same pair: the platform's own no, on an account the customer is
        // perfectly happy with. Either side alone closes it.
        when(consultantService.canEnter(ACCOUNT, TENANT)).thenReturn(false);

        assertThat(checker.stillAuthorized(ACCOUNT)).isFalse();
    }

    @Test
    void aFreshAnswerIsResolvedAndThenRemembered() {
        assertThat(checker.stillAuthorized(ACCOUNT)).isTrue();

        verify(consultantService).canEnter(ACCOUNT, TENANT);
        verify(cacheService).save(eq(ConsultantAccessCheckerImpl.cacheKey(ACCOUNT)), eq(true),
                eq(ConsultantAccessCheckerImpl.TTL_SECONDS));
    }

    @Test
    void aRememberedAnswerCostsNoReads() {
        when(cacheService.get(ConsultantAccessCheckerImpl.cacheKey(ACCOUNT), Boolean.class))
                .thenReturn(Boolean.TRUE);

        assertThat(checker.stillAuthorized(ACCOUNT)).isTrue();

        verify(accountService, never()).getById(any());
        verify(consultantService, never()).canEnter(any(), any());
    }

    @Test
    void aRememberedRefusalIsAlsoHonoured() {
        // Not symmetrical by accident: a cache that only remembered "yes" would re-read on every
        // request of the one caller it has already refused, which is the session that retries most.
        when(cacheService.get(ConsultantAccessCheckerImpl.cacheKey(ACCOUNT), Boolean.class))
                .thenReturn(Boolean.FALSE);

        assertThat(checker.stillAuthorized(ACCOUNT)).isFalse();

        verify(consultantService, never()).canEnter(any(), any());
    }

    @Test
    void disablingAConsultantForgetsEveryAccountsAnswer() {
        ConsultantWorld world = new ConsultantWorld();
        ConsultantProfile ada = world.consultant("Ada", "ada@advisers.com", "+6591234567");
        world.authorize(ada, ConsultantWorld.ACME, null);
        world.authorize(ada, ConsultantWorld.BETA, null);
        clearInvocations(world.cache);

        world.consultants.setActive(ada.getId(), false);

        verify(world.cache).clear(ConsultantAccessCheckerImpl.cacheKey(world.accountOf(ada, ConsultantWorld.ACME).getId()));
        verify(world.cache).clear(ConsultantAccessCheckerImpl.cacheKey(world.accountOf(ada, ConsultantWorld.BETA).getId()));
    }

    @Test
    void changingAGrantForgetsEveryAccountsAnswer() {
        ConsultantWorld world = new ConsultantWorld();
        ConsultantProfile ada = world.consultant("Ada", "ada@advisers.com", "+6591234567");
        ConsultantAuthorization acme = world.authorize(ada, ConsultantWorld.ACME, null);
        world.authorize(ada, ConsultantWorld.BETA, null);
        clearInvocations(world.cache);

        // Cut short to yesterday: she must be out on her next request, not when a minute is up.
        ConsultantAuthorization moved = new ConsultantAuthorization();
        moved.setId(acme.getId());
        moved.setEndDate(world.today.minusDays(1));
        world.consultants.applyAuthorizations(ada.getId(),
                new ConsultantService.AuthorizationChanges(List.of(), List.of(moved), List.of()));

        verify(world.cache).clear(ConsultantAccessCheckerImpl.cacheKey(world.accountOf(ada, ConsultantWorld.ACME).getId()));
        verify(world.cache).clear(ConsultantAccessCheckerImpl.cacheKey(world.accountOf(ada, ConsultantWorld.BETA).getId()));
    }

    @Test
    void theWriteSideBuildsTheSameKeyTheReadSideStoredUnder() {
        // The one way this pairing fails silently: two spellings of the key. Pinned by asserting the
        // stored key and the cleared key against each other rather than against a literal, so a
        // change to the format cannot pass by being made twice.
        ConsultantWorld world = new ConsultantWorld();
        ConsultantProfile ada = world.consultant("Ada", "ada@advisers.com", "+6591234567");
        world.authorize(ada, ConsultantWorld.ACME, null);
        Long account = world.accountOf(ada, ConsultantWorld.ACME).getId();
        ReflectionTestUtils.setField(checker, "accountService", world.accountService);
        ReflectionTestUtils.setField(checker, "consultantService", world.consultants);
        ReflectionTestUtils.setField(checker, "cacheService", world.cache);
        clearInvocations(world.cache);

        assertThat(checker.stillAuthorized(account)).isTrue();
        world.consultants.setActive(ada.getId(), false);

        verify(world.cache).save(eq(ConsultantAccessCheckerImpl.cacheKey(account)), eq(true), anyInt());
        verify(world.cache).clear(ConsultantAccessCheckerImpl.cacheKey(account));
    }
}
