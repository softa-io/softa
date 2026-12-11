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
import io.softa.starter.user.enums.AccountStatus;

/**
 * A tenant administrator's account always has somewhere to send a verification code.
 *
 * <p>Such an account does not sign in with a password ({@link AdministratorAccounts}), so a mobile
 * or an email is the only way into it. Two writes could leave it with neither, and both are refused
 * here, at the write roots — the role wizard, the bulk grant, a dynamic role rule, an import and the
 * account form all pass through:
 * <ul>
 *   <li>granting the tenant administrator role to an account that has no mobile and no email;</li>
 *   <li>clearing the last of the two on an account that holds the role.</li>
 * </ul>
 * Closing an account is not the second: off-boarding moves both aside on purpose, and takes the
 * roles with them.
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
            + "Give this account a mobile number or an email first.";
    static final String MUST_KEEP_CONTACT = "A tenant administrator signs in with a verification code, "
            + "so this account must keep a mobile number or an email.";

    private static final Set<String> MODELS = Set.of(ACCOUNT, GRANT);

    private final AdministratorAccounts administrators;
    private final ModelService<Long> modelService;

    @SuppressWarnings("unchecked")
    public TenantAdminContactValidator(AdministratorAccounts administrators, ModelService<?> modelService) {
        this.administrators = administrators;
        this.modelService = (ModelService<Long>) modelService;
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
        if (adminRole && this.hasNoContact(userId)) {
            ctx.reject(USER_ID, GRANT_NEEDS_CONTACT);
        }
    }

    private void checkAccount(WriteContext ctx) {
        if (!ctx.patch().containsKey(MOBILE) && !ctx.patch().containsKey(EMAIL)) {
            return;
        }
        Map<String, Object> merged = ctx.row();
        Map<String, Object> stored = ctx.originalRow();
        if (!isBlank(merged.get(MOBILE)) || !isBlank(merged.get(EMAIL)) || isClosed(merged.get(STATUS))) {
            return;
        }
        // Only the write that takes the last one away: an account that already had neither is not
        // made worse by being edited.
        if (stored == null || (isBlank(stored.get(MOBILE)) && isBlank(stored.get(EMAIL)))) {
            return;
        }
        if (administrators.isTenantAdmin(asLong(ctx.id()))) {
            ctx.reject(ctx.patch().containsKey(MOBILE) ? MOBILE : EMAIL, MUST_KEEP_CONTACT);
        }
    }

    /** Whether the account exists and has neither a mobile nor an email. */
    private boolean hasNoContact(Long accountId) {
        // In whichever tenant the account is, and whatever the caller may read of it: the question
        // is about the row, not about the caller.
        Context context = ContextHolder.cloneContext();
        context.setCrossTenant(true);
        context.setSkipPermissionCheck(true);
        List<Map<String, Object>> rows = ContextHolder.callWith(context, () -> modelService.searchList(ACCOUNT,
                new FlexQuery(List.of(MOBILE, EMAIL), new Filters().eq(ModelConstant.ID, accountId))));
        return !rows.isEmpty() && isBlank(rows.get(0).get(MOBILE)) && isBlank(rows.get(0).get(EMAIL));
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
