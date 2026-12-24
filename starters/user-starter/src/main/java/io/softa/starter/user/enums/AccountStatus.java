package io.softa.starter.user.enums;

import com.fasterxml.jackson.annotation.JsonValue;
import lombok.AllArgsConstructor;
import lombok.Getter;

import io.softa.framework.base.annotation.OptionItem;
import io.softa.framework.base.annotation.OptionSet;
import io.softa.framework.base.enums.OptionItemTone;

/**
 * Account Status — a single axis of six values (D-series / A4).
 *
 * <p>{@code Unverified}, {@code PendingDeletion}, {@code Deleted} and {@code Blacklisted} were
 * removed: nothing ever wrote them (verified against the live dev and test schemas — zero rows in
 * either) and each one duplicated a distinction the axis already makes, so they could only ever
 * produce a state no operation knew how to leave.
 *
 * <p>The column is {@code varchar}, not a database enum, so their removal needs no DDL. It does
 * leave stale rows in the {@code AccountStatus} option set, which is create-or-update and never
 * deletes — those are cleaned by an ops script, not by the scanner.
 */
@Getter
@AllArgsConstructor
@OptionSet
public enum AccountStatus {
    @OptionItem(itemTone = OptionItemTone.SUCCESS)
    ACTIVE("Active"),
    /**
     * Created but never invited: the account exists (so HR can maintain it and
     * an employee record can point at it) and no invitation has been sent yet.
     * Distinguishing this from {@link #INVITED} is what lets the account list
     * answer "has this person been contacted?" — creating and inviting are
     * separate actions.
     */
    @OptionItem(itemTone = OptionItemTone.NEUTRAL)
    PENDING("Pending"),
    @OptionItem(itemTone = OptionItemTone.INFO)
    INVITED("Invited"),
    @OptionItem(itemTone = OptionItemTone.WARNING)
    LOCKED("Locked"),
    @OptionItem(itemTone = OptionItemTone.WARNING)
    FROZEN("Frozen"),
    /**
     * Off-boarded: its holder has left the tenant, so the account is closed — nobody signs in to
     * it, its sessions are ended, its email and mobile moved aside. NOT terminal: undoing the
     * termination reopens this row as it was ({@code UserAccountService.reinstate}), and re-hiring
     * reopens it reset to a fresh {@code PENDING}, with no password and no roles
     * ({@code rehire} / {@code reviveAccount}), rather than making a second account beside it, so
     * the records that point at the account still do.
     */
    @OptionItem(itemTone = OptionItemTone.NEUTRAL)
    DEACTIVATED("Deactivated"),
    ;

    @JsonValue
    private final String status;
}
