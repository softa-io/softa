package io.softa.starter.message.sms.service;

import java.util.List;

import io.softa.framework.orm.service.EntityService;
import io.softa.starter.message.sms.entity.SmsTemplateProviderBinding;

/**
 * CRUD and query service for {@link SmsTemplateProviderBinding}: the ids that Aliyun Mainland and
 * Tencent Cloud issued for a template row's text.
 */
public interface SmsTemplateProviderBindingService extends EntityService<SmsTemplateProviderBinding, Long> {

    /**
     * The enabled bindings of one template row, at most one per provider.
     *
     * @param templateId the template row's id
     * @return its enabled bindings, or an empty list if none is configured
     */
    List<SmsTemplateProviderBinding> findByTemplateId(Long templateId);
}
