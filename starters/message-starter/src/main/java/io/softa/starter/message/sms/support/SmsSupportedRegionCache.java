package io.softa.starter.message.sms.support;

import java.util.List;
import java.util.function.Supplier;
import tools.jackson.core.type.TypeReference;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import io.softa.framework.orm.service.CacheService;
import io.softa.starter.message.sms.dto.SmsSupportedRegionDTO;

/**
 * The list of countries SMS can be sent to, cached under one Redis key.
 * <p>
 * One key because the list takes no parameter and is the same for every caller: routing is the
 * platform's, once, for every tenant. The endpoint that serves it needs no session, so a hit must not
 * reach the database — and with a single key there is no input to vary to force a miss.
 * <p>
 * Dropped by {@link SmsSupportedRegionCacheEvictor} when a route, a provider or a template is written; the TTL only
 * covers a change made past the write validators (a row edited in the database). The list is a hint for
 * screens. Whether a code is actually sent is decided from the routing rows themselves, at the send.
 */
@Component
public class SmsSupportedRegionCache {

    /**
     * Named for what a row holds: a list cached by a version whose rows had no templates would otherwise
     * be read, until it expired, as every country having none.
     */
    static final String KEY = "sms:supported-regions:templates";

    private static final int TTL_SECONDS = 300;

    private static final TypeReference<List<SmsSupportedRegionDTO>> LIST = new TypeReference<>() {};

    @Autowired
    private CacheService cacheService;

    /** The cached list, or the loader's — an empty list is cached too: "nowhere yet" is an answer. */
    public List<SmsSupportedRegionDTO> get(Supplier<List<SmsSupportedRegionDTO>> loader) {
        List<SmsSupportedRegionDTO> cached = cacheService.get(KEY, LIST);
        if (cached != null) {
            return cached;
        }
        List<SmsSupportedRegionDTO> loaded = List.copyOf(loader.get());
        cacheService.save(KEY, loaded, TTL_SECONDS);
        return loaded;
    }

    public void evict() {
        cacheService.clear(KEY);
    }
}
