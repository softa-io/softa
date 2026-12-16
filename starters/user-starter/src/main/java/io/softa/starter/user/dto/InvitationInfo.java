package io.softa.starter.user.dto;

import lombok.Data;

import io.softa.starter.user.enums.InvitationPurpose;

/**
 * Result of validating an invitation token (for the public set-password page). Never leaks WHY a
 * token is invalid (expired vs used vs unknown) — the page only needs {@code valid}, the email to
 * greet the holder of a still-valid link, and, on a set-password link, the Org ID and Employee ID the
 * new password signs in with.
 */
@Data
public class InvitationInfo {

    private boolean valid;
    private String email;
    private InvitationPurpose purpose;
    /** The organization the password is for; on a set-password link only. */
    private String tenantName;
    /** Its Org ID — with the Employee ID, what the new password signs in with; on a set-password link only. */
    private String tenantCode;
    /** The Employee ID; on a set-password link only. */
    private String username;

    public static InvitationInfo invalid() {
        return new InvitationInfo();
    }

    public static InvitationInfo valid(String email, InvitationPurpose purpose) {
        InvitationInfo info = new InvitationInfo();
        info.setValid(true);
        info.setEmail(email);
        info.setPurpose(purpose);
        return info;
    }

    /** What the set-password page shows above the new password: where it signs in, and with what. */
    public InvitationInfo signingIn(String tenantName, String tenantCode, String username) {
        this.tenantName = tenantName;
        this.tenantCode = tenantCode;
        this.username = username;
        return this;
    }
}
