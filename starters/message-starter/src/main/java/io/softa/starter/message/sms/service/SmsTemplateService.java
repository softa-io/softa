package io.softa.starter.message.sms.service;

import java.util.Map;

import io.softa.framework.orm.service.EntityService;
import io.softa.starter.message.sms.entity.SmsTemplate;

/**
 * CRUD and resolution service for {@link SmsTemplate}.
 * <p>
 * SMS templates are platform-owned and exist once, for every tenant, so a code and a country
 * resolve to the same row whatever the send's scope.
 */
public interface SmsTemplateService extends EntityService<SmsTemplate, Long> {

    /**
     * Resolve the <b>active</b> row of template {@code code} for the country {@code regionCode}. There is
     * no fallback to another country's row: a country without a row is not sent the template.
     *
     * @param code       template code, e.g. {@code "user.verification-code"}
     * @param regionCode ISO 3166-1 alpha-2 country of the number, e.g. {@code "MY"}
     * @return the resolved row
     * @throws io.softa.framework.base.exception.BusinessException if the code has no active row for the country
     */
    SmsTemplate resolve(String code, String regionCode);

    /**
     * Render the content of {@code template} by substituting {@code variables}
     * into {@code {{ key }}} placeholders.
     */
    String renderContent(SmsTemplate template, Map<String, Object> variables);
}
