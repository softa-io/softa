package io.softa.starter.user.entity;

import java.io.Serial;
import java.time.LocalDateTime;

import io.softa.starter.user.enums.InvitationPurpose;
import io.softa.starter.user.enums.InvitationStatus;
import lombok.Data;
import lombok.EqualsAndHashCode;

import io.softa.framework.orm.annotation.Field;
import io.softa.framework.orm.annotation.Index;
import io.softa.framework.orm.annotation.Model;
import io.softa.framework.orm.entity.AuditableModel;
import io.softa.framework.orm.enums.FieldType;
import io.softa.framework.orm.enums.IdStrategy;
import io.softa.framework.orm.enums.WidgetType;

/**
 * A link token record ("邀请明细") — issued when an account is invited or re-invited, and when an
 * administrator copies a Reset Password link. One row per issuance; a resend REVOKEs the prior
 * PENDING row and issues a new one. Rows of purpose {@code PasswordReset} are from the mailed reset
 * link this module once had.
 *
 * <p>Lives in its OWN package ({@code io.softa.starter.user.invitation}) so the metadata scanner can
 * reconcile just this new model via a narrow {@code scanner-scope} — annotation-scanning the shared
 * {@code io.softa.starter.user.entity} package would clobber studio-defined fields there (e.g.
 * {@code UserAccount.roles}).
 *
 * <p><b>Multi-tenant</b>: each row carries a {@code tenant_id}, stamped &amp; filtered by the framework
 * so the authed 明细 view is naturally tenant-scoped. Issuance pins the context to the invited account's
 * tenant ({@code UserInvitationServiceImpl#newLink}). The public accept / inspect token
 * endpoints run under {@link io.softa.framework.orm.annotation.CrossTenant} (no tenant context) and match
 * the row by {@link #tokenHash} globally — the token hash is the unique key ({@code uk_user_invitation_token}).
 *
 * <p>Security: the raw token is emailed to the user and NEVER stored — only its SHA-256 hash lives
 * here (a DB leak can't yield usable tokens). The token is single-use (see {@link InvitationStatus})
 * and expires at {@link #expiresAt}.
 *
 * <p>Kept out of export and import ({@code enableImportExport = false}): a link is found by its token hash, so
 * a row written from a file would be a password link nobody sent, and {@code acceptToken} would honour it
 * for the account whose email it names.
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Model(idStrategy = IdStrategy.DISTRIBUTED_LONG, multiTenant = true,
        description = "User invitation / password-set token record",
        enableImportExport = false)
@Index(indexName = "uk_user_invitation_token", fields = {"tokenHash"}, unique = true)
public class UserInvitation extends AuditableModel {

    @Serial
    private static final long serialVersionUID = 1L;

    @Field(label = "ID")
    private Long id;

    @Field(label = "Tenant ID")
    private Long tenantId;

    @Field(fieldType = FieldType.MANY_TO_ONE, relatedModel = UserAccount.class, required = true,
            description = "The account being invited / reset")
    private Long userId;

    @Field(length = 256, description = "Recipient email (denormalized for display + auditing); null when the "
            + "account had no work email and the invitation went out by SMS alone")
    private String email;

    @Field(widgetType = WidgetType.PHONE, description = "Recipient mobile, dial code included (denormalized for display + auditing); "
            + "null when the account had no work mobile. Together with email this records WHICH "
            + "channels one invitation was addressed to — the delivery OUTCOME lives in "
            + "message-starter's MailSendRecord / SmsSendRecord, which stay the authority on it")
    private String mobile;

    @Field(description = "Why the token was issued: INVITE (onboarding) / PASSWORD_RESET "
            + "(self-service) / REINVITE (the account was bound to the wrong person)")
    private InvitationPurpose purpose;

    @Field(length = 500,
            description = "Why the account was unbound, required for REINVITE and null "
                    + "otherwise. Kept on the invitation rather than only in the audit log because "
                    + "unbinding detaches a person from an account that keeps its roles: the row "
                    + "that caused it has to carry the account of why, where anyone reviewing the "
                    + "account will actually see it")
    private String reason;

    @Field(length = 64, copyable = false,
            description = "SHA-256 hex of the emailed token (the raw token is never stored)")
    private String tokenHash;

    @Field(description = "Lifecycle: PENDING / ACCEPTED / EXPIRED / REVOKED")
    private InvitationStatus status;

    // A reference, not a bare id, so the list shows who it was. Empty when nobody issued it: the system
    // sent it (an employee's invitation on the hire date) or the person asked for a password reset.
    // Accounts are never deleted, so the reference always has a row to point at.
    @Field(label = "Invited By", fieldType = FieldType.MANY_TO_ONE, relatedModel = UserAccount.class,
            description = "Who issued it; empty when nobody did — sent by the system, or a password reset the "
                    + "person asked for themselves")
    private Long invitedBy;

    @Field(copyable = false, description = "When the invitation was sent; empty for a link an administrator "
            + "copied to pass on themselves, which nothing was sent for")
    private LocalDateTime sentAt;

    @Field(copyable = false, description = "Token expiry — after this the token is rejected")
    private LocalDateTime expiresAt;

    @Field(copyable = false, description = "When the token was accepted (password set)")
    private LocalDateTime acceptedAt;
}
