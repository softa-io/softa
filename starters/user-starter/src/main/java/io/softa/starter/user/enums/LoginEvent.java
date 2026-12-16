package io.softa.starter.user.enums;

import com.fasterxml.jackson.annotation.JsonValue;
import lombok.AllArgsConstructor;
import lombok.Getter;

import io.softa.framework.base.annotation.OptionItem;
import io.softa.framework.base.annotation.OptionSet;

/**
 * What a login-history row records.
 */
@Getter
@AllArgsConstructor
@OptionSet
public enum LoginEvent {
    LOGIN_SUCCESS("LoginSuccess"),
    LOGIN_FAILED("LoginFailed"),
    LOCKED("Locked"),
    UNLOCKED("Unlocked"),
    PASSWORD_SET("PasswordSet"),
    /** A request found the account Frozen or Deactivated and ended its session. */
    ORG_UNAVAILABLE("OrgUnavailable"),
    /**
     * An administrator's Update Login Contacts or Unbind &amp; Re-invite, or a re-hire reopening the
     * account, ended the session. The code is from when the first was called Reset User; rows written
     * under it are already in the history.
     */
    @OptionItem(label = "Signed Out by Administrator")
    RESET_USER("ResetUser"),
    TENANT_SWITCHED("TenantSwitched"),
    LOGOUT("Logout"),
    /** Ended because the account's password, mobile or email was changed elsewhere, or the password reset. */
    KICKED("Kicked"),
    ;

    @JsonValue
    private final String code;
}
