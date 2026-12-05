package io.softa.starter.message.sms.support;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.softa.framework.base.exception.BusinessException;
import io.softa.starter.message.sms.entity.SmsProviderConfig;
import io.softa.starter.message.sms.entity.SmsTemplate;
import io.softa.starter.message.sms.entity.SmsTemplateProviderBinding;
import io.softa.starter.message.sms.enums.SmsProvider;
import io.softa.starter.message.sms.service.SmsTemplateProviderBindingService;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * The country's routes decide the provider, in order; the first that can send the message is used. A
 * provider that sends only templates registered with it (Aliyun Mainland, Tencent Cloud) can send a
 * template row only with a registered id for it — the caller's, else the row's — and is skipped without.
 */
class SmsRoutingPlannerTest {

    private static final String CN_NUMBER = "+8613800138000";

    private SmsRoutingPlanner planner;
    private SmsProviderDispatcher dispatcher;
    private SmsTemplateProviderBindingService bindingService;

    @BeforeEach
    void setUp() {
        dispatcher = mock(SmsProviderDispatcher.class);
        bindingService = mock(SmsTemplateProviderBindingService.class);
        planner = new SmsRoutingPlanner(dispatcher, bindingService);
    }

    @Test
    void aTextProviderFirstInTheRoutesIsUsedEvenWhenTheRowHasRegisteredIds() {
        SmsProviderConfig twilio = provider(1L, SmsProvider.TWILIO, "BRAND");
        SmsProviderConfig aliyun = provider(2L, SmsProvider.ALIYUN, "Acme");
        when(dispatcher.resolveProviders(CN_NUMBER)).thenReturn(List.of(twilio, aliyun));
        when(bindingService.findByTemplateId(10L)).thenReturn(List.of(binding(2L, "SMS_1")));

        SmsRoutingPlanner.Plan plan = planner.plan(request(null, null, null, template(10L)));

        assertEquals(1L, plan.providerConfig().getId());
        assertNull(plan.externalTemplateId());
        // A text provider's sender comes from its config when the adapter sends; no sign name here.
        assertNull(plan.signName());
    }

    @Test
    void aRegisteredTemplatesProviderSendsTheRowsIdUnderTheConfigsSenderId() {
        SmsProviderConfig aliyun = provider(2L, SmsProvider.ALIYUN, "Acme");
        when(dispatcher.resolveProviders(CN_NUMBER)).thenReturn(List.of(aliyun));
        when(bindingService.findByTemplateId(10L)).thenReturn(List.of(binding(2L, "SMS_1")));

        SmsRoutingPlanner.Plan plan = planner.plan(request(null, null, null, template(10L)));

        assertEquals(2L, plan.providerConfig().getId());
        assertEquals("SMS_1", plan.externalTemplateId());
        assertEquals("Acme", plan.signName());
    }

    @Test
    void aRegisteredTemplatesProviderWithoutTheRowsIdIsSkippedForTheNextRoute() {
        SmsProviderConfig aliyun = provider(2L, SmsProvider.ALIYUN, "Acme");
        SmsProviderConfig tencent = provider(3L, SmsProvider.TENCENT, "Acme");
        when(dispatcher.resolveProviders(CN_NUMBER)).thenReturn(List.of(aliyun, tencent));
        when(bindingService.findByTemplateId(10L)).thenReturn(List.of(binding(3L, "1234567")));

        SmsRoutingPlanner.Plan plan = planner.plan(request(null, null, null, template(10L)));

        assertEquals(3L, plan.providerConfig().getId());
        assertEquals("1234567", plan.externalTemplateId());
    }

    @Test
    void withIdsForBothTheRouteOrderDecides() {
        SmsProviderConfig tencent = provider(3L, SmsProvider.TENCENT, "Acme");
        SmsProviderConfig aliyun = provider(2L, SmsProvider.ALIYUN, "Acme");
        when(dispatcher.resolveProviders(CN_NUMBER)).thenReturn(List.of(tencent, aliyun));
        when(bindingService.findByTemplateId(10L)).thenReturn(List.of(binding(2L, "SMS_1"), binding(3L, "1234567")));

        SmsRoutingPlanner.Plan plan = planner.plan(request(null, null, null, template(10L)));

        assertEquals(3L, plan.providerConfig().getId());
        assertEquals("1234567", plan.externalTemplateId());
    }

    @Test
    void noRouteCanSendTheRow_failsNamingTheTemplateTheCountryAndTheProviders() {
        SmsProviderConfig aliyun = provider(2L, SmsProvider.ALIYUN, "Aliyun CN");
        SmsProviderConfig tencent = provider(3L, SmsProvider.TENCENT, "Tencent CN");
        when(dispatcher.resolveProviders(CN_NUMBER)).thenReturn(List.of(aliyun, tencent));
        when(bindingService.findByTemplateId(10L)).thenReturn(List.of());

        BusinessException e = assertThrows(BusinessException.class,
                () -> planner.plan(request(null, null, null, template(10L))));

        assertTrue(e.getMessage().contains("'user.verification-code' (CN)"), e.getMessage());
        assertTrue(e.getMessage().contains("Aliyun CN #2 or Tencent CN #3"), e.getMessage());
    }

    @Test
    void theCallersIdAndSignNameWinOverTheRowsAndTheConfigs() {
        SmsProviderConfig aliyun = provider(2L, SmsProvider.ALIYUN, "Acme");
        when(dispatcher.resolveProviders(CN_NUMBER)).thenReturn(List.of(aliyun));
        when(bindingService.findByTemplateId(10L)).thenReturn(List.of(binding(2L, "SMS_1")));

        SmsRoutingPlanner.Plan plan = planner.plan(request(null, "SMS_CALLER", "Caller Sign", template(10L)));

        assertEquals("SMS_CALLER", plan.externalTemplateId());
        assertEquals("Caller Sign", plan.signName());
    }

    @Test
    void aPinnedProviderIsTheOnlyCandidate() {
        SmsProviderConfig tencent = provider(3L, SmsProvider.TENCENT, "Acme");
        when(dispatcher.resolveProviderById(3L)).thenReturn(tencent);
        when(bindingService.findByTemplateId(10L)).thenReturn(List.of(binding(3L, "1234567")));

        SmsRoutingPlanner.Plan plan = planner.plan(request(3L, null, null, template(10L)));

        assertEquals(3L, plan.providerConfig().getId());
        assertEquals("1234567", plan.externalTemplateId());
        verify(dispatcher, never()).resolveProviders(any());
    }

    @Test
    void textWithoutATemplateGoesToTheFirstRouteWithTheCallersValues() {
        SmsProviderConfig twilio = provider(1L, SmsProvider.TWILIO, "BRAND");
        when(dispatcher.resolveProviders("+15551234567")).thenReturn(List.of(twilio));

        SmsRoutingPlanner.Plan plan = planner.plan(new SmsRoutingPlanner.RoutingRequest(
                "+15551234567", null, "ext-1", "sign-1", null));

        assertEquals(1L, plan.providerConfig().getId());
        assertEquals("ext-1", plan.externalTemplateId());
        assertEquals("sign-1", plan.signName());
        verifyNoInteractions(bindingService);
    }

    @Test
    void textWithoutATemplateOrAnIdCannotGoToARegisteredTemplatesProvider() {
        SmsProviderConfig aliyun = provider(2L, SmsProvider.ALIYUN, "Aliyun CN");
        when(dispatcher.resolveProviders(CN_NUMBER)).thenReturn(List.of(aliyun));

        BusinessException e = assertThrows(BusinessException.class,
                () -> planner.plan(request(null, null, null, null)));

        assertTrue(e.getMessage().contains("Aliyun CN #2"), e.getMessage());
        assertTrue(e.getMessage().contains("externalTemplateId"), e.getMessage());
    }

    @Test
    void missingPhoneNumberIsRejected() {
        assertThrows(BusinessException.class,
                () -> planner.plan(new SmsRoutingPlanner.RoutingRequest(null, null, null, null, null)));
    }

    private static SmsRoutingPlanner.RoutingRequest request(Long providerConfigId, String externalTemplateId,
                                                            String signName, SmsTemplate template) {
        return new SmsRoutingPlanner.RoutingRequest(CN_NUMBER, providerConfigId, externalTemplateId, signName, template);
    }

    private static SmsTemplate template(Long id) {
        SmsTemplate template = new SmsTemplate();
        template.setId(id);
        template.setCode("user.verification-code");
        template.setRegionCode("CN");
        return template;
    }

    private static SmsProviderConfig provider(Long id, SmsProvider type, String name) {
        SmsProviderConfig config = new SmsProviderConfig();
        config.setId(id);
        config.setProviderType(type);
        config.setName(name);
        config.setSenderId(name);
        config.setActive(true);
        return config;
    }

    private static SmsTemplateProviderBinding binding(Long providerConfigId, String externalTemplateId) {
        SmsTemplateProviderBinding binding = new SmsTemplateProviderBinding();
        binding.setTemplateId(10L);
        binding.setProviderConfigId(providerConfigId);
        binding.setExternalTemplateId(externalTemplateId);
        binding.setActive(true);
        return binding;
    }
}
