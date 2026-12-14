package io.softa.starter.user.service.impl;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.service.CacheService;
import io.softa.framework.orm.service.TenantInfoService;
import io.softa.starter.user.dto.ConsultantProfileDTO;
import io.softa.starter.user.entity.ConsultantAuthorization;
import io.softa.starter.user.entity.ConsultantProfile;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.service.AccountInfoService;
import io.softa.starter.user.service.ConsultantService;
import io.softa.starter.user.service.UserRoleRelService;
import io.softa.starter.user.service.UserSessionService;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

/**
 * The three tables a consultant lives in — profiles, grants, accounts — held in memory behind the
 * real {@link ConsultantServiceImpl} and the real {@link UserAccountServiceImpl}.
 *
 * <p>The rules are questions asked across those tables: is this mobile another account's in that
 * tenant, which account does this grant name, which accounts are this consultant's. A test states
 * the rows and the two services find them with the filters they really build.
 *
 * <p>Tenants 10 (Acme), 11 (Beta) and 12 (Gamma) exist and are open; today is 2026-12-11.
 */
final class ConsultantWorld {

    static final Long ACME = 10L;
    static final Long BETA = 11L;
    static final Long GAMMA = 12L;

    final UserAccountServiceImpl accountService = spy(new UserAccountServiceImpl());
    final AccountRows accounts;
    final ConsultantServiceImpl consultants = spy(new ConsultantServiceImpl());
    final List<ConsultantProfile> profiles = new ArrayList<>();
    final List<ConsultantAuthorization> grants = new ArrayList<>();
    final ConsultantAuthorizationService authorizationService = mock(ConsultantAuthorizationService.class);
    final UserSessionService sessions = mock(UserSessionService.class);
    final AccountInfoService accountInfo = mock(AccountInfoService.class);
    final CacheService cache = mock(CacheService.class);
    final TenantInfoService tenants = mock(TenantInfoService.class);
    LocalDate today = LocalDate.of(2026, 12, 11);

    private long nextId = 1;

    ConsultantWorld() {
        AccountServiceTestSupport.quiet(accountService);
        ReflectionTestUtils.setField(accountService, "roleRelService", mock(UserRoleRelService.class));
        ReflectionTestUtils.setField(accountService, "sessionService", sessions);
        accounts = AccountRows.behind(accountService);

        doAnswer(call -> profiles.stream()
                .filter(row -> AccountRows.matches(call.getArgument(0), row)).toList())
                .when(consultants).searchList(any(Filters.class));
        // The list's one query: everybody, newest first.
        doAnswer(call -> profiles.stream()
                .sorted(Comparator.comparing(ConsultantProfile::getId).reversed()).toList())
                .when(consultants).searchList(any(FlexQuery.class));
        doAnswer(call -> profiles.stream()
                .filter(row -> Objects.equals(row.getId(), call.getArgument(0))).findFirst())
                .when(consultants).getById(any());
        doAnswer(call -> {
            ConsultantProfile row = call.getArgument(0);
            row.setId(nextId++);
            profiles.add(row);
            return row.getId();
        }).when(consultants).createOne(any(ConsultantProfile.class));
        // The rows handed out are the stored ones, so a write has nothing left to copy.
        doAnswer(call -> true).when(consultants).updateOne(any(ConsultantProfile.class));
        doAnswer(call -> today).when(consultants).today();

        when(authorizationService.searchList(any(Filters.class))).thenAnswer(call -> grantsMatching(call.getArgument(0)));
        when(authorizationService.searchOne(any(Filters.class)))
                .thenAnswer(call -> grantsMatching(call.getArgument(0)).stream().findFirst());
        when(authorizationService.createOne(any(ConsultantAuthorization.class))).thenAnswer(call -> {
            ConsultantAuthorization row = call.getArgument(0);
            row.setId(nextId++);
            grants.add(row);
            return row.getId();
        });
        when(authorizationService.updateOne(any(ConsultantAuthorization.class), anyBoolean())).thenReturn(true);
        when(authorizationService.deleteById(any()))
                .thenAnswer(call -> grants.removeIf(row -> Objects.equals(row.getId(), call.getArgument(0))));

        when(tenants.getTenantName(ACME)).thenReturn("Acme");
        when(tenants.getTenantName(BETA)).thenReturn("Beta");
        when(tenants.getTenantName(GAMMA)).thenReturn("Gamma");
        when(tenants.isTenantActive(any())).thenReturn(true);

        ReflectionTestUtils.setField(consultants, "accountService", accountService);
        // After quiet(), which wires a mock: here a change on an account reaches the real module.
        ReflectionTestUtils.setField(accountService, "consultantService", consultants);
        ReflectionTestUtils.setField(consultants, "authorizationService", authorizationService);
        ReflectionTestUtils.setField(consultants, "accountInfoService", accountInfo);
        ReflectionTestUtils.setField(consultants, "sessionService", sessions);
        ReflectionTestUtils.setField(consultants, "cacheService", cache);
        ReflectionTestUtils.setField(consultants, "tenantInfoService", tenants);
    }

    /** The grants passing a filter, each carrying its account's status as the cascaded field does. */
    private List<ConsultantAuthorization> grantsMatching(Filters filters) {
        List<ConsultantAuthorization> found = grants.stream()
                .filter(row -> AccountRows.matches(filters, row)).toList();
        found.forEach(row -> row.setAccountStatus(account(row.getAccountId())
                .map(UserAccount::getStatus).orElse(null)));
        return found;
    }

    // ── what a test says ─────────────────────────────────────────────

    static ConsultantProfileDTO form(Long id, String fullName, String email, String mobile) {
        ConsultantProfileDTO form = new ConsultantProfileDTO();
        form.setId(id);
        form.setFullName(fullName);
        form.setEmail(email);
        form.setMobile(mobile);
        return form;
    }

    /** A consultant on file, enabled, authorized nowhere. */
    ConsultantProfile consultant(String fullName, String email, String mobile) {
        ConsultantProfile row = new ConsultantProfile();
        row.setId(nextId++);
        row.setFullName(fullName);
        row.setEmail(email);
        row.setMobile(mobile);
        row.setActive(Boolean.TRUE);
        profiles.add(row);
        return row;
    }

    /** Authorizes through the service, as the form does; returns the grant. */
    ConsultantAuthorization authorize(ConsultantProfile consultant, Long tenantId, LocalDate endDate) {
        ConsultantAuthorization grant = new ConsultantAuthorization();
        grant.setTenantId(tenantId);
        grant.setEndDate(endDate);
        consultants.applyAuthorizations(consultant.getId(),
                new ConsultantService.AuthorizationChanges(List.of(grant), List.of(), List.of()));
        return grants.stream().filter(row -> Objects.equals(row.getConsultantId(), consultant.getId())
                && Objects.equals(row.getTenantId(), tenantId)).findFirst().orElseThrow();
    }

    void revoke(ConsultantProfile consultant, ConsultantAuthorization grant) {
        consultants.applyAuthorizations(consultant.getId(),
                new ConsultantService.AuthorizationChanges(List.of(), List.of(), List.of(grant.getId())));
    }

    /** An employee's account of a tenant. */
    UserAccount employee(Long id, Long tenantId, String mobile, String email) {
        return accounts.add(id, tenantId, AccountStatus.ACTIVE, account -> {
            account.setMobile(mobile);
            account.setEmail(email);
        });
    }

    Optional<UserAccount> account(Long id) {
        return accounts.all().stream().filter(row -> Objects.equals(row.getId(), id)).findFirst();
    }

    /** The consultant's account in a tenant. */
    UserAccount accountOf(ConsultantProfile consultant, Long tenantId) {
        return accounts.all().stream()
                .filter(row -> Objects.equals(row.getConsultantId(), consultant.getId())
                        && Objects.equals(row.getTenantId(), tenantId))
                .findFirst().orElseThrow();
    }
}
