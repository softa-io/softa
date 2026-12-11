package io.softa.starter.user.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/**
 * Request body for {@code POST /login/loginByPassword}: the three things a password sign-in names.
 *
 * <p>A password belongs to one account in one tenant, so the tenant is named first — by its code —
 * and the account by its user name in that tenant. A mobile number or an email address signs in
 * with a verification code instead, and is not accepted here.
 */
@Data
public class IdentifierPasswordDTO {

    /** Required wherever there are tenants; a deployment without them has no codes and ignores it. */
    private String tenantCode;

    @NotBlank(message = "User name cannot be empty!")
    private String username;

    @NotBlank(message = "Password cannot be empty!")
    private String password;
}
