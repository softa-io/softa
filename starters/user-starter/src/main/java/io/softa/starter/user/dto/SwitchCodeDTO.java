package io.softa.starter.user.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * Request body for {@code POST /login/sendSwitchCode} and {@code /login/verifySwitchCode}: the
 * signed-in account proving its own mobile or email before it switches tenant.
 */
@Data
public class SwitchCodeDTO {

    /** {@code mobile} or {@code email}: which of the account's own contacts the code goes to. */
    @NotBlank(message = "Channel cannot be empty!")
    private String channel;

    /** The code; only {@code verifySwitchCode} reads it. */
    private String verificationCode;
}
