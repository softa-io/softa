package io.softa.starter.user.service;

import org.junit.jupiter.api.Test;

import io.softa.framework.orm.domain.Filters;
import io.softa.starter.user.entity.UserRoleRel;
import io.softa.starter.user.enums.AccountStatus;

import static org.assertj.core.api.Assertions.assertThat;

/** The one condition every "who holds this role" read shares. */
class RoleHoldersTest {

    @Test
    void leavesOutTheMembershipsOfClosedAccounts_byTheStatusAsItIsStored() {
        Filters holders = RoleHolders.inForce(new Filters().eq(UserRoleRel::getRoleId, 7L));

        // The stored code, not the constant's name: the column holds "Deactivated".
        assertThat(holders.toString())
                .isEqualTo(Filters.and(new Filters().eq(UserRoleRel::getRoleId, 7L),
                        new Filters().ne("userId.status", AccountStatus.DEACTIVATED.getStatus())).toString())
                .contains("userId.status", "Deactivated", "roleId");
    }

    @Test
    void aloneIsTheConditionItself() {
        assertThat(RoleHolders.inForce(null).toString())
                .isEqualTo(new Filters().ne("userId.status", "Deactivated").toString());
    }
}
