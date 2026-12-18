package io.softa.starter.user.service.impl;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.starter.user.constant.RoleConstant;
import io.softa.starter.user.entity.Role;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserRoleRel;
import io.softa.starter.user.service.RoleService;
import io.softa.starter.user.service.UserRoleRelService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Who is a tenant administrator, and who may move where an administrator's codes go.
 *
 * <p>An administrator's account is entered with a verification code and nothing else. Update Login Contacts
 * and Unbind &amp; Re-invite both point an account at the mobile on the employee record — which HR
 * edits. So on an administrator's account they are an administrator's to do: otherwise whoever may
 * edit that record and reset accounts writes their own number there, resets the administrator, and
 * signs in as them.
 */
class AdministratorAccountsTest {

    private static final Long ACME = 10L;
    private static final long ADMIN_ROLE = 1L;
    private static final long HR_ROLE = 2L;
    private static final long SUPER_ADMIN_ROLE = 3L;
    private static final long ADMIN = 100L;
    private static final long HR = 200L;
    private static final long EMPLOYEE = 300L;
    private static final long PLATFORM_OPS = 400L;

    private final List<Role> roles = new ArrayList<>();
    private final List<UserRoleRel> grants = new ArrayList<>();
    private final UserRoleRelService grantService = mock(UserRoleRelService.class);
    private final RoleService roleService = mock(RoleService.class);
    private final AdministratorAccounts administrators = new AdministratorAccounts(grantService, roleService);

    AdministratorAccountsTest() {
        when(grantService.searchList(any(FlexQuery.class))).thenAnswer(call -> grants.stream()
                .filter(grant -> AccountRows.matches(call.<FlexQuery>getArgument(0).getFilters(), grant)).toList());
        when(roleService.searchList(any(FlexQuery.class))).thenAnswer(call -> roles.stream()
                .filter(role -> AccountRows.matches(call.<FlexQuery>getArgument(0).getFilters(), role)).toList());
        role(ADMIN_ROLE, RoleConstant.CODE_TENANT_ADMIN);
        role(HR_ROLE, "HR_ADMIN");
        role(SUPER_ADMIN_ROLE, RoleConstant.CODE_SUPER_ADMIN);
        grant(ADMIN, ADMIN_ROLE);
        grant(HR, HR_ROLE);
        grant(PLATFORM_OPS, SUPER_ADMIN_ROLE);
    }

    private Role role(long id, String code) {
        Role role = new Role();
        role.setId(id);
        role.setCode(code);
        role.setActive(true);
        roles.add(role);
        return role;
    }

    private void grant(long accountId, long roleId) {
        UserRoleRel grant = new UserRoleRel();
        grant.setUserId(accountId);
        grant.setRoleId(roleId);
        grants.add(grant);
    }

    private static UserAccount account(long id) {
        UserAccount account = new UserAccount();
        account.setId(id);
        account.setTenantId(ACME);
        return account;
    }

    private static void as(Long callerId, Runnable action) {
        Context context = new Context();
        context.setTenantId(ACME);
        context.setUserId(callerId);
        ContextHolder.runWith(context, action);
    }

    // ── who is one ───────────────────────────────────────────────────

    @Test
    void anAccountHoldingTheRole_isATenantAdministrators() {
        assertThat(administrators.isTenantAdmin(ADMIN)).isTrue();
        assertThat(administrators.isTenantAdmin(HR)).isFalse();
        assertThat(administrators.isTenantAdmin(EMPLOYEE)).isFalse();
        assertThat(administrators.isTenantAdmin(null)).isFalse();
        // The platform's own role is not the tenant's.
        assertThat(administrators.isTenantAdmin(PLATFORM_OPS)).isFalse();
    }

    @Test
    void aDisabledRole_makesNobodyAnAdministrator() {
        roles.get(0).setActive(false);

        assertThat(administrators.isTenantAdmin(ADMIN)).isFalse();
    }

    @Test
    void theRoleIsToldByItsCode_whicheverTenantsItIs() {
        role(9L, RoleConstant.CODE_TENANT_ADMIN);

        assertThat(administrators.isTenantAdminRole(ADMIN_ROLE)).isTrue();
        assertThat(administrators.isTenantAdminRole(9L)).isTrue();
        assertThat(administrators.isTenantAdminRole(HR_ROLE)).isFalse();
        assertThat(administrators.isTenantAdminRole(null)).isFalse();
    }

    // ── who may reset or re-invite one ───────────────────────────────

    @Test
    void hrMayNotResetAnAdministratorsAccount_whateverTheirPermissionsSay() {
        as(HR, () -> assertThatThrownBy(() -> administrators.requireAdministratorFor(account(ADMIN), "reset"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("Only a tenant administrator can reset a tenant administrator's account."));
    }

    @Test
    void anotherAdministratorMay() {
        grant(500L, ADMIN_ROLE);

        as(500L, () -> assertThatCode(() -> administrators.requireAdministratorFor(account(ADMIN), "reset"))
                .doesNotThrowAnyException());
    }

    @Test
    void thePlatformsSuperAdministratorMay_itIsWhoATenantCallsWhenItsOnlyAdministratorIsLockedOut() {
        as(PLATFORM_OPS, () -> assertThatCode(
                () -> administrators.requireAdministratorFor(account(ADMIN), "unbind and re-invite"))
                .doesNotThrowAnyException());
    }

    @Test
    void anAccountThatIsNotAnAdministrators_isAnybodysWithThePermission() {
        as(HR, () -> assertThatCode(() -> administrators.requireAdministratorFor(account(EMPLOYEE), "reset"))
                .doesNotThrowAnyException());
    }

    @Test
    void aCallWithNoUserBehindIt_passes() {
        as(null, () -> assertThatCode(() -> administrators.requireAdministratorFor(account(ADMIN), "reset"))
                .doesNotThrowAnyException());
    }

    /** A tenant administrator uses a password like anyone in the tenant; codes only is for the platform's and a consultant's. */
    @Test
    void aTenantAdministratorMayHaveAPassword_aPlatformOrConsultantAccountSignsInByCodeOnly() {
        UserAccount admin = account(ADMIN);
        admin.setUsername("E0001");
        assertThat(administrators.codeOnly(admin)).isFalse();
        assertThat(administrators.ownPasswordAllowed(admin, false)).isTrue();

        UserAccount consultant = account(EMPLOYEE);
        consultant.setUsername("C0001");
        consultant.setConsultantId(9L);
        assertThat(administrators.codeOnly(consultant)).isTrue();
        assertThat(administrators.ownPasswordAllowed(consultant, false)).isFalse();

        UserAccount platform = account(PLATFORM_OPS);
        platform.setTenantId(-1L);
        platform.setUsername("ops@example.com");
        assertThat(administrators.codeOnly(platform)).isTrue();
        // The first super-administrator: it holds a password already, and keeps it.
        assertThat(administrators.ownPasswordAllowed(platform, true)).isTrue();
        assertThat(administrators.ownPasswordAllowed(platform, false)).isFalse();

        // No user name, nothing to sign in with a password as.
        assertThat(administrators.ownPasswordAllowed(account(HR), true)).isFalse();
    }

    @Test
    void theRoleHeldNowDecides_notTheOneHeldOnce() {
        // HR was an administrator until the role was taken back.
        as(HR, () -> assertThatThrownBy(() -> administrators.requireAdministratorFor(account(ADMIN), "reset"))
                .isInstanceOf(BusinessException.class));
        // And the target stopped being one: an ordinary account again.
        grants.removeIf(grant -> grant.getUserId() == ADMIN);
        as(HR, () -> assertThatCode(() -> administrators.requireAdministratorFor(account(ADMIN), "reset"))
                .doesNotThrowAnyException());
    }
}
