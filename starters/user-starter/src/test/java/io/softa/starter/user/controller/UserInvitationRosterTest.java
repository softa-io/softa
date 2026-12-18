package io.softa.starter.user.controller;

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
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.service.ModelService;
import io.softa.starter.user.constant.RoleConstant;
import io.softa.starter.user.entity.Role;
import io.softa.starter.user.entity.UserRoleRel;
import io.softa.starter.user.service.RoleService;
import io.softa.starter.user.service.UserRoleRelService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The platform sees the invitations of administrators who can act, as its account roster does: not of one who left. */
class UserInvitationRosterTest {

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

    @SuppressWarnings("unchecked")
    private static ModelService<Long> mockModelService() {
        return mock(ModelService.class);
    }

    @Test
    void anAdministratorWhoLeftIsNotOnTheRoster() {
        ModelService<Long> modelService = mockModelService();
        UserInvitationController controller =
                new UserInvitationController(modelService, roleService, userRoleRelService);

        ContextHolder.callWith(superAdmin(), () -> controller.searchPage(null));

        ArgumentCaptor<FlexQuery> query = ArgumentCaptor.forClass(FlexQuery.class);
        verify(modelService).searchPage(any(), query.capture(), any());
        Filters scoped = query.getValue().getFilters();

        ArgumentCaptor<Filters> holders = ArgumentCaptor.forClass(Filters.class);
        verify(userRoleRelService).searchList(holders.capture());
        assertThat(holders.getValue().toString()).contains("userId.status", "Deactivated");
        assertThat(scoped.toString()).contains(String.valueOf(ADMIN));
    }
}
