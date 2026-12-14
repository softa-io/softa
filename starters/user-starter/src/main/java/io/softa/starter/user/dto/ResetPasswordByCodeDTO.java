package io.softa.starter.user.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * A code-based password reset. The password that is reset is the one of the account registered
 * with {@code identifier} — an email OR a dial-code mobile — in the tenant {@code tenantCode} names;
 * the same person's accounts in other tenants keep theirs.
 */
@Data
public class ResetPasswordByCodeDTO {

    /**
     * The Org ID of the account picked from what {@code checkResetCode} listed. Required wherever there
     * are tenants; a deployment without them has no codes and ignores it.
     */
    private String tenantCode;

    @NotBlank(message = "Account cannot be empty!")
    private String identifier;

    @NotBlank(message = "Verification code cannot be empty!")
    private String verificationCode;

    @NotBlank(message = "New password cannot be empty!")
    private String newPassword;
}
