package io.softa.starter.user.service.impl;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import io.softa.framework.base.exception.BusinessException;
import io.softa.starter.user.config.RoleProperties;
import io.softa.starter.user.constant.RoleConstant;
import io.softa.starter.user.entity.Role;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

/**
 * With built-in grants editable, a built-in business role takes the access its wizard writes and keeps what
 * names it; the administrator roles stay immutable, and with the switch off nothing changes.
 */
class RoleServiceImplBuiltinGrantsTest {

    private RoleServiceImpl svc;

    @BeforeEach
    void setUp() {
        RoleProperties properties = new RoleProperties();
        properties.setBuiltinGrantsEditable(true);
        svc = spy(new RoleServiceImpl(mock(ApplicationEventPublisher.class), properties));
        doReturn(Optional.of(stored(10L, "EMPLOYEE", "Employee", "Every employee", true))).when(svc).getById(10L);
        doReturn(Optional.of(stored(2L, RoleConstant.CODE_TENANT_ADMIN, "Tenant Admin", null, true))).when(svc).getById(2L);
    }

    @Test
    void aBuiltinRoleTakesTheGrantsItsWizardWrites() {
        Role patch = patch(10L);
        ObjectNode grant = JsonNodeFactory.instance.objectNode();
        grant.put("mode", "ALL");
        patch.setDepartmentGrant(grant);
        patch.setDynamicFilter(JsonNodeFactory.instance.arrayNode());
        // The wizard sends what names the role back as it read it.
        patch.setName("Employee");
        patch.setDescription("Every employee");
        patch.setActive(true);

        assertThatCode(() -> svc.guardSystemMutation(patch)).doesNotThrowAnyException();
    }

    @Test
    void anEmptyDescriptionSentBackForNoneIsNoChange() {
        doReturn(Optional.of(stored(11L, "MANAGER", "Manager", null, true))).when(svc).getById(11L);
        Role patch = patch(11L);
        patch.setDescription("");

        assertThatCode(() -> svc.guardSystemMutation(patch)).doesNotThrowAnyException();
    }

    @Test
    void aBuiltinRoleKeepsItsName() {
        Role patch = patch(10L);
        patch.setName("Staff");

        assertThatThrownBy(() -> svc.guardSystemMutation(patch))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("keeps its name, description and status");
    }

    @Test
    void aBuiltinRoleKeepsItsDescription() {
        Role patch = patch(10L);
        patch.setDescription("Changed");

        assertThatThrownBy(() -> svc.guardSystemMutation(patch)).isInstanceOf(BusinessException.class);
    }

    @Test
    void aBuiltinRoleCannotBeDisabled() {
        Role patch = patch(10L);
        patch.setActive(false);

        assertThatThrownBy(() -> svc.guardSystemMutation(patch))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("keeps its name, description and status");
    }

    @Test
    void anAdministratorRoleStaysImmutable() {
        Role patch = patch(2L);
        patch.setDynamicFilter(JsonNodeFactory.instance.arrayNode());

        assertThatThrownBy(() -> svc.guardSystemMutation(patch))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Cannot edit system role");
    }

    @Test
    void withTheSwitchOffABuiltinRoleStaysImmutable() {
        RoleServiceImpl fixed = spy(new RoleServiceImpl(mock(ApplicationEventPublisher.class)));
        doReturn(Optional.of(stored(10L, "EMPLOYEE", "Employee", "Every employee", true))).when(fixed).getById(10L);
        Role patch = patch(10L);
        patch.setDynamicFilter(JsonNodeFactory.instance.arrayNode());

        assertThatThrownBy(() -> fixed.guardSystemMutation(patch))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Cannot edit system role");
    }

    private static Role stored(Long id, String code, String name, String description, boolean active) {
        Role role = new Role();
        role.setId(id);
        role.setCode(code);
        role.setName(name);
        role.setDescription(description);
        role.setActive(active);
        return role;
    }

    private static Role patch(Long id) {
        Role role = new Role();
        role.setId(id);
        return role;
    }
}
