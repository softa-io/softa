package io.softa.starter.user.enums;

import com.fasterxml.jackson.annotation.JsonValue;
import io.softa.starter.user.entity.UserInvitation;
import lombok.AllArgsConstructor;
import lombok.Getter;

import io.softa.framework.base.annotation.OptionSet;

/** Why a {@link UserInvitation} token was issued. */
@Getter
@AllArgsConstructor
@OptionSet
public enum InvitationPurpose {
    INVITE("Invite"),                 // Ops onboards a new (INVITED) account — first-time password set
    PASSWORD_RESET("PasswordReset"),  // a reset link mailed on request: no longer issued, kept for the rows that hold it
    REINVITE("Reinvite"),             // the account was bound to the WRONG person — see W5
    ADMIN_PASSWORD_RESET("AdminPasswordReset"),  // Reset Password: an administrator's link, no code reaching
    ;

    /** Whether the link only sets a password — on the set-password page — rather than joining. */
    public boolean setsPasswordOnly() {
        return this == PASSWORD_RESET || this == ADMIN_PASSWORD_RESET;
    }

    @JsonValue
    private final String purpose;
}
