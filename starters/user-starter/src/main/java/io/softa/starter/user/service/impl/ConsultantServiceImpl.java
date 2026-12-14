package io.softa.starter.user.service.impl;

import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import lombok.extern.slf4j.Slf4j;

import io.softa.framework.base.constant.BaseConstant;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.utils.Assert;
import io.softa.framework.orm.annotation.CrossTenant;
import io.softa.framework.orm.annotation.SkipPermissionCheck;
import io.softa.framework.orm.constant.ModelConstant;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.domain.Orders;
import io.softa.framework.orm.service.CacheService;
import io.softa.framework.orm.service.TenantInfoService;
import io.softa.framework.orm.service.impl.EntityServiceImpl;
import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.starter.user.dto.ConsultantGrantDTO;
import io.softa.starter.user.dto.ConsultantProfileDTO;
import io.softa.starter.user.dto.ConsultantRowDTO;
import io.softa.starter.user.entity.ConsultantAuthorization;
import io.softa.starter.user.entity.ConsultantProfile;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.service.AccountInfoService;
import io.softa.starter.user.service.ConsultantService;
import io.softa.starter.user.service.UserAccountService;
import io.softa.starter.user.service.UserSessionService;
import io.softa.starter.user.util.LoginIdentifiers;

import static io.softa.framework.base.context.ContextUtils.inTenantContext;

/**
 * Consultants — see {@link ConsultantService} for what they are.
 *
 * <p>{@code @CrossTenant} throughout: every question here spans tenants by nature. Whether an
 * account of tenant B may be entered is asked while the caller sits in tenant A, or in none at all —
 * a tenant-filtered read would answer "no" for access that exists, which is the failure mode that
 * looks like a permission bug and is really a scoping one.
 *
 * <p>{@code @SkipPermissionCheck} for the same reason it sits on the provisioning paths: these rows
 * are the platform's, and the tenant-side row scope has no anchor for them — left to it, a
 * consultant's own grants would fail closed and nobody could enter anywhere.
 */
@Slf4j
@Service
public class ConsultantServiceImpl extends EntityServiceImpl<ConsultantProfile, Long>
        implements ConsultantService {

    static final String EMAIL_USED = "This email is already used by another consultant profile.";
    static final String MOBILE_USED = "This mobile is already used by another consultant profile.";

    @Autowired
    private UserAccountService accountService;

    /** Grants are their own model; this service owns both sides of the pair. */
    @Autowired
    private ConsultantAuthorizationService authorizationService;

    @Autowired
    private AccountInfoService accountInfoService;

    @Autowired
    private UserSessionService sessionService;

    /** Only ever used to drop {@link ConsultantAccessCheckerImpl}'s per-account answers — see
     *  {@link #forgetEntryAnswers}. Reached through the cache rather than through that bean, which
     *  depends on this service: a bean cycle here would fail the context outright. */
    @Autowired
    private CacheService cacheService;

    /** Optional: the list shows tenant names; absent tenant-starter → the id alone. */
    @Autowired(required = false)
    private TenantInfoService tenantInfoService;

    /** Upper bound on one {@code consultantActors} lookup — the actors on one audit page. */
    private static final int MAX_ACTOR_LOOKUP = 500;

    @Override
    public LocalDate today() {
        return LocalDate.now();
    }

    // ── may this account be entered ──────────────────────────────────

    @SkipPermissionCheck
    @CrossTenant
    @Override
    public boolean canEnter(Long accountId, Long tenantId) {
        if (accountId == null || tenantId == null) {
            return false;
        }
        // The tenant's own state outranks the grant. A tenant the platform has frozen or closed is
        // not open to anyone, and a consultant is the one principal who would otherwise walk
        // straight in: their data access is unrestricted and their menus come from the plan, so
        // nothing further down would stop them. Absent tenant-starter there is no such state to
        // consult, and the grant alone decides.
        //
        // Asked first because it is the cheaper question (cached by the tenant directory) and rules
        // the rest out.
        if (tenantInfoService != null && !tenantInfoService.isTenantActive(tenantId)) {
            return false;
        }
        return grantStands(accountId);
    }

    @SkipPermissionCheck
    @CrossTenant
    @Override
    public boolean grantStands(Long accountId) {
        if (accountId == null) {
            return false;
        }
        // By the account the grant names: the grant and the account it admits to are one pair, and
        // nothing about who else holds the consultant's mobile or email enters into it.
        return authorizationService.searchOne(new Filters()
                        .eq(ConsultantAuthorization::getAccountId, accountId))
                .filter(this::coversToday)
                .map(grant -> isEnabled(grant.getConsultantId()))
                .orElse(false);
    }

    @SkipPermissionCheck
    @CrossTenant
    @Override
    public List<ConsultantAuthorization> authorizationsOf(Long consultantId) {
        if (consultantId == null) {
            return List.of();
        }
        return authorizationService.searchList(
                new Filters().eq(ConsultantAuthorization::getConsultantId, consultantId));
    }

    @SkipPermissionCheck
    @CrossTenant
    @Override
    public List<ConsultantGrantDTO> grantsOf(Long consultantId) {
        // One read. The grant names its account, and the status rides along as a cascaded field, so
        // the two halves of "may this consultant get in" arrive together.
        return authorizationsOf(consultantId).stream().map(grant -> {
            ConsultantGrantDTO row = new ConsultantGrantDTO();
            row.setId(grant.getId());
            row.setTenantId(grant.getTenantId());
            row.setTenantName(tenantNameOf(grant.getTenantId()));
            row.setEndDate(grant.getEndDate());
            row.setAccountStatus(grant.getAccountStatus());
            return row;
        }).toList();
    }

    // ── the profile ──────────────────────────────────────────────────

    @SkipPermissionCheck
    @CrossTenant
    @Override
    @Transactional
    public Long save(ConsultantProfileDTO form) {
        Assert.notNull(form, "A consultant profile is required");
        String name = StringUtils.trimToNull(form.getFullName());
        // The canonical spelling, never what was typed: the accounts are looked up at sign-in by a
        // number written "+6591234567", and one stored as "+65 9123-4567" is a row no code finds.
        String email = LoginIdentifiers.normalize(form.getEmail());
        String mobile = LoginIdentifiers.normalize(form.getMobile());
        // All three, the same rule the payload declares — repeated here because not every caller of
        // the service comes through the controller's validation.
        Assert.notNull(name, "Name is required");
        Assert.notNull(email, "Please enter a valid email address");
        Assert.notNull(mobile, "Mobile is required");

        boolean fresh = form.getId() == null;
        // A supplied id names a consultant who must exist.
        ConsultantProfile profile = fresh ? new ConsultantProfile() : this.getById(form.getId())
                .orElseThrow(() -> new BusinessException("No consultant profile exists with id {0}.", form.getId()));
        refuseUsedByAnotherConsultant(email, mobile, profile.getId());

        boolean detailsChanged = !name.equals(profile.getFullName()) || !email.equals(profile.getEmail())
                || !mobile.equals(profile.getMobile());
        profile.setFullName(name);
        profile.setEmail(email);
        profile.setMobile(mobile);
        // Enabled on create unless the form says otherwise — a consultant is made in order to be
        // used. On an edit a form that does not mention the switch leaves it where it is.
        if (form.getActive() != null || fresh) {
            profile.setActive(form.getActive() == null ? Boolean.TRUE : form.getActive());
        }
        Long consultantId = profile.getId();
        if (fresh) {
            consultantId = this.createOne(profile);
            profile.setId(consultantId);
        } else {
            this.updateOne(profile);
            if (detailsChanged) {
                // Only when something changed: a form saved as it was opened rewrites no account
                // and signs nobody out.
                carryToAccounts(profile, null);
            }
        }

        applyAuthorizations(consultantId, changesFrom(form.getAuthorizations(), fresh));
        return consultantId;
    }

    /** Within the consultant profiles an email and a mobile each name one consultant. */
    private void refuseUsedByAnotherConsultant(String email, String mobile, Long ownId) {
        // Refused per channel, and the message names the channel: the operator typed two values and
        // the one guess they can act on is which field it was.
        if (email != null && heldByAnother(new Filters().eq(ConsultantProfile::getEmail, email), ownId)) {
            throw new BusinessException(EMAIL_USED);
        }
        if (mobile != null && heldByAnother(new Filters().eq(ConsultantProfile::getMobile, mobile), ownId)) {
            throw new BusinessException(MOBILE_USED);
        }
    }

    private boolean heldByAnother(Filters filters, Long ownId) {
        return this.searchList(filters).stream().anyMatch(other -> !Objects.equals(other.getId(), ownId));
    }

    @SkipPermissionCheck
    @CrossTenant
    @Override
    @Transactional
    public void adoptMobile(Long accountId, String mobile) {
        String wanted = LoginIdentifiers.normalize(mobile);
        adopt(accountId, profile -> {
            if (wanted == null || wanted.equals(profile.getMobile())) {
                return false;
            }
            refuseUsedByAnotherConsultant(null, wanted, profile.getId());
            profile.setMobile(wanted);
            return true;
        });
    }

    @SkipPermissionCheck
    @CrossTenant
    @Override
    @Transactional
    public void adoptEmail(Long accountId, String email) {
        String wanted = LoginIdentifiers.normalize(email);
        adopt(accountId, profile -> {
            if (wanted == null || wanted.equals(profile.getEmail())) {
                return false;
            }
            refuseUsedByAnotherConsultant(wanted, null, profile.getId());
            profile.setEmail(wanted);
            return true;
        });
    }

    /**
     * Take onto the profile what the holder of one consultant account changed there, and carry it to
     * the consultant's other accounts. The account that changed is left alone: it already has the
     * value, and what follows a change of one's own (the sessions, the log, the notices) is done by
     * the flow that made it.
     *
     * @param change puts the new value on the profile; false when the profile already has it
     */
    private void adopt(Long accountId, Predicate<ConsultantProfile> change) {
        Long consultantId = accountId == null ? null : accountService.getById(accountId)
                .map(UserAccount::getConsultantId).orElse(null);
        if (consultantId == null) {
            return;
        }
        this.getById(consultantId).filter(change).ifPresent(profile -> {
            this.updateOne(profile);
            carryToAccounts(profile, accountId);
        });
    }

    /**
     * Rewrite the consultant's accounts to match the profile.
     *
     * <p>Every account that is not closed — one whose grant was revoked while the tenant had it
     * frozen included, so it is current if the tenant is authorized again. A closed account carries
     * neither mobile nor email; it gets the profile's when it is reopened.
     *
     * <p>An account whose mobile or email changed has its sessions ended, as after any change of
     * what signs somebody in: whoever holds the old number or address may be signed in. The session
     * making the change stays.
     *
     * @param exceptAccountId the account the change came from, already holding it; null for none
     */
    private void carryToAccounts(ConsultantProfile profile, Long exceptAccountId) {
        for (UserAccount account : accountsOf(profile.getId())) {
            if (Objects.equals(account.getId(), exceptAccountId)
                    || account.getStatus() == AccountStatus.DEACTIVATED) {
                continue;
            }
            Written written = writeDetails(account, account.getTenantId(), profile);
            if (!written.anything()) {
                continue;
            }
            accountService.updateOne(account, false);
            // The cached UserInfo carries the name and the contacts, and nothing evicts it on a bare
            // update.
            accountInfoService.evictUserInfo(account.getId());
            if (written.signInValues()) {
                sessionService.revokeAccount(account.getId(), sessionService.currentSessionId(),
                        SessionRevokeReason.LOGIN_IDENTIFIER_CHANGED);
            }
        }
    }

    /** What {@link #writeDetails} changed on an account. */
    private record Written(boolean anything, boolean signInValues) {
    }

    /**
     * Put the profile's name, mobile and email on a consultant's account. No user name: a
     * consultant's account is entered with a code, never with a password.
     *
     * <p><b>The mobile must be free in that tenant.</b> Within a tenant a mobile names one account,
     * and the account already holding it is the same person's as an employee, or somebody else's
     * number typed here by mistake — either way not something to write past.
     *
     * <p><b>The email is written only where it is free.</b> Some unrelated employee of that tenant
     * may hold the address as their enterprise email, and that must not keep the consultant out: the
     * account goes without one, and is entered with a code to the mobile.
     */
    private Written writeDetails(UserAccount account, Long tenantId, ConsultantProfile profile) {
        boolean name = !Objects.equals(profile.getFullName(), account.getPreferredName())
                || account.getUsername() != null;
        account.setPreferredName(profile.getFullName());
        account.setUsername(null);

        boolean signInValues = false;
        if (!Objects.equals(profile.getMobile(), account.getMobile())) {
            if (accountService.findContactHolderInTenant(tenantId, profile.getMobile(), account.getId()).isPresent()) {
                throw new BusinessException("An account in " + tenantLabel(tenantId) + " already uses this mobile "
                        + "number, so the consultant cannot use it there.");
            }
            account.setMobile(profile.getMobile());
            signInValues = true;
        }
        String email = accountService.findContactHolderInTenant(tenantId, profile.getEmail(), account.getId())
                .isPresent() ? null : profile.getEmail();
        if (!StringUtils.equalsIgnoreCase(email, account.getEmail())) {
            account.setEmail(email);
            signInValues = true;
        }
        return new Written(name || signInValues, signInValues);
    }

    /** Every account of this consultant, closed ones included. */
    private List<UserAccount> accountsOf(Long consultantId) {
        return accountService.searchList(new Filters().eq(UserAccount::getConsultantId, consultantId));
    }

    private String tenantNameOf(Long tenantId) {
        return tenantInfoService == null ? null : tenantInfoService.getTenantName(tenantId);
    }

    private String tenantLabel(Long tenantId) {
        return StringUtils.defaultIfBlank(tenantNameOf(tenantId), "tenant " + tenantId);
    }

    /**
     * The form's authorization patch as the service's own changes.
     *
     * <p>A consultant being created has no grants yet, so naming one to re-date or revoke is a
     * payload that cannot be about anything. Refused by name rather than left to the ownership
     * check, whose message would say the grant no longer exists — true, and useless.
     */
    private ConsultantService.AuthorizationChanges changesFrom(
            ConsultantProfileDTO.AuthorizationPatch patch, boolean fresh) {
        if (patch == null) {
            return ConsultantService.AuthorizationChanges.none();
        }
        if (fresh) {
            Assert.isTrue(patch.getUpdate() == null || patch.getUpdate().isEmpty(),
                    "A consultant being created has no authorization to change.");
            Assert.isTrue(patch.getDelete() == null || patch.getDelete().isEmpty(),
                    "A consultant being created has no authorization to revoke.");
        }
        return new ConsultantService.AuthorizationChanges(
                rowsToGrants(patch.getCreate(), false),
                rowsToGrants(patch.getUpdate(), true),
                patch.getDelete());
    }

    /** Form rows as grant entities; {@code identified} rows must name the row they change. */
    private List<ConsultantAuthorization> rowsToGrants(List<ConsultantProfileDTO.AuthorizationRow> rows,
                                                       boolean identified) {
        if (rows == null) {
            return List.of();
        }
        return rows.stream().map(row -> {
            ConsultantAuthorization grant = new ConsultantAuthorization();
            if (identified) {
                Assert.notNull(row.getId(), "An authorization being changed must name which one.");
                grant.setId(row.getId());
            }
            grant.setTenantId(row.getTenantId());
            grant.setEndDate(row.getEndDate());
            return grant;
        }).toList();
    }

    // ── the lists ────────────────────────────────────────────────────

    /**
     * The Consultant Profiles list.
     *
     * <p>Two reads for the whole page, not one per row: the profiles, and every grant of theirs,
     * matched up in memory. The search runs here rather than in the query; the table is the
     * platform's own staff and small.
     */
    @SkipPermissionCheck
    @CrossTenant
    @Override
    public List<ConsultantRowDTO> list(String search) {
        String needle = search == null ? "" : search.trim().toLowerCase();
        // Newest first, like every other list in the product: the row an operator is looking for
        // right after creating it is the one they just made.
        List<ConsultantProfile> profiles = this.searchList(
                new FlexQuery(new Filters(), Orders.ofDesc(ModelConstant.ID)));
        if (profiles.isEmpty()) {
            return List.of();
        }
        List<Long> consultantIds = profiles.stream().map(ConsultantProfile::getId).toList();
        Map<Long, List<ConsultantAuthorization>> grantsByConsultant = authorizationService
                .searchList(new Filters().in(ConsultantAuthorization::getConsultantId, consultantIds)).stream()
                .filter(grant -> grant.getConsultantId() != null)
                .collect(Collectors.groupingBy(ConsultantAuthorization::getConsultantId));

        return profiles.stream()
                .filter(profile -> needle.isEmpty()
                        || StringUtils.containsIgnoreCase(profile.getFullName(), needle)
                        || StringUtils.containsIgnoreCase(profile.getEmail(), needle))
                .map(profile -> toRow(profile, grantsByConsultant.getOrDefault(profile.getId(), List.of())))
                .toList();
    }

    private ConsultantRowDTO toRow(ConsultantProfile profile, List<ConsultantAuthorization> grants) {
        ConsultantRowDTO row = new ConsultantRowDTO();
        row.setId(profile.getId());
        row.setFullName(profile.getFullName());
        row.setEmail(profile.getEmail());
        row.setMobile(profile.getMobile());
        row.setActive(profile.getActive());
        // Live grants only — the badges must agree with the tenant list the consultant will see.
        // The enabled check is answered from the row already in hand rather than by re-reading it.
        Set<Long> live = Boolean.TRUE.equals(profile.getActive())
                ? grants.stream().filter(this::coversToday)
                        .map(ConsultantAuthorization::getTenantId).collect(Collectors.toSet())
                : Set.of();
        row.setAuthorizedTenants(live.stream().map(tenantId -> {
            ConsultantRowDTO.Tenant badge = new ConsultantRowDTO.Tenant();
            badge.setTenantId(tenantId);
            badge.setTenantName(tenantNameOf(tenantId));
            return badge;
        }).toList());
        return row;
    }

    @SkipPermissionCheck
    @CrossTenant
    @Override
    public Map<Long, String> consultantActors(Collection<Long> accountIds) {
        if (accountIds == null || accountIds.isEmpty()) {
            return Map.of();
        }
        // The audit panel asks for the actors on one page. A list longer than any page could hold is
        // not a page, and an unbounded IN is how a lookup becomes a way to walk the account table.
        Assert.isTrue(accountIds.size() <= MAX_ACTOR_LOOKUP,
                "At most {0} actors can be looked up at once.", MAX_ACTOR_LOOKUP);
        // Bounded to the CALLER'S OWN tenant. The lookup answers for the actors on one page of one
        // tenant's audit log, and those are by definition accounts of that tenant — but the method
        // is @CrossTenant (the platform reads it too) and the endpoint is on the
        // authenticated-bypass list, so without this clause any signed-in user of any tenant could
        // post another tenant's account ids and harvest the emails of its consultants.
        //
        // Null tenant = the platform's own read, which is allowed to span tenants.
        Long tenantId = ContextHolder.getContext() == null ? null : ContextHolder.getContext().getTenantId();
        Filters filters = new Filters()
                .in(UserAccount::getId, accountIds)
                .eq(UserAccount::getConsultant, true);
        if (tenantId != null) {
            filters = filters.eq(UserAccount::getTenantId, tenantId);
        }
        // Read straight from the accounts, closed ones included: the tenant may not administer
        // these accounts, but it must be able to attribute changes made to its own data. The flag
        // and the consultant's email are exposed — the actor column names the consultant by email
        // so the tenant can tell WHICH consultant, and can quote it back to the platform. Nothing
        // else: no mobile, no grant dates, nothing about other customers.
        List<UserAccount> consultants = accountService.searchList(filters);
        if (consultants.isEmpty()) {
            return Map.of();
        }
        // One read for the page's consultants, not one per row.
        List<Long> consultantIds = consultants.stream().map(UserAccount::getConsultantId)
                .filter(Objects::nonNull).distinct().toList();
        Map<Long, String> emailByConsultant = new HashMap<>();
        if (!consultantIds.isEmpty()) {
            this.searchList(new Filters().in(ConsultantProfile::getId, consultantIds))
                    .forEach(profile -> emailByConsultant.put(profile.getId(), profile.getEmail()));
        }
        Map<Long, String> out = new HashMap<>();
        for (UserAccount account : consultants) {
            out.put(account.getId(), StringUtils.trimToNull(emailByConsultant.get(account.getConsultantId())));
        }
        return out;
    }

    @SkipPermissionCheck
    @CrossTenant
    @Override
    @Transactional
    public void setActive(Long consultantId, boolean active) {
        ConsultantProfile profile = consultantId == null ? null : this.getById(consultantId).orElse(null);
        if (profile == null) {
            throw new BusinessException("That consultant profile does not exist.");
        }
        profile.setActive(active);
        this.updateOne(profile);
        forgetEntryAnswers(consultantId);
        log.info("Consultant {} {}.", consultantId, active ? "enabled" : "disabled");
    }

    // ── the grants ───────────────────────────────────────────────────

    @SkipPermissionCheck
    @CrossTenant
    @Override
    @Transactional
    public void applyAuthorizations(Long consultantId, ConsultantService.AuthorizationChanges changes) {
        Assert.notNull(consultantId, "consultantId is required");
        ConsultantService.AuthorizationChanges patch =
                changes == null ? ConsultantService.AuthorizationChanges.none() : changes;
        if (patch.isEmpty()) {
            return;
        }
        ConsultantProfile profile = this.getById(consultantId)
                .orElseThrow(() -> new BusinessException("That consultant profile does not exist."));

        // Validated before anything is read or written: a grant naming the platform tier, or no
        // tenant at all, is refused at the door rather than after an account has been made for a
        // row that is not going to exist.
        patch.created().forEach(this::validate);

        Map<Long, ConsultantAuthorization> held = authorizationsOf(consultantId).stream()
                .collect(Collectors.toMap(ConsultantAuthorization::getId, Function.identity()));

        // Named rows must be this consultant's, and must still exist. Both failures mean the same
        // thing in practice — somebody else revoked the grant while this form was open — and it is
        // the only concurrent edit that can be detected at all, because a row that is gone leaves
        // nothing behind to compare against.
        Stream.concat(patch.updated().stream().map(ConsultantAuthorization::getId),
                        patch.revokedIds().stream())
                .filter(id -> !held.containsKey(id))
                .findFirst()
                .ifPresent(id -> {
                    throw new BusinessException(
                            "That authorization no longer exists — somebody else changed this "
                                    + "consultant while you had the page open. Refresh and try again.");
                });

        // One row per tenant: two grants for the same pair would make "is this live today?"
        // answerable two ways. Checked against what will be left standing, not against the payload
        // alone, so adding a tenant that is already authorized is refused here as a sentence
        // rather than at the unique index as a constraint naming a column.
        Set<Long> revoked = new HashSet<>(patch.revokedIds());
        Set<Long> tenants = held.values().stream()
                .filter(grant -> !revoked.contains(grant.getId()))
                .map(ConsultantAuthorization::getTenantId)
                .collect(Collectors.toCollection(HashSet::new));
        patch.created().forEach(grant -> {
            if (!tenants.add(grant.getTenantId())) {
                throw new BusinessException("That tenant is authorized twice — one grant per tenant.");
            }
        });

        // Revoked first: a save that moves a consultant's access is one grant removed and another
        // added, and the account being closed must have let go of the mobile before anything else
        // in the payload is written.
        for (Long revokedId : patch.revokedIds()) {
            ConsultantAuthorization gone = held.get(revokedId);
            authorizationService.deleteById(gone.getId());
            closeAccount(gone);
            log.info("Consultant {} authorization for tenant {} revoked; account closed.",
                    consultantId, gone.getTenantId());
        }

        for (ConsultantAuthorization fresh : patch.created()) {
            fresh.setConsultantId(consultantId);
            // The account FIRST, so the grant is written already pointing at it: a grant that names
            // no account admits to nothing.
            fresh.setAccountId(openAccount(profile, fresh.getTenantId()));
            authorizationService.createOne(fresh);
        }

        for (ConsultantAuthorization moved : patch.updated()) {
            ConsultantAuthorization stored = held.get(moved.getId());
            // Objects.equals, not a.equals(b): an open-ended grant carries no end date at all, so
            // both sides are legitimately null. An update that turns out to change nothing is simply
            // not written — a form may send a row back untouched, and a no-op write would still
            // stamp the audit log with an edit nobody made.
            if (!Objects.equals(stored.getEndDate(), moved.getEndDate())) {
                stored.setEndDate(moved.getEndDate());
                // Nulls written, not skipped. The plain updateOne drops null fields, and a null end
                // date is the one value this edit exists to set — "No end" turns a dated grant into
                // an open-ended one. Safe to write the whole row: it is the stored row just read.
                authorizationService.updateOne(stored, false);
            }
        }

        forgetEntryAnswers(consultantId);
    }

    /**
     * Close the account behind a revoked grant, as off-boarding closes an employee's: its mobile
     * and email are moved aside, its devices and sessions dropped, and the row stays for the
     * tenant's audit log, which names it as the actor of what the consultant did.
     */
    private void closeAccount(ConsultantAuthorization gone) {
        Optional.ofNullable(gone.getAccountId()).flatMap(accountService::getById)
                .filter(account -> Boolean.TRUE.equals(account.getConsultant()))
                // Only a LIVE account is closed. One the customer suspended keeps their state:
                // revoking is the platform withdrawing its own yes, not an occasion to erase theirs.
                // Were it closed, authorizing again would reopen it as Active — a platform operator
                // undoing a customer's suspension by revoking and re-granting, with nothing on
                // either screen saying it had happened.
                .filter(account -> account.getStatus() == AccountStatus.ACTIVE)
                .ifPresent(account -> accountService.offBoard(account.getId()));
    }

    /**
     * Drop the gate's cached "may this account still be entered" answers for this consultant.
     *
     * <p>Disabling a consultant and revoking a grant are decisions somebody takes, and they have to
     * bite on the next request rather than whenever a minute happens to be up — a consultant removed
     * because of an incident must stop working now. Expiry by date is the case with nothing to hook,
     * and the cache's short TTL is what bounds that one; see {@link ConsultantAccessCheckerImpl}.
     *
     * <p>Every account, closed ones included — the one a revoke has just closed is the one that has
     * to be cut off at once — and not just the ones whose grant changed: the cheap over-eviction
     * costs one re-read each.
     */
    private void forgetEntryAnswers(Long consultantId) {
        accountsOf(consultantId).forEach(account ->
                cacheService.clear(ConsultantAccessCheckerImpl.cacheKey(account.getId())));
    }

    /**
     * The consultant's account in a tenant being authorized: made, or reopened.
     *
     * <p>A tenant holds at most one account per consultant. Revoking closes it and keeps the row,
     * and authorizing again reopens that row — it is the actor the tenant's audit log already points
     * at, so a new one would split one consultant's history into two identities with a gap between.
     *
     * <p>Reopened only from the state REVOKING left it in. An account the CUSTOMER suspended stays
     * suspended: authorizing again is the platform answering its own question, and it does not get
     * to overturn the tenant's.
     */
    private Long openAccount(ConsultantProfile profile, Long tenantId) {
        Optional<UserAccount> held = accountService.searchList(new Filters()
                        .eq(UserAccount::getTenantId, tenantId)
                        .eq(UserAccount::getConsultantId, profile.getId())).stream().findFirst();
        if (held.isPresent()) {
            UserAccount account = held.get();
            if (account.getStatus() == AccountStatus.DEACTIVATED) {
                account.setClosedEmail(null);
                account.setClosedMobile(null);
                writeDetails(account, tenantId, profile);
                account.setStatus(AccountStatus.ACTIVE);
                accountService.updateOne(account, false);
                log.info("Consultant {} authorized for tenant {} again — account {} reopened.",
                        profile.getId(), tenantId, account.getId());
            }
            return account.getId();
        }
        // Inside the target tenant's context so the row lands under it: tenantId is stamped from
        // context, not from the object.
        Long accountId = inTenantContext(tenantId, () -> {
            UserAccount account = new UserAccount();
            account.setConsultant(Boolean.TRUE);
            account.setConsultantId(profile.getId());
            writeDetails(account, tenantId, profile);
            // ACTIVE because nothing about the account itself is pending — there is no invitation
            // to accept and no password to set for it. Whether it may be ENTERED is the grant's
            // question, asked live; status is not where a consultant's access is decided.
            account.setStatus(AccountStatus.ACTIVE);
            return accountService.createOne(account);
        });
        log.info("Consultant {} authorized for tenant {} — account {} created.", profile.getId(), tenantId, accountId);
        return accountId;
    }

    private boolean isEnabled(Long consultantId) {
        return consultantId != null
                && this.getById(consultantId).map(p -> Boolean.TRUE.equals(p.getActive())).orElse(false);
    }

    /**
     * Whether this grant admits today.
     *
     * <p>Inclusive on its end day, and <b>open-ended when it carries no end date</b> — a grant with
     * no agreed finish is the common case, and the absence of a date means "until somebody says
     * otherwise", never "expired". Reading an empty end as expired would silently lock out every
     * consultant on an open engagement.
     *
     * <p>There is no start day to check: a grant admits from the moment it is saved.
     */
    private boolean coversToday(ConsultantAuthorization a) {
        return a.getEndDate() == null || !today().isAfter(a.getEndDate());
    }

    private void validate(ConsultantAuthorization a) {
        if (a.getTenantId() == null) {
            throw new BusinessException("Every authorization needs a tenant.");
        }
        // The platform's own tier is not a customer. It carries the operator's console and the
        // seeded reference data, and a consultant admitted into it would hold full data access
        // over the platform itself rather than over a tenant that asked for help.
        //
        // Guarded here and not only in the picker: the picker is a convenience, the endpoint took
        // any id, and -1 is the one id somebody would reach for by hand.
        if (BaseConstant.PLATFORM_TENANT_ID.equals(a.getTenantId())) {
            throw new BusinessException("The platform is not a tenant a consultant can be authorized into.");
        }
        // The tenant has to exist before an account is made under it. The picker only offers real
        // tenants, but the API took any number. Skipped without the tenant directory — there is
        // nothing to ask.
        if (tenantInfoService != null && tenantInfoService.getTenantName(a.getTenantId()) == null) {
            throw new BusinessException("No tenant exists with id " + a.getTenantId() + ".");
        }
    }
}
