package io.softa.starter.user.service.impl;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.commons.lang3.StringUtils;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.orm.constant.ModelConstant;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.service.ModelService;
import io.softa.framework.orm.service.validation.ModelWriteValidator;
import io.softa.framework.orm.service.validation.WriteContext;
import io.softa.starter.message.service.MessageService;
import io.softa.starter.user.enums.AccountStatus;

/**
 * A tenant administrator's account always has somewhere a verification code can reach.
 *
 * <p>A code is how such an account is joined, and the only way back into it once its password is
 * forgotten: Reset Password is not offered for it ({@link AdministratorAccounts}). "Somewhere" is an
 * email, or a mobile of a country codes are texted to ({@link SmsCodeRoute}) — a number nothing
 * routes to is no way in at all. Two writes could leave the account without one, and both are
 * refused here, at the write roots — the role wizard, the bulk grant, a dynamic role rule, an import
 * and the account form all pass through:
 * <ul>
 *   <li>granting the tenant administrator role to an account no code can reach;</li>
 *   <li>taking the last such contact from an account that holds the role.</li>
 * </ul>
 * Closing an account is not the second: off-boarding moves both aside on purpose, and takes the
 * roles with them. Nor is an account that already had no such contact made worse by being edited:
 * one granted the role before this rule keeps it, and is put right by adding an email.
 */
@Component
@Order(150)
public class TenantAdminContactValidator implements ModelWriteValidator {

    static final String ACCOUNT = "UserAccount";
    static final String GRANT = "UserRoleRel";
    static final String USER_ID = "userId";
    static final String ROLE_ID = "roleId";
    static final String MOBILE = "mobile";
    static final String EMAIL = "email";
    static final String STATUS = "status";

    static final String GRANT_NEEDS_CONTACT = "A tenant administrator signs in with a verification code. "
            + "Give this account an email, or a mobile number a code can be texted to, first.";
    static final String MUST_KEEP_CONTACT = "A tenant administrator signs in with a verification code, "
            + "so this account must keep an email, or a mobile number a code can be texted to.";

    private static final Set<String> MODELS = Set.of(ACCOUNT, GRANT);

    private final AdministratorAccounts administrators;
    private final ModelService<Long> modelService;
    private final MessageService messageService;

    @SuppressWarnings("unchecked")
    public TenantAdminContactValidator(AdministratorAccounts administrators, ModelService<?> modelService,
                                       MessageService messageService) {
        this.administrators = administrators;
        this.modelService = (ModelService<Long>) modelService;
        this.messageService = messageService;
    }

    @Override
    public boolean supports(String modelName) {
        return MODELS.contains(modelName);
    }

    @Override
    public void validateCreate(WriteContext ctx) {
        if (GRANT.equals(ctx.modelName())) {
            this.checkGrant(ctx);
        }
    }

    @Override
    public void validateUpdate(WriteContext ctx) {
        if (GRANT.equals(ctx.modelName())) {
            if (ctx.patch().containsKey(USER_ID) || ctx.patch().containsKey(ROLE_ID)) {
                this.checkGrant(ctx);
            }
        } else {
            this.checkAccount(ctx);
        }
    }

    private void checkGrant(WriteContext ctx) {
        Long roleId = asLong(ctx.row().get(ROLE_ID));
        Long userId = asLong(ctx.row().get(USER_ID));
        if (roleId == null || userId == null) {
            return;
        }
        // One role for a whole batch is the usual write (a role's members, a rule's matches): asked
        // once per role per write.
        boolean adminRole = (Boolean) ctx.scratch().computeIfAbsent(ROLE_ID + ":" + roleId,
                key -> administrators.isTenantAdminRole(roleId));
        if (adminRole && this.noCodeReaches(userId)) {
            ctx.reject(USER_ID, GRANT_NEEDS_CONTACT);
        }
    }

    private void checkAccount(WriteContext ctx) {
        if (!ctx.patch().containsKey(MOBILE) && !ctx.patch().containsKey(EMAIL)) {
            return;
        }
        Map<String, Object> merged = ctx.row();
        Map<String, Object> stored = ctx.originalRow();
        if (this.codeReaches(merged.get(MOBILE), merged.get(EMAIL)) || isClosed(merged.get(STATUS))) {
            return;
        }
        // Only the write that takes the last one away: an account no code reached already is not
        // made worse by being edited.
        if (stored == null || !this.codeReaches(stored.get(MOBILE), stored.get(EMAIL))) {
            return;
        }
        if (administrators.isTenantAdmin(asLong(ctx.id()))) {
            ctx.reject(ctx.patch().containsKey(MOBILE) ? MOBILE : EMAIL, MUST_KEEP_CONTACT);
        }
    }

    /** Whether the account exists and has neither an email nor a mobile a code can be texted to. */
    private boolean noCodeReaches(Long accountId) {
        // In whichever tenant the account is, and whatever the caller may read of it: the question
        // is about the row, not about the caller.
        Context context = ContextHolder.cloneContext();
        context.setCrossTenant(true);
        context.setSkipPermissionCheck(true);
        List<Map<String, Object>> rows = ContextHolder.callWith(context, () -> modelService.searchList(ACCOUNT,
                new FlexQuery(List.of(MOBILE, EMAIL), new Filters().eq(ModelConstant.ID, accountId))));
        return !rows.isEmpty() && !this.codeReaches(rows.get(0).get(MOBILE), rows.get(0).get(EMAIL));
    }

    /** An email always carries a code; a mobile does when its country is one codes are texted to. */
    private boolean codeReaches(Object mobile, Object email) {
        return !isBlank(email) || (!isBlank(mobile) && SmsCodeRoute.reaches(messageService, mobile.toString()));
    }

    private static boolean isBlank(Object value) {
        return value == null || StringUtils.isBlank(value.toString());
    }

    /** The status as an enum or as its stored code, whichever the write carries. */
    private static boolean isClosed(Object status) {
        return status == AccountStatus.DEACTIVATED
                || (status != null && AccountStatus.DEACTIVATED.getStatus().equals(status.toString()));
    }

    /** An id as a number or as the string a client sends; anything else is not an id to look up. */
    private static Long asLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && StringUtils.isNumeric(text.trim())) {
            return Long.valueOf(text.trim());
        }
        return null;
    }
}
