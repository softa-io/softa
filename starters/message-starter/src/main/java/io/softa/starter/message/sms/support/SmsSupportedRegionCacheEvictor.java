package io.softa.starter.message.sms.support;

import java.io.Serializable;
import java.util.List;
import java.util.Set;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import io.softa.framework.orm.service.validation.ModelWriteValidator;
import io.softa.framework.orm.service.validation.WriteContext;

/**
 * Drops the cached list of countries SMS can be sent to when a write may have changed it, once the
 * write commits: a route added, removed, enabled or disabled, a provider enabled, disabled or
 * deleted — a route only counts while its provider is enabled — and a template written, since the list
 * says what each country's templates carry. Any write to one of the three models drops the list; working out whether this particular edit moved a country in or out would cost more than the
 * one query that rebuilds it.
 * <p>
 * A write validator only for the write roots it is called at, like {@code ConfigCacheEvictor}: it never
 * refuses anything and runs after every real validator. After the commit, not before the write, so a
 * read in between does not cache the old list again.
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class SmsSupportedRegionCacheEvictor implements ModelWriteValidator {

    private static final Set<String> MODELS = Set.of("SmsProviderRegion", "SmsProviderConfig", "SmsTemplate");

    private final SmsSupportedRegionCache cache;

    public SmsSupportedRegionCacheEvictor(SmsSupportedRegionCache cache) {
        this.cache = cache;
    }

    @Override
    public boolean supports(String modelName) {
        return MODELS.contains(modelName);
    }

    @Override
    public void validateCreate(WriteContext ctx) {
        evictAfterCommit();
    }

    @Override
    public void validateUpdate(WriteContext ctx) {
        evictAfterCommit();
    }

    @Override
    public void validateDelete(String modelName, List<? extends Serializable> ids) {
        evictAfterCommit();
    }

    private void evictAfterCommit() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    cache.evict();
                }
            });
        } else {
            cache.evict();
        }
    }
}
