package io.softa.starter.user.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import io.softa.starter.user.enums.AccountStatus;

/**
 * One account a proven mobile number or email address opens, as the tenant list shows it.
 *
 * @param accountId         the account
 * @param tenantId          its tenant
 * @param tenantName        the tenant's name
 * @param tenantCode        the tenant's code — what a password sign-in to it asks for
 * @param status            the account's status
 * @param locked            password sign-in to this account is locked; a verification code still enters it
 * @param consultant        a consultant's account in a client tenant
 * @param unavailableReason why the tenant cannot be entered; null when it can
 * @param lastUsed          of the accounts listed, the one entered most recently
 */
public record MembershipOption(Long accountId, Long tenantId, String tenantName, String tenantCode,
                               AccountStatus status, boolean locked, boolean consultant,
                               String unavailableReason, boolean lastUsed) {

    @JsonProperty("selectable")
    public boolean selectable() {
        return (status == AccountStatus.ACTIVE || status == AccountStatus.LOCKED) && unavailableReason == null;
    }
}
