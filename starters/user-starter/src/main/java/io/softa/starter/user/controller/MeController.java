package io.softa.starter.user.controller;

import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import lombok.RequiredArgsConstructor;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.EmpInfo;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.context.UserInfo;
import io.softa.framework.orm.meta.WithheldFields;
import io.softa.framework.orm.service.CacheService;
import io.softa.framework.orm.service.EntitlementService;
import io.softa.framework.orm.service.PermissionService;
import io.softa.framework.web.response.ApiResponse;
import io.softa.starter.user.constant.RoleConstant;
import io.softa.starter.user.dto.HiddenUiEntries;
import io.softa.starter.user.dto.MeCredentialRequests.ChangePasswordBody;
import io.softa.starter.user.dto.MeCredentialRequests.ChangeResult;
import io.softa.starter.user.dto.MeCredentialRequests.ChannelBody;
import io.softa.starter.user.dto.MeCredentialRequests.CheckNewBody;
import io.softa.starter.user.dto.MeCredentialRequests.CodeBody;
import io.softa.starter.user.dto.MeCredentialRequests.ConfirmBody;
import io.softa.starter.user.dto.MeCredentialRequests.NewValueCheck;
import io.softa.starter.user.dto.MeCredentialRequests.OtherTenants;
import io.softa.starter.user.dto.MeCredentialRequests.TicketBody;
import io.softa.starter.user.dto.MeCredentialRequests.TicketCodeBody;
import io.softa.starter.user.dto.MeCredentialRequests.TicketView;
import io.softa.starter.user.dto.MeCredentialRequests.VerifyCurrentBody;
import io.softa.starter.user.dto.MyAccountSummary;
import io.softa.starter.user.dto.MyProfileDTO;
import io.softa.starter.user.dto.UiContext;
import io.softa.starter.user.service.AccountInfoService;
import io.softa.starter.user.service.MyCredentialService;
import io.softa.starter.user.service.MyCredentialService.Contact;
import io.softa.starter.user.service.UiEntrySettingsService;
import io.softa.starter.user.service.impl.UiContextBuilder;
import io.softa.starter.user.util.PermissionSnapshotKey;

/**
 * /me endpoints — the current user's UI context.
 *
 * <p>Reads the permission snapshot from the shared cache into a typed {@link UiContext} (the engine —
 * permission-starter — is the authoritative builder + writer; user-starter deserializes the cached
 * JSON into its OWN {@code UiContext} DTO, never referencing the engine's {@code PermissionInfo} type,
 * so ⊥ holds). On a cache MISS (Redis blip, or the engine cache not yet warmed by a gated request),
 * falls back to {@link UiContextBuilder}, which assembles the same {@code UiContext} from user-starter's
 * OWN RBAC entities — so {@code /me/uiContext} is self-sufficient and never returns a bare {@code null}
 * to the bootstrap.
 *
 * <p>Frontend Sidebar / RouteGuard / business pages all consume this single
 * payload via the {@code useUIContext} hook (cached 30s; 401 triggers refetch).
 *
 * <p>Also who the signed-in account is ({@code /me/userInfo}) and the part of it the person may change
 * ({@code /me/profile}, {@code /me/preferredName}, {@code /me/photo}): the account's own name, photo,
 * language and timezone, in the tenant they are signed in to.
 *
 * <p>Also the holder of the signed-in account changing its password, its mobile and its email
 * ({@link MyCredentialService}). Each acts on the caller's own account only, so the application lists
 * {@code /me/**} under its authenticated-bypass patterns; a change is proved step by step, each step handing
 * back a ticket that only the next step accepts.
 */
@Tag(name = "Me")
@RestController
@RequestMapping("/me")
@RequiredArgsConstructor
public class MeController {

    private final CacheService cacheService;
    private final UiContextBuilder uiContextBuilder;
    /** Optional — only present when tenant-starter (entitlement) is installed; null = pure
     *  RBAC, no version gating (frontend then treats every module as entitled). */
    private final ObjectProvider<EntitlementService> entitlementServiceProvider;
    /** The data plane's own answer for which sensitive fields the caller never sees; absent in a
     *  deployment without a permission engine, which then hides nothing. */
    private final ObjectProvider<PermissionService> permissionServiceProvider;
    private final MyCredentialService credentialService;
    private final AccountInfoService accountInfoService;
    private final UiEntrySettingsService uiEntrySettingsService;

    @GetMapping("/userInfo")
    @Operation(summary = "Who the signed-in account is: name, tenant, language, timezone, photo")
    public ApiResponse<UserInfo> userInfo() {
        return ApiResponse.success(accountInfoService.withPhotoUrl(accountInfoService.getMyUserInfo()));
    }

    @GetMapping("/profile")
    @Operation(summary = "The signed-in account's own profile")
    public ApiResponse<Map<String, Object>> profile() {
        return ApiResponse.success(accountInfoService.getMyProfile());
    }

    @PostMapping("/profile")
    @Operation(summary = "Save the photo, language, timezone and density of the signed-in account")
    public ApiResponse<Void> saveProfile(@RequestBody MyProfileDTO body) {
        accountInfoService.saveMyProfile(body);
        return ApiResponse.success();
    }

    @PostMapping("/preferredName")
    @Operation(summary = "Change what the signed-in account is called")
    public ApiResponse<String> changePreferredName(@RequestBody PreferredNameRequest body) {
        return ApiResponse.success(accountInfoService.changeMyPreferredName(body == null ? null : body.preferredName()));
    }

    /** @param preferredName the account's new Preferred Name; never blank */
    public record PreferredNameRequest(String preferredName) {
    }

    @PostMapping("/photo")
    @Operation(summary = "Replace the signed-in account's photo with an uploaded picture")
    public ApiResponse<Void> changePhoto(@RequestParam MultipartFile file) {
        accountInfoService.changeMyPhoto(file);
        return ApiResponse.success();
    }

    @GetMapping("/uiContext")
    @Operation(summary = "Get the current user's UI context (navigations, permissions, sensitive field sets)")
    public ApiResponse<UiContext> uiContext() {
        Context ctx = ContextHolder.getContext();
        UiContext info = cacheService.get(
                PermissionSnapshotKey.forUser(ctx.getTenantId(), ctx.getUserId()), UiContext.class);
        if (info == null) {
            // Engine cache cold — build the same shape from user-starter's own
            // RBAC entities so the bootstrap always gets a payload.
            info = uiContextBuilder.build(ctx.getUserId());
        }
        appendEntitlement(info, ctx.getTenantId());
        appendEmployeeIdentity(info, ctx);
        appendHiddenFields(info);
        withholdHiddenEntries(info);
        return ApiResponse.success(info);
    }

    /**
     * Add the fields the caller can never see, per model.
     *
     * <p>Asked of the permission engine on every request rather than read from the cached snapshot:
     * it is the same computation the write guard refuses by, so the screen and the server cannot
     * disagree about it. Only field names leave the server — not the set catalogue behind them.
     *
     * <p>Besides the sensitive fields, the relations onto a model the caller can read nothing of
     * ({@link WithheldFields}): the metadata leaves those out too, and a screen takes a declared field
     * the metadata lacks for a mistake unless this list names it.
     */
    private void appendHiddenFields(UiContext info) {
        PermissionService permissionService = permissionServiceProvider.getIfAvailable();
        Map<String, Set<String>> hidden = permissionService == null ? null : permissionService.getHiddenSensitiveFields();
        info.setModelHiddenFieldsMap(hidden == null ? Map.of() : WithheldFields.withRelations(hidden));
    }

    /**
     * Add the caller's own employee id.
     *
     * <p>Read from the context — {@code EmployeeContextEnricher} resolved it for this request — rather
     * than from the cached snapshot, so linking an account to an employee takes effect on the next
     * request instead of after the snapshot's hour.
     */
    private void appendEmployeeIdentity(UiContext info, Context ctx) {
        EmpInfo empInfo = ctx == null ? null : ctx.getEmpInfo();
        info.setEmpId(empInfo == null ? null : empInfo.getEmpId());
    }

    /**
     * Leave out the entries the tenant hides, and say which they are.
     *
     * <p>Done to the answer, never to the cached snapshot: the snapshot is also what the endpoints are gated by, and
     * hiding an entry closes none of them. Everyone in the tenant is answered alike, its administrators included.
     */
    private void withholdHiddenEntries(UiContext info) {
        if (info.getRoleCodes() != null && info.getRoleCodes().contains(RoleConstant.CODE_SUPER_ADMIN)) {
            return;
        }
        HiddenUiEntries hidden = uiEntrySettingsService.hidden();
        if (hidden.entryIds().isEmpty()) {
            // Most tenants hide nothing: the answer is as it was, said to hide nothing.
            info.setHiddenEntries(Set.of());
            info.setHiddenNavigations(Set.of());
            return;
        }
        Set<String> held = info.getNavigations() == null ? Set.of() : info.getNavigations();
        info.setHiddenNavigations(held.stream().filter(hidden.navigationIds()::contains).collect(Collectors.toSet()));
        info.setNavigations(without(held, hidden.navigationIds()));
        info.setPermissions(without(info.getPermissions(), hidden.permissionIds()));
        info.setHiddenEntries(hidden.entryIds());
    }

    private static Set<String> without(Set<String> held, Set<String> hidden) {
        return held == null ? null : held.stream().filter(id -> !hidden.contains(id)).collect(Collectors.toSet());
    }

    /**
     * Add the tenant's entitled module ids to the uiContext (版本计费). The frontend uses it to
     * filter the role wizard (and, later, to gate navigation). Omitted entirely when no
     * {@link EntitlementService} is installed — the frontend then applies no version filtering.
     */
    private void appendEntitlement(UiContext info, Long tenantId) {
        // Platform SUPER_ADMIN is NOT entitlement-scoped: it operates above any single tenant, so
        // entitledModules(tenantId) resolves to the floor plan (no subscribed tenant in context) and the
        // frontend would wrongly narrow the role wizard / sidebar to the floor's modules — down to nothing
        // at all on a deployment whose floor is a zero-module plan. Leave entitledModules unset so the
        // frontend applies NO version filtering (every module visible) — same as the
        // no-EntitlementService case.
        if (info.getRoleCodes() != null && info.getRoleCodes().contains(RoleConstant.CODE_SUPER_ADMIN)) {
            return;
        }
        EntitlementService entitlementService = entitlementServiceProvider.getIfAvailable();
        if (entitlementService == null) {
            return;
        }
        Set<String> modules = entitlementService.entitledModules(tenantId);
        info.setEntitledModules(modules != null ? modules : Set.of());
    }

    @GetMapping("/account")
    @Operation(summary = "The signed-in account's own sign-in details: mobile, email, user name, tenant, what it may do")
    public ApiResponse<MyAccountSummary> account() {
        return ApiResponse.success(credentialService.summary());
    }

    @PostMapping("/sendCode")
    @Operation(summary = "Send a code to the account's own mobile or email, to prove it is you")
    public ApiResponse<Void> sendCode(@RequestBody ChannelBody body) {
        credentialService.sendCurrentCode(Contact.of(body.channel()));
        return ApiResponse.success();
    }

    @PostMapping("/password/verifyCode")
    @Operation(summary = "Check the code; the ticket opens /password/change for ten minutes")
    public ApiResponse<TicketView> verifyPasswordCode(@RequestBody CodeBody body) {
        return ApiResponse.success(new TicketView(
                credentialService.verifyCodeForPassword(Contact.of(body.channel()), body.verificationCode())));
    }

    @PostMapping("/password/change")
    @Operation(summary = "Set a new password for this account; every other device is signed out")
    public ApiResponse<Void> changePassword(@RequestBody ChangePasswordBody body) {
        credentialService.changePassword(body.ticket(), body.newPassword());
        return ApiResponse.success();
    }

    // The mobile and the email change the same way, step by step: {contact} is "mobile" or "email".

    @PostMapping("/{contact}/verifyCurrent")
    @Operation(summary = "Prove it is you before replacing or adding: a code to the current value (adding: to the "
            + "other contact), or your password")
    public ApiResponse<TicketView> verifyCurrent(@PathVariable String contact, @RequestBody VerifyCurrentBody body) {
        return ApiResponse.success(new TicketView(credentialService.verifyCurrent(
                Contact.of(contact), body.method(), body.verificationCode(), body.password(),
                StringUtils.isBlank(body.channel()) ? null : Contact.of(body.channel()))));
    }

    @PostMapping("/{contact}/checkNew")
    @Operation(summary = "Name the new value; a code is sent to it. Says whether other tenants can follow. "
            + "No ticket is needed to add the account's first")
    public ApiResponse<NewValueCheck> checkNew(@PathVariable String contact, @RequestBody CheckNewBody body) {
        return ApiResponse.success(credentialService.checkNew(Contact.of(contact), body.ticket(), body.newValue()));
    }

    @PostMapping("/{contact}/resendCode")
    @Operation(summary = "Send the new value another code; the ticket stays the same")
    public ApiResponse<Void> resendCode(@PathVariable String contact, @RequestBody TicketBody body) {
        credentialService.resendNewCode(Contact.of(contact), body.ticket());
        return ApiResponse.success();
    }

    @PostMapping("/{contact}/sendOldCode")
    @Operation(summary = "Send a code to the current value, to prove it before the other tenants follow")
    public ApiResponse<Void> sendOldCode(@PathVariable String contact, @RequestBody TicketBody body) {
        credentialService.sendOldCode(Contact.of(contact), body.ticket());
        return ApiResponse.success();
    }

    @PostMapping("/{contact}/verifyOld")
    @Operation(summary = "Check the code sent to the current value; answers with the other tenants that can follow")
    public ApiResponse<OtherTenants> verifyOld(@PathVariable String contact, @RequestBody TicketCodeBody body) {
        return ApiResponse.success(credentialService.verifyOld(
                Contact.of(contact), body.ticket(), body.verificationCode()));
    }

    @PostMapping("/{contact}/confirm")
    @Operation(summary = "Confirm the new value with its code; every other device of the account is signed out")
    public ApiResponse<ChangeResult> confirm(@PathVariable String contact, @RequestBody ConfirmBody body) {
        return ApiResponse.success(credentialService.confirm(
                Contact.of(contact), body.ticket(), body.verificationCode(), body.sync()));
    }
}
