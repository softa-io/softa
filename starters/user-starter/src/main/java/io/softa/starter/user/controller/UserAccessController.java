package io.softa.starter.user.controller;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;

import io.softa.framework.orm.constant.ModelConstant;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.Page;
import io.softa.framework.base.exception.IllegalArgumentException;
import io.softa.framework.base.utils.JsonUtils;
import io.softa.framework.orm.meta.ModelManager;
import io.softa.framework.orm.service.CacheService;
import io.softa.framework.orm.service.ModelService;
import io.softa.framework.web.response.ApiResponse;
import io.softa.starter.user.constant.RoleConstant;
import io.softa.starter.user.dto.EffectivePermissionsView;
import io.softa.starter.user.dto.UiContext;
import io.softa.starter.user.dto.UserRef;
import io.softa.starter.user.entity.UserRoleRel;
import io.softa.starter.user.service.UserRoleRelService;
import io.softa.starter.user.service.UserRosterScope;
import io.softa.starter.user.service.impl.UiContextBuilder;
import io.softa.starter.user.util.ModelRefIds;
import io.softa.starter.user.util.PermissionSnapshotKey;
import io.softa.framework.base.enums.BuiltinRole;

/**
 * Read-only admin API for the user-access (RBAC) management UI — the endpoints
 * the FE {@code user/access} section calls that are NOT plain entity CRUD.
 * Served under {@code /userAccess} (renamed from the generic {@code /admin}; the
 * whole surface — FE {@code src/app/user/access} + this {@code user-starter}
 * controller — is user-module scoped). Sibling {@code NavigationConfigOptionsController}
 * shares the prefix for the role-wizard option endpoints.
 *
 * <h3>{@code GET /userAccess/userRefs}</h3>
 * {@link UserRef} rows for the Add-Members / AssignRoles dialogs: the UserAccount
 * auth identity plus its Organizational identity (employeeId / departmentId /
 * legalEntityId) when the user is linked to an Employee — joined on the BE with
 * one extra IN query so the dialog classifies role-compatibility correctly
 * (reading UserAccount directly made every user look "pure"). Rows are read as
 * {@code Map} (not the entity overload) to sidestep a JsonNode/Long conversion bug
 * on snowflake audit-id columns. A tenant may have more accounts than one call returns, so a
 * caller that knows who it wants names them by {@code ids}, and one that is choosing walks the
 * pages, narrowed by {@code keyword} or to the holders of {@code roleId}.
 *
 * <h3>{@code GET /userAccess/userEffectivePermissions}</h3>
 * The effective permission snapshot for an ARBITRARY user, read straight from the
 * shared cache as raw JSON (the permission engine is the sole builder; it warms a
 * user's entry on that user's own authenticated requests). {@code GET /me/uiContext}
 * serves the CURRENT user the same way. A target user who has not been active since
 * the last cache expiry returns {@code null} here — an accepted degradation for this
 * admin view. The key is scoped by the caller's tenantId (no cross-tenant leak).
 *
 * <h3>Org identity</h3>
 * The employeeId / departmentId / legalEntityId columns come from reading the
 * {@code Employee} model directly (约定读). {@code /userAccess/*} is super-admin
 * only, so the read isn't scope-filtered and needs no permission bypass; a
 * deployment with no {@code Employee} model degrades to pure UserAccount rows.
 */
@Slf4j
@Tag(name = "User Access")
@RestController
@RequestMapping("/userAccess")
@RequiredArgsConstructor
public class UserAccessController {

    /** The most accounts one page returns. */
    private static final int USER_PAGE_CAP = 1000;

    /**
     * The most ids one call names. They ride in the query string, and a request line is refused past a few
     * kilobytes before it reaches this controller: this many 19-digit ids stay well inside that.
     */
    private static final int USER_IDS_CAP = 200;

    private final ModelService<?> modelService;
    private final CacheService cacheService;
    private final UiContextBuilder uiContextBuilder;
    private final UserRosterScope rosterScope;
    private final UserRoleRelService userRoleRelService;

    // ─────────────────────── user refs (member / assign dialogs) ───────────────────────

    /**
     * @param ids        the accounts to return, at most {@value #USER_IDS_CAP}. One that is missing from the
     *                   answer may not be given a role or is not visible to the caller. Present but empty is nobody.
     *                   The other parameters do not apply with it.
     * @param keyword    part of the name, user name, email or mobile, in any case
     * @param roleId     only the accounts holding this role, closed ones included
     * @param pageNumber counting from 1, the default
     * @param pageSize   at most {@value #USER_PAGE_CAP}, the default. A page shorter than this is the last
     */
    @GetMapping("/userRefs")
    @Operation(summary = "User refs (UserAccount + org identity) for admin dialogs — by id, or a page at a time")
    public ApiResponse<List<UserRef>> listUserRefs(
            @RequestParam(value = "ids", required = false) List<Long> ids,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "roleId", required = false) Long roleId,
            @RequestParam(value = "pageNumber", required = false) Integer pageNumber,
            @RequestParam(value = "pageSize", required = false) Integer pageSize) {
        if (ids != null && ids.isEmpty()) {
            return ApiResponse.success(List.of());
        }
        if (ids != null && ids.size() > USER_IDS_CAP) {
            throw new IllegalArgumentException("At most {0} ids can be asked for at a time, but got {1}.",
                    USER_IDS_CAP, ids.size());
        }
        int size = pageSize == null ? USER_PAGE_CAP : pageSize;
        if (size < 1 || size > USER_PAGE_CAP) {
            throw new IllegalArgumentException("Page size must be between 1 and {0}, but got {1}.", USER_PAGE_CAP, size);
        }
        // Through the roster scope, like every other UserAccount read — and additionally without
        // consultants, which is the one place that distinction matters.
        //
        // A consultant IS listed on the account roster, so the customer can suspend one. This is a
        // different question: who may be GRANTED A ROLE. A consultant's reach comes from the
        // tenant's subscription and not from any role, so offering one here would invite an
        // administrator to configure something that decides nothing, and then to wonder why it had
        // no effect. Reading the model raw is what used to put them in the Add-Members and
        // Assign-Roles dialogs.
        List<Map<String, Object>> users = rosterScope.call(() -> {
            Filters wanted = ids != null ? new Filters().in(ModelConstant.ID, ids) : matching(keyword, roleId);
            FlexQuery q = new FlexQuery();
            q.setFields(List.of(
                    "id", "preferredName", "username", "email", "mobile",
                    "status", "createdTime", "updatedTime"));
            q.setFilters(rosterScope.excludeConsultants(rosterScope.scopeByTenant(wanted)));
            if (ids != null) {
                q.setLimitSize(USER_IDS_CAP);
                return modelService.searchList("UserAccount", q);
            }
            return modelService.searchPage("UserAccount", q, Page.ofCursorPage(pageNumber, size)).getRows();
        });

        Map<Long, EmployeeOrgView> ctxByUser = loadOrgContext(users);

        List<UserRef> out = new ArrayList<>(users.size());
        for (Map<String, Object> u : users) {
            Long id = ModelRefIds.extractLongId(u.get("id"));
            EmployeeOrgView ctx = ctxByUser.get(id);
            out.add(new UserRef(
                    id,
                    asString(u.get("preferredName")),
                    asString(u.get("username")),
                    asString(u.get("email")),
                    asString(u.get("mobile")),
                    asString(u.get("status")),
                    asString(u.get("createdTime")),
                    asString(u.get("updatedTime")),
                    ctx == null ? null : ctx.getId(),
                    ctx == null ? null : ctx.getDepartmentId(),
                    ctx == null ? null : ctx.getCompanyId()));
        }
        return ApiResponse.success(out);
    }

    /** The accounts {@code keyword} finds among those holding {@code roleId}; null when neither narrows. */
    private Filters matching(String keyword, Long roleId) {
        Filters filters = null;
        if (StringUtils.isNotBlank(keyword)) {
            String text = keyword.trim();
            filters = Filters.or(new Filters().contains("preferredName", text),
                    new Filters().contains("username", text),
                    new Filters().contains("email", text),
                    new Filters().contains("mobile", text));
        }
        if (roleId != null) {
            List<Long> holders = userRoleRelService.searchList(new Filters().eq(UserRoleRel::getRoleId, roleId))
                    .stream().map(UserRoleRel::getUserId).distinct().toList();
            // Nobody holds it: an id no account has, since an empty IN is not a condition.
            Filters held = new Filters().in(ModelConstant.ID, holders.isEmpty() ? List.of(-1L) : holders);
            filters = filters == null ? held : Filters.and(filters, held);
        }
        return filters;
    }

    /** Resolve employeeId / departmentId / companyId per user by reading the
     *  {@code Employee} model directly, by convention rather than through a shared
     *  contract. Empty map when no {@code Employee}
     *  model exists (non-HR deployment) or on error — degrades to "every user is
     *  pure". {@code /userAccess/*} is super-admin only, so the read is not
     *  scope-filtered (super-admin bypasses) and needs no permission skip. */
    private Map<Long, EmployeeOrgView> loadOrgContext(List<Map<String, Object>> users) {
        if (users.isEmpty() || !ModelManager.existModel("Employee")) return Map.of();
        Set<Long> userIds = new HashSet<>(users.size());
        for (Map<String, Object> u : users) {
            Long id = ModelRefIds.extractLongId(u.get("id"));
            if (id != null) userIds.add(id);
        }
        if (userIds.isEmpty()) return Map.of();
        List<EmployeeOrgView> rows;
        try {
            rows = modelService.searchList("Employee",
                    new FlexQuery(List.of("userId", "id", "departmentId", "companyId"),
                            new Filters().in("userId", userIds)),
                    EmployeeOrgView.class);
        } catch (Throwable t) {
            log.warn("userRefs — Employee read failed; degrading to no org context", t);
            return Map.of();
        }
        Map<Long, EmployeeOrgView> out = new HashMap<>(rows.size());
        for (EmployeeOrgView e : rows) {
            if (e.getUserId() != null) out.put(e.getUserId(), e);
        }
        return out;
    }

    private static String asString(Object v) {
        return v == null ? null : v.toString();
    }

    /** {@code Employee} projection for org-identity enrichment. {@code id} is the
     *  employeeId; department / company may be null. Public + no-arg ctor so
     *  the ModelService Class projection (BeanTool) can populate it. */
    @Data
    public static class EmployeeOrgView {
        private Long userId;
        private Long id;
        private Long departmentId;
        private Long companyId;
    }

    // ─────────────────────── effective permissions (user detail view) ───────────────────────

    /**
     * One user's effective access, cache-first: the engine's live snapshot when it has one, a fresh
     * build when it does not.
     *
     * <p>Both halves used to be wrong. The key was built from {@code ContextHolder}'s tenant — the
     * CALLER's — while {@code userId} names the SUBJECT, and the engine writes each snapshot under the
     * subject's own tenant, so a platform super-admin inspecting another tenant's user could never
     * hit. And on a miss the endpoint simply answered null ("this endpoint no longer builds"), which
     * the panel rendered as a load failure — so the view was permanently blank for any user who had
     * not authenticated within the cache TTL, which is every freshly created account.
     *
     * <p>The subject's tenant is resolved through {@link UserRosterScope}, the same window and the
     * same bounds that let {@code /UserAccount/getById} open the detail page this panel sits on: a
     * platform super-admin reaches roster members across tenants, everyone else stays tenant-local
     * and can therefore only ever inspect their own tenant's users.
     *
     * <p>A rebuild is NOT written back to the engine's key. The engine reads that key as
     * {@code PermissionInfo}; a {@link UiContext}-shaped payload would deserialize with
     * {@code grantedCompanyIds} absent, silently disabling the company row-scope axis for that user
     * until the TTL expired. Rebuilding costs a handful of indexed reads on an admin's single page
     * open, which is not worth that risk.
     */
    @GetMapping("/userEffectivePermissions")
    @Operation(summary = "Effective access for a user — engine snapshot when cached, freshly built otherwise")
    public ApiResponse<EffectivePermissionsView> userEffectivePermissions(@RequestParam("userId") Long userId) {
        return ApiResponse.success(rosterScope.call(() -> {
            Long subjectTenantId = resolveSubjectTenantId(userId);
            if (subjectTenantId == null) {
                // Outside what this caller may read (another tenant's user, or no such account) —
                // same answer as a nonexistent record, mirroring getById's roster behaviour.
                return null;
            }
            JsonNode cached =
                    cacheService.get(PermissionSnapshotKey.forUser(subjectTenantId, userId), JsonNode.class);
            EffectivePermissionsView view = cached != null ? fromSnapshot(cached)
                    : fromUiContext(uiContextBuilder.build(userId, subjectTenantId),
                            uiContextBuilder.modelScopeMapFor(userId));
            if (view.getRoleGrants() == null) {
                // A snapshot cached before per-role grants existed, or a rebuild: read them fresh.
                view.setRoleGrants(uiContextBuilder.roleGrantsFor(userId));
            }
            return view;
        }));
    }

    /** The subject's OWN tenant — the half the old key got wrong. Runs inside the roster window, so a
     *  non-super-admin caller is tenant-filtered by the ORM and simply finds nothing for a user
     *  outside their tenant. */
    private Long resolveSubjectTenantId(Long userId) {
        List<Map<String, Object>> rows = modelService.searchList("UserAccount",
                new FlexQuery(List.of(ModelConstant.TENANT_ID), new Filters().eq(ModelConstant.ID, userId)));
        if (rows.isEmpty()) {
            return null;
        }
        Object tenantId = rows.get(0).get(ModelConstant.TENANT_ID);
        return tenantId instanceof Number n ? n.longValue() : null;
    }

    /** Cache hit — the engine's PermissionInfo JSON is a superset of this view (see
     *  {@link EffectivePermissionsView} on why unknown fields are tolerated). */
    private EffectivePermissionsView fromSnapshot(JsonNode snapshot) {
        EffectivePermissionsView view =
                JsonUtils.jsonNodeToObject(snapshot, EffectivePermissionsView.class);
        view.setSuperAdmin(holdsSuperAdmin(view.getRoleCodes()));
        view.setSource("cache");
        return view;
    }

    /** Cache miss — map the freshly built context onto the same shape. */
    private EffectivePermissionsView fromUiContext(UiContext ui, Map<String, List<JsonNode>> modelScopeMap) {
        EffectivePermissionsView view = new EffectivePermissionsView();
        view.setRoleCodes(ui.getRoleCodes());
        view.setNavigations(ui.getNavigations());
        view.setPermissions(ui.getPermissions());
        view.setModelSensitiveFieldSetsMap(ui.getModelSensitiveFieldSetsMap());
        view.setModelScopeMap(modelScopeMap);
        view.setSuperAdmin(holdsSuperAdmin(ui.getRoleCodes()));
        view.setSource("rebuilt");
        return view;
    }

    private static boolean holdsSuperAdmin(Set<String> roleCodes) {
        return BuiltinRole.SUPER_ADMIN.heldBy(roleCodes);
    }
}
