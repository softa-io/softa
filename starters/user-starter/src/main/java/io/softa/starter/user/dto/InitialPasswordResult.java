package io.softa.starter.user.dto;

import java.time.LocalDateTime;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * What an administrator is shown, once, after setting an initial password: everything the account's
 * holder needs to sign in with it. The password is not stored in a readable form and cannot be
 * shown again — setting another one is the only way to get one.
 */
@Schema(name = "InitialPasswordResult")
public record InitialPasswordResult(
        @Schema(description = "The account holder's name") String name,
        @Schema(description = "The tenant code to sign in with") String tenantCode,
        @Schema(description = "The user name to sign in with") String username,
        @Schema(description = "The generated password; shown this once") String initialPassword,
        @Schema(description = "When the password stops working for password sign-in") LocalDateTime expiresAt) {
}
