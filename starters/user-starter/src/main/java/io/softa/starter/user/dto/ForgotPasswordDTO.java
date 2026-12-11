package io.softa.starter.user.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/** Request body for {@code POST /login/forgetPassword}: mail a reset link for one tenant's account. */
@Data
public class ForgotPasswordDTO {

    /** Required wherever there are tenants; a deployment without them has no codes and ignores it. */
    private String tenantCode;

    @Email(message = "Email format is incorrect!")
    @NotBlank(message = "Email cannot be empty!")
    private String email;
}
