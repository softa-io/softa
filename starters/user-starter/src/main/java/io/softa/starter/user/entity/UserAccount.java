package io.softa.starter.user.entity;

import java.io.Serial;
import java.time.LocalDateTime;
import java.util.List;
import lombok.Data;
import lombok.EqualsAndHashCode;

import io.softa.framework.base.enums.Language;
import io.softa.framework.base.enums.Timezone;
import io.softa.framework.base.utils.PhoneUtils;
import io.softa.framework.orm.annotation.Field;
import io.softa.framework.orm.annotation.Index;
import io.softa.framework.orm.annotation.Model;
import io.softa.framework.orm.entity.AuditableModel;
import io.softa.framework.orm.enums.FieldType;
import io.softa.framework.orm.enums.IdStrategy;
import io.softa.framework.orm.enums.WidgetType;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.UserLayoutDensity;

/**
 * UserAccount Model
 */
@Data
@EqualsAndHashCode(callSuper = true)
// copyable = false: an account is not a thing to duplicate — its user name, email and mobile are each
// unique within the tenant, so a copy could only ever fail at an index — and, more to the point, it
// closes the four generic copy endpoints without a shadow each. UserAccountController shadows every
// OTHER generic endpoint so the roster scope applies to by-id reads and writes; copy is the one
// family the framework refuses on its own once this is false.
// displayName: the account as pickers and references show it — the holder's name (preferredName) and the
// login it signs in with, which tells two people of one name apart. Undeclared, it fell back to the
// id, and every account picker listed bare numbers.
@Model(
        idStrategy = IdStrategy.DISTRIBUTED_LONG,
        multiTenant = true,
        copyable = false,
        displayName = {"preferredName", "username"},
        searchName = {"preferredName", "username"},
        defaultOrder = {"preferredName", "username"}
)
/**
 * One tenant's account of somebody: what they sign in to, and everything they are in that tenant.
 *
 * <p>Complete in itself. Its user name, its email and its mobile each name one account of the
 * tenant; its password is its own ({@link UserCredential}); its sessions, history and security log
 * are its own. Nothing links it to an account of another tenant — the same email or number there is
 * another account, which a verification code to that email or number happens to open as well.
 */
@Index(indexName = "uk_user_account_tenant_email", fields = {"tenantId", "email"}, unique = true,
        message = "This email is already registered in this organization.")
@Index(indexName = "uk_user_account_tenant_mobile", fields = {"tenantId", "mobile"}, unique = true,
        message = "This mobile number is already registered in this organization.")
@Index(indexName = "uk_user_account_tenant_username", fields = {"tenantId", "username"}, unique = true,
        message = "This user name is already used in this organization.")
public class UserAccount extends AuditableModel {

    @Serial
    private static final long serialVersionUID = 1L;

    @Field(label = "ID")
    private Long id;

    @Field(label = "Tenant ID")
    private Long tenantId;

    /**
     * The consultant this account belongs to; null on an employee's account. Set is what makes it a
     * consultant's account — the roster, the permission snapshot and sign-in all ask this column.
     *
     * <p>Kept on the account and not only on the grant, because it outlives the grant: revoking
     * deletes the grant and closes the account, and authorizing the same consultant again must
     * reopen this row rather than make a second one — the tenant's audit log names its actor by
     * this account. It is also how a change to the consultant's name, mobile or email finds every
     * account to rewrite.
     */
    @Field(label = "Consultant", fieldType = FieldType.MANY_TO_ONE, relatedModel = ConsultantProfile.class,
            copyable = false, description = "The consultant profile behind a consultant's account. "
            + "Set by the platform; never edited by a tenant")
    private Long consultantId;

    /**
     * The person's name as the account shows it. An account minted for a member of the business —
     * created with them, rather than signed up for — takes their full name, so it has the room a full
     * name is given (128); the 64 a bare string defaults to refused the long names those records accept,
     * and the whole create with them.
     *
     * <p>Was {@code nickname} until 4.0.0. The column is renamed in place where the scanner manages
     * this package; elsewhere it is renamed by hand before the new jar boots.
     */
    @Field(length = 128, renamedFrom = "nickname")
    private String preferredName;

    /**
     * The user name password sign-in takes, unique in the tenant; null for an account that signs in
     * with verification codes only. What it means is the application's to say — an HR application
     * writes the employee code. Kept when the account closes: it is still that record's.
     */
    @Field(length = 256)
    private String username;

    // The password is not here: it is this account's, on UserCredential.

    /**
     * The email a code is sent to, unique in the tenant; an HR application keeps it in step with the
     * employee record's Work Email. Moved to {@code previousEmail} when the account closes.
     */
    @Field(length = 256)
    private String email;

    /**
     * The mobile a code is sent to, unique in the tenant: where the invitation goes until the
     * account is joined, its holder's to change after. Moved to {@code previousMobile} when the
     * account closes.
     */
    @Field(widgetType = WidgetType.PHONE, pattern = PhoneUtils.E164, constraintMessage = PhoneUtils.E164_MESSAGE)
    private String mobile;

    /** The email the account had when it closed: never a login or a uniqueness check. */
    @Field(renamedFrom = "closedEmail", length = 256, copyable = false,
            description = "The email the account had before it was deactivated. Empty on any other account.")
    private String previousEmail;

    /** The mobile the account had when it closed: never a login or a uniqueness check. */
    @Field(renamedFrom = "closedMobile", widgetType = WidgetType.PHONE, copyable = false,
            description = "The mobile the account had before it was deactivated. Empty on any other account.")
    private String previousMobile;

    /**
     * What {@code status} was when the account closed, written with the close itself: what undoing a
     * termination returns it to. Null on an open account, and on one closed before this was kept.
     */
    @Field(copyable = false, description = "The status the account had when it closed; "
            + "what undoing a termination returns it to")
    private AccountStatus closedStatus;

    @Field(label = "Photo File ID", fieldType = FieldType.FILE, copyable = false)
    private Long photoId;

    @Field
    private Language language;

    @Field
    private Timezone timezone;

    @Field
    private UserLayoutDensity density;

    @Field(copyable = false, description = "When this account was last entered. The "
            + "accounts a verified mobile or email opens are listed with the one entered most recently first")
    private LocalDateTime lastEnteredTime;

    @Field(copyable = false)
    private LocalDateTime activationTime;

    @Field(copyable = false, description = "When this account was last reopened for someone taken on again; "
            + "empty if it never was. Invitations issued before it belong to the previous employment")
    private LocalDateTime reopenedTime;

    @Field(label = "Policy ID")
    private Long policyId;

    // DERIVED, not stored: the lock lives on the account's credential
    // (UserCredential.passwordLockedUntil) and the account only reports it, so there is nothing
    // here for a write to own — two copies of one fact would drift the moment the lockout expires.
    // dynamic = true is what keeps it out of the DDL (SysDdlContextBuilder.isStored) while still
    // producing a sys_field row, so the account list gets the field in model metadata and can badge
    // it. UserAccountController fills it per row; see there for the batch read.
    // readonly: the field is derived on READ, so there is nothing here a write may own. This is
    // what keeps it out of getModelUpdatableFields — the set an update payload is intersected with
    // — and so out of POST /UserAccount/updateOne {"locked":true} rendering
    // UPDATE user_account SET locked = ?, which writes to the orphaned legacy column on an upgraded
    // database and fails with unknown-column on a fresh one. The value would be ignored either way
    // (the controller overwrites it on every read), which is why accepting the write is worse
    // than refusing it: it silently does nothing visible. Read from sys_field, so it shares the
    // reconciliation window that UserAccountController's unconditional strip covers.
    @Field(label = "Password lock", dynamic = true, readonly = true)
    private Boolean locked;

    // DERIVED, not stored, like locked: the employee record this account signs in, read per row by
    // the account list. Null when no employee record points at the account.
    @Field(label = "Employee Name", dynamic = true, readonly = true)
    private String employeeName;

    @Field(label = "Employee Code", dynamic = true, readonly = true)
    private String employeeCode;

    @Field
    private AccountStatus status;
    
    @Field(label = "Roles", fieldType = FieldType.MANY_TO_MANY,
            relatedModel = Role.class, joinModel = UserRoleRel.class,
            joinLeft = "userId", joinRight = "roleId")
    private List<Long> roles;

    // Read-only: a link is issued, used and cancelled by UserInvitationService alone. Written through the
    // account, a row here would be a password link nobody issued. Conditions on it that must hold of one
    // and the same link go in one group: across groups, each may be met by a different link.
    @Field(label = "Invitations", fieldType = FieldType.ONE_TO_MANY, relatedModel = UserInvitation.class,
            relatedField = "userId", readonly = true, copyable = false,
            description = "The links issued for this account: invitations, and the Reset Password links an "
                    + "administrator created")
    private List<UserInvitation> invitations;
}
