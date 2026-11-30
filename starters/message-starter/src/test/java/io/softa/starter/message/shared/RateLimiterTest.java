package io.softa.starter.message.shared;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.orm.service.CacheService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RateLimiterTest {

    private RateLimiter limiter;
    private CacheService cacheService;
    private StringRedisTemplate redisTemplate;

    @BeforeEach
    void setUp() {
        limiter = new RateLimiter();
        cacheService = mock(CacheService.class);
        redisTemplate = mock(StringRedisTemplate.class);
        when(cacheService.getKeyPath(anyString())).thenAnswer(inv -> "softa:" + inv.getArgument(0));
        ReflectionTestUtils.setField(limiter, "cacheService", cacheService);
        ReflectionTestUtils.setField(limiter, "stringRedisTemplate", redisTemplate);
    }

    @Test
    void disabledLimitsDoNotTouchRedis() {
        RateLimiter.Outcome outcome = limiter.tryAcquire("sms", 1L, null, 0);

        assertEquals(RateLimiter.Outcome.ALLOWED, outcome);
        verifyNoInteractions(cacheService, redisTemplate);
    }

    @Test
    void luaAllowedMapsToAllowed() {
        redisResult(0L);

        RateLimiter.Outcome outcome = limiter.tryAcquire("sms", 1L, 100, 10);

        assertEquals(RateLimiter.Outcome.ALLOWED, outcome);
    }

    @Test
    void luaDailyExceededMapsToDailyOutcome() {
        redisResult(1L);

        RateLimiter.Outcome outcome = limiter.tryAcquire("sms", 1L, 100, 10);

        assertEquals(RateLimiter.Outcome.DAILY_EXCEEDED, outcome);
    }

    @Test
    void luaMinuteExceededMapsToMinuteOutcome() {
        redisResult(2L);

        RateLimiter.Outcome outcome = limiter.tryAcquire("sms", 1L, 100, 10);

        assertEquals(RateLimiter.Outcome.MINUTE_EXCEEDED, outcome);
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void theWindowsAreTheServersSharedByEveryTenantItCarries() {
        // A platform server relaying for many tenants stops at its own daily limit, not at that limit
        // once per tenant: two tenants' sends count in the same two windows.
        redisResult(0L);
        for (long tenant : new long[] {5L, 7L}) {
            Context ctx = new Context();
            ctx.setTenantId(tenant);
            ContextHolder.runWith(ctx, () -> limiter.tryAcquire("mail", 99L, 100, 10));
        }

        ArgumentCaptor<List> keys = ArgumentCaptor.forClass(List.class);
        verify(redisTemplate, times(2)).execute(any(DefaultRedisScript.class), keys.capture(),
                any(), any(), any(), any());
        for (List<String> pair : (List<List<String>>) (List) keys.getAllValues()) {
            assertTrue(pair.get(0).startsWith("softa:rl:{mail:99}:daily:"), pair.get(0));
            assertTrue(pair.get(1).startsWith("softa:rl:{mail:99}:min:"), pair.get(1));
        }
        assertEquals(keys.getAllValues().get(0).get(0), keys.getAllValues().get(1).get(0));
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void bothWindowsOfAConfigHashToOneClusterSlot() {
        // Redis Cluster refuses a script whose keys hash to different slots (CROSSSLOT): the slot is
        // computed from the first {...} hash tag only, so both keys must carry the same one.
        redisResult(0L);

        limiter.tryAcquire("sms", 42L, 100, 10);
        limiter.tryAcquire("mail", 42L, 100, 10);

        ArgumentCaptor<List> keys = ArgumentCaptor.forClass(List.class);
        verify(redisTemplate, times(2)).execute(any(DefaultRedisScript.class), keys.capture(),
                any(), any(), any(), any());
        List<List<String>> pairs = (List<List<String>>) (List) keys.getAllValues();
        assertEquals("sms:42", hashTag(pairs.get(0).get(0)));
        assertEquals("sms:42", hashTag(pairs.get(0).get(1)));
        assertEquals("mail:42", hashTag(pairs.get(1).get(0)));
        assertEquals("mail:42", hashTag(pairs.get(1).get(1)));
    }

    /** The part of a key Redis Cluster hashes: the content of its first non-empty {...}. */
    private static String hashTag(String key) {
        int open = key.indexOf('{');
        int close = open < 0 ? -1 : key.indexOf('}', open + 1);
        return close > open + 1 ? key.substring(open + 1, close) : key;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    @Test
    void eachWindowNamesTheCodeItIsRecordedWith() {
        assertEquals(ErrorClassifier.SEND_LIMIT_DAILY_EXCEEDED, RateLimiter.Outcome.DAILY_EXCEEDED.errorCode());
        assertEquals(ErrorClassifier.SEND_LIMIT_MINUTE_EXCEEDED, RateLimiter.Outcome.MINUTE_EXCEEDED.errorCode());
    }

    @Test
    void theNextMinuteWindowOpensAtTheNextMinutePlusASpread() {
        LocalDateTime before = LocalDateTime.now();
        LocalDateTime nextMinute = before.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1);

        LocalDateTime at = RateLimiter.nextMinuteWindow();

        assertTrue(!at.isBefore(nextMinute), at.toString());
        // The minute may roll over between the two reads: allow one more.
        assertTrue(!at.isAfter(nextMinute.plusMinutes(1).plusSeconds(RateLimiter.DEFER_SPREAD_SECONDS)), at.toString());
    }

    private void redisResult(Long result) {
        doReturn(result).when(redisTemplate).execute(
                any(DefaultRedisScript.class),
                any(List.class),
                any(), any(), any(), any());
    }
}
