package io.softa.starter.message.sms.service;

import java.util.List;

import io.softa.framework.orm.service.EntityService;
import io.softa.starter.message.sms.dto.SmsSupportedRegionDTO;
import io.softa.starter.message.sms.entity.SmsProviderRegion;

/**
 * CRUD + query service for {@link SmsProviderRegion} routing rows.
 */
public interface SmsProviderRegionService extends EntityService<SmsProviderRegion, Long> {

    /**
     * Enabled routing rows for {@code regionCode}, ordered by {@code priority}
     * ascending. Returns the rows themselves (not joined provider configs) so
     * the caller (dispatcher) can join them to the enabled provider configs.
     *
     * @param regionCode ISO 3166-1 alpha-2 country code parsed from the recipient's E.164 number
     * @return ordered enabled rows; empty when no row matches the region
     */
    List<SmsProviderRegion> findEnabledByRegion(String regionCode);

    /**
     * The countries SMS can be sent to now: every country with an enabled route to an enabled
     * provider — the same rule the dispatcher routes by. One row per country, ordered by country
     * code; country and dial code only. Cached (see {@code SmsSupportedRegionCache}), so it is for
     * screens that want to say so before the person asks for a code, never for deciding a send.
     */
    List<SmsSupportedRegionDTO> listSupportedRegions();
}
