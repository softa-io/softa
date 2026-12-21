package io.softa.starter.user.provisioning;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import io.softa.framework.base.config.SystemConfig;
import io.softa.framework.base.utils.LambdaUtils;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.service.ModelService;
import io.softa.framework.orm.service.TenantInfoService;
import io.softa.starter.user.config.PlatformAdminProperties;
import io.softa.starter.user.constant.RoleConstant;
import io.softa.starter.user.entity.Role;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserRoleRel;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.UserRoleSource;
import io.softa.starter.user.service.RoleHolders;
import io.softa.starter.user.service.RoleService;
import io.softa.starter.user.service.UserAccountService;
import io.softa.starter.user.service.UserCredentialService;
import io.softa.starter.user.service.UserRoleRelService;

import static io.softa.framework.base.constant.BaseConstant.PLATFORM_TENANT_ID;
import static io.softa.framework.base.context.ContextUtils.inTenantContext;

/**
 * Creates the first platform super-administrator from {@link PlatformAdminProperties} once the application
 * has started.
 *
 * <p>Why at startup rather than through an endpoint: every endpoint that can create an account needs a
 * signed-in caller, and a new database has nobody to sign in as. This used to be a SQL script run by hand
 * after the first boot, carrying a password hash every reader of the repository could see. Here the password
 * comes from the environment, the work runs after the boot DDL has built the schema, and every row goes
 * through the same services as any other account — so a change to the user model cannot leave it behind.
 *
 * <p>A first-deployment bootstrap, not a way to keep adding administrators. Once the platform tenant has any
 * account holding SUPER_ADMIN, it does nothing at all — whatever the configured address. Keyed on the
 * address alone, changing one environment variable would mint another platform administrator, and an
 * environment whose first admin came from elsewhere would gain a second one. The one case it acts again is
 * a platform left with no super-administrator, where it serves as the way back — under an address that has
 * no account yet.
 *
 * <p>Creates, never repairs. An account with this address already in the platform tenant is never touched —
 * above all its password, or this configuration would quietly reset the super-administrator's password on
 * every restart; and a revoked role is not re-granted, because revoking it was someone's decision.
 *
 * <p>The account's user name is the configured address, and the password is its own: the same address on an
 * account of some other tenant is another account, with whatever password that one has. This is the one
 * platform account that signs in with a password — tenant code, address, password — because it is how a
 * deployment with no mail and no SMS configured yet gets configured. Every other platform account signs in
 * with a verification code.
 *
 * <p>That refusal on a platform with no super-administrator stops the boot, naming the way out. Carrying on
 * would leave nobody able to administer the platform, which is what switching this on was meant to prevent.
 */
@Slf4j
@Component
public class PlatformAdminBootstrap {

    private static final String ROLE = "Role";
    private static final String USER_ROLE_REL = "UserRoleRel";

    private final PlatformAdminProperties properties;
    private final UserAccountService accountService;
    private final UserCredentialService credentialService;
    private final RoleService roleService;
    private final UserRoleRelService userRoleRelService;
    private final ModelService<Long> modelService;
    private final TransactionTemplate transactionTemplate;

    /** Absent without tenant-starter; then there is no platform tenant to create, see {@link #platformTenant}. */
    @Autowired(required = false)
    private TenantInfoService tenantInfoService;

    public PlatformAdminBootstrap(PlatformAdminProperties properties,
                                  UserAccountService accountService,
                                  UserCredentialService credentialService,
                                  RoleService roleService,
                                  UserRoleRelService userRoleRelService,
                                  ModelService<Long> modelService,
                                  TransactionTemplate transactionTemplate) {
        this.properties = properties;
        this.accountService = accountService;
        this.credentialService = credentialService;
        this.roleService = roleService;
        this.userRoleRelService = userRoleRelService;
        this.modelService = modelService;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * Runs after the application is ready — after the boot DDL, so every table it writes exists. A failure
     * here stops the application: an operator who switched this on and gets no administrator should hear
     * about it at once, not when they try to sign in.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        if (!properties.isEnabled()) {
            return;
        }
        String email = require(properties.getEmail(), "softa.user.platform-admin.email").trim();
        String password = require(properties.getPassword(), "softa.user.platform-admin.password");
        Long tenantId = platformTenant();
        try {
            // One transaction: a role with no account, or an account with no password, is worse than nothing.
            transactionTemplate.executeWithoutResult(
                    status -> inTenantContext(tenantId, () -> createIfAbsent(email, password)));
        } catch (RuntimeException e) {
            // Several replicas starting together against a fresh database all see no admin and race to create
            // it; the losers hit the account's unique email, or find the winner's account half-way through
            // their checks. Not a failure if the platform has its super-administrator now.
            if (inTenantContext(tenantId, this::platformHasSuperAdmin)) {
                log.info("The platform admin was created concurrently by another instance.");
                return;
            }
            throw e;
        }
    }

    /**
     * The tenant the admin belongs to: the platform tenant under multi-tenancy, made sure of first; none in a
     * single-tenant deployment, which has no tenant row and no tenant check at login.
     */
    private Long platformTenant() {
        if (!SystemConfig.env.isEnableMultiTenancy()) {
            return null;
        }
        if (tenantInfoService == null) {
            throw new IllegalStateException("Multi-tenancy is enabled but there is no TenantInfoService: the "
                    + "platform admin belongs to the platform tenant, which needs the tenant model to exist.");
        }
        tenantInfoService.ensurePlatformTenant();
        if (!tenantInfoService.isTenantActive(PLATFORM_TENANT_ID)) {
            // Left alone on purpose (ensurePlatformTenant never repairs), but every platform account will be
            // refused at login until it is active again, so say so now rather than at the first sign-in.
            log.warn("The platform tenant (id {}) exists but is not active; platform accounts cannot sign in "
                    + "until it is.", PLATFORM_TENANT_ID);
        }
        return PLATFORM_TENANT_ID;
    }

    void createIfAbsent(String email, String password) {
        Optional<Role> superAdmin = superAdminRole();
        if (superAdmin.isPresent() && hasHolder(superAdmin.get().getId())) {
            log.info("The platform already has a super-administrator; not creating {}.", email);
            return;
        }
        // From here on the platform has no super-administrator, so not creating one is a failure.
        if (accountExists(email)) {
            throw new IllegalStateException("The platform has no super-administrator, and " + email
                    + " already has an account in the platform tenant. The bootstrap never changes an existing "
                    + "account: grant it SUPER_ADMIN directly, or configure an address with no account.");
        }
        Long roleId = superAdmin.map(Role::getId).orElseGet(this::createSuperAdminRole);

        // The one platform account with a user name and a password: the address doubles as the user
        // name, so it can be signed in to — tenant code, this address, the password — when mail and
        // SMS are what is not working yet. Every other platform account signs in with a code.
        Long accountId = accountService.registerInvitedUser(email, email, null, null).getId();
        UserAccount account = accountService.getById(accountId).orElseThrow(() ->
                new IllegalStateException("Account " + accountId + " is missing right after its creation."));
        // Goes through the password policy; a weak configured password fails here and rolls everything back.
        credentialService.setPassword(account, password);
        // Active from the start. An invited account is activated by accepting a mailed link, and a fresh
        // deployment may not have mail configured yet — this account is how it gets configured.
        account.setStatus(AccountStatus.ACTIVE);
        account.setActivationTime(LocalDateTime.now());
        accountService.updateOne(account);

        // Through the model service for the same reason as the role: the typed create refuses every
        // SUPER_ADMIN binding, whoever asks, while the write root's guard lets system paths through. What the
        // typed create adds on top — evicting the holder's cached permissions — has nothing to evict for an
        // account that did not exist a moment ago.
        Map<String, Object> grant = new HashMap<>();
        grant.put(LambdaUtils.getAttributeName(UserRoleRel::getUserId), account.getId());
        grant.put(LambdaUtils.getAttributeName(UserRoleRel::getRoleId), roleId);
        // MANUAL, so the dynamic role sync never mistakes it for one of its own and revokes it.
        grant.put(LambdaUtils.getAttributeName(UserRoleRel::getSource), UserRoleSource.MANUAL);
        modelService.createOne(USER_ROLE_REL, grant);
        log.info("Created platform admin {}.", email);
    }

    /**
     * Whether the admin's account exists in the current (platform) tenant. Not {@code getUserByEmail}: that
     * one is cross-tenant, and the same address on an account in some other tenant does not mean this admin
     * exists. Under the platform tenant's context the model layer narrows this to that tenant.
     */
    private boolean accountExists(String email) {
        return accountService.exist(new Filters().eq(UserAccount::getEmail, email));
    }

    private Optional<Role> superAdminRole() {
        return roleService.searchOne(new Filters().eq(Role::getCode, RoleConstant.CODE_SUPER_ADMIN));
    }

    private boolean platformHasSuperAdmin() {
        return superAdminRole().map(role -> hasHolder(role.getId())).orElse(false);
    }

    /** Whether any account in the current (platform) tenant that can act holds this role. */
    private boolean hasHolder(Long roleId) {
        return userRoleRelService.exist(RoleHolders.inForce(new Filters().eq(UserRoleRel::getRoleId, roleId)));
    }

    /**
     * Creates the platform tenant's SUPER_ADMIN role. It needs no grants of its own: what its holders reach is
     * derived from the platform's navigation, not stored on the role.
     *
     * <p>Written through the model service, not {@link RoleService}: the typed create refuses every role
     * that has a code, so that an administrator can never mint a built-in one, and has no notion of the
     * framework doing it. The write root's own guard lets this through for the same reason it lets the
     * built-in role seeds through — the permission check is skipped, which only system paths do.
     */
    private Long createSuperAdminRole() {
        Map<String, Object> role = new HashMap<>();
        role.put(LambdaUtils.getAttributeName(Role::getCode), RoleConstant.CODE_SUPER_ADMIN);
        role.put(LambdaUtils.getAttributeName(Role::getName), "Super Admin");
        role.put(LambdaUtils.getAttributeName(Role::getDescription),
                "Platform administrator. Reaches the platform's own modules, derived from the navigation; needs no grants.");
        role.put(LambdaUtils.getAttributeName(Role::getActive), true);
        Serializable id = modelService.createOne(ROLE, role);
        return ((Number) id).longValue();
    }

    private static String require(String value, String property) {
        if (StringUtils.isBlank(value)) {
            throw new IllegalStateException(property + " is required when softa.user.platform-admin.enabled is true.");
        }
        return value;
    }
}
