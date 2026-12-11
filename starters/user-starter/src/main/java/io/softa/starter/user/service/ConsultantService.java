package io.softa.starter.user.service;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import io.softa.framework.orm.service.EntityService;
import io.softa.starter.user.dto.ConsultantGrantDTO;
import io.softa.starter.user.dto.ConsultantProfileDTO;
import io.softa.starter.user.dto.ConsultantRowDTO;
import io.softa.starter.user.entity.ConsultantAuthorization;
import io.softa.starter.user.entity.ConsultantProfile;

/**
 * Consultants — platform staff who work inside customer tenants for a bounded period.
 *
 * <p>A consultant is not a role a tenant grants; it is a record the platform keeps
 * ({@link ConsultantProfile}: name, email, mobile, one switch) plus a list of tenants and dates
 * ({@link ConsultantAuthorization}). Saving a grant makes the consultant's {@code UserAccount} in
 * that tenant, carrying the profile's mobile and email — so a consultant signs in like anyone else,
 * with a code to either, and picks among the accounts it opens. The grant, not the account's
 * status alone, decides whether a consultant's account may be entered.
 *
 * <p>The profile is the master copy. The platform edits it, or the consultant changes the mobile or
 * the email of one of their accounts themselves; either way every consultant account of theirs is
 * rewritten to match.
 *
 * <p>Everything here is platform-side. A tenant sees a consultant's account on its roster and may
 * freeze it; it changes nothing else about it.
 */
public interface ConsultantService extends EntityService<ConsultantProfile, Long> {

    /**
     * Whether this consultant account may be entered <b>right now</b>: its tenant is open, and the
     * grant behind it stands.
     *
     * <p>Evaluated against the calendar rather than stored state: a grant that ended yesterday stops
     * admitting today with nothing having run overnight, and extending it takes effect the moment the
     * date is saved.
     */
    boolean canEnter(Long accountId, Long tenantId);

    /**
     * Whether the GRANT behind this account still stands — a grant naming the account, covering
     * today, of a consultant who is enabled — saying nothing about the tenant's own state.
     *
     * <p>Split from {@link #canEnter} because the tenant list treats the two causes differently. A
     * grant that has lapsed, or a consultant who has been disabled, is a relationship that no longer
     * exists: the row goes. A live grant into a tenant the platform has frozen is a relationship
     * that DOES exist and cannot be used right now — that row stays, greyed, carrying the reason.
     */
    boolean grantStands(Long accountId);

    /**
     * Create or update a consultant from the platform's form, grants included.
     *
     * <p>A change to the name, the email or the mobile is written to every consultant account of
     * theirs, and an account whose email or mobile changed has its sessions ended. Nothing is looked
     * up outside the consultant profiles: an employee's account that happens to hold the same mobile
     * is another account, and is neither found nor touched.
     *
     * @return the consultant profile's id
     * @throws io.softa.framework.base.exception.BusinessException if another consultant profile has
     *         the email or the mobile, or an account of an authorized tenant already has the mobile
     */
    Long save(ConsultantProfileDTO form);

    /**
     * Enable or disable a consultant across every authorized tenant at once.
     *
     * <p>Distinct from revoking: the grants stay, so re-enabling restores exactly the access that
     * was there with each grant's own dates still deciding. The accounts stay too — the tenant's
     * audit log names them as the actor of what was done while the access lasted.
     */
    void setActive(Long consultantId, boolean active);

    /**
     * The Consultant Profiles list: each consultant with the tenants whose grant covers today.
     *
     * @param search matched against name and email, case-insensitively; blank returns everyone
     */
    List<ConsultantRowDTO> list(String search);

    /**
     * Which of these acting accounts belong to consultants — for labelling an audit trail.
     *
     * <p>Asked as its own question rather than carried on the audit record. Change logging is
     * generic: it captures whoever the actor was for every model, and it has no business knowing
     * that consultants exist.
     *
     * <p>A tenant may not administer a consultant's account, but it must be able to see WHO changed
     * its data. The answer carries the consultant's email — the profile's, since the account in a
     * tenant where another account has that address carries none, and a closed one has it moved
     * aside.
     *
     * @param accountIds the actors on the page being rendered
     * @return the subset that are consultant accounts, each mapped to the consultant's email
     */
    Map<Long, String> consultantActors(Collection<Long> accountIds);

    /**
     * Apply what changed in a consultant's grants, making an account for each tenant newly
     * authorized.
     *
     * <p><b>Changes, not a replacement set.</b> Taking the whole table made every save assert the
     * whole truth, about rows the operator had edited and equally about rows they had never looked
     * at, so two operators with the form open overwrote one another while editing nothing in
     * common. With changes, an untouched row is absent from the payload, and an operator who
     * changed nothing writes nothing. A row that one operator removed is gone by the time the other
     * saves, so naming it is refused rather than silently recreated.
     *
     * <p>What it does not do is decide between two operators who moved the SAME grant's date: the
     * later save wins, as on every other child table here.
     *
     * <p>A new grant makes the consultant's account in that tenant — Active, with the profile's name,
     * mobile and email (the email only where no other account of the tenant has it), no user name
     * and no password — or reopens the one a revoke closed. A revoked grant is deleted and its
     * account closed as off-boarding closes an employee's: mobile and email moved aside, sessions
     * ended, the row kept for the tenant's audit log.
     *
     * @throws io.softa.framework.base.exception.BusinessException if a named grant is not this
     *         consultant's — it was revoked by somebody else while this form was open — or if an
     *         account of the tenant already has the consultant's mobile: within a tenant a mobile
     *         names one account, so nobody is both employee and consultant there
     */
    void applyAuthorizations(Long consultantId, AuthorizationChanges changes);

    /**
     * The three things that can happen to the Authorized Tenants table in one save.
     *
     * <p>Entities rather than the form's own rows, so this interface stays independent of the
     * screen that happens to drive it today.
     *
     * @param created grants to add, carrying tenant and end date; no id, as the row is new
     * @param updated grants whose end date moved, each identified by id — the date is authoritative,
     *                and an empty one means the grant was made open-ended
     * @param revokedIds grants to remove
     */
    record AuthorizationChanges(List<ConsultantAuthorization> created,
                                List<ConsultantAuthorization> updated,
                                List<Long> revokedIds) {

        /** Null-tolerant: a payload that mentions only one of the three leaves the others out. */
        public AuthorizationChanges {
            created = created == null ? List.of() : List.copyOf(created);
            updated = updated == null ? List.of() : List.copyOf(updated);
            revokedIds = revokedIds == null ? List.of() : List.copyOf(revokedIds);
        }

        public static AuthorizationChanges none() {
            return new AuthorizationChanges(List.of(), List.of(), List.of());
        }

        public boolean isEmpty() {
            return created.isEmpty() && updated.isEmpty() && revokedIds.isEmpty();
        }
    }

    /**
     * A consultant account's holder changed its mobile themselves: the profile takes the number,
     * and every other consultant account of theirs with it. Nothing happens for an account that is
     * not a consultant's, or when the profile already has the number.
     *
     * @throws io.softa.framework.base.exception.BusinessException if another consultant profile, or
     *         an account of another authorized tenant, already has the number — which undoes the
     *         change that asked
     */
    void adoptMobile(Long accountId, String mobile);

    /** The same for the email; an authorized tenant where another account has it carries none. */
    void adoptEmail(Long accountId, String email);

    /** This consultant's grants, live or not, for the platform's own screens. */
    List<ConsultantAuthorization> authorizationsOf(Long consultantId);

    /**
     * The same grants, assembled for the platform's form: tenant name and the status of the account
     * behind each grant, neither of which the grant row itself carries.
     */
    List<ConsultantGrantDTO> grantsOf(Long consultantId);

    /**
     * Today, as the grants are read against. One method so a test can pin it and so every caller
     * agrees on the boundary — the platform's day, not the tenant's.
     */
    LocalDate today();
}
