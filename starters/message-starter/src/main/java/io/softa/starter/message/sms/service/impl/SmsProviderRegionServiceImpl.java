package io.softa.starter.message.sms.service.impl;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.domain.Orders;
import io.softa.framework.orm.service.impl.EntityServiceImpl;
import io.softa.starter.message.sms.dto.SmsSupportedRegionDTO;
import io.softa.starter.message.sms.entity.SmsProviderConfig;
import io.softa.starter.message.sms.entity.SmsProviderRegion;
import io.softa.starter.message.sms.entity.SmsTemplate;
import io.softa.starter.message.sms.service.SmsProviderConfigService;
import io.softa.starter.message.sms.service.SmsProviderRegionService;
import io.softa.starter.message.sms.service.SmsTemplateService;
import io.softa.starter.message.sms.support.SmsSupportedRegionCache;
import io.softa.starter.message.sms.support.SmsTemplatePlaceholders;

/**
 * Implementation of {@link SmsProviderRegionService}.
 *
 * <p>{@code regionCode} is an id-FK to {@code country_region.id} (CountryRegion is
 * code-as-id, so the id IS the ISO alpha-2 code): it renders a country picker, and {@code dialCode}
 * is a framework-maintained stored cascade ({@code regionCode.dialCode}). That the code exists in the
 * country_region master is checked on every write path by
 * {@link io.softa.starter.message.sms.validation.SmsProviderRegionWriteValidator}.
 */
@Service
public class SmsProviderRegionServiceImpl extends EntityServiceImpl<SmsProviderRegion, Long>
        implements SmsProviderRegionService {

    @Autowired
    private SmsProviderConfigService configService;

    @Autowired
    private SmsSupportedRegionCache supportedRegionCache;

    // Lazy: the template service is only asked when the list is rebuilt, and the two services would
    // otherwise have to exist before each other.
    @Autowired
    @Lazy
    private SmsTemplateService templateService;

    @Override
    public List<SmsProviderRegion> findEnabledByRegion(String regionCode) {
        // active = true is appended by the framework's active control.
        return searchList(new FlexQuery(
                new Filters().eq(SmsProviderRegion::getRegionCode, regionCode),
                Orders.ofAsc(SmsProviderRegion::getPriority)));
    }

    @Override
    public List<SmsSupportedRegionDTO> listSupportedRegions() {
        return supportedRegionCache.get(this::loadSupportedRegions);
    }

    /**
     * Enabled routes whose provider is enabled, one row per country, each with its active templates.
     * All three reads rely on active control — a disabled route, provider or template is simply not
     * returned — which is what the dispatcher and the send check one number at a time.
     */
    private List<SmsSupportedRegionDTO> loadSupportedRegions() {
        Set<Long> enabledProviders = configService.searchList().stream()
                .map(SmsProviderConfig::getId)
                .collect(Collectors.toSet());
        Map<String, Map<String, List<String>>> templatesByCountry = new HashMap<>();
        for (SmsTemplate template : templateService.searchList()) {
            if (StringUtils.hasText(template.getRegionCode()) && StringUtils.hasText(template.getCode())) {
                templatesByCountry.computeIfAbsent(template.getRegionCode(), country -> new TreeMap<>())
                        .put(template.getCode(), SmsTemplatePlaceholders.of(template.getContent()));
            }
        }
        Map<String, SmsSupportedRegionDTO> byCountry = new LinkedHashMap<>();
        for (SmsProviderRegion route : searchList()) {
            if (StringUtils.hasText(route.getRegionCode()) && enabledProviders.contains(route.getProviderConfigId())) {
                byCountry.putIfAbsent(route.getRegionCode(), new SmsSupportedRegionDTO(route.getRegionCode(),
                        route.getDialCode(), templatesByCountry.getOrDefault(route.getRegionCode(), Map.of())));
            }
        }
        return byCountry.values().stream()
                .sorted(Comparator.comparing(SmsSupportedRegionDTO::code))
                .toList();
    }
}
