package io.softa.starter.user.service;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import io.softa.framework.base.config.SystemConfig;
import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.orm.domain.Filters;
import io.softa.starter.user.constant.RoleConstant;
import io.softa.starter.user.entity.Role;
import io.softa.starter.user.entity.UserRoleRel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The platform's account roster lists the administrators who can act: a closed account keeps its roles and is none of them. */
class UserRosterScopeTest {

    private static final long ADMIN_ROLE = 500L;
    private static final long ADMIN = 7L;

    private final RoleService roleService = mock(RoleService.class);
    private final UserRoleRelService userRoleRelService = mock(UserRoleRelService.class);
    private SystemConfig previousConfig;

    @BeforeEach
    void setUp() {
        previousConfig = SystemConfig.env;
        SystemConfig config = new SystemConfig();
        config.setEnableMultiTenancy(true);
        SystemConfig.env = config;
        Role admin = new Role();
        admin.setId(ADMIN_ROLE);
        when(roleService.searchList(any(Filters.class))).thenReturn(List.of(admin));
        UserRoleRel holder = new UserRoleRel();
        holder.setUserId(ADMIN);
        when(userRoleRelService.searchList(any(Filters.class))).thenReturn(List.of(holder));
    }

    @AfterEach
    void tearDown() {
        SystemConfig.env = previousConfig;
    }

    private static Context superAdmin() {
        Context context = new Context();
        context.setTenantId(1L);
        context.setUserId(2L);
        context.setRoleCodes(Set.of(RoleConstant.CODE_SUPER_ADMIN));
        return context;
    }

    @Test
    void anAdministratorWhoLeftIsNotOnTheRoster() {
        Filters scoped = ContextHolder.callWith(superAdmin(),
                () -> new UserRosterScope(roleService, userRoleRelService).scopeByTenant(null));

        ArgumentCaptor<Filters> holders = ArgumentCaptor.forClass(Filters.class);
        verify(userRoleRelService).searchList(holders.capture());
        assertThat(holders.getValue().toString()).contains("userId.status", "Deactivated");
        assertThat(scoped.toString()).contains(String.valueOf(ADMIN));
    }
}
