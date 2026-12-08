package io.softa.starter.user.service.impl;

import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import io.softa.framework.base.constant.BaseConstant;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.enums.BuiltinRole;
import io.softa.framework.orm.annotation.SkipPermissionCheck;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.service.ModelService;
import io.softa.starter.user.constant.RoleConstant;
import io.softa.starter.user.dto.EffectiveAccess;
import io.softa.starter.user.dto.RoleGrantView;
import io.softa.starter.user.dto.UiContext;
import io.softa.starter.user.entity.*;
import io.softa.starter.user.service.*;
import io.softa.starter.user.util.JsonArrayUtils;

/**
 * Fallback builder for {@code /me/uiContext} when the permission engine's cached
 * snapshot is cold (Redis miss / not yet warmed / Redis blip).
 *
 * <h3>Why user-starter can build this without the engine</h3>
 * The RBAC config models ({@code Role} / {@code UserRoleRel} / {@code RoleNavigation}
 * / {@code RoleSensitiveFieldSet} / {@code Navigation} / {@code SensitiveFieldSet})
 * are user-starter's OWN entities, so it reads them directly — no dependency on
 * {@code permission-starter}. The engine's {@code DefaultPermissionSnapshotProvider}
 * builds the same shape via 约定读 view DTOs precisely because it's ⊥ of user-starter
 * and can't see these entities; user-starter can.
 *
 * <h3>Output shape</h3>
 * Returns a typed {@link UiContext} — the FE-facing subset of the engine's {@code PermissionInfo}
 * ({@code roleCodes} / {@code navigations} / {@code permissions} / {@code modelSensitiveFieldSetsMap}),
 * so a cache-hit (the engine's serialized {@code PermissionInfo}, deserialized into the same
 * {@code UiContext}) and this cache-miss fallback are identical to the FE. NOT built: {@code superAdmin}
 * (the FE derives it from {@code roleCodes}), {@code permissionCodes} (server-side), and scope rules
 * ({@code modelScopeMap}) — the latter drive server-side row filtering, the FE never reads them, and
 * building them would pull in the engine's {@code ScopeRule} type (permission-starter, ⊥ user-starter).
 *
 * <h3>Consistency caveat</h3>
 * This is a SECOND assembly of "the user's effective nav / permissions" alongside the
 * engine's (which enforces). They derive from the same entities with the same rules
 * (active-role filter, SUPER_ADMIN short-circuit, consultant derivation, ancestor expansion), but a
 * future change must touch both or the FE view drifts from enforcement — a UX/consistency
 * risk, never a security one (the interceptor stays authoritative).
 *
 * <p>The consultant principal is what that caveat looks like when it is missed. It was added to the
 * engine alone, where it made the gate and the row scope work; this build still fell through to
 * empty grants, so the consultant passed every permission check and saw a shell with no menus in
 * it — a drift that reads as broken seed data rather than as a half-applied change.
 *
 * <h3>{@code @SkipPermissionCheck}</h3>
 * {@link #build} reads RBAC config models that a normal user can't see under scope
 * filtering; the annotation (honored on the proxied cross-bean call from
 * {@code MeController}) bypasses the scope aspect for these reads — same reason the
 * former {@code PermissionInfoEnricher.enrich} carried it.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UiContextBuilder {

    private final UserRoleRelService userRoleRelService;
    private final RoleService roleService;
    private final RoleNavigationService roleNavigationService;
    private final RoleSensitiveFieldSetService roleSensitiveFieldSetService;
    private final RoleDataScopeService roleDataScopeService;
    private final NavigationModelResolver navigationModelResolver;
    private final ModelService<?> modelService;

    /** Platform-only nav-id prefixes (never in a tenant admin's grant); from
     *  {@code permission.platform-nav-prefixes}. Field-injected — the ctor is RequiredArgs over finals. */
    @Value("${permission.platform-nav-prefixes:}")
    private String platformNavPrefixesCsv;

    /** Prefixes a tenant AND the platform both work in (pages on multiTenant models, where each side
     *  reads its own rows). A separate list from the one above: that one is what
     *  a tenant admin is kept out of — and decides alone for it, so a platform prefix inside a shared
     *  one carves that subtree out — this is what both are let into. */
    @Value("${permission.shared-nav-prefixes:}")
    private String sharedNavPrefixesCsv;

    /** Plan (entitlement) gate — optional: a pure-enforce deployment without tenant-starter has none,
     *  in which case every module is treated as entitled (no plan narrowing). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private io.softa.framework.orm.service.EntitlementService entitlementService;

    /** leafNavId → root→leaf ancestor chain (inclusive), derived on first use from the Navigation
     *  snapshot {@link NavigationModelResolver} exposes. That snapshot is built at startup and never
     *  changes after, so neither does this; asked before startup, the snapshot refuses. */
    private volatile Map<String, List<String>> ancestorChains;

    /**
     * Build the current user's UI context from user-starter's own RBAC entities.
     * Mirrors the engine's snapshot build (minus scope rules). Never returns null —
     * a user with no active roles yields an empty-grants object.
     */
    @SkipPermissionCheck
    public UiContext build(Long userId) {
        return build(userId, ContextHolder.getContext() == null ? null : ContextHolder.getContext().getTenantId());
    }

    /**
     * Same build, with the tenant supplied explicitly.
     *
     * <p>{@link #build(Long)} reads the tenant off the ambient context, which is right for
     * {@code /me} (caller and subject are the same person) and WRONG whenever an admin builds the
     * context of somebody else: the TENANT_ADMIN branch narrows by the tenant's plan, so a platform
     * super-admin inspecting a tenant admin would otherwise narrow by the PLATFORM tenant's plan and
     * produce a grant set that belongs to nobody. Callers acting on another user pass that user's own
     * tenant.
     */
    @SkipPermissionCheck
    public UiContext build(Long userId, Long tenantId) {
        List<Role> activeRoles = loadActiveRolesFor(userId);
        Set<String> roleCodes = activeRoles.stream()
                .map(Role::getCode)
                .filter(c -> c != null && !c.isEmpty())
                .collect(Collectors.toCollection(LinkedHashSet::new));

        // Derived, never stored — see BuiltinRole.CONSULTANT. Added before the branches below so
        // it reaches the FE in roleCodes as well as steering this build.
        if (isConsultantMembership(userId)) {
            roleCodes.add(BuiltinRole.CONSULTANT.getCode());
        }

        UiContext out = new UiContext();
        out.setRoleCodes(roleCodes);
        boolean superAdmin = BuiltinRole.SUPER_ADMIN.heldBy(roleCodes);

        List<Long> roleIds = activeRoles.stream().map(Role::getId).filter(Objects::nonNull).toList();

        // SUPER_ADMIN → the platform's own navigations and nothing else, mirroring the
        // engine's platformAdminSnapshot. It used to be the empty-grants shape, which was safe only
        // while the gate bypassed a super-admin outright; that bypass is gone, and the two
        // assemblies have to agree or the sidebar stops matching what the gate allows.
        if (superAdmin) {
            return platformAdminGrants(out);
        }

        // Consultant — ahead of the roleless check, which is the whole reason this branch exists.
        // A consultant holds no role rows at all, so the check below would return empty grants and
        // the FE would render a shell with no menus in it.
        if (BuiltinRole.CONSULTANT.heldBy(roleCodes)) {
            return consultantGrants(out, tenantId);
        }

        // No active roles → empty grants.
        if (roleIds.isEmpty()) {
            return emptyGrants(out);
        }

        // TENANT_ADMIN → all tenant-facing navs (all minus platform-only prefixes) narrowed by the
        // tenant's plan, + their permissions, computed at runtime (mirrors
        // DefaultPermissionSnapshotProvider).
        if (BuiltinRole.TENANT_ADMIN.heldBy(roleCodes)) {
            return tenantAdminGrants(out, tenantId);
        }

        // Navigation + permission grants. A tenant's own role never reaches the platform's menus,
        // whatever it was granted (mirrors DefaultPermissionSnapshotProvider): a grant saved before a
        // menu became platform-only, or written around the wizard, opens nothing. Nor past the tenant's
        // plan, as in the engine's build: this build answers /me/uiContext when the engine's snapshot is
        // not cached, and the two have to agree or the menus show what the gate refuses.
        Set<String> navigations = new HashSet<>();
        Set<String> permissions = new HashSet<>();
        boolean tenantSide = isTenantSide(tenantId);
        Set<String> platformPermissions = tenantSide ? platformPermissionIds() : Set.of();
        List<RoleNavigation> navGrants = roleNavigationService.searchList(new FlexQuery(
                List.of("navigationId", "permissionIds"),
                new Filters().in(RoleNavigation::getRoleId, roleIds)));
        PlanGate plan = tenantSide ? planGate(tenantId, navGrants) : PlanGate.ALL;
        for (RoleNavigation rn : navGrants) {
            if (rn.getNavigationId() == null || (tenantSide && isPlatformNav(rn.getNavigationId()))
                    || !plan.allowsNavigation(rn.getNavigationId())) continue;
            navigations.add(rn.getNavigationId());
            for (String pid : JsonArrayUtils.toStringList(rn.getPermissionIds(), true)) {
                if (!platformPermissions.contains(pid) && plan.allowsPermission(pid, rn.getNavigationId())) {
                    permissions.add(pid);
                }
            }
        }

        out.setNavigations(expandAncestors(navigations));
        out.setPermissions(permissions);
        out.setModelSensitiveFieldSetsMap(buildModelSfsMap(roleIds));
        return out;
    }

    /**
     * Row-scope rules for a user, keyed by model and OR-combined across their roles.
     *
     * <p>Deliberately NOT part of {@link UiContext}: that DTO is the {@code /me/uiContext} response
     * and omits scope on purpose (see its javadoc — server-side row-filtering only, and the engine's
     * {@code ScopeRule} type lives in permission-starter, which this module must not depend on). The
     * admin "effective permissions" view does need to SHOW them, so they are exposed here as raw
     * {@link JsonNode} — the wire shape of {@code {scopeType, scopeExpr?}} is identical either way,
     * and the dependency stays absent.
     *
     * <p>Mirrors the engine's own step: SUPER_ADMIN and TENANT_ADMIN carry no scope rows (they bypass
     * or are computed at runtime), so both answer with an empty map rather than a stray read.
     */
    @SkipPermissionCheck
    public Map<String, List<JsonNode>> modelScopeMapFor(Long userId) {
        List<Role> activeRoles = loadActiveRolesFor(userId);
        Set<String> roleCodes = activeRoles.stream()
                .map(Role::getCode)
                .filter(c -> c != null && !c.isEmpty())
                .collect(Collectors.toSet());
        if (BuiltinRole.anyHeldBy(roleCodes, BuiltinRole.SUPER_ADMIN, BuiltinRole.TENANT_ADMIN)) {
            return Map.of();
        }
        List<Long> roleIds = activeRoles.stream().map(Role::getId).filter(Objects::nonNull).toList();
        if (roleIds.isEmpty()) {
            return Map.of();
        }
        Map<String, List<JsonNode>> out = new HashMap<>();
        List<RoleDataScope> grants = roleDataScopeService.searchList(new FlexQuery(
                List.of("model", "dataScopes"),
                new Filters().in(RoleDataScope::getRoleId, roleIds)));
        for (RoleDataScope rds : grants) {
            String model = rds.getModel();
            JsonNode rules = rds.getDataScopes();
            if (model == null || model.isBlank() || rules == null || !rules.isArray()) {
                continue;
            }
            for (JsonNode rule : rules) {
                out.computeIfAbsent(model, k -> new ArrayList<>()).add(rule);
            }
        }
        return out;
    }

    /**
     * Each of a user's roles as a grant pair of its own, for the effective-permissions panel — the
     * shape the engine keeps per role. Empty for the admin principals, which hold no grant rows and
     * bypass the data plane.
     */
    @SkipPermissionCheck
    public List<RoleGrantView> roleGrantsFor(Long userId) {
        List<Role> activeRoles = loadActiveRolesFor(userId);
        Set<String> roleCodes = activeRoles.stream()
                .map(Role::getCode)
                .filter(c -> c != null && !c.isEmpty())
                .collect(Collectors.toSet());
        if (BuiltinRole.anyHeldBy(roleCodes, BuiltinRole.SUPER_ADMIN, BuiltinRole.TENANT_ADMIN)) {
            return List.of();
        }
        Set<Long> grantedRoots = new HashSet<>();
        for (Role role : activeRoles) {
            Set<Long> roots = DepartmentGrants.roots(role.getDepartmentGrant());
            if (roots != null) grantedRoots.addAll(roots);
        }
        Map<Long, String> departmentPaths = DepartmentGrants.idPathsOf(modelService, grantedRoots);
        Map<Long, RoleGrantView> byRole = new LinkedHashMap<>();
        for (Role role : activeRoles) {
            if (role.getId() == null) continue;
            RoleGrantView view = new RoleGrantView();
            view.setRoleId(role.getId());
            view.setRoleCode(role.getCode());
            view.setRoleName(role.getName());
            view.setPermissions(new HashSet<>());
            view.setModelScopeMap(new HashMap<>());
            view.setModelScopeConditions(new HashMap<>());
            view.setModelSensitiveFieldSetsMap(new HashMap<>());
            view.setDepartmentExemptModels(new HashSet<>());
            Set<Long> departments = DepartmentGrants.roots(role.getDepartmentGrant());
            if (departments != null) {
                Set<String> paths = new HashSet<>();
                for (Long department : departments) {
                    String path = departmentPaths.get(department);
                    if (path != null) paths.add(path);
                }
                view.setGrantedDepartmentPaths(paths);
                view.setDepartmentConditions(DepartmentGrants.holderConditions(role.getDepartmentGrant()));
            }
            byRole.put(role.getId(), view);
        }
        if (byRole.isEmpty()) {
            return List.of();
        }
        List<Long> roleIds = new ArrayList<>(byRole.keySet());
        Long tenantId = ContextHolder.getContext() == null ? null : ContextHolder.getContext().getTenantId();
        boolean tenantSide = isTenantSide(tenantId);
        Set<String> platformPermissions = tenantSide ? platformPermissionIds() : Set.of();
        List<RoleNavigation> navGrants = roleNavigationService.searchList(new FlexQuery(
                List.of("roleId", "navigationId", "permissionIds"),
                new Filters().in(RoleNavigation::getRoleId, roleIds)));
        // Narrowed by the plan as the engine narrows each role's pair, so the panel shows what holds.
        PlanGate plan = tenantSide ? planGate(tenantId, navGrants) : PlanGate.ALL;
        for (RoleNavigation rn : navGrants) {
            RoleGrantView view = byRole.get(rn.getRoleId());
            String navId = rn.getNavigationId();
            if (view == null || (tenantSide && navId != null && isPlatformNav(navId))
                    || (navId != null && !plan.allowsNavigation(navId))) {
                continue;
            }
            for (String pid : JsonArrayUtils.toStringList(rn.getPermissionIds(), true)) {
                if (!platformPermissions.contains(pid) && plan.allowsPermission(pid, navId)) {
                    view.getPermissions().add(pid);
                }
            }
        }
        List<String> scopeFields = new ArrayList<>(List.of("roleId", "model", "dataScopes", "scopeCondition"));
        // Asked for only where declared, as the department grant below is.
        if (DepartmentGrants.exemptDeclared()) {
            scopeFields.add("departmentGrantExempt");
        }
        for (RoleDataScope rds : roleDataScopeService.searchList(new FlexQuery(
                scopeFields, new Filters().in(RoleDataScope::getRoleId, roleIds)))) {
            RoleGrantView view = byRole.get(rds.getRoleId());
            if (view != null && rds.getModel() != null && Boolean.TRUE.equals(rds.getDepartmentGrantExempt())) {
                view.getDepartmentExemptModels().add(rds.getModel());
            }
            JsonNode rules = rds.getDataScopes();
            if (view == null || rds.getModel() == null || rds.getModel().isBlank()
                    || rules == null || !rules.isArray() || rules.isEmpty()) {
                continue;
            }
            for (JsonNode rule : rules) {
                view.getModelScopeMap().computeIfAbsent(rds.getModel(), k -> new ArrayList<>()).add(rule);
            }
            JsonNode condition = rds.getScopeCondition();
            if (condition != null && condition.isArray() && !condition.isEmpty()) {
                view.getModelScopeConditions().put(rds.getModel(), condition);
            }
        }
        buildModelSfsMapByRole(roleIds).forEach((roleId, sets) -> {
            RoleGrantView view = byRole.get(roleId);
            if (view != null) view.getModelSensitiveFieldSetsMap().putAll(sets);
        });
        return new ArrayList<>(byRole.values());
    }

    /**
     * Platform administrator: every platform navigation, and no tenant module.
     *
     * <p>The mirror of {@link #tenantAdminGrants} — that one takes everything EXCEPT the platform
     * prefixes. No plan narrowing: a platform module is not something a tenant buys, and there is no
     * subscription on the platform's own tenant to read.
     *
     * <p>The navigations come from the startup snapshot, like the other branches: the seed files holding
     * them load at startup, before the snapshot is built, so the snapshot holds every navigation there is —
     * the Seed Data page's own menu included.
     */
    private UiContext platformAdminGrants(UiContext out) {
        Set<String> navigations = new HashSet<>();
        for (Navigation n : navigationModelResolver.allNavigations()) {
            if (n != null && n.getId() != null && isPlatformAdminNav(n.getId())) {
                navigations.add(n.getId());
            }
        }
        Set<String> permissions = new HashSet<>();
        List<Map<String, Object>> perms = modelService.searchList("Permission",
                new FlexQuery(List.of("id", "navigationId"), new Filters()));
        for (Map<String, Object> p : perms) {
            Object id = p.get("id");
            Object navId = p.get("navigationId");
            if (id != null && navId != null && navigations.contains(navId.toString())) {
                permissions.add(id.toString());
            }
        }
        // With ancestors, like the role-based build. A prefix such as `navigation.users.people.`
        // admits the group's pages and not the `navigation.users` module row above them, and the
        // sidebar asks about that row too — without this the FE had to keep its own copy of the
        // prefix list to reconstruct what the server left out, a third place for one rule to drift.
        out.setNavigations(expandAncestors(navigations));
        out.setPermissions(permissions);
        out.setModelSensitiveFieldSetsMap(Map.of());
        return out;
    }

    /**
     * Consultant grants — every navigation the tenant's plan entitles, exactly like a tenant admin's.
     *
     * <p>Delegates rather than sharing the branch above, and that is the point: these are two rules
     * that happen to agree today, not one rule. The requirement defines a consultant's reach as "the
     * tenant's current subscription, in full", and a tenant admin's is computed the same way — but
     * narrowing consultants later (the platform deciding they should not see payroll, say) needs no
     * new role-configuration surface, only a different body here. Merged into one branch there would
     * be nothing to change without unpicking the two apart first.
     */
    private UiContext consultantGrants(UiContext out, Long tenantId) {
        return tenantAdminGrants(out, tenantId);
    }

    /**
     * True when this membership was minted for a consultant.
     *
     * <p>The same question {@code DefaultPermissionSnapshotProvider} asks of the same column, and
     * deliberately not shared with it: the two starters are independent, so sharing would mean a type
     * in the framework, and "consultant" is not a concept every deployment of the framework has. The
     * duplicated rule is "this column is true" — rename the column and both sides stop compiling.
     * What actually went wrong once was this build not asking at all, which no shared helper fixes.
     */
    private boolean isConsultantMembership(Long userId) {
        if (userId == null) {
            return false;
        }
        List<Map<String, Object>> rows = modelService.searchList("UserAccount",
                new FlexQuery(List.of("consultant"), new Filters().eq("id", userId)));
        if (rows.isEmpty()) {
            return false;
        }
        Object flag = rows.get(0).get("consultant");
        // Boolean or 1/0, depending on how the driver maps the column.
        return Boolean.TRUE.equals(flag) || (flag instanceof Number n && n.intValue() == 1);
    }

    private static UiContext emptyGrants(UiContext out) {
        out.setNavigations(Set.of());
        out.setPermissions(Set.of());
        out.setModelSensitiveFieldSetsMap(Map.of());
        return out;
    }

    /**
     * Tenant super-admin: every tenant-facing nav (all minus platform-only prefixes), narrowed by the
     * tenant's plan, + those navs' permissions. SFS map empty (sees all).
     *
     * <p>The plan narrowing has to happen here, not only on the FE. A tenant admin holds no static nav
     * grants — its access is recomputed on every request — so a downgrade has no rows to strip for it
     * and {@code EntitlementRoleCleanupService} passes it over entirely. Runtime narrowing is therefore
     * the only thing that can take a dropped module away from an admin.
     */
    private UiContext tenantAdminGrants(UiContext out, Long tenantId) {
        Collection<Navigation> allNavs = navigationModelResolver.allNavigations();
        Set<String> entitled = entitledModulesOrNull(tenantId);
        Set<String> navigations = new HashSet<>();
        if (allNavs != null) {
            for (Navigation n : allNavs) {
                if (n != null && n.getId() != null && !isPlatformNav(n.getId())
                        && isEntitled(n.getId(), entitled)) {
                    navigations.add(n.getId());
                }
            }
        }
        Set<String> permissions = new HashSet<>();
        List<Map<String, Object>> perms = modelService.searchList("Permission",
                new FlexQuery(List.of("id", "navigationId"), new Filters()));
        for (Map<String, Object> p : perms) {
            Object id = p.get("id");
            Object navId = p.get("navigationId");
            if (id != null && navId != null && navigations.contains(navId.toString())) {
                permissions.add(id.toString());
            }
        }
        out.setNavigations(navigations);
        out.setPermissions(permissions);
        out.setModelSensitiveFieldSetsMap(Map.of());
        return out;
    }

    /** A tenant other than the platform's own: its roles never reach the platform's menus. */
    private static boolean isTenantSide(Long tenantId) {
        return tenantId != null && !BaseConstant.PLATFORM_TENANT_ID.equals(tenantId);
    }

    /** The permissions that hang off a platform-only navigation; empty when no platform prefix is set. */
    private Set<String> platformPermissionIds() {
        if (platformNavPrefixesCsv == null || platformNavPrefixesCsv.isBlank()) {
            return Set.of();
        }
        Set<String> ids = new HashSet<>();
        for (Map<String, Object> p : modelService.searchList("Permission",
                new FlexQuery(List.of("id", "navigationId"), new Filters()))) {
            Object id = p.get("id");
            Object navId = p.get("navigationId");
            if (id != null && navId != null && isPlatformNav(navId.toString())) {
                ids.add(id.toString());
            }
        }
        return ids;
    }

    /** True when a nav id falls under a configured platform-only prefix (never tenant-facing). */
    private boolean isPlatformNav(String navId) {
        return matchesPrefixCsv(navId, platformNavPrefixesCsv);
    }

    /** What a platform administrator may reach: the platform's own modules plus the shared ones. */
    private boolean isPlatformAdminNav(String navId) {
        return isPlatformNav(navId) || matchesPrefixCsv(navId, sharedNavPrefixesCsv);
    }

    private static boolean matchesPrefixCsv(String navId, String csv) {
        if (csv == null || csv.isBlank()) {
            return false;
        }
        for (String prefix : csv.split(",")) {
            String p = prefix.trim();
            if (!p.isEmpty() && navId.startsWith(p)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Read-only <b>effective</b> access for an admin ROLE (role-detail display), mirroring the runtime
     * bypass computation. {@code SUPER_ADMIN} → every navigation + permission (platform included).
     * {@code TENANT_ADMIN} → all tenant-facing navs (minus platform-only prefixes), narrowed by the
     * tenant's plan ({@code entitledModules}), plus those navs' permissions. Row-scope and sensitive
     * fields are unrestricted (admin bypass), signalled by {@code dataScopeAll}/{@code sensitiveAll}.
     * Returns {@code computed = false} for a non-admin role — the caller then shows that role's static grants.
     */
    @SkipPermissionCheck
    public EffectiveAccess effectiveAccessForRole(String roleCode, Long tenantId) {
        EffectiveAccess out = new EffectiveAccess();
        boolean superAdmin = RoleConstant.CODE_SUPER_ADMIN.equals(roleCode);
        boolean tenantAdmin = RoleConstant.CODE_TENANT_ADMIN.equals(roleCode);
        if (!superAdmin && !tenantAdmin) {
            return out;   // computed = false — non-admin role; the caller renders its static grants.
        }
        Set<String> navigations = new HashSet<>();
        Collection<Navigation> allNavs = navigationModelResolver.allNavigations();
        Set<String> entitled = tenantAdmin ? entitledModulesOrNull(tenantId) : null;
        if (allNavs != null) {
            for (Navigation n : allNavs) {
                if (n == null || n.getId() == null) continue;
                String navId = n.getId();
                // SUPER_ADMIN keeps everything; TENANT_ADMIN drops platform-only + plan-excluded navs.
                if (tenantAdmin && (isPlatformNav(navId) || !isEntitled(navId, entitled))) {
                    continue;
                }
                navigations.add(navId);
            }
        }
        Set<String> permissions = new HashSet<>();
        List<Map<String, Object>> perms = modelService.searchList("Permission",
                new FlexQuery(List.of("id", "navigationId"), new Filters()));
        for (Map<String, Object> p : perms) {
            Object id = p.get("id");
            Object navId = p.get("navigationId");
            if (id != null && navId != null && navigations.contains(navId.toString())) {
                permissions.add(id.toString());
            }
        }
        out.setComputed(true);
        out.setRoleCode(roleCode);
        out.setNavigations(navigations);
        out.setPermissions(permissions);
        out.setDataScopeAll(true);   // admin bypasses row-scope
        out.setSensitiveAll(true);   // admin sees all sensitive fields
        return out;
    }

    /**
     * The tenant's entitled module ids, or {@code null} for "narrow nothing" — no gate installed (bean
     * absent) or no tenant in context. Resolved ONCE per build and passed to {@link #isEntitled}: the
     * resolver is cache-aside, so calling it per nav would spend a Redis round-trip on each of a
     * hundred-odd navigations to re-read one unchanging set.
     */
    private Set<String> entitledModulesOrNull(Long tenantId) {
        if (entitlementService == null || tenantId == null) {
            return null;
        }
        return entitlementService.entitledModules(tenantId);
    }

    /** Plan narrowing — mirrors the FE {@code navigationModuleOf} gating: the module the navigation declares, else
     *  its id's first segment. Null set → everything entitled. */
    private boolean isEntitled(String navId, Set<String> entitled) {
        if (entitled == null) {
            return true;
        }
        String moduleId = NavigationModelResolver.moduleOf(navigationModelResolver, navId);
        return moduleId == null || entitled.contains(moduleId);
    }

    /**
     * Which of a customer tenant's role grants its plan includes: navigations of an entitled module, and
     * permissions registered under such navigations. Mirrors the engine's own gate
     * ({@code DefaultPermissionSnapshotProvider.planGate}); {@link PlanGate#ALL} without a gate.
     */
    private PlanGate planGate(Long tenantId, Collection<RoleNavigation> navGrants) {
        Set<String> entitled = entitledModulesOrNull(tenantId);
        if (entitled == null) {
            return PlanGate.ALL;
        }
        Set<String> permissionIds = new HashSet<>();
        for (RoleNavigation rn : navGrants) {
            permissionIds.addAll(JsonArrayUtils.toStringList(rn.getPermissionIds(), true));
        }
        Map<String, String> navigationOf = new HashMap<>();
        if (!permissionIds.isEmpty()) {
            for (Map<String, Object> p : modelService.searchList("Permission", new FlexQuery(
                    List.of("id", "navigationId"), new Filters().in("id", new ArrayList<>(permissionIds))))) {
                Object id = p.get("id");
                Object navId = p.get("navigationId");
                if (id != null && navId != null) {
                    navigationOf.put(id.toString(), navId.toString());
                }
            }
        }
        return new PlanGate(navId -> navId != null && isEntitled(navId, entitled), navigationOf);
    }

    /**
     * The plan's answer for a role's grants; {@link #ALL} where every grant stands. A permission is judged by
     * the navigation it is registered under, wherever the role row filed it; one the catalog does not know is
     * judged by its row's navigation.
     */
    private record PlanGate(Predicate<String> navigation, Map<String, String> navigationOf) {
        static final PlanGate ALL = new PlanGate(n -> true, Map.of());

        boolean allowsNavigation(String navId) {
            return navigation.test(navId);
        }

        boolean allowsPermission(String permissionId, String rowNavigation) {
            String registered = navigationOf.get(permissionId);
            return navigation.test(registered != null ? registered : rowNavigation);
        }
    }

    /** Roles for a user, filtered to active=true (inactive = revoked, per design §3.5). */
    private List<Role> loadActiveRolesFor(Long userId) {
        List<UserRoleRel> rels = userRoleRelService.searchList(new FlexQuery(
                List.of("roleId"), new Filters().eq(UserRoleRel::getUserId, userId)));
        if (rels.isEmpty()) return List.of();
        Set<Long> roleIds = rels.stream()
                .map(UserRoleRel::getRoleId).filter(Objects::nonNull).collect(Collectors.toSet());
        if (roleIds.isEmpty()) return List.of();
        List<String> fields = new ArrayList<>(List.of("id", "code", "name", "active"));
        // Asked for only where declared, so an application that has not added it reads its roles as before.
        if (DepartmentGrants.declared()) {
            fields.add(DepartmentGrants.FIELD);
        }
        return roleService.searchList(new FlexQuery(
                fields, new Filters().in(Role::getId, roleIds).eq(Role::getActive, true)));
    }

    /** Granted sensitive-field-set ids grouped by their canonical model. SFS id→model
     *  read via ModelService (no SensitiveFieldSetService in user-starter). */
    private Map<String, Set<String>> buildModelSfsMap(List<Long> roleIds) {
        List<RoleSensitiveFieldSet> sfsGrants = roleSensitiveFieldSetService.searchList(new FlexQuery(
                List.of("sensitiveFieldSetId"),
                new Filters().in(RoleSensitiveFieldSet::getRoleId, roleIds)));
        Set<String> sfsIds = new HashSet<>();
        for (RoleSensitiveFieldSet g : sfsGrants) {
            if (g.getSensitiveFieldSetId() != null) sfsIds.add(g.getSensitiveFieldSetId());
        }
        if (sfsIds.isEmpty()) return Map.of();
        List<Map<String, Object>> defs = modelService.searchList("SensitiveFieldSet",
                new FlexQuery(List.of("id", "model"), new Filters().in("id", new ArrayList<>(sfsIds))));
        Map<String, Set<String>> byModel = new HashMap<>();
        for (Map<String, Object> m : defs) {
            Object id = m.get("id");
            Object model = m.get("model");
            if (id == null || model == null) continue;
            byModel.computeIfAbsent(model.toString(), k -> new HashSet<>()).add(id.toString());
        }
        return byModel;
    }

    /** Each role's granted sensitive-field-set ids grouped by their canonical model — every role's
     *  grant rows read in one query and the sets' models in one more, whatever the number of roles. */
    private Map<Long, Map<String, Set<String>>> buildModelSfsMapByRole(List<Long> roleIds) {
        List<RoleSensitiveFieldSet> sfsGrants = roleSensitiveFieldSetService.searchList(new FlexQuery(
                List.of("roleId", "sensitiveFieldSetId"),
                new Filters().in(RoleSensitiveFieldSet::getRoleId, roleIds)));
        Set<String> sfsIds = new HashSet<>();
        for (RoleSensitiveFieldSet g : sfsGrants) {
            if (g.getSensitiveFieldSetId() != null) sfsIds.add(g.getSensitiveFieldSetId());
        }
        if (sfsIds.isEmpty()) return Map.of();
        Map<String, String> modelBySet = new HashMap<>();
        for (Map<String, Object> m : modelService.searchList("SensitiveFieldSet",
                new FlexQuery(List.of("id", "model"), new Filters().in("id", new ArrayList<>(sfsIds))))) {
            Object id = m.get("id");
            Object model = m.get("model");
            if (id != null && model != null) modelBySet.put(id.toString(), model.toString());
        }
        Map<Long, Map<String, Set<String>>> byRole = new HashMap<>();
        for (RoleSensitiveFieldSet g : sfsGrants) {
            String model = g.getSensitiveFieldSetId() == null ? null : modelBySet.get(g.getSensitiveFieldSetId());
            if (g.getRoleId() == null || model == null) continue;
            byRole.computeIfAbsent(g.getRoleId(), k -> new HashMap<>())
                    .computeIfAbsent(model, k -> new HashSet<>()).add(g.getSensitiveFieldSetId());
        }
        return byRole;
    }

    /** A granted child nav implies its container ancestors are visible. */
    private Set<String> expandAncestors(Set<String> leafNavIds) {
        if (leafNavIds.isEmpty()) return Collections.emptySet();
        Set<String> out = new LinkedHashSet<>(leafNavIds);
        Map<String, List<String>> chains = ancestorChains;
        if (chains == null) {
            initAncestorIndex();
            chains = ancestorChains;
        }
        for (String leaf : leafNavIds) {
            List<String> chain = chains.get(leaf);
            if (chain == null) continue;
            for (String id : chain) {
                if (!id.equals(leaf)) out.add(id);
            }
        }
        return out;
    }

    /** Build the leaf→ancestor-chain index from the navigation snapshot. Mirrors the
     *  former {@code PermissionInfoEnricher.initAncestorIndex}: root→leaf order,
     *  cycle guard + depth cap 32. */
    void initAncestorIndex() {
        Collection<Navigation> all = navigationModelResolver.allNavigations();
        if (all == null || all.isEmpty()) {
            ancestorChains = Map.of();
            return;
        }
        Map<String, Navigation> byId = new HashMap<>(all.size());
        for (Navigation n : all) {
            if (n != null && n.getId() != null) byId.put(n.getId(), n);
        }
        Map<String, List<String>> built = new HashMap<>(byId.size());
        for (Navigation n : byId.values()) {
            String leafId = n.getId();
            List<String> chain = new ArrayList<>();
            chain.add(leafId);
            String cursor = n.getParentId();
            int guard = 0;
            Set<String> visited = new HashSet<>();
            visited.add(leafId);
            while (cursor != null && guard++ < 32 && visited.add(cursor)) {
                chain.add(cursor);
                Navigation parent = byId.get(cursor);
                cursor = parent == null ? null : parent.getParentId();
            }
            Collections.reverse(chain);
            built.put(leafId, List.copyOf(chain));
        }
        ancestorChains = Map.copyOf(built);
        log.debug("UiContextBuilder — ancestor chain index built for {} navigation(s)", built.size());
    }
}
