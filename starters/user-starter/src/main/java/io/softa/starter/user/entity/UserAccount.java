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
// copyable = false: a membership is not a thing to duplicate — (tenantId, profileId) is unique, so a
// copy could only ever fail at the index — and, more to the point, it closes the four generic copy
// endpoints without a shadow each. UserAccountController shadows every OTHER generic endpoint so the
// roster scope applies to by-id reads and writes; copy is the one family the framework refuses on
// its own once this is false.
// displayName: the account as pickers and references show it — the person's name (nickname) and the
// login it signs in with, which tells two people of one name apart. Undeclared, it fell back to the
// id, and every account picker listed bare numbers.
@Model(
        idStrategy = IdStrategy.DISTRIBUTED_LONG,
        multiTenant = true,
        copyable = false,
        displayName = {"nickname", "username"},
        searchName = {"nickname", "username"},
        defaultOrder = {"nickname", "username"}
)
/**
 * A MEMBERSHIP: one person's employment at one company. The person is {@link UserProfile}.
 *
 * <p>Email stays GLOBALLY unique here, exactly as before. Relaxing it to per-tenant is what
 * enables one person to work for two tenants, and that belongs to the release which adds that
 * ability — not to this one, which only moves where credentials are stored. Login still resolves an
 * account by its email, and a relaxed index would make that resolution ambiguous.
 */
// Unique WITHIN a tenant, not globally. The work email is this company's contact for an
// employment, and two unrelated customers employing people who happen to share an address is not a
// conflict — a global index made the second company's hire fail on the first company's data, and
// told them an account exists elsewhere while doing it.
//
// What made the global index load-bearing was login resolving an ACCOUNT by its email. It does not
// any more: it resolves a PERSON by UserIdentity.loginEmail, which carries its own unique index.
@Index(indexName = "uk_user_account_tenant_email", fields = {"tenantId", "email"}, unique = true,
        message = "This email is already registered in this company.")
@Index(indexName = "uk_user_account_tenant_mobile", fields = {"tenantId", "mobile"}, unique = true,
        message = "This mobile number is already registered in this company.")
@Index(indexName = "uk_user_account_tenant_username", fields = {"tenantId", "username"}, unique = true,
        message = "This user name is already used in this company.")
@Index(indexName = "uk_user_account_tenant_profile", fields = {"tenantId", "profileId"},
        unique = true, message = "This person already has an account in this company.")
public class UserAccount extends AuditableModel {

    @Serial
    private static final long serialVersionUID = 1L;

    @Field(label = "ID")
    private Long id;

    @Field(label = "Tenant ID")
    private Long tenantId;

    @Field(fieldType = FieldType.MANY_TO_ONE, relatedModel = UserProfile.class,
            description = "The person this membership belongs to. No delete cascade in either "
                    + "direction: closing one company's account must not remove the person, and "
                    + "deleting a person is not something a tenant-scoped action may do")
    private Long profileId;

    @Field(fieldType = FieldType.MANY_TO_ONE, relatedModel = UserProfile.class, copyable = false,
            description = "The person this membership belonged to before it was closed and reopened "
                    + "for a re-hire. While the reopened row has no person, /join recognises this one "
                    + "by their login mobile and binds them back instead of treating the number as "
                    + "dormant")
    private Long formerProfileId;

    /**
     * Whether this is a consultant's account rather than an employee's.
     *
     * <p>A column of its own, beside {@link #consultantId}, because every roster read filters on it
     * and the permission snapshot reads it per request: a flag says so without a join.
     */
    @Field(description = "Whether this account is a consultant's rather than an employee's. "
            + "Set when the platform authorizes the consultant; never edited by a tenant")
    private Boolean consultant;

    /**
     * The consultant this account belongs to; null on an employee's account.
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
     */
    @Field(length = 128)
    private String nickname;

    /**
     * The user name password sign-in takes, unique in the tenant; null for an account that signs in
     * with verification codes only. What it means is the application's to say — an HR application
     * writes the employee code. Kept when the account closes: it is still that record's.
     */
    @Field(length = 256)
    private String username;

    // password and passwordSalt moved to UserProfile — a credential belongs to the person, not to
    // one employment. Both columns stay in the database but are no longer declared here: the
    // scanner never auto-DROPs, so rolling the binary back still finds its credentials. Dropping
    // them for real is a separate release step (user-02-drop-old-credential-columns.sql).

    /**
     * The email a code is sent to, unique in the tenant; an HR application keeps it in step with the
     * employee record's Work Email. Moved to {@code closedEmail} when the account closes.
     */
    @Field(length = 256)
    private String email;

    /**
     * The mobile a code is sent to, unique in the tenant: where the invitation goes until the
     * account is joined, its holder's to change after. Moved to {@code closedMobile} when the
     * account closes.
     */
    @Field(widgetType = WidgetType.PHONE, pattern = PhoneUtils.E164, constraintMessage = PhoneUtils.E164_MESSAGE)
    private String mobile;

    @Field(length = 256, copyable = false, description = "The enterprise email the account had when it closed; "
            + "shown in the account list, never a login or a uniqueness check")
    private String closedEmail;

    @Field(widgetType = WidgetType.PHONE, copyable = false, description = "The mobile the account had when it "
            + "closed; shown in the account list, never a login or a uniqueness check")
    private String closedMobile;

    @Field(label = "Photo File ID", fieldType = FieldType.FILE, copyable = false)
    private Long photoId;

    @Field
    private Language language;

    @Field
    private Timezone timezone;

    @Field
    private UserLayoutDensity density;

    @Field(copyable = false, description = "When this account was last entered. Of the "
            + "accounts a verified mobile or email opens, sign-in enters the one entered most recently")
    private LocalDateTime lastEnteredTime;

    @Field(copyable = false)
    private LocalDateTime activationTime;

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

    // DERIVED the same way, from UserCredential.initialPassword: the password is one an
    // administrator set and its holder has not replaced yet.
    @Field(label = "Initial password not changed", dynamic = true, readonly = true)
    private Boolean initialPassword;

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
}
