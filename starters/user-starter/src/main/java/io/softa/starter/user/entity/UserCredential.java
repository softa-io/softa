package io.softa.starter.user.entity;

import java.io.Serial;
import java.time.LocalDateTime;
import lombok.Data;
import lombok.EqualsAndHashCode;

import io.softa.framework.orm.annotation.Field;
import io.softa.framework.orm.annotation.Index;
import io.softa.framework.orm.annotation.Model;
import io.softa.framework.orm.entity.AuditableModel;
import io.softa.framework.orm.enums.FieldType;
import io.softa.framework.orm.enums.IdStrategy;
import io.softa.framework.orm.enums.OnDelete;

/**
 * An account's password: its hash, its lock, and whether an administrator set it.
 *
 * <p>One row per account, in the account's tenant, and only once the account has a password — an
 * account with no row has none, and signs in with a verification code. The password opens this one
 * account and nothing else: the same person's account in another tenant has its own row, or none.
 *
 * <p>Its own model rather than columns on {@link UserAccount}, because the two have opposite exposure:
 * the account list is ordinary browsable data, a password hash is not. Nothing reads or writes this
 * model but {@code UserCredentialService}; every generic model endpoint for it is refused
 * ({@code UserCredentialController}). For the same reason it keeps no change log: a log entry holds the
 * row before and after, and the Audit Log would hand the hashes to whoever may read it. Who set or reset a
 * password is in the security log.
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Model(
        idStrategy = IdStrategy.DISTRIBUTED_LONG,
        multiTenant = true,
        copyable = false,
        enableAuditLog = false
)
@Index(indexName = "uk_user_credential_account", fields = {"accountId"}, unique = true)
public class UserCredential extends AuditableModel {

    @Serial
    private static final long serialVersionUID = 1L;

    @Field(label = "ID")
    private Long id;

    @Field(label = "Tenant ID")
    private Long tenantId;

    @Field(fieldType = FieldType.ONE_TO_ONE, relatedModel = UserAccount.class, onDelete = OnDelete.CASCADE,
            required = true, description = "The account this password opens. Deleted with it")
    private Long accountId;

    @Field(copyable = false, length = 256,
            description = "Password hash, pbkdf2-sha256$<iterations>$<salt>$<hash> with the salt inside "
                    + "(87 characters); rows not yet upgraded still hold the old one-round SHA-512 "
                    + "(128 hex characters)")
    private String password;

    @Field(copyable = false,
            description = "Salt of the old one-round SHA-512 hash, read only to verify a row not yet "
                    + "upgraded. Cleared whenever a password is stored in the current scheme, whose "
                    + "salt is inside the hash")
    private String passwordSalt;

    @Field(copyable = false,
            description = "While set and in the future, password sign-in to this account is refused. "
                    + "A verification code still signs in")
    private LocalDateTime passwordLockedUntil;

    @Field(copyable = false, defaultValue = "false",
            description = "Whether an administrator set this password and its owner has not replaced "
                    + "it yet. Signing in with it leads to setting one's own before going any further")
    private Boolean initialPassword;

    @Field(copyable = false,
            description = "When the initial password stops working for password sign-in. Kept from when "
                    + "it was set; empty on a password its owner chose, and on an initial password set "
                    + "before initial passwords expired, which keeps working until it is replaced")
    private LocalDateTime initialPasswordExpiresAt;
}
