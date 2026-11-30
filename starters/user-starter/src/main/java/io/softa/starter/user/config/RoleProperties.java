package io.softa.starter.user.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * How far a tenant administrator may change the built-in roles (those carrying a {@code code}).
 */
@Data
@Component
@ConfigurationProperties(prefix = "softa.user.role")
public class RoleProperties {

    /**
     * Whether a built-in business role's grants — the pages and actions it holds, the records it reaches
     * (data scopes, department grant), the sensitive fields it sees, and the rule that picks its members —
     * may be edited through the role wizard. Its identity stays fixed either way: code, name, description and
     * status, and it cannot be deleted. The administrator roles (SUPER_ADMIN, TENANT_ADMIN) are never
     * editable; their access is computed at runtime and their stored grants are ignored.
     *
     * <p>Off by default: a built-in role then stays exactly as its seed defines it. An application that turns
     * it on must also stop reloading the roles' seed over tenants that ran it, or every edit is undone on the
     * next run.
     */
    private boolean builtinGrantsEditable;
}
