package io.softa.starter.message.sms.entity;

import java.io.Serial;
import java.util.List;
import lombok.Data;
import lombok.EqualsAndHashCode;

import io.softa.framework.orm.annotation.Field;
import io.softa.framework.orm.annotation.Index;
import io.softa.framework.orm.annotation.Model;
import io.softa.framework.orm.enums.FieldType;
import io.softa.framework.orm.enums.IdStrategy;
import io.softa.framework.orm.entity.AuditableModel;
import io.softa.starter.message.shared.MessageCategory;
import io.softa.starter.referencedata.entity.CountryRegion;

/**
 * SMS template.
 * <p>
 * A row is one country's version of a template: {@code (code, regionCode)} is unique, and a send
 * renders the row for its code and the country of the number. A country without a row is not sent
 * that template — the first delivery attempt records why — so there is no generic row to fall back
 * on: what a country receives is the row listed for it. Countries whose rules differ (Malaysia blocks
 * links and phone numbers) get their own text this way.
 * <p>
 * Platform-owned: SMS is a platform service, so each row exists once, for
 * every tenant. The table is not multi-tenant and has no tenant column; the
 * tenant a send is made for decides whom its record is filed under and whose
 * monthly quota it draws on, never which template it renders.
 * <p>
 * Content supports {@code {{ variable }}} placeholders rendered by
 * {@link io.softa.framework.base.placeholder.PlaceholderUtils}.
 */
@Data
@Model(label = "SMS Template", idStrategy = IdStrategy.DISTRIBUTED_LONG,
        activeControl = true,
        displayName = {"name", "regionCode"},
        defaultOrder = {"code", "regionCode"})
@Index(indexName = "uk_sms_template_code_region", fields = {"code", "regionCode"}, unique = true,
        message = "This template already has a row for this country.")
@EqualsAndHashCode(callSuper = true)
public class SmsTemplate extends AuditableModel {

    @Serial
    private static final long serialVersionUID = 1L;

    @Field(label = "ID")
    private Long id;

    @Field(required = true, length = 100,
            description = "Template code used for programmatic lookup, e.g. user.verification-code. "
                    + "A code has one row per country it is sent to.")
    private String code;

    @Field(label = "Country", required = true, fieldType = FieldType.MANY_TO_ONE, relatedModel = CountryRegion.class,
            description = "Numbers of this country get this row. Each country a template is sent to has its own "
                    + "row: a country without one cannot be sent this template.")
    private String regionCode;

    @Field(required = true, length = 100)
    private String name;

    @Field(length = 500)
    private String description;

    /** As on a mail template: the variable set ({@code @TemplateVariableSet}) the content is written against. */
    @Field(label = "Variable Set", length = 100,
            description = "Name of the declared set of template variables this template is written "
                    + "against, e.g. user.verification-code. Empty = unchecked.")
    private String variableSetName;

    @Field(fieldType = FieldType.TEXT,
            description = "SMS body template with {{ variable }} placeholders")
    private String content;

    @Field(description = "What messages from this template are for: OTP, Transactional or Marketing. "
            + "Passed to providers that route or price by it (Aliyun Global's Type); empty sends none, "
            + "and the provider applies its own default. A sender's category overrides it.")
    private MessageCategory category;

    /**
     * Framework active control: reads are auto-filtered to {@code active = true},
     * so a disabled row is retired from every list and every resolution without
     * being deleted (rows referenced by send records stay intact). Filter on
     * {@code active} explicitly to see disabled rows.
     */
    @Field(renamedFrom = "isEnabled")
    private Boolean active;

    /** Not copied by Duplicate: a registered id belongs to this row's text, not to a copy of it. */
    @Field(fieldType = FieldType.ONE_TO_MANY, relatedField = "templateId", copyable = false,
            description = "Only for Aliyun Mainland and Tencent Cloud, which send a template registered with them "
                    + "instead of this content: the id each issued for this row's text (e.g. Aliyun SMS_12345678, "
                    + "Tencent 1234567). Other providers send the content and ignore it.")
    private List<SmsTemplateProviderBinding> registeredTemplates;
}
