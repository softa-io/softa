package io.softa.starter.user.service.impl;

import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.web.session.SessionRecord;
import io.softa.framework.web.session.SessionRevokedEvent;
import io.softa.starter.user.entity.UserLoginHistory;
import io.softa.starter.user.enums.LoginChannel;
import io.softa.starter.user.enums.LoginDeviceType;
import io.softa.starter.user.enums.LoginEvent;
import io.softa.starter.user.enums.LoginMethod;
import io.softa.starter.user.enums.LoginStatus;
import io.softa.starter.user.service.UserLoginHistoryService;
import io.softa.starter.user.util.ClientInfo;

/**
 * Writes {@code user_login_history}: sign-in outcomes, lock changes, a password being set, and
 * every session that ended (from {@link SessionRevokedEvent}).
 *
 * <p>A row belongs to the account it is about, in that account's tenant. A password is one
 * account's, so a wrong password, a lock and an unlock are that account's rows and no other
 * tenant's. An attempt that names no account — a code that did not verify, a tenant code or a user
 * name nobody has — has no tenant to belong to: it is one row without account or tenant, which only
 * the platform reads.
 *
 * <p>Never fails its caller. A history row is evidence about a login, not part of it: a write that
 * fails is logged and the login goes on.
 */
@Slf4j
@Component
public class LoginHistoryRecorder {

    @Autowired
    private UserLoginHistoryService historyService;

    /**
     * Record one sign-in event.
     *
     * @param accountId     the account it is about; null when the attempt named none
     * @param tenantId      that account's tenant; null with a null account
     * @param failureReason null for a success; otherwise the refusal's code, or its message when it has none
     */
    public void record(LoginEvent event, Long accountId, Long tenantId,
                       LoginChannel channel, LoginMethod method, String failureReason) {
        ClientInfo client = ClientInfo.current();
        UserLoginHistory row = baseRow(event, accountId, tenantId,
                client.platform(), client.appVersion(), client.deviceModel(), client.osVersion());
        row.setChannel(channel);
        row.setLoginMethod(method);
        row.setFailureReason(StringUtils.abbreviate(failureReason, 255));
        row.setStatus(failureReason == null ? LoginStatus.SUCCESS : LoginStatus.INVALID);
        this.write(row);
    }

    /**
     * The person-keyed form.
     *
     * @deprecated the person is no longer recorded; goes with its last callers.
     */
    @Deprecated
    public void record(LoginEvent event, Long profileId, Long accountId, Long tenantId,
                       LoginChannel channel, LoginMethod method, String failureReason) {
        this.record(event, accountId, tenantId, channel, method, failureReason);
    }

    /** A session moved from one account to another of the accounts its proven identifier opens. */
    public void recordSwitch(Long fromAccountId, Long toAccountId, Long toTenantId) {
        ClientInfo client = ClientInfo.current();
        UserLoginHistory row = baseRow(LoginEvent.TENANT_SWITCHED, toAccountId, toTenantId,
                client.platform(), client.appVersion(), client.deviceModel(), client.osVersion());
        row.setFromAccountId(fromAccountId);
        row.setStatus(LoginStatus.SUCCESS);
        this.write(row);
    }

    /**
     * A session ended. The device columns come from the session — the request that ended it may be
     * an administrator's, on another machine.
     */
    @EventListener
    public void onSessionRevoked(SessionRevokedEvent event) {
        LoginEvent loginEvent = switch (event.reason()) {
            case LOGOUT -> LoginEvent.LOGOUT;
            case ORG_UNAVAILABLE -> LoginEvent.ORG_UNAVAILABLE;
            case RESET_USER, UNBOUND -> LoginEvent.RESET_USER;
            case KICKED_BY_OTHER_DEVICE, PASSWORD_RESET, LOGIN_IDENTIFIER_CHANGED -> LoginEvent.KICKED;
            // The switch writes its own row, naming both accounts; leaving for the tenant list is not an end.
            case SWITCHED_TENANT, LEFT_TENANT -> null;
        };
        if (loginEvent == null) {
            return;
        }
        SessionRecord session = event.session();
        UserLoginHistory row = baseRow(loginEvent, session.accountId(), session.tenantId(),
                session.platform(), session.appVersion(), session.deviceModel(), session.osVersion());
        row.setStatus(LoginStatus.SUCCESS);
        row.setFailureReason(switch (event.reason()) {
            case PASSWORD_RESET -> "Password reset";
            case LOGIN_IDENTIFIER_CHANGED -> "Login email or mobile changed";
            default -> null;
        });
        this.write(row);
    }

    private static UserLoginHistory baseRow(LoginEvent event, Long accountId, Long tenantId,
                                            String platform, String appVersion, String deviceModel,
                                            String osVersion) {
        ClientInfo client = ClientInfo.current();
        UserLoginHistory row = new UserLoginHistory();
        row.setEvent(event);
        row.setUserId(accountId);
        row.setTenantId(tenantId);
        row.setPlatform(platform);
        row.setAppVersion(appVersion);
        row.setDeviceModel(deviceModel);
        row.setOsVersion(osVersion);
        row.setLoginDeviceType(platform == null ? LoginDeviceType.WEB_BROWSER : LoginDeviceType.MOBILE_APP);
        row.setIpAddress(client.ip());
        row.setUserAgent(client.userAgent());
        return row;
    }

    /**
     * Write the row in the tenant it names. Sign-in runs before any tenant is entered, and a session
     * can be ended from another tenant (the platform closing a consultant's access), so the ambient
     * context is not the row's: a context is opened for the row's own tenant, or across tenants for
     * a row that has none.
     */
    private void write(UserLoginHistory row) {
        try {
            Long tenantId = row.getTenantId();
            boolean inThatTenant = ContextHolder.existContext()
                    && Objects.equals(ContextHolder.getContext().getTenantId(), tenantId);
            if (tenantId != null && !inThatTenant) {
                Context context = ContextHolder.existContext()
                        ? new Context(ContextHolder.getContext().getTraceId()) : new Context();
                context.setTenantId(tenantId);
                context.setSkipPermissionCheck(true);
                context.setTriggerFlow(false);
                ContextHolder.runWith(context, () -> historyService.record(row));
            } else if (ContextHolder.existContext()) {
                historyService.record(row);
            } else {
                Context context = new Context();
                context.setCrossTenant(true);
                context.setSkipPermissionCheck(true);
                ContextHolder.runWith(context, () -> historyService.record(row));
            }
        } catch (RuntimeException e) {
            log.warn("Login history not written for event {} of account {}: {}",
                    row.getEvent(), row.getUserId(), e.getMessage());
        }
    }
}
