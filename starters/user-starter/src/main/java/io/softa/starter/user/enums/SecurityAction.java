package io.softa.starter.user.enums;

import com.fasterxml.jackson.annotation.JsonValue;
import lombok.AllArgsConstructor;
import lombok.Getter;

import io.softa.framework.base.annotation.OptionItem;
import io.softa.framework.base.annotation.OptionSet;

/**
 * What a security-log row records.
 */
@Getter
@AllArgsConstructor
@OptionSet
public enum SecurityAction {
    ENTERPRISE_EMAIL_CHANGED("EnterpriseEmailChanged"),
    /**
     * HR's Update Login Contacts. Called Reset User before 4.0.0, and the code keeps that name:
     * rows written under it are already in the log.
     */
    @OptionItem(label = "Update Login Contacts")
    RESET_USER("ResetUser"),
    UNBIND_AND_REINVITE("UnbindAndReinvite"),
    FROZEN("Frozen"),
    UNFROZEN("Unfrozen"),
    /** Any other account status change: deactivated on the leaving date, reopened for re-hire. */
    STATUS_CHANGED("StatusChanged"),
    LOGIN_MOBILE_CHANGED("LoginMobileChanged"),
    /** The account's holder changed its email themselves. */
    LOGIN_EMAIL_CHANGED("LoginEmailChanged"),
    PASSWORD_CHANGED("PasswordChanged"),
    PASSWORD_RESET("PasswordReset"),
    /** An administrator copied a link that sets the account's password (Reset Password). */
    PASSWORD_RESET_LINK_ISSUED("PasswordResetLinkIssued"),
    ;

    @JsonValue
    private final String code;
}
