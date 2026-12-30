package io.softa.starter.user.service;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import jakarta.validation.constraints.NotNull;

import io.softa.framework.base.context.UserInfo;
import io.softa.framework.orm.service.EntityService;
import io.softa.starter.user.dto.InviteContacts;
import io.softa.starter.user.dto.UserAccountDTO;
import io.softa.starter.user.dto.WorkContacts;
import io.softa.starter.user.entity.UserAccount;

/**
 * UserAccount Model Service Interface
 */
public interface UserAccountService extends EntityService<UserAccount, Long> {

    /**
     * Put a new mobile on one account. For a joined account whose holder changed the number, or
     * whose number HR reset — an account nobody has joined yet takes its mobile from the employee
     * record ({@link #syncInviteContacts}).
     *
     * <p>The account alone: the application's own copy of a number — the personal phone on an
     * employee record, say — is not written and nobody is told. A consultant's account is the one
     * exception, because its accounts are one identity: the profile and the consultant's other
     * accounts take the number in the same transaction ({@link ConsultantService#adoptMobile}).
     * Whether another account of the tenant holds the number is the caller's to ask first
     * ({@link #findContactHolderInTenant(Long, String, Long)}).
     */
    void changeMobile(Long accountId, String mobile);

    /**
     * Put a new email on one account. On the same terms as {@link #changeMobile}: for a joined
     * account whose holder changed the address, or whose address HR reset — an account nobody has
     * joined yet takes its email from the employee record ({@link #syncInviteContacts}).
     */
    void changeEmail(Long accountId, String email);

    /**
     * The joined accounts in OTHER tenants registered with this mobile or email — the ones a holder
     * may ask to have changed along with their own. Asked from a consultant's account, their other
     * consultant accounts are left out: those are one identity and change together without asking.
     */
    List<UserAccount> listJoinedElsewhere(UserAccount account, String identifier);

    /**
     * Make an account for somebody who registers themselves — today, a first sign-in through a
     * third party where {@code social-oauth.auto-register} is on. Active at once, with a user name
     * and no password. Refused in a multi-tenant deployment: nothing says which tenant the account
     * would belong to, and accounts there are created or invited by an administrator.
     *
     * @return the new account's user info
     */
    UserInfo registerNewUser(@NotNull UserAccountDTO accountInfo);

    /**
     * Create an account in the current tenant for somebody it is taking on: Pending, with no
     * password, and nobody contacted — inviting is a separate, visible step.
     *
     * <p>Always a new account, whatever number it is given: a closed account is reopened only by
     * {@link #rehire} or {@link #reviveAccount}, which name it. A number a leaver closed with may be
     * someone else's by now.
     *
     * <p>Refused, with the reason {@link #newAccountRefusal} gives, when the user name, the email or
     * the mobile already names another account of the tenant.
     *
     * @param username the user name password sign-in takes — what it means is the application's to
     *                 say (an HR application writes the employee code); may be blank
     * @param email    may be blank
     * @param mobile   may be blank; one of the three is needed
     * @param fullName the name shown for the account; may be blank
     * @return the account created
     */
    UserAccount registerInvitedUser(String username, String email, String mobile, String fullName);

    /**
     * Why {@link #registerInvitedUser} would refuse these names in the current tenant, or null when
     * it would not. Asks, writes nothing — for a form or an import to say so before it creates
     * anything.
     */
    String newAccountRefusal(String username, String email, String mobile);

    /**
     * Off-board an account: close it, and let go of what others may need.
     *
     * <p>These happen together because leaving any one of them out is a real defect:
     *
     * <ol>
     *   <li><b>status → DEACTIVATED</b> — nobody signs in to it. What the status was is kept with it
     *       ({@code closedStatus});</li>
     *   <li><b>the email and the mobile moved aside</b> ({@code previousEmail}, {@code previousMobile})
     *       — each names one account of the tenant, and the mailbox or the number goes to the next
     *       hire. The copies say who a closed account was, in columns of their own.</li>
     * </ol>
     *
     * <p>The password and the roles stay, as on a frozen account: closed, it can be entered with
     * neither and grants nothing, and undoing the termination ({@link #reinstate}) gives them back.
     * A re-hire, which reopens this same row, clears both. A consultant's account is the exception:
     * authorizing the consultant again reopens it without clearing anything, so it closes with
     * neither.
     *
     * <p>Sessions end and devices stop receiving notifications. Idempotent: off-boarding an
     * already-closed account changes nothing.
     *
     * @param accountId the account to close
     */
    void offBoard(Long accountId);

    /**
     * Undo an off-boarding: the account is its holder's again, as it was.
     *
     * <p>For a termination withdrawn or moved ahead — not a re-hire, which {@link #rehire} and
     * {@link #reviveAccount} reopen for an invitation to be accepted. The status goes back to the one
     * the account closed with, and the email and the mobile come back, each unless another account of
     * the tenant took it meanwhile or it is a mobile no code can be sent to. The password and the roles
     * never left. Sessions stay ended: the holder signs in again. What it closed with is then cleared,
     * given back or not.
     *
     * <p>Three come back as {@code PENDING}, with no password, for HR to invite — and with the contacts
     * on the employee record, as for a re-hire, falling back on the ones it closed with: an account that
     * was not joined yet (an invited one's link was revoked by closing); one closed before its status
     * was kept, which may have been frozen or never joined, and must not open by itself; and a joined
     * one left with neither email nor mobile nor a password to sign in with, which nobody could enter.
     *
     * <p>A contact another account takes between the check and the write fails the write on the
     * tenant's unique index, and the caller's transaction with it: undone again, it comes back without.
     *
     * @param accountId the account to reopen; null, or one that is not closed, is left alone
     * @return whether it was closed and is reopened
     * @throws io.softa.framework.base.exception.BusinessException for a consultant's account, which
     *         authorizing the consultant again reopens
     */
    boolean reinstate(Long accountId);

    /**
     * Re-hire: reopen a closed account as {@code PENDING}, with the contacts on its employee record
     * (else the ones it closed with), keeping its user name and name. Sends nothing — HR follows
     * with the ordinary Send Invitation, or copies the invitation link.
     *
     * @throws io.softa.framework.base.exception.BusinessException unless the row is DEACTIVATED
     */
    void rehire(Long accountId);


    /**
     * Another account in the CURRENT company holding this work contact, if any.
     *
     * <p>Scoped to one tenant because that is the scope of the rule: an email and a mobile each
     * name one account within a tenant ({@code uk_user_account_tenant_email} / {@code _mobile}), and
     * nothing wider. The same email or number on an account of another tenant is another account —
     * the same person's second tenant, or somebody else.
     *
     * @param contact work email or work mobile; null/blank finds nothing
     * @param exceptAccountId the account being written, excluded from the search; may be null
     */
    Optional<UserAccount> findContactHolderInTenant(String contact, Long exceptAccountId);

    /** {@link #findContactHolderInTenant(String, Long)} asked of a named tenant rather than the current one. */
    Optional<UserAccount> findContactHolderInTenant(Long tenantId, String contact, Long exceptAccountId);

    /**
     * The work contacts this account's EMPLOYEE RECORD currently holds.
     *
     * <p>The record is the single source of contact details, so the two operations that move them —
     * Update Login Contacts and Unbind &amp; Re-invite — read them from here rather than from their caller, and
     * their dialogs echo these read-only. To change a number, HR edits the record and comes back;
     * that is what makes "the account follows the record" true without a second writer.
     *
     * <p>Read generically by model name, the way {@code UserAccessController} and the framework's
     * {@code EmployeeContextEnricher} already do — no corehr dependency, and
     * {@link io.softa.framework.orm.meta.ModelManager#existModel} makes it a no-op in a deployment
     * with no {@code Employee} model at all.
     *
     * <p>The ACCOUNT's own contacts are deliberately not consulted: they still hold the value being
     * replaced, which is what Update Login Contacts notifies. Reading the new value from the record and the old
     * one from the account is the whole reason both are available at once.
     *
     * @return the record's contacts, or {@link WorkContacts#none()} when there is no record
     */
    WorkContacts archiveWorkContacts(Long userId);

    /**
     * {@link #archiveWorkContacts} with the personal mobile on the record and the account's
     * current mobile and email: what the Update Login Contacts and Unbind &amp; Re-invite dialogs show.
     */
    WorkContacts archiveContactsForAccount(Long userId);

    /**
     * The personal mobile on the employee record behind this account — what the invitation is sent
     * to and what Update Login Contacts makes the account's mobile. Null when there is no record or none.
     */
    String archivePersonalMobile(Long userId);

    /**
     * The name a notice about this account greets its holder by: the full name on the employee record
     * behind the account, else the account's preferred name. Empty when neither is known, never null.
     *
     * <p>The record comes first because it is the name the company keeps current, and the preferred name is
     * not: an account reopened for a re-hire or an unbind loses its preferred name, and joining again does
     * not give it one back.
     */
    String noticeNameOf(UserAccount account);

    /**
     * Now, as a security notice about this account prints it: to the minute, in the time zone of the
     * legal entity on its employee record ({@code 2026-11-12 13:00}).
     */
    String noticeTimeOf(UserAccount account);

    /**
     * Why the employee record's new Work Email or personal mobile cannot go on this account, or null
     * when they can — asked before the employee record is saved, so the record and the account
     * cannot disagree. Only an account nobody has joined takes them ({@link #syncInviteContacts}),
     * and only a value that differs from the account's counts. Two grounds:
     * <ul>
     *   <li>another account of the same tenant holds the email (the same address in another tenant
     *       is another account, and no obstacle);</li>
     *   <li>the account is a tenant administrator's and the caller is not one
     *       ({@code AdministratorAccounts.requireAdministratorFor}): whoever may edit the record
     *       would otherwise put their own address on it and receive the administrator's
     *       invitation.</li>
     * </ul>
     */
    String inviteContactsRefusal(Long accountId, InviteContacts contacts);

    /**
     * The employee record's Work Email or personal mobile changed: before the account is joined
     * (Pending / Invited) its email and mobile — where the invitation goes — follow the record;
     * after that they are its holder's to change, or HR's to reset ({@link #resetWorkContacts}),
     * and this does nothing. Both go in one write, so a save that clears one and fills in the other
     * never leaves the account, for a moment, with neither. Refused on the grounds of
     * {@link #inviteContactsRefusal}, with {@code EMAIL_TAKEN} for a held email.
     */
    void syncInviteContacts(Long accountId, InviteContacts contacts);

    /**
     * The employee record's number or name changed: the account's user name and the name shown for
     * it follow. A blank one leaves what the account has. In every status — a closed account keeps
     * its user name, and the record it belongs to is still what names it. A consultant's account is
     * the platform's and is left alone.
     *
     * <p>Refused when the user name is another account's in the tenant. Whoever is signed in stays
     * signed in; the next password sign-in types the new user name.
     */
    void syncNames(Long accountId, String username, String fullName);

    /**
     * Reopen a closed account for somebody taken on again: Pending, with the contacts given, no
     * roles and no password — they accept a new invitation. The account keeps its id, so the records that point at it still do.
     *
     * <p>Refused when the user name, the email or the mobile names another account of its tenant.
     *
     * @param username blank keeps the user name the account has
     * @param fullName blank keeps the name the account has
     * @return the reopened account, or empty when the account is not closed
     */
    Optional<UserAccount> reviveAccount(Long accountId, String username, String email, String mobile, String fullName);

    /**
     * Change the signed-in account's password, given the current one. The account's other devices
     * are signed out. Refused for an account that signs in with verification codes only.
     *
     * @param currentPassword Current password
     * @param newPassword New password
     */
    void changeMyPassword(String currentPassword, String newPassword);

    /**
     * The caller's own account, read past row scope. UserAccount carries no employee or department
     * anchor, so a role without a grant on it reads no row at all — not even its own — and every
     * self-service call (personal settings, change or set password) failed for such a role. The row
     * is the session's, never one named in a request, so the skipped scope cannot reach anyone else.
     *
     * @param userId the session's user id
     * @return the account, empty when there is none
     */
    Optional<UserAccount> getMyOwnAccount(Long userId);

    /**
     * Suspend an account: it keeps its password, its roles and its record, and nobody gets in
     * until the suspension is lifted.
     *
     * <p>Replaces Lock: a MANUAL lock and the automatic password lockout were two mechanisms
     * for two different things wearing one name. The lockout is a reaction to guessing, lives on
     * the credential, and expires by itself; freezing is an administrator's decision about this
     * account, and only an administrator lifts it.
     *
     * <p>Freezing a LOCKED account clears the password lock on the way through. Otherwise lifting
     * the freeze would hand back an account the lockout still refuses, and the administrator who
     * lifted it has no way to see why.
     *
     * <p>Idempotent: freezing an already-frozen account changes nothing.
     */
    void freezeAccount(Long userId, String reason);

    /**
     * Lift a suspension, returning the account to ACTIVE.
     *
     * <p>Only from FROZEN. Refusing on anything else is deliberate: silently "unfreezing" an
     * INVITED or DEACTIVATED account would drag it into a state its own flow never reaches.
     */
    void unfreezeAccount(Long userId, String reason);

    void unfreezeAccounts(List<Long> userIds, String reason);

    /**
     * Update Login Contacts: replace the mobile and the email of a joined account with the personal mobile and
     * the Work Email on the employee record, for a holder whose number or address changed and who
     * can no longer get a code. A value the record does not have leaves the account's as it is;
     * refused with {@code CONTACTS_UNCHANGED} when neither would change.
     *
     * <p>The everyday case Unbind & Re-invite is too big a hammer for: the RIGHT person holds this
     * account, their contacts simply changed. So the account stays joined, its password is
     * untouched, and no invitation is issued.
     *
     * <p>This account alone: its devices are signed out. An account the same person holds in
     * another tenant is that tenant's to reset.
     *
     * <p>The OLD number and the OLD email are notified, not the new ones: if this reset was not the
     * holder's own doing, the message reaches where they can still read it. Telling only the new
     * values would inform whoever now holds them.
     */
    void resetWorkContacts(Long userId, String reason);

    /**
     * Writes account rows through {@code write}, refusing a change of email or mobile on an account
     * that has been joined: those are what its holder signs in with, and an account form is not
     * where they change. An account nobody has joined yet (Pending / Invited) takes the change —
     * it is where the invitation goes.
     */
    <T> T updateKeepingJoinedContacts(List<Map<String, Object>> rows, Supplier<T> write);

    // ── finding the account a sign-in names ──────────────────────────

    /**
     * The account that signs in with this user name in a tenant. A closed account is not found: its
     * user name signs nobody in.
     *
     * @param tenantId the tenant; null only in a deployment without tenants, where user names are
     *                 looked up on their own
     * @param username matched exactly, apart from surrounding spaces
     */
    Optional<UserAccount> findByUsername(Long tenantId, String username);

    /**
     * Every account, in any tenant, registered with this mobile number or email address, whatever its
     * status apart from closed. This is what a verification code opens: proving the identifier proves
     * each account registered with it, and nothing links them beyond that.
     *
     * @param identifier a mobile number or an email address, as typed
     */
    List<UserAccount> listRegisteredWith(String identifier);

    /**
     * The one account in a tenant registered with this mobile number or email address, unless closed.
     *
     * @param tenantId the tenant; null only in a deployment without tenants
     */
    Optional<UserAccount> findRegisteredInTenant(Long tenantId, String identifier);

    /** Note that the account was just entered; sign-in offers the one entered most recently first. */
    void markEntered(Long accountId);
}
