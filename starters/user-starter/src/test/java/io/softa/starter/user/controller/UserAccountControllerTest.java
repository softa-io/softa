package io.softa.starter.user.controller;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.config.SystemConfig;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.UserInfo;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.orm.service.ModelService;
import io.softa.framework.orm.utils.IdUtils;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.web.dto.GetByIdParams;
import io.softa.framework.web.dto.SearchListParams;
import io.softa.framework.web.response.ApiResponse;
import io.softa.starter.user.constant.RoleConstant;
import io.softa.starter.user.dto.InitialPasswordResult;
import io.softa.starter.user.dto.ResetWorkContactsDTO;
import io.softa.starter.user.dto.UnbindAndReinviteDTO;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.service.PermissionCacheInvalidator;
import io.softa.starter.user.service.RoleService;
import io.softa.starter.user.service.UserAccountService;
import io.softa.starter.user.service.UserCredentialService;
import io.softa.starter.user.service.UserInvitationService;
import io.softa.starter.user.service.UserRoleRelService;
import io.softa.starter.user.service.UserRosterScope;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.mockito.ArgumentCaptor;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tests the roles-eviction shadow on {@link UserAccountController}. Editing the
 * {@code roles} ManyToMany via a UserAccount update cascades into
 * {@code user_role_rel} through the generic ORM write, which does NOT publish
 * {@code UserRoleRelChangedEvent} — so the controller must evict that user's
 * cached PermissionInfo itself, and ONLY when the payload actually touched
 * roles.
 *
 * <p>{@code IdUtils.formatMapId} is a static that consults model metadata (not
 * loaded in a unit test), so it is mocked to a no-op; the {@code @DataMask}
 * aspect is inert when the method is invoked directly (no Spring proxy).
 */
@SuppressWarnings({"rawtypes", "unchecked"})
class UserAccountControllerTest {

    private UserAccountController controller;
    private ModelService modelService;
    private PermissionCacheInvalidator invalidator;

    /** {@code SystemConfig.env} is a @PostConstruct singleton; a plain unit test has to supply it. */
    private SystemConfig previousEnv;

    @AfterEach
    void restoreEnv() {
        SystemConfig.env = previousEnv;   // a static — do not leak it into the next test class
    }

    @BeforeEach
    void setUp() {
        previousEnv = SystemConfig.env;
        SystemConfig env = new SystemConfig();
        env.setEnableMultiTenancy(true);
        SystemConfig.env = env;
        controller = new UserAccountController();
        modelService = mock(ModelService.class);
        invalidator = mock(PermissionCacheInvalidator.class);
        ReflectionTestUtils.setField(controller, "modelService", modelService);
        ReflectionTestUtils.setField(controller, "permissionCacheInvalidator", invalidator);
        // The account service carries a contact edit's login identifier before the write it is
        // handed; these cases are about the write, so it simply runs it.
        UserAccountService accountService = mock(UserAccountService.class);
        when(accountService.updateKeepingJoinedContacts(any(), any()))
                .thenAnswer(call -> call.<Supplier<?>>getArgument(1).get());
        ReflectionTestUtils.setField(controller, "service", accountService);
        // The roster window + bounds moved to UserRosterScope; the controller now delegates. Bare
        // mocks are enough for the non-super-admin paths, which return before resolving the roster.
        installRosterScope(mock(RoleService.class));
    }

    /**
     * Every by-id path now asks the roster count before acting — for everyone, consultant rows
     * excluded (see UserAccountByIdHidesConsultantsTest). These cases are about what happens AFTER
     * that gate, so the row is simply visible. Set per case rather than in setUp, because other
     * cases rely on the mock's default 0 to assert the refusal.
     */
    private void rosterSeesTheRow() {
        when(modelService.searchList(eq("UserAccount"), any(FlexQuery.class)))
                .thenReturn(List.of(Map.of("id", 1L)));
        when(modelService.count(eq("UserAccount"), any())).thenReturn(1L);
    }

    private static Map<String, Object> row(Object id, boolean withRoles) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", id);
        row.put("preferredName", "Alice");
        if (withRoles) row.put("roles", List.of("r1", "r2"));
        return row;
    }

    @Test
    void updateOne_rolesChanged_evictsThatUser() {
        rosterSeesTheRow();
        when(modelService.updateOne(eq("UserAccount"), any())).thenReturn(true);

        try (MockedStatic<IdUtils> ignored = Mockito.mockStatic(IdUtils.class)) {
            inTenant(9L, () -> controller.updateOne(row(7L, true)));
        }

        verify(invalidator).evictBatch(9L, Set.of(7L));
    }

    @Test
    void updateOne_stringId_coercedAndEvicted() {
        rosterSeesTheRow();
        when(modelService.updateOne(eq("UserAccount"), any())).thenReturn(true);

        try (MockedStatic<IdUtils> ignored = Mockito.mockStatic(IdUtils.class)) {
            inTenant(9L, () -> controller.updateOne(row("7", true)));
        }

        verify(invalidator).evictBatch(9L, Set.of(7L));
    }

    @Test
    void updateOne_noRolesInPayload_doesNotEvict() {
        rosterSeesTheRow();
        when(modelService.updateOne(eq("UserAccount"), any())).thenReturn(true);

        try (MockedStatic<IdUtils> ignored = Mockito.mockStatic(IdUtils.class)) {
            inTenant(9L, () -> controller.updateOne(row(7L, false)));
        }

        verify(invalidator, never()).evictBatch(any(), any());
    }

    @Test
    void updateOneAndFetch_rolesChanged_evictsThatUser() {
        rosterSeesTheRow();
        when(modelService.updateOneAndFetch(eq("UserAccount"), any(), any()))
                .thenReturn(new HashMap<>());

        try (MockedStatic<IdUtils> ignored = Mockito.mockStatic(IdUtils.class)) {
            inTenant(9L, () -> controller.updateOneAndFetch(row(7L, true)));
        }

        verify(invalidator).evictBatch(9L, Set.of(7L));
    }

    // ─── the derived `locked` flag is not writable ───

    /**
     * The payload a browser sends when the account form was rendered from model metadata: every
     * displayed field comes back, {@code locked} among them, because the readonly flag the form
     * would have obeyed lives in {@code sys_field} and is not there until the metadata scanner has
     * run. The annotation on {@link UserAccount#getLocked()} is read from that same row, so in this
     * window the controller's own strip is the only thing standing between the request and
     * {@code UPDATE user_account SET locked = ?}.
     */
    private static Map<String, Object> rowWithLock(Object id) {
        Map<String, Object> row = row(id, false);
        row.put("locked", true);
        return row;
    }

    @Test
    void updateOne_doesNotWriteTheDerivedLock_butKeepsEveryOtherKey() {
        rosterSeesTheRow();
        when(modelService.updateOne(eq("UserAccount"), any())).thenReturn(true);
        ArgumentCaptor<Map<String, Object>> sent = ArgumentCaptor.forClass(Map.class);

        try (MockedStatic<IdUtils> ignored = Mockito.mockStatic(IdUtils.class)) {
            inTenant(9L, () -> controller.updateOne(rowWithLock(7L)));
        }

        verify(modelService).updateOne(eq("UserAccount"), sent.capture());
        // Load-bearing: the key never reaches the ORM, so no SET clause is rendered for a column
        // that is orphaned on an upgraded database and absent on a converged one.
        assertThat(sent.getValue()).doesNotContainKey("locked");
        // ...and the strip is surgical — the rest of the form still saves.
        assertThat(sent.getValue()).containsEntry("preferredName", "Alice").containsEntry("id", 7L);
    }

    @Test
    void updateOneAndFetch_doesNotWriteTheDerivedLock_butKeepsEveryOtherKey() {
        rosterSeesTheRow();
        when(modelService.updateOneAndFetch(eq("UserAccount"), any(), any())).thenReturn(new HashMap<>());
        ArgumentCaptor<Map<String, Object>> sent = ArgumentCaptor.forClass(Map.class);

        try (MockedStatic<IdUtils> ignored = Mockito.mockStatic(IdUtils.class)) {
            inTenant(9L, () -> controller.updateOneAndFetch(rowWithLock(7L)));
        }

        verify(modelService).updateOneAndFetch(eq("UserAccount"), sent.capture(), any());
        assertThat(sent.getValue()).doesNotContainKey("locked");
        assertThat(sent.getValue()).containsEntry("preferredName", "Alice").containsEntry("id", 7L);
    }

    @Test
    void createOne_neverForwardsACallerSuppliedLock() {
        // The create endpoints do not pass the row to the write pipeline at all — inviteFromRow
        // reads named keys and builds the account itself. This pins that: only the policyId patch
        // reaches modelService, and it carries id + policyId, nothing the caller smuggled in.
        UserAccountService accountService = mock(UserAccountService.class);
        UserAccount created = new UserAccount();
        created.setId(7L);
        when(accountService.registerInvitedUser(any(), any(), any(), any())).thenReturn(created);
        ReflectionTestUtils.setField(controller, "service", accountService);

        Map<String, Object> row = rowWithLock(null);
        row.put("email", "alice@example.com");
        row.put("policyId", 3L);
        ArgumentCaptor<Map<String, Object>> sent = ArgumentCaptor.forClass(Map.class);

        inTenant(9L, () -> controller.createOne(row));

        verify(modelService).updateOne(eq("UserAccount"), sent.capture());
        assertThat(sent.getValue()).doesNotContainKey("locked")
                .containsOnlyKeys("id", "policyId");
    }

    private static void inTenant(Long tenantId, Runnable action) {
        Context ctx = new Context();
        ctx.setTenantId(tenantId);
        ContextHolder.runWith(ctx, action);
    }

    // ─── the roster's cross-tenant window ───

    /**
     * The super-admin's account list spans tenants by definition (every tenant's admins, plus its own
     * tenant's users), so these reads run inside a deliberate cross-tenant window. It has to be
     * exactly that narrow: opened only for the super-admin, and only around this read. The check is
     * on the context the search observes, because that is what the ORM consults when it decides
     * whether to append {@code tenant_id = ?}.
     */
    private Boolean crossTenantSeenBySearch(Set<String> roleCodes) {
        AtomicReference<Boolean> seen = new AtomicReference<>();
        when(modelService.searchList(eq("UserAccount"), any())).thenAnswer(inv -> {
            seen.set(ContextHolder.getContext().isCrossTenant());
            return List.of();
        });
        Context ctx = new Context();
        ctx.setTenantId(9L);
        ctx.setRoleCodes(roleCodes);
        ContextHolder.runWith(ctx, () -> controller.searchList(null));
        return seen.get();
    }

    @Test
    void searchList_superAdmin_readsInsideACrossTenantWindow() {
        installRosterScope(roleServiceReturningNoAdminRoles());

        assertThat(crossTenantSeenBySearch(Set.of(RoleConstant.CODE_SUPER_ADMIN))).isTrue();
    }

    @Test
    void searchList_tenantAdmin_staysTenantIsolated() {
        // A TENANT_ADMIN is the whole point of the distinction: it administers users, but only its
        // own tenant's. If the window keyed off "is an admin" rather than "is THE platform admin",
        // this is the test that would fail.
        assertThat(crossTenantSeenBySearch(Set.of(RoleConstant.CODE_TENANT_ADMIN))).isFalse();
    }

    @Test
    void searchList_ordinaryUser_staysTenantIsolated() {
        assertThat(crossTenantSeenBySearch(Set.of("HR"))).isFalse();
    }

    @Test
    void searchList_leavesTheOuterContextUntouched() {
        // The window is scoped to the read. A leak would hand the rest of the request — including any
        // write — an un-isolated context.
        installRosterScope(roleServiceReturningNoAdminRoles());
        when(modelService.searchList(eq("UserAccount"), any())).thenReturn(List.of());

        Context ctx = new Context();
        ctx.setTenantId(9L);
        ctx.setRoleCodes(Set.of(RoleConstant.CODE_SUPER_ADMIN));
        ContextHolder.runWith(ctx, () -> controller.searchList(null));

        assertThat(ctx.isCrossTenant()).isFalse();
    }

    /** Install a UserRosterScope backed by the given RoleService — the roster resolution the
     *  controller used to do itself. */
    private void installRosterScope(RoleService roleService) {
        ReflectionTestUtils.setField(controller, "rosterScope",
                new UserRosterScope(roleService, mock(UserRoleRelService.class)));
    }

    private static RoleService roleServiceReturningNoAdminRoles() {
        RoleService roleService = mock(RoleService.class);
        when(roleService.searchList(any(Filters.class))).thenReturn(List.of());
        return roleService;
    }

    // ─── the derived password flags on the roster ───

    /**
     * The lock and the "initial password not changed yet" mark live on the account's credential,
     * and a row reports them as extra axes next to its status — so the list derives them per row,
     * and cheaply.
     */
    private static Map<String, Object> accountRow(Object accountId) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", accountId);
        row.put("status", "Active");
        return row;
    }

    private UserCredentialService credentials(Set<Long> locked, Set<Long> initial) {
        UserCredentialService credentialService = mock(UserCredentialService.class);
        when(credentialService.findPasswordLockedAccounts(any())).thenReturn(locked);
        when(credentialService.findInitialPasswordAccounts(any())).thenReturn(initial);
        when(credentialService.findExpiredInitialPasswordAccounts(any())).thenReturn(Set.of());
        ReflectionTestUtils.setField(controller, "credentialService", credentialService);
        return credentialService;
    }

    private List<Map<String, Object>> searchListAsHr(List<Map<String, Object>> stored) {
        when(modelService.searchList(eq("UserAccount"), any())).thenReturn(stored);
        Context ctx = new Context();
        ctx.setTenantId(9L);
        ctx.setRoleCodes(Set.of("HR"));
        return ContextHolder.callWith(ctx, () -> controller.searchList(null).getData());
    }

    @Test
    void searchList_badgesEachAccountsOwnLockAndInitialPassword_inOneReadEach() {
        // Two accounts: 100 is locked, 200 holds a password an administrator set. The status stays
        // whatever it was — these are extra axes, not status values.
        UserCredentialService credentialService = credentials(Set.of(100L), Set.of(200L));

        List<Map<String, Object>> rows = searchListAsHr(List.of(accountRow(100L), accountRow(200L)));

        assertThat(rows.get(0)).containsEntry("locked", true).containsEntry("initialPassword", false)
                .containsEntry("status", "Active");
        assertThat(rows.get(1)).containsEntry("locked", false).containsEntry("initialPassword", true);
        // The whole page is resolved together. Per-row lookups would put one credential query on
        // the roster read for every account listed.
        verify(credentialService, times(1)).findPasswordLockedAccounts(Set.of(100L, 200L));
        verify(credentialService, times(1)).findInitialPasswordAccounts(Set.of(100L, 200L));
    }

    @Test
    void searchList_anInitialPasswordPastItsExpiry_isAlsoMarkedExpired() {
        // 200 holds an initial password that has expired, 300 one that has not.
        UserCredentialService credentialService = credentials(Set.of(), Set.of(200L, 300L));
        when(credentialService.findExpiredInitialPasswordAccounts(any())).thenReturn(Set.of(200L));

        List<Map<String, Object>> rows = searchListAsHr(List.of(accountRow(200L), accountRow(300L)));

        assertThat(rows.get(0)).containsEntry("initialPassword", true).containsEntry("initialPasswordExpired", true)
                .containsEntry("status", "Active");
        assertThat(rows.get(1)).containsEntry("initialPassword", true).containsEntry("initialPasswordExpired", false);
        verify(credentialService, times(1)).findExpiredInitialPasswordAccounts(Set.of(200L, 300L));
    }

    @Test
    void searchList_notChangedAndNotExpired_becomesBothIdLists() {
        // The list's "Not changed" choice: still on an initial password, and not one that has expired.
        UserCredentialService credentialService = credentials(Set.of(), Set.of());
        when(credentialService.findInitialPasswordAccounts()).thenReturn(Set.of(200L, 300L));
        when(credentialService.findExpiredInitialPasswordAccounts()).thenReturn(Set.of(200L));

        Filters sent = searchedAsHrWith(Filters.and(new Filters().eq("initialPassword", true),
                new Filters().eq("initialPasswordExpired", false))).getFilters();

        assertThat(sent.extractFields()).containsOnly("id");
        assertThat(sent.toString()).contains("300").contains("NOT IN");
    }

    private FlexQuery searchedAsHrWith(Filters filters) {
        when(modelService.searchList(eq("UserAccount"), any())).thenReturn(List.of());
        SearchListParams params = new SearchListParams();
        params.setFilters(filters);
        Context ctx = new Context();
        ctx.setTenantId(9L);
        ctx.setRoleCodes(Set.of("HR"));
        ContextHolder.runWith(ctx, () -> controller.searchList(params));
        ArgumentCaptor<FlexQuery> query = ArgumentCaptor.forClass(FlexQuery.class);
        verify(modelService).searchList(eq("UserAccount"), query.capture());
        return query.getValue();
    }

    @Test
    void searchList_filterOnInitialPassword_becomesTheAccountsThatHoldOne() {
        // The mark lives on the credential: the account table has no column to compare.
        UserCredentialService credentialService = credentials(Set.of(), Set.of());
        when(credentialService.findInitialPasswordAccounts()).thenReturn(Set.of(200L));

        Filters sent = searchedAsHrWith(Filters.and(
                new Filters().eq("status", "Active"), new Filters().eq("initialPassword", true))).getFilters();

        assertThat(sent.extractFields()).containsExactlyInAnyOrder("status", "id");
        assertThat(sent.toString()).contains("200").contains("IN").doesNotContain("NOT IN");
    }

    @Test
    void searchList_filterOnInitialPasswordFalse_excludesThem_andNobodyHoldingOneExcludesNobody() {
        UserCredentialService credentialService = credentials(Set.of(), Set.of());
        when(credentialService.findInitialPasswordAccounts()).thenReturn(Set.of());

        Filters sent = searchedAsHrWith(new Filters().eq("initialPassword", false)).getFilters();

        // -1 names no account, so NOT IN (-1) keeps everybody; an empty IN is ill-defined.
        assertThat(sent.extractFields()).containsExactly("id");
        assertThat(sent.toString()).contains("NOT IN").contains("-1");
    }

    @Test
    void searchList_withoutThatFilter_asksTheCredentialsNothingExtra() {
        UserCredentialService credentialService = credentials(Set.of(), Set.of());

        searchedAsHrWith(new Filters().eq("status", "Active"));

        verify(credentialService, never()).findInitialPasswordAccounts();
        verify(credentialService, never()).findExpiredInitialPasswordAccounts();
    }

    @Test
    void searchList_anAccountWithoutAPassword_isNeither() {
        // False, not null: the badge reads a boolean.
        credentials(Set.of(), Set.of());

        List<Map<String, Object>> rows = searchListAsHr(List.of(accountRow(100L)));

        assertThat(rows.get(0)).containsEntry("locked", false).containsEntry("initialPassword", false);
    }

    @Test
    void searchList_readsTheIdInWhateverShapeTheRowCarriesIt() {
        // Ids reach a browser as strings (a 19-digit long loses precision in JS). Read wrongly,
        // every row silently reports "not locked".
        credentials(Set.of(100L), Set.of());

        List<Map<String, Object>> rows = searchListAsHr(List.of(accountRow("100")));

        assertThat(rows.get(0)).containsEntry("locked", true);
    }

    // ─── the caller's own account is read past row scope ───

    /**
     * The self-service read takes the session's own row through {@code getMyOwnAccount}, which
     * skips row scope — see its test on the service.
     */
    private UserAccountService ownAccount(UserAccount stored) {
        UserAccountService accountService = mock(UserAccountService.class);
        ReflectionTestUtils.setField(controller, "service", accountService);
        when(accountService.getMyOwnAccount(stored.getId())).thenReturn(java.util.Optional.of(stored));
        return accountService;
    }

    private static Context signedInAs(Long userId) {
        Context ctx = new Context();
        ctx.setUserId(userId);
        ctx.setTenantId(9L);
        return ctx;
    }

    @Test
    void getMyAccount_readsTheSessionsOwnRow() {
        UserAccount stored = new UserAccount();
        stored.setId(42L);
        stored.setPreferredName("Alice");
        UserAccountService accountService = ownAccount(stored);

        AtomicReference<ApiResponse<UserAccount>> response = new AtomicReference<>();
        ContextHolder.runWith(signedInAs(42L), () -> response.set(controller.getMyAccount()));

        assertThat(response.get().isSuccess()).isTrue();
        assertThat(response.get().getData().getPreferredName()).isEqualTo("Alice");
        verify(accountService, never()).getById(any());
    }

    @Test
    void getMyAccount_letsAFailureThrough_insteadOfAnOpaqueError() {
        UserAccountService accountService = mock(UserAccountService.class);
        ReflectionTestUtils.setField(controller, "service", accountService);
        when(accountService.getMyOwnAccount(42L)).thenThrow(new BusinessException("boom"));

        assertThatThrownBy(() -> ContextHolder.callWith(signedInAs(42L), () -> controller.getMyAccount()))
                .isInstanceOf(BusinessException.class)
                .hasMessage("boom");
    }

    // ─── @CrossTenant operations are bounded to the caller's own tenant ───

    /**
     * rehire / resetWorkContacts / unbindAndReinvite are {@code @CrossTenant} on the service so the
     * platform super-admin can reach a roster row in another company. The annotation waives the
     * ORM's tenant filter for every caller, and onRosterAccounts bounds only the super-admin — so a
     * tenant HR holding the grant could post another tenant's account id. The service mock here
     * returns the row whatever the caller's tenant, exactly as the un-filtered load does.
     */
    private UserAccountService accountServiceHolding(Long accountId, Long tenantId) {
        UserAccountService accountService = mock(UserAccountService.class);
        UserAccount row = new UserAccount();
        row.setId(accountId);
        row.setTenantId(tenantId);
        when(accountService.getById(accountId)).thenReturn(java.util.Optional.of(row));
        ReflectionTestUtils.setField(controller, "service", accountService);
        return accountService;
    }

    private static void asCallerIn(Long tenantId, Set<String> roleCodes, Runnable action) {
        Context ctx = new Context();
        ctx.setUserId(1L);
        ctx.setTenantId(tenantId);
        ctx.setRoleCodes(roleCodes);
        ContextHolder.runWith(ctx, action);
    }

    @Test
    void rehire_byATenantHR_onAnotherTenantsRow_isRefused_andTheServiceIsNeverInvoked() {
        UserAccountService accountService = accountServiceHolding(7L, 9L);

        assertThatThrownBy(() -> asCallerIn(2L, Set.of("HR"), () -> controller.rehire(7L)))
                .isInstanceOf(BusinessException.class)
                .hasMessage("User not found.");   // same answer as a nonexistent id: no existence leak

        verify(accountService, never()).rehire(any());
    }

    @Test
    void resetWorkContacts_byATenantHR_onAnotherTenantsRow_isRefused() {
        UserAccountService accountService = accountServiceHolding(7L, 9L);
        ResetWorkContactsDTO dto = new ResetWorkContactsDTO();
        dto.setReason("moved");

        assertThatThrownBy(() -> asCallerIn(2L, Set.of("HR"), () -> controller.resetWorkContacts(7L, dto)))
                .isInstanceOf(BusinessException.class)
                .hasMessage("User not found.");

        verify(accountService, never()).resetWorkContacts(any(), any());
    }

    @Test
    void unbindAndReinvite_byATenantHR_onAnotherTenantsRow_isRefused() {
        accountServiceHolding(7L, 9L);
        UserInvitationService invitationService = mock(UserInvitationService.class);
        ReflectionTestUtils.setField(controller, "invitationService", invitationService);
        UnbindAndReinviteDTO dto = new UnbindAndReinviteDTO();
        dto.setReason("wrong person");

        assertThatThrownBy(() -> asCallerIn(2L, Set.of("HR"), () -> controller.unbindAndReinvite(7L, dto)))
                .isInstanceOf(BusinessException.class)
                .hasMessage("User not found.");

        verify(invitationService, never()).unbindAndReinvite(any(), any(), any());
    }

    @Test
    void rehire_byATenantHR_onItsOwnTenantsRow_reachesTheService() {
        rosterSeesTheRow();
        UserAccountService accountService = accountServiceHolding(7L, 2L);

        asCallerIn(2L, Set.of("HR"), () -> controller.rehire(7L));

        verify(accountService).rehire(7L);
    }

    @Test
    void rehire_byThePlatformSuperAdmin_onARosterRowInAnotherTenant_reachesTheService() {
        // The case the annotation exists for: the super-admin works a roster that spans tenants, and
        // the roster check (not the caller's tenant) is what bounds it.
        UserAccountService accountService = accountServiceHolding(7L, 9L);
        installRosterScope(roleServiceReturningNoAdminRoles());
        when(modelService.searchList(eq("UserAccount"), any(FlexQuery.class)))
                .thenReturn(List.of(Map.of("id", 1L)));
        when(modelService.count(eq("UserAccount"), any())).thenReturn(1L);

        asCallerIn(2L, Set.of(RoleConstant.CODE_SUPER_ADMIN), () -> controller.rehire(7L));

        verify(accountService).rehire(7L);
    }

    // ─── set initial password ───

    @Test
    void setInitialPassword_onTheCallersOwnTenantsRow_returnsWhatTheServiceGenerated() {
        rosterSeesTheRow();
        UserAccountService accountService = accountServiceHolding(7L, 2L);
        InitialPasswordResult generated = new InitialPasswordResult("Ada L", "ACME", "E0042", "K7mP-9xQ2-RtW4",
                LocalDateTime.of(2026, 12, 21, 10, 0));
        when(accountService.setInitialPassword(7L)).thenReturn(generated);
        AtomicReference<InitialPasswordResult> answer = new AtomicReference<>();

        asCallerIn(2L, Set.of("HR"), () -> answer.set(controller.setInitialPassword(7L).getData()));

        assertThat(answer.get()).isEqualTo(generated);
    }

    @Test
    void setInitialPassword_onAnotherTenantsRow_orOnesOwn_isRefused_andNothingIsGenerated() {
        UserAccountService accountService = accountServiceHolding(7L, 9L);

        assertThatThrownBy(() -> asCallerIn(2L, Set.of("HR"), () -> controller.setInitialPassword(7L)))
                .isInstanceOf(BusinessException.class)
                .hasMessage("User not found.");   // same answer as a nonexistent id: no existence leak
        // The caller is account 1.
        assertThatThrownBy(() -> asCallerIn(2L, Set.of("HR"), () -> controller.setInitialPassword(1L)))
                .isInstanceOf(BusinessException.class)
                .hasMessage("You cannot set an initial password for your own account.");

        verify(accountService, never()).setInitialPassword(any());
    }

    // ─── the flags on a read that names its own fields ───

    @Test
    void searchList_withAnExplicitFieldList_readsWhatWasAskedFor_andStillBadgesTheRows() {
        // The shape the production caller sends: a field list built from the table's columns. The
        // flags are keyed by the row's id, which the ORM always returns, so nothing is added to
        // the selection and nothing has to be taken back out.
        credentials(Set.of(100L), Set.of());
        AtomicReference<List<String>> asked = new AtomicReference<>();
        when(modelService.searchList(eq("UserAccount"), any())).thenAnswer(invocation -> {
            asked.set(invocation.<FlexQuery>getArgument(1).getFields());
            return List.of(accountRow(100L), accountRow(200L));
        });
        SearchListParams params = new SearchListParams();
        params.setFields(List.of("status"));
        Context ctx = new Context();
        ctx.setTenantId(9L);
        ctx.setRoleCodes(Set.of("HR"));

        List<Map<String, Object>> rows = ContextHolder.callWith(ctx, () -> controller.searchList(params).getData());

        assertThat(asked.get()).containsExactly("status");
        assertThat(rows.get(0)).containsEntry("locked", true);
        assertThat(rows.get(1)).containsEntry("locked", false);
    }

    @Test
    void searchList_anAggregateQuery_isPassedThroughUntouched() {
        // The shape a chart sends: "count the accounts per status" — a field list plus groupBy,
        // which is what flips FlexQuery.aggregate. A grouped row is not an account: there is
        // nothing to badge and nobody to ask about.
        UserCredentialService credentialService = credentials(Set.of(), Set.of());
        AtomicReference<List<String>> asked = new AtomicReference<>();
        when(modelService.searchList(eq("UserAccount"), any())).thenAnswer(invocation -> {
            FlexQuery query = invocation.getArgument(1);
            asked.set(query.getFields());
            // A mutable row: the guard is what must keep the stamping away, not an
            // UnsupportedOperationException from an immutable map.
            Map<String, Object> grouped = new HashMap<>();
            grouped.put("status", "Active");
            grouped.put("count", 3L);
            return List.of(grouped);
        });

        SearchListParams params = new SearchListParams();
        params.setFields(List.of("status"));
        params.setGroupBy(List.of("status"));
        Context ctx = new Context();
        ctx.setTenantId(9L);
        ctx.setRoleCodes(Set.of("HR"));
        List<Map<String, Object>> rows =
                ContextHolder.callWith(ctx, () -> controller.searchList(params).getData());

        // Load-bearing: the field set reaches the ORM exactly as the caller sent it.
        assertThat(asked.get()).containsExactly("status");
        verify(credentialService, never()).findPasswordLockedAccounts(any());
        assertThat(rows.get(0)).doesNotContainKey("locked").doesNotContainKey("initialPassword");
    }

    @Test
    void getById_badgesTheRowToo() {
        rosterSeesTheRow();
        credentials(Set.of(100L), Set.of(100L));
        when(modelService.getById(eq("UserAccount"), any(), any(), any(), any()))
                .thenAnswer(invocation -> Optional.of(accountRow(100L)));

        GetByIdParams params = new GetByIdParams();
        params.setId(100L);
        params.setFields(List.of("status"));
        Context ctx = new Context();
        ctx.setTenantId(9L);
        ctx.setRoleCodes(Set.of("HR"));
        Map<String, Object> row;
        try (MockedStatic<IdUtils> ids = Mockito.mockStatic(IdUtils.class)) {
            ids.when(() -> IdUtils.formatId(eq("UserAccount"), any())).thenReturn(100L);
            row = ContextHolder.callWith(ctx, () -> controller.getById(params).getData());
        }

        assertThat(row).containsEntry("locked", true).containsEntry("initialPassword", true);
    }
}
