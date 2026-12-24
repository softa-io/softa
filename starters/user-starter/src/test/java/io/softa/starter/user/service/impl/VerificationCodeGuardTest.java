package io.softa.starter.user.service.impl;

import java.util.HashMap;
import java.util.Objects;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.orm.service.CacheService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The five abuse limits from PRD D2, one test each — plus the two rules that only show up in
 * combination and are the easy ones to get wrong:
 *
 * <ul>
 *   <li>requesting a fresh code must NOT clear the consecutive-failure counter, or
 *       "resend" becomes the way to reset a ban;</li>
 *   <li>the ban must gate SENDING too, for the same reason.</li>
 * </ul>
 *
 * <p>Backed by an in-memory cache rather than a mock with per-call stubs: these rules are about
 * counters accumulating across calls, and stubbing each read separately would assert the test's
 * idea of the sequence rather than the guard's behaviour.
 */
class VerificationCodeGuardTest {

    private final Map<String, String> store = new HashMap<>();
    private final Map<String, Long> counters = new HashMap<>();
    private final CacheService cache = mock(CacheService.class);
    private final VerificationCodeGuard guard = new VerificationCodeGuard(cache);

    VerificationCodeGuardTest() {
        when(cache.get(anyString())).thenAnswer(inv -> store.get(inv.<String>getArgument(0)));
        doAnswer(inv -> store.put(inv.getArgument(0), Objects.toString(inv.getArgument(1), null)))
                .when(cache).save(anyString(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt());
        doAnswer(inv -> {
            String k = inv.getArgument(0);
            store.remove(k);
            counters.remove(k);
            return null;
        }).when(cache).clear(anyString());
        when(cache.increment(anyString(), org.mockito.ArgumentMatchers.anyLong())).thenAnswer(inv -> {
            String k = inv.getArgument(0);
            long next = counters.getOrDefault(k, 0L) + 1;
            counters.put(k, next);
            return next;
        });
        when(cache.decrement(anyString())).thenAnswer(inv -> {
            String k = inv.getArgument(0);
            return counters.computeIfPresent(k, (key, n) -> n - 1);
        });
    }

    private static final String ID = "+8613800138000";

    /** Send a code, bypassing the 60s cooldown so multi-send tests stay about their own rule. */
    private String issueIgnoringCooldown(String code) {
        store.remove("verification-code:cooldown:" + ID);
        guard.beforeSend(ID);
        guard.store(ID, code);
        return code;
    }

    // ─────────────────────── sending ───────────────────────

    @Test
    void secondSendWithinTheMinute_isRefused() {
        guard.beforeSend(ID);

        assertThatThrownBy(() -> guard.beforeSend(ID))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Too many requests");
    }

    @Test
    void eleventhSendInADay_isRefused() {
        for (int i = 0; i < 10; i++) {
            store.remove("verification-code:cooldown:" + ID);
            guard.beforeSend(ID);
        }
        store.remove("verification-code:cooldown:" + ID);

        assertThatThrownBy(() -> guard.beforeSend(ID))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Too many requests");
    }

    // ─────────────────────── verifying ───────────────────────

    @Test
    void correctCode_passes_andIsConsumed() {
        issueIgnoringCooldown("123456");

        assertThatCode(() -> guard.verify(ID, "123456")).doesNotThrowAnyException();

        // Consumed: the same code cannot be replayed.
        assertThatThrownBy(() -> guard.verify(ID, "123456"))
                .hasMessageContaining("expired");
    }

    @Test
    void aCheck_passesWithoutSpendingTheCode_whichTheActionThenSpends() {
        issueIgnoringCooldown("123456");

        assertThatCode(() -> guard.check(ID, "123456")).doesNotThrowAnyException();
        assertThatCode(() -> guard.check(ID, "123456")).doesNotThrowAnyException();

        // Still there for the action the check came before — and gone once that spends it.
        assertThatCode(() -> guard.verify(ID, "123456")).doesNotThrowAnyException();
        assertThatThrownBy(() -> guard.verify(ID, "123456"))
                .hasMessageContaining("expired");
    }

    // ─────────────────────── the hold a check earns ───────────────────────

    private static final String CODE_KEY = "verification-code:code:" + ID;
    private static final String CHECKED_KEY = "verification-code:checked:" + ID;

    @Test
    void theFirstRightCheck_keepsTheCodeFifteenMinutesFromThen_andOnlyTheFirst() {
        issueIgnoringCooldown("123456");
        org.mockito.Mockito.clearInvocations(cache);

        guard.check(ID, "123456");

        org.mockito.Mockito.verify(cache).save(CODE_KEY, "123456", VerificationCodeGuard.CHECKED_TTL_SECONDS);
        org.mockito.Mockito.verify(cache).save(CHECKED_KEY, "1", VerificationCodeGuard.CHECKED_TTL_SECONDS);
        assertThat(VerificationCodeGuard.CHECKED_TTL_SECONDS).isEqualTo(900);

        // Checking again pushes nothing further: the hold runs from the first check.
        org.mockito.Mockito.clearInvocations(cache);
        guard.check(ID, "123456");
        org.mockito.Mockito.verify(cache, org.mockito.Mockito.never())
                .save(org.mockito.ArgumentMatchers.eq(CODE_KEY), org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void aWrongCheck_earnsNoHold() {
        issueIgnoringCooldown("123456");

        assertThatThrownBy(() -> guard.check(ID, "000000")).hasMessageContaining("Incorrect code");

        assertThat(store).doesNotContainKey(CHECKED_KEY);
    }

    @Test
    void theHold_goesWithTheCode_whenItIsSpent_orANewOneIsSent() {
        issueIgnoringCooldown("123456");
        guard.check(ID, "123456");
        assertThat(store).containsKey(CHECKED_KEY);

        guard.verify(ID, "123456");
        assertThat(store).doesNotContainKey(CHECKED_KEY);

        issueIgnoringCooldown("654321");
        guard.check(ID, "654321");
        // A new code has not been checked yet: it starts on its own five minutes, and its first check
        // earns it the hold.
        issueIgnoringCooldown("111111");
        assertThat(store).doesNotContainKey(CHECKED_KEY);
        org.mockito.Mockito.clearInvocations(cache);
        guard.check(ID, "111111");
        org.mockito.Mockito.verify(cache).save(CODE_KEY, "111111", VerificationCodeGuard.CHECKED_TTL_SECONDS);
    }

    @Test
    void wrongChecks_drawOnTheSameBudget_asWrongVerifies() {
        issueIgnoringCooldown("123456");

        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> guard.check(ID, "000000"))
                    .hasMessageContaining("Incorrect code");
        }
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> guard.verify(ID, "000000"))
                    .hasMessageContaining("Incorrect code");
        }
        // The fifth wrong try, whichever call makes it, kills the code: a check is no free guess.
        assertThatThrownBy(() -> guard.check(ID, "000000"))
                .hasMessageContaining("no longer valid");
        assertThatThrownBy(() -> guard.check(ID, "123456"))
                .hasMessageContaining("expired");
    }

    @Test
    void aRightCheck_renewsNoBudget_forTheCodeItLeavesAlive() {
        issueIgnoringCooldown("123456");

        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> guard.check(ID, "000000"))
                    .hasMessageContaining("Incorrect code");
        }
        // The owner checks the right code. Clearing the count here would give whoever is guessing four
        // more tries against the same, still-live code.
        assertThatCode(() -> guard.check(ID, "123456")).doesNotThrowAnyException();

        assertThatThrownBy(() -> guard.check(ID, "000000"))
                .hasMessageContaining("no longer valid");
    }

    @Test
    void missingCode_isRefused_withoutSpendingAnAttempt() {
        issueIgnoringCooldown("123456");
        Map<String, Long> countersBefore = new HashMap<>(counters);

        for (int i = 0; i < 12; i++) {
            String missing = i % 2 == 0 ? null : " ";
            assertThatThrownBy(() -> guard.verify(ID, missing))
                    .hasMessageContaining("enter the verification code");
        }
        // Twelve empty tries moved no counter: not the code's budget, not the ban.
        assertThat(counters).isEqualTo(countersBefore);
        assertThatCode(() -> guard.verify(ID, "123456")).doesNotThrowAnyException();
    }

    @Test
    void wrongCode_saysTryAgain_untilTheFifth_whichKillsTheCode() {
        issueIgnoringCooldown("123456");

        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> guard.verify(ID, "000000"))
                    .hasMessageContaining("Incorrect code");
        }
        // The 5th exhausts this code's budget — different message, different remedy.
        assertThatThrownBy(() -> guard.verify(ID, "000000"))
                .hasMessageContaining("no longer valid");
        // And the right code no longer works: the code itself is gone.
        assertThatThrownBy(() -> guard.verify(ID, "123456"))
                .hasMessageContaining("expired");
    }

    @Test
    void tenConsecutiveFailures_banTheChannel() {
        // Spread across three codes: the per-code limit alone would never reach ten, which is
        // exactly why the consecutive counter exists.
        for (int round = 0; round < 3; round++) {
            issueIgnoringCooldown("123456");
            for (int i = 0; i < 4; i++) {
                try {
                    guard.verify(ID, "000000");
                } catch (BusinessException expected) {
                    // counting failures
                }
            }
        }
        // 12 failures total — the ban fires at 10.
        assertThatThrownBy(() -> guard.verify(ID, "123456"))
                .hasMessageContaining("temporarily unavailable");
    }

    @Test
    void aBannedChannel_cannotRequestANewCode() {
        // Otherwise "request a new code" would be the way out of a ban.
        store.put("verification-code:ban:" + ID, "1");

        assertThatThrownBy(() -> guard.beforeSend(ID))
                .hasMessageContaining("temporarily unavailable");
    }

    @Test
    void requestingAFreshCode_doesNotResetTheConsecutiveCounter() {
        issueIgnoringCooldown("123456");
        for (int i = 0; i < 3; i++) {
            try {
                guard.verify(ID, "000000");
            } catch (BusinessException expected) {
                // counting failures
            }
        }
        long before = counters.get("verification-code:consecutive:" + ID);

        issueIgnoringCooldown("654321");

        assertThat(counters.get("verification-code:consecutive:" + ID)).isEqualTo(before);
    }

    @Test
    void success_clearsTheConsecutiveCounter() {
        // The counter exists to catch a RUN of failures; a success ends the run.
        issueIgnoringCooldown("123456");
        try {
            guard.verify(ID, "000000");
        } catch (BusinessException expected) {
            // one failure
        }

        guard.verify(ID, "123456");

        assertThat(counters).doesNotContainKey("verification-code:consecutive:" + ID);
    }

    @Test
    void expiredOrNeverSent_saysExpired() {
        assertThatThrownBy(() -> guard.verify(ID, "123456"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("expired");
    }

    @Test
    void theGuessThatBringsOnABan_triedTheCode_theRefusalsAfterItDidNot() {
        issueIgnoringCooldown("123456");
        BusinessException banning = null;
        for (int i = 0; i < 50 && banning == null; i++) {
            if (i % 2 == 0) {
                // A fresh code now and then, so the per-code budget never ends the run before the ban.
                issueIgnoringCooldown("123456");
            }
            try {
                guard.verify(ID, "000000");
            } catch (BusinessException e) {
                if (io.softa.starter.user.constant.AccountErrorCodes.CODE_BLOCKED.equals(e.getErrorCode())) {
                    banning = e;
                } else {
                    org.assertj.core.api.Assertions.assertThat(VerificationCodeGuard.refusedUntried(e)).isFalse();
                }
            }
        }
        org.assertj.core.api.Assertions.assertThat(banning).isNotNull();
        org.assertj.core.api.Assertions.assertThat(VerificationCodeGuard.refusedUntried(banning)).isFalse();

        BusinessException whileBanned = org.junit.jupiter.api.Assertions.assertThrows(BusinessException.class,
                () -> guard.verify(ID, "000000"));
        org.assertj.core.api.Assertions.assertThat(whileBanned.getErrorCode())
                .isEqualTo(io.softa.starter.user.constant.AccountErrorCodes.CODE_BLOCKED);
        org.assertj.core.api.Assertions.assertThat(VerificationCodeGuard.refusedUntried(whileBanned)).isTrue();
    }

    @Test
    void noCodeSent_orNoneThereToMatch_triedNothing() {
        BusinessException blank = org.junit.jupiter.api.Assertions.assertThrows(BusinessException.class,
                () -> guard.verify(ID, " "));
        BusinessException expired = org.junit.jupiter.api.Assertions.assertThrows(BusinessException.class,
                () -> guard.verify(ID, "123456"));

        org.assertj.core.api.Assertions.assertThat(VerificationCodeGuard.refusedUntried(blank)).isTrue();
        org.assertj.core.api.Assertions.assertThat(VerificationCodeGuard.refusedUntried(expired)).isTrue();
        org.assertj.core.api.Assertions.assertThat(expired.getErrorCode())
                .isEqualTo(io.softa.starter.user.constant.AccountErrorCodes.CODE_EXPIRED);
    }

    // ─────────────────────── guesses sent at the same moment ───────────────────────

    /** Puts the counters where guesses already in flight would have taken them, before any was compared. */
    private void inFlight(long consecutive, long attempts) {
        counters.put("verification-code:consecutive:" + ID, consecutive);
        counters.put("verification-code:attempts:" + ID, attempts);
    }

    @Test
    void aGuessPastThisCodesBudget_isRefusedUncompared_evenWhenRight() {
        issueIgnoringCooldown("123456");
        inFlight(5, 5);

        BusinessException e = org.junit.jupiter.api.Assertions.assertThrows(BusinessException.class,
                () -> guard.verify(ID, "123456"));

        assertThat(e.getErrorCode()).isEqualTo(io.softa.starter.user.constant.AccountErrorCodes.CODE_INVALIDATED);
        assertThat(VerificationCodeGuard.refusedUntried(e)).isTrue();
        // Not spent: it was never compared.
        assertThat(store).containsKey("verification-code:code:" + ID);
    }

    @Test
    void aGuessPastTheBanBudget_isRefusedUncompared_evenWhenRight() {
        issueIgnoringCooldown("123456");
        inFlight(10, 1);

        BusinessException e = org.junit.jupiter.api.Assertions.assertThrows(BusinessException.class,
                () -> guard.check(ID, "123456"));

        assertThat(e.getErrorCode()).isEqualTo(io.softa.starter.user.constant.AccountErrorCodes.CODE_BLOCKED);
        assertThat(VerificationCodeGuard.refusedUntried(e)).isTrue();
    }

    @Test
    void theLastPlaceInTheBudget_isStillCompared() {
        issueIgnoringCooldown("123456");
        inFlight(9, 4);

        assertThatCode(() -> guard.verify(ID, "123456")).doesNotThrowAnyException();
        assertThat(counters).doesNotContainKeys("verification-code:consecutive:" + ID,
                "verification-code:attempts:" + ID);
    }

    @Test
    void aRightCheck_givesBackThePlaceItTook() {
        issueIgnoringCooldown("123456");
        assertThatThrownBy(() -> guard.check(ID, "000000")).hasMessageContaining("Incorrect code");

        guard.check(ID, "123456");

        assertThat(counters.get("verification-code:attempts:" + ID)).isEqualTo(1L);
        assertThat(counters.get("verification-code:consecutive:" + ID)).isEqualTo(1L);
    }
}
