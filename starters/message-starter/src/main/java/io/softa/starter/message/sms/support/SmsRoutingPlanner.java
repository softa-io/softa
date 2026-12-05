package io.softa.starter.message.sms.support;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import io.softa.framework.base.exception.BusinessException;
import io.softa.starter.message.sms.entity.SmsProviderConfig;
import io.softa.starter.message.sms.entity.SmsTemplate;
import io.softa.starter.message.sms.entity.SmsTemplateProviderBinding;
import io.softa.starter.message.sms.service.SmsTemplateProviderBindingService;

/**
 * Builds the final SMS provider plan for one recipient.
 * <p>
 * The planner keeps the model explicit:
 * <ul>
 *   <li>country routing says which provider accounts may serve the recipient, and in what order —
 *       the only order there is;</li>
 *   <li>the first of them that can send the message is used. Every provider can send rendered text
 *       except one that sends only templates registered with it (Aliyun Mainland, Tencent Cloud):
 *       that one needs a registered template id — the caller's, else the template row's binding for
 *       it — and is skipped without one;</li>
 *   <li>the send record stores one selected provider and replays that provider
 *       on retry. Provider switching is not a failure-handling mechanism.</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class SmsRoutingPlanner {

    private final SmsProviderDispatcher dispatcher;

    private final SmsTemplateProviderBindingService bindingService;

    /**
     * Build a route from the immutable acceptance snapshot. The template row was
     * already resolved for the number's country, so rendering and the registered
     * template ids come from the same row.
     */
    public Plan plan(RoutingRequest request) {
        String phoneNumber = request.phoneNumber();
        if (!StringUtils.hasText(phoneNumber)) {
            throw new BusinessException("Phone number is required for SMS dispatch");
        }
        List<SmsProviderConfig> providers = request.providerConfigId() != null
                ? List.of(dispatcher.resolveProviderById(request.providerConfigId()))
                : dispatcher.resolveProviders(phoneNumber);
        Map<Long, String> registeredIds = registeredIds(request.template());

        List<SmsProviderConfig> skipped = new ArrayList<>();
        for (SmsProviderConfig provider : providers) {
            if (provider.getProviderType() == null || !provider.getProviderType().isRegisteredTemplatesOnly()) {
                return new Plan(provider, request.externalTemplateId(), request.signName());
            }
            String registeredId = firstText(request.externalTemplateId(), registeredIds.get(provider.getId()));
            if (registeredId != null) {
                return new Plan(provider, registeredId, firstText(request.signName(), provider.getSenderId()));
            }
            skipped.add(provider);
        }
        throw noRegisteredTemplate(request.template(), skipped);
    }

    /** The enabled registered template ids of a template row, by provider config id. */
    private Map<Long, String> registeredIds(SmsTemplate template) {
        if (template == null || template.getId() == null) {
            return Map.of();
        }
        return bindingService.findByTemplateId(template.getId()).stream()
                .filter(binding -> StringUtils.hasText(binding.getExternalTemplateId()))
                .collect(Collectors.toMap(SmsTemplateProviderBinding::getProviderConfigId,
                        SmsTemplateProviderBinding::getExternalTemplateId, (first, second) -> first));
    }

    private static BusinessException noRegisteredTemplate(SmsTemplate template, List<SmsProviderConfig> skipped) {
        String providers = skipped.stream().map(SmsRoutingPlanner::describe).collect(Collectors.joining(" or "));
        if (template == null) {
            return new BusinessException("No routed SMS provider can send this text: {0} send only templates "
                    + "registered with them, and no registered template id (externalTemplateId) was given.", providers);
        }
        return new BusinessException("SMS template ''{0}'' ({1}) has no registered template id for {2}.",
                template.getCode(), template.getRegionCode(), providers);
    }

    private static String describe(SmsProviderConfig provider) {
        return (StringUtils.hasText(provider.getName()) ? provider.getName() : String.valueOf(provider.getProviderType()))
                + " #" + provider.getId();
    }

    private static String firstText(String preferred, String fallback) {
        if (StringUtils.hasText(preferred)) {
            return preferred;
        }
        return StringUtils.hasText(fallback) ? fallback : null;
    }

    /** Immutable input captured by the acceptance handler before routing. */
    public record RoutingRequest(String phoneNumber,
                                 Long providerConfigId,
                                 String externalTemplateId,
                                 String signName,
                                 SmsTemplate template) {}

    public record Plan(SmsProviderConfig providerConfig,
                       String externalTemplateId,
                       String signName) {}
}
