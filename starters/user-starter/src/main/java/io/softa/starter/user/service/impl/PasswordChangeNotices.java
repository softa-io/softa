package io.softa.starter.user.service.impl;

import java.util.ArrayList;
import java.util.List;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;
import lombok.extern.slf4j.Slf4j;

import io.softa.framework.base.context.ContextUtils;
import io.softa.framework.base.message.MessageScope;
import io.softa.framework.orm.service.TenantInfoService;
import io.softa.starter.message.mail.dto.SendMailDTO;
import io.softa.starter.message.service.MessageService;
import io.softa.starter.message.sms.dto.SendSmsDTO;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserSecurityLog;
import io.softa.starter.user.service.MyCredentialService.Contact;
import io.softa.starter.user.service.UserAccountService;
import io.softa.starter.user.service.UserSecurityLogService;
import io.softa.starter.user.template.PasswordChangedVariables;

/**
 * The notice that an account's password was set, changed or reset ({@code user.password-changed}),
 * and the security log row that records it.
 *
 * <p>It goes to the account's mobile and email except the one that proved the change: whoever took
 * that code has just shown they hold it, so telling it again says nothing, while the other contact is
 * where a change made by somebody else gets noticed. Proved by the current password or by an
 * administrator's link, it goes to both; an account with neither is told nothing, and the log row is
 * all there is. The password is never in it.
 */
@Slf4j
@Component
public class PasswordChangeNotices {

    static final String TEMPLATE_PASSWORD_CHANGED = "user.password-changed";

    @Autowired
    private MessageService messageService;

    /** @Lazy: the account service changes passwords and tells of it through this. */
    @Lazy
    @Autowired
    private UserAccountService accountService;

    @Autowired
    private UserSecurityLogService securityLog;

    @Autowired(required = false)
    private TenantInfoService tenantInfoService;

    /**
     * Once the change commits — at once, outside a transaction — tell the contacts that did not prove
     * it, then record the row with the channels and how each send went. A change that rolls back is
     * told to nobody and logged nowhere; a send that fails never undoes it.
     *
     * @param row      the security log row of the change
     * @param provenBy the contact whose code proved the change; null when none did
     */
    public void afterCommit(UserAccount account, UserSecurityLog row, Contact provenBy) {
        Long tenantId = account.getTenantId();
        String mobile = provenBy == Contact.MOBILE ? null : StringUtils.trimToNull(account.getMobile());
        String email = provenBy == Contact.EMAIL ? null : StringUtils.trimToNull(account.getEmail());
        // Read now, while the account is at hand; sent once the change has committed. Platform notices:
        // the platform's template through the platform's servers, filed under the account's tenant.
        PasswordChangedVariables vars = mobile == null && email == null ? null
                : new PasswordChangedVariables(accountService.noticeNameOf(account), this.companyNameOf(tenantId),
                        accountService.noticeTimeOf(account));
        UserSessionServiceImpl.afterCommit(() -> {
            List<String> channels = new ArrayList<>();
            List<String> results = new ArrayList<>();
            if (mobile != null && messageService.canSendSms(mobile, TEMPLATE_PASSWORD_CHANGED)) {
                channels.add("sms");
                results.add("sms:" + remind(tenantId, () -> messageService.sendSms(
                        SendSmsDTO.ofTemplate(mobile, TEMPLATE_PASSWORD_CHANGED, vars, MessageScope.PLATFORM))));
            }
            if (email != null) {
                channels.add("email");
                results.add("email:" + remind(tenantId, () -> messageService.sendMail(
                        SendMailDTO.ofTemplate(List.of(email), TEMPLATE_PASSWORD_CHANGED, vars, MessageScope.PLATFORM))));
            }
            if (!channels.isEmpty()) {
                row.setReminderChannels(String.join(",", channels));
                row.setReminderResult(String.join(",", results));
            }
            securityLog.record(row);
            return 0;
        });
    }

    private String companyNameOf(Long tenantId) {
        if (tenantId == null || tenantInfoService == null) {
            return "";
        }
        return StringUtils.defaultString(tenantInfoService.getTenantName(tenantId));
    }

    /** Send in the account's tenant, "sent" or "failed". */
    private static String remind(Long tenantId, Runnable send) {
        try {
            if (tenantId == null) {
                send.run();
            } else {
                ContextUtils.inTenantContext(tenantId, send);
            }
            return "sent";
        } catch (RuntimeException e) {
            log.error("Password change notice could not be sent: {}", e.getMessage());
            return "failed";
        }
    }
}
