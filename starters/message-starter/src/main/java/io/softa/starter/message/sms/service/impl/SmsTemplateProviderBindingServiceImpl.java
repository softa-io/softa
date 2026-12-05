package io.softa.starter.message.sms.service.impl;

import java.util.List;
import org.springframework.stereotype.Service;

import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.service.impl.EntityServiceImpl;
import io.softa.starter.message.sms.entity.SmsTemplateProviderBinding;
import io.softa.starter.message.sms.service.SmsTemplateProviderBindingService;

/**
 * Implementation of {@link SmsTemplateProviderBindingService}.
 */
@Service
public class SmsTemplateProviderBindingServiceImpl extends EntityServiceImpl<SmsTemplateProviderBinding, Long>
        implements SmsTemplateProviderBindingService {

    @Override
    public List<SmsTemplateProviderBinding> findByTemplateId(Long templateId) {
        // active = true is appended by the framework's active control.
        return this.searchList(new Filters().eq(SmsTemplateProviderBinding::getTemplateId, templateId));
    }
}
