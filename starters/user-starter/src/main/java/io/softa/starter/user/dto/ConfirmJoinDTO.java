package io.softa.starter.user.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/** Request body for {@code POST /login/confirmJoin}. */
@Data
public class ConfirmJoinDTO {

    @NotBlank(message = "Token cannot be empty!")
    private String token;

    /**
     * Returned by verifyJoinCode; ties this anonymous call to a code that was actually passed.
     * Required unless the join page set a password instead ({@code JoinEntry.setsPassword}).
     */
    private String proof;

    /** The password a join without a code sets; only when {@code JoinEntry.setsPassword}. */
    private String newPassword;
}
