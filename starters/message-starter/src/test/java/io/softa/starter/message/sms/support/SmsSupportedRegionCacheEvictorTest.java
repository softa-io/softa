package io.softa.starter.message.sms.support;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.softa.framework.orm.enums.AccessType;
import io.softa.framework.orm.service.validation.WriteContext;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * A change to routing — a route, or the provider a route depends on — drops the cached list of
 * countries once it commits, so a dial-code picker stops marking a country the platform just turned off.
 */
class SmsSupportedRegionCacheEvictorTest {

    private final SmsSupportedRegionCache cache = mock(SmsSupportedRegionCache.class);
    private final SmsSupportedRegionCacheEvictor evictor = new SmsSupportedRegionCacheEvictor(cache);

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void coversRoutes_theProvidersTheyDependOn_andTheTemplatesTheListDescribes() {
        assertTrue(evictor.supports("SmsProviderRegion"));
        assertTrue(evictor.supports("SmsProviderConfig"));
        assertTrue(evictor.supports("SmsTemplate"));
        assertFalse(evictor.supports("SmsSendRecord"));
    }

    @Test
    void aDisabledRouteDropsTheList_onceTheWriteCommits() {
        TransactionSynchronizationManager.initSynchronization();
        Map<String, Object> row = new HashMap<>(Map.of("id", 5L, "active", false));

        evictor.validateUpdate(WriteContext.of("SmsProviderRegion", AccessType.UPDATE, row, Map.of("id", 5L)));
        verify(cache, never()).evict();
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

        verify(cache).evict();
    }

    @Test
    void aRolledBackWriteLeavesTheListAlone() {
        TransactionSynchronizationManager.initSynchronization();

        evictor.validateDelete("SmsProviderRegion", List.of(5L));
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        verify(cache, never()).evict();
    }

    @Test
    void aNewRouteAndADeletedProviderDropItToo() {
        evictor.validateCreate(WriteContext.of("SmsProviderRegion", AccessType.CREATE,
                new HashMap<>(Map.of("regionCode", "MY")), null));
        evictor.validateDelete("SmsProviderConfig", List.of(1L));

        verify(cache, times(2)).evict();
    }
}
