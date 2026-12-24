package io.softa.starter.user.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/** Request body for {@code POST /login/confirmJoin}. */
@Data
public class ConfirmJoinDTO {

    @NotBlank(message = "Token cannot be empty!")
    private String token;

    /** The password the join sets; only when {@code JoinEntry.setsPassword}. */
    private String newPassword;
}
