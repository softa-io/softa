package io.softa.starter.user.dto;

import java.util.List;
import lombok.Data;

/**
 * One row of the Consultant Profiles list.
 *
 * <p>The consultant's own columns plus one that is computed: Authorized Tenants is only the grants
 * covering today, resolved to names.
 */
@Data
public class ConsultantRowDTO {

    /** The consultant profile — what every other call about this consultant is keyed on. */
    private Long id;

    private String fullName;

    private String email;

    private String mobile;

    /** Enabled / Disabled. Disabled stops every tenant at once without touching the grants. */
    private Boolean active;

    /**
     * Tenants whose authorization covers today, for the row's badges.
     *
     * <p>Only the live ones, matching what the consultant's own tenant switcher will offer — a list
     * that showed lapsed grants here would disagree with the screen the consultant sees. The
     * platform's edit form asks separately and does show them, because that is the row an operator
     * extends.
     */
    private List<Tenant> authorizedTenants;

    /** A tenant badge: the name if the directory can supply one, always the id behind it. */
    @Data
    public static class Tenant {
        private Long tenantId;
        private String tenantName;
    }
}
