package io.softa.starter.message.sms.validation;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import io.softa.framework.base.context.ContextUtils;
import io.softa.framework.orm.service.validation.ModelWriteValidator;
import io.softa.framework.orm.service.validation.WriteContext;
import io.softa.starter.message.sms.entity.SmsProviderConfig;
import io.softa.starter.message.sms.enums.SmsProvider;
import io.softa.starter.message.sms.service.SmsProviderConfigService;

/**
 * A registered template id is only for a provider that sends templates registered with it (Aliyun
 * Mainland, Tencent Cloud — {@link SmsProvider#isRegisteredTemplatesOnly()}), on every write path: the
 * Registered Templates table on a template's page (written as that row's one-to-many rows), import and a
 * direct service call. Every other provider sends the rendered content, so an id for it would never be
 * read.
 */
@Component
@Order(150)
public class SmsTemplateProviderBindingWriteValidator implements ModelWriteValidator {

    static final String MODEL = "SmsTemplateProviderBinding";
    static final String PROVIDER_CONFIG_ID = "providerConfigId";

    private final SmsProviderConfigService providerConfigService;

    public SmsTemplateProviderBindingWriteValidator(SmsProviderConfigService providerConfigService) {
        this.providerConfigService = providerConfigService;
    }

    @Override
    public boolean supports(String modelName) {
        return MODEL.equals(modelName);
    }

    @Override
    public void validateCreate(WriteContext ctx) {
        checkProvider(ctx);
    }

    @Override
    public void validateUpdate(WriteContext ctx) {
        if (ctx.patch().containsKey(PROVIDER_CONFIG_ID)) {
            checkProvider(ctx);
        }
    }

    private void checkProvider(WriteContext ctx) {
        // A missing or unknown provider is the required and relation checks' to report.
        if (!(ctx.row().get(PROVIDER_CONFIG_ID) instanceof Number id)) {
            return;
        }
        SmsProviderConfig config = ContextUtils.withoutPermissionChecks(
                () -> providerConfigService.getById(id.longValue()).orElse(null));
        if (config == null || config.getProviderType() == null) {
            return;
        }
        if (!config.getProviderType().isRegisteredTemplatesOnly()) {
            ctx.reject(PROVIDER_CONFIG_ID, "Only Aliyun Mainland and Tencent Cloud send templates registered with "
                    + "them; " + config.getName() + " sends the content, so it takes no registered template id.");
        }
    }
}
