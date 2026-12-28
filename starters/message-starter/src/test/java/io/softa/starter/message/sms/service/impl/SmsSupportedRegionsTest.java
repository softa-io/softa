package io.softa.starter.message.sms.service.impl;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import tools.jackson.core.type.TypeReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.orm.service.CacheService;
import io.softa.starter.message.sms.dto.SmsSupportedRegionDTO;
import io.softa.starter.message.sms.entity.SmsProviderConfig;
import io.softa.starter.message.sms.entity.SmsProviderRegion;
import io.softa.starter.message.sms.entity.SmsTemplate;
import io.softa.starter.message.sms.service.SmsProviderConfigService;
import io.softa.starter.message.sms.service.SmsTemplateService;
import io.softa.starter.message.sms.support.SmsSupportedRegionCache;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The list of countries SMS can be sent to follows the rule the dispatcher routes by — an enabled route
 * to an enabled provider — and is read from the database only when the cache has nothing.
 */
class SmsSupportedRegionsTest {

    private final CacheService cacheService = mock(CacheService.class);
    private final SmsProviderConfigService configService = mock(SmsProviderConfigService.class);
    private final SmsTemplateService templateService = mock(SmsTemplateService.class);
    private final SmsSupportedRegionCache cache = new SmsSupportedRegionCache();
    private SmsProviderRegionServiceImpl service;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(cache, "cacheService", cacheService);
        service = spy(new SmsProviderRegionServiceImpl());
        ReflectionTestUtils.setField(service, "configService", configService);
        ReflectionTestUtils.setField(service, "supportedRegionCache", cache);
        ReflectionTestUtils.setField(service, "templateService", templateService);
    }

    private static SmsTemplate template(String code, String country, String content) {
        SmsTemplate template = new SmsTemplate();
        template.setCode(code);
        template.setRegionCode(country);
        template.setContent(content);
        return template;
    }

    private static SmsProviderRegion route(long provider, String country, String dialCode) {
        SmsProviderRegion route = new SmsProviderRegion();
        route.setProviderConfigId(provider);
        route.setRegionCode(country);
        route.setDialCode(dialCode);
        return route;
    }

    private static SmsProviderConfig provider(long id) {
        SmsProviderConfig config = new SmsProviderConfig();
        config.setId(id);
        return config;
    }

    /** What active control returns: the enabled providers, and the enabled routes. */
    private void stored(List<SmsProviderConfig> enabledProviders, List<SmsProviderRegion> enabledRoutes) {
        when(configService.searchList()).thenReturn(enabledProviders);
        doReturn(enabledRoutes).when(service).searchList();
    }

    @Test
    void aCountryCounts_onlyWhileAnEnabledRoutePointsToAnEnabledProvider() {
        // Provider 2 is disabled, so active control does not return it: its MY route counts for nothing.
        stored(List.of(provider(1L)),
                List.of(route(1L, "SG", "65"), route(2L, "MY", "60"), route(1L, "NZ", "64")));

        assertEquals(List.of(new SmsSupportedRegionDTO("NZ", "64"), new SmsSupportedRegionDTO("SG", "65")),
                service.listSupportedRegions());
    }

    /**
     * A route alone sends nothing: each country lists its own active templates and what their text carries,
     * so a screen can tell a country a code can be texted to from one that has only a route, and a
     * country whose invitation has its link from one whose carriers block links.
     */
    @Test
    void aCountryListsItsOwnTemplates_andTheVariablesTheirTextCarries() {
        stored(List.of(provider(1L)),
                List.of(route(1L, "SG", "65"), route(1L, "MY", "60"), route(1L, "CN", "86")));
        when(templateService.searchList()).thenReturn(List.of(
                template("user.invitation", "SG", "{{companyName}} invited you: {{ link }} ({{expiryDays}} days)"),
                template("user.verification-code", "SG", "Your code is {{code}}"),
                template("user.invitation", "MY", "{{companyName}} invited you. Check your email."),
                template("user.invitation", "NZ", "{{link}}")));

        List<SmsSupportedRegionDTO> regions = service.listSupportedRegions();

        assertEquals(List.of("CN", "MY", "SG"), regions.stream().map(SmsSupportedRegionDTO::code).toList());
        SmsSupportedRegionDTO china = regions.get(0);
        SmsSupportedRegionDTO malaysia = regions.get(1);
        SmsSupportedRegionDTO singapore = regions.get(2);
        // Routed, with no template: nothing can be texted there.
        assertEquals(Map.of(), china.templates());
        assertFalse(china.has("user.verification-code"));
        assertEquals(Map.of("user.invitation", List.of("companyName")), malaysia.templates());
        assertTrue(malaysia.has("user.invitation"));
        assertFalse(malaysia.carries("user.invitation", "link"));
        assertEquals(List.of("companyName", "link", "expiryDays"), singapore.templates().get("user.invitation"));
        assertTrue(singapore.carries("user.invitation", "link"));
        assertTrue(singapore.has("user.verification-code"));
    }

    @Test
    void aCountryWithTwoProvidersIsListedOnce() {
        stored(List.of(provider(1L), provider(2L)), List.of(route(1L, "SG", "65"), route(2L, "SG", "65")));

        assertEquals(List.of(new SmsSupportedRegionDTO("SG", "65")), service.listSupportedRegions());
    }

    @Test
    @SuppressWarnings("unchecked")
    void aCachedListIsServedWithoutReadingTheDatabase() {
        List<SmsSupportedRegionDTO> cached = List.of(new SmsSupportedRegionDTO("SG", "65"));
        when(cacheService.get(anyString(), any(TypeReference.class))).thenReturn(cached);

        assertEquals(cached, service.listSupportedRegions());

        verify(configService, never()).searchList();
        verify(service, never()).searchList();
    }

    @Test
    void whatWasReadIsCached_anEmptyListToo() {
        stored(List.of(), List.of(route(9L, "SG", "65")));

        assertEquals(List.of(), service.listSupportedRegions());

        ArgumentCaptor<Object> saved = ArgumentCaptor.forClass(Object.class);
        verify(cacheService).save(eq("sms:supported-regions:templates"), saved.capture(), anyInt());
        assertEquals(new ArrayList<>(), new ArrayList<>((List<?>) saved.getValue()));
    }

    @Test
    void theCacheAsksTheLoaderOnce_whenItHasNothing() {
        Supplier<List<SmsSupportedRegionDTO>> loader = mock(Supplier.class);
        when(loader.get()).thenReturn(List.of(new SmsSupportedRegionDTO("SG", "65")));

        cache.get(loader);

        verify(loader).get();
    }
}
