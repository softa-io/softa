package io.softa.starter.user.enums;

import com.fasterxml.jackson.annotation.JsonValue;
import io.softa.starter.user.entity.UserInvitation;
import lombok.AllArgsConstructor;
import lombok.Getter;

import io.softa.framework.base.annotation.OptionSet;

/** Lifecycle of a {@link UserInvitation} token. */
@Getter
@AllArgsConstructor
@OptionSet
public enum InvitationStatus {
    PENDING("Pending"),     // issued and not yet used; past expiresAt it no longer works, and stays Pending
    ACCEPTED("Accepted"),   // password set via the token (terminal)
    EXPIRED("Expired"),     // never written here: expiry is read off expiresAt
    REVOKED("Revoked"),     // superseded by a resend or manually revoked (terminal)
    ;

    @JsonValue
    private final String status;
}
