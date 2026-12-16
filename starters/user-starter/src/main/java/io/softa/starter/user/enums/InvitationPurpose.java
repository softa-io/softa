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
    PASSWORD_RESET("PasswordReset"),  // existing ACTIVE user self-service forgot-password
    REINVITE("Reinvite"),             // the account was bound to the WRONG person — see W5
    PASSWORD_LINK("PasswordLink"),    // an administrator's link that sets an ACTIVE account's password
    ;

    /** Whether the link only sets a password — on the set-password page — rather than joining. */
    public boolean setsPasswordOnly() {
        return this == PASSWORD_RESET || this == PASSWORD_LINK;
    }

    @JsonValue
    private final String purpose;
}
