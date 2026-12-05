package io.softa.starter.message.sms.entity;

import java.io.Serial;
import lombok.Data;
import lombok.EqualsAndHashCode;

import io.softa.framework.orm.annotation.Field;
import io.softa.framework.orm.annotation.Index;
import io.softa.framework.orm.annotation.Model;
import io.softa.framework.orm.entity.AuditableModel;
import io.softa.framework.orm.enums.FieldType;
import io.softa.framework.orm.enums.IdStrategy;
import io.softa.framework.orm.enums.OnDelete;

/**
 * The id a provider that sends only templates registered with it (Aliyun Mainland, Tencent Cloud —
 * {@link io.softa.starter.message.sms.enums.SmsProvider#isRegisteredTemplatesOnly()}) issued for one
 * {@link SmsTemplate} row's text. Edited as that row's {@code registeredTemplates}.
 * <p>
 * One row of a template is one country's text, and each such provider registers it under its own id,
 * so a row has one binding per provider: with both registered, a country can move from one provider to
 * the other by reordering its routes, or send some templates through each. Bindings do not choose the
 * provider — the country's routes do, in order; routing only skips a registered-templates provider that
 * has no binding for the row. The signature such a provider sends with the id is its config's
 * {@code senderId}.
 * <p>
 * Platform-owned, like the templates and providers it joins: the table is not multi-tenant and has no
 * tenant column.
 */
@Data
@Model(label = "SMS Template Provider Binding", idStrategy = IdStrategy.DISTRIBUTED_LONG,
        activeControl = true,
        defaultOrder = {"templateId", "providerConfigId"})
@Index(indexName = "uk_sms_tmpl_provider", fields = {"templateId", "providerConfigId"}, unique = true,
        message = "This row already has a registered template id for this provider.")
@EqualsAndHashCode(callSuper = true)
public class SmsTemplateProviderBinding extends AuditableModel {

    @Serial
    private static final long serialVersionUID = 1L;

    @Field(label = "ID")
    private Long id;

    // onDelete = CASCADE: a registered id belongs to its template row's text.
    @Field(label = "Template", required = true, fieldType = FieldType.MANY_TO_ONE,
            relatedModel = SmsTemplate.class, onDelete = OnDelete.CASCADE,
            description = "The template row, one country's text, this id was registered for")
    private Long templateId;

    // onDelete = CASCADE: the id was issued by that provider account and means nothing without it.
    @Field(label = "Provider", required = true, fieldType = FieldType.MANY_TO_ONE,
            relatedModel = SmsProviderConfig.class, onDelete = OnDelete.CASCADE,
            description = "Aliyun Mainland or Tencent Cloud: the provider that issued the id")
    private Long providerConfigId;

    @Field(label = "Registered Template ID", required = true, length = 100,
            description = "The id the provider issued for the row's text, e.g. Aliyun SMS_12345678, Tencent 1234567. "
                    + "Register the row's content as it is: the provider fills the same variables into its copy.")
    private String externalTemplateId;

    /**
     * Framework active control: reads are auto-filtered to {@code active = true}, so a disabled binding
     * stops routing this row to its provider without deleting it — the way to send a row through the
     * next route instead.
     */
    @Field(renamedFrom = "isEnabled")
    private Boolean active;
}
