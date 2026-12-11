package io.softa.starter.user.service.impl;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import io.softa.framework.base.constant.BaseConstant;
import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.starter.user.constant.RoleConstant;
import io.softa.starter.user.entity.Role;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserRoleRel;
import io.softa.starter.user.service.RoleService;
import io.softa.starter.user.service.UserRoleRelService;
import org.apache.commons.lang3.StringUtils;

/**
 * Which accounts are administrators' — the ones that do not use a password.
 *
 * <p>An administrator's account opens everything in its tenant, so it signs in only with a
 * verification code sent to its own mobile or email: no password to guess, to share, or to be set
 * by somebody else. That covers an account holding the tenant administrator role, and every
 * account of the platform tenant. (The platform's first super administrator keeps a password — it
 * is how the platform is entered when mail and SMS are down — and is told apart where it is created,
 * not here.)
 *
 * <p>Decided by the role held at the moment of asking. Granting the role does not delete a
 * password, and taking the role back makes the old password work again.
 */
@Component
@RequiredArgsConstructor
public class AdministratorAccounts {

    private final UserRoleRelService userRoleRelService;
    private final RoleService roleService;

    /** Whether the account holds the tenant administrator role now. */
    public boolean isTenantAdmin(Long accountId) {
        if (accountId == null) {
            return false;
        }
        Context context = ContextHolder.cloneContext();
        context.setCrossTenant(true);
        context.setSkipPermissionCheck(true);
        return ContextHolder.callWith(context, () -> {
            Set<Long> roleIds = userRoleRelService.searchList(new FlexQuery(
                            List.of("roleId"), new Filters().eq(UserRoleRel::getUserId, accountId))).stream()
                    .map(UserRoleRel::getRoleId).filter(Objects::nonNull).collect(Collectors.toSet());
            return !roleIds.isEmpty() && !roleService.searchList(new FlexQuery(List.of("id"), new Filters()
                    .in(Role::getId, roleIds)
                    .eq(Role::getActive, true)
                    .eq(Role::getCode, RoleConstant.CODE_TENANT_ADMIN))).isEmpty();
        });
    }

    /** Whether the account is one of the platform tenant's. */
    public static boolean isPlatform(UserAccount account) {
        return account != null && BaseConstant.PLATFORM_TENANT_ID.equals(account.getTenantId());
    }

    /**
     * Whether the account signs in with verification codes only: a consultant's, the platform
     * tenant's, or a tenant administrator's. Such an account is never given a password — no
     * initial password, no reset by code or by link.
     *
     * <p>The first platform super-administrator is the one exception, and it is one by already
     * holding a password: the bootstrap sets it, so that the platform can still be entered when
     * mail and SMS are what is broken. Nothing here takes a password away, and password sign-in
     * asks only whether the account is a tenant administrator's ({@link #isTenantAdmin}) — a
     * consultant's or platform account has no password to sign in with in the first place.
     */
    public boolean codeOnly(UserAccount account) {
        return account != null && (Boolean.TRUE.equals(account.getConsultant()) || isPlatform(account)
                || this.isTenantAdmin(account.getId()));
    }

    /**
     * Whether the account's holder may set or change its password themselves. Not a tenant
     * administrator's; not a consultant's or a platform account's unless it holds one already,
     * which is the platform's first super-administrator; and not an account with no user name,
     * which could never sign in with it.
     */
    public boolean ownPasswordAllowed(UserAccount account, boolean hasPassword) {
        if (account == null || StringUtils.isBlank(account.getUsername()) || this.isTenantAdmin(account.getId())) {
            return false;
        }
        return hasPassword || !(Boolean.TRUE.equals(account.getConsultant()) || isPlatform(account));
    }
}
