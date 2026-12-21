package io.softa.starter.user.service;

import io.softa.framework.orm.domain.Filters;
import io.softa.starter.user.entity.UserRoleRel;
import io.softa.starter.user.enums.AccountStatus;

/**
 * Who holds a role, as acting on it and counting it ask.
 *
 * <p>A closed (deactivated) account keeps its roles: off-boarding leaves them so a termination undone gives them
 * back as they were. Held there, they grant nothing — nobody signs in — and they make nobody an administrator, an
 * approver or the last holder of a role someone must hold. Asking "who holds it" for any of those reads the
 * {@code UserRoleRel} rows through {@link #inForce}. The role pages list them as they list a frozen account's.
 */
public final class RoleHolders {

    /** The account a {@link UserRoleRel} row grants, and its status, as a filter path. */
    static final String ACCOUNT_STATUS = "userId.status";

    private RoleHolders() {
    }

    /** {@code filters} over {@link UserRoleRel}, narrowed to the rows whose account is not closed. */
    public static Filters inForce(Filters filters) {
        Filters open = new Filters().ne(ACCOUNT_STATUS, AccountStatus.DEACTIVATED.getStatus());
        return filters == null ? open : Filters.and(filters, open);
    }
}
