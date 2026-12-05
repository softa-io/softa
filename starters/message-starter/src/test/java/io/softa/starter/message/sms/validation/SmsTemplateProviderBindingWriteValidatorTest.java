package io.softa.starter.message.sms.validation;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.softa.framework.orm.enums.AccessType;
import io.softa.framework.orm.service.validation.WriteContext;
import io.softa.starter.message.sms.entity.SmsProviderConfig;
import io.softa.starter.message.sms.enums.SmsProvider;
import io.softa.starter.message.sms.service.SmsProviderConfigService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A registered template id is only for a provider that sends templates registered with it. */
class SmsTemplateProviderBindingWriteValidatorTest {

    private SmsTemplateProviderBindingWriteValidator validator;

    @BeforeEach
    void setUp() {
        SmsProviderConfigService configs = mock(SmsProviderConfigService.class);
        when(configs.getById(any())).thenReturn(Optional.empty());
        when(configs.getById(2L)).thenReturn(Optional.of(config(2L, SmsProvider.ALIYUN, "Aliyun CN")));
        when(configs.getById(3L)).thenReturn(Optional.of(config(3L, SmsProvider.TENCENT, "Tencent CN")));
        when(configs.getById(4L)).thenReturn(Optional.of(config(4L, SmsProvider.ONEWAYSMS, "OneWaySMS SG")));
        validator = new SmsTemplateProviderBindingWriteValidator(configs);
    }

    private static SmsProviderConfig config(Long id, SmsProvider type, String name) {
        SmsProviderConfig config = new SmsProviderConfig();
        config.setId(id);
        config.setProviderType(type);
        config.setName(name);
        return config;
    }

    private static WriteContext create(Object providerConfigId) {
        Map<String, Object> row = new HashMap<>();
        row.put("templateId", 10L);
        row.put("providerConfigId", providerConfigId);
        row.put("externalTemplateId", "SMS_1");
        return WriteContext.of("SmsTemplateProviderBinding", AccessType.CREATE, row, null);
    }

    @Test
    void appliesToBindingsOnly() {
        assertThat(validator.supports("SmsTemplateProviderBinding")).isTrue();
        assertThat(validator.supports("SmsTemplate")).isFalse();
    }

    @Test
    void aliyunMainlandAndTencentTakeARegisteredId() {
        for (long id : new long[] {2L, 3L}) {
            WriteContext ctx = create(id);
            validator.validateCreate(ctx);
            assertThat(ctx.hasErrors()).as("provider %s", id).isFalse();
        }
    }

    @Test
    void aProviderThatSendsTheContentIsRefused() {
        WriteContext ctx = create(4L);
        validator.validateCreate(ctx);
        assertThat(ctx.errors()).singleElement().satisfies(error -> {
            assertThat(error.field()).isEqualTo("providerConfigId");
            assertThat(error.message()).contains("OneWaySMS SG sends the content");
        });
    }

    @Test
    void aMissingOrUnknownProviderIsLeftToTheRequiredAndRelationChecks() {
        for (Object id : new Object[] {null, 99L}) {
            WriteContext ctx = create(id);
            validator.validateCreate(ctx);
            assertThat(ctx.hasErrors()).isFalse();
        }
    }
}
