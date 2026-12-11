package io.softa.starter.user.enums;

import com.fasterxml.jackson.annotation.JsonValue;
import lombok.AllArgsConstructor;
import lombok.Getter;

import io.softa.framework.base.annotation.OptionSet;

/**
 * What a security-log row records.
 */
@Getter
@AllArgsConstructor
@OptionSet
public enum SecurityAction {
    ENTERPRISE_EMAIL_CHANGED("EnterpriseEmailChanged"),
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
    /** An administrator set an initial password for the account. */
    INITIAL_PASSWORD_SET("InitialPasswordSet"),
    /** No longer written (4.0.0); kept so rows that hold it still read. */
    JOIN_BLOCKED("JoinBlocked"),
    /** No longer written (4.0.0); kept so rows that hold it still read. */
    DORMANT_MOBILE_RELEASED("DormantMobileReleased"),
    /** No longer written (4.0.0); kept so rows that hold it still read. */
    WORK_MOBILE_RELEASED("WorkMobileReleased"),
    ;

    @JsonValue
    private final String code;
}
