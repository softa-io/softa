package io.softa.starter.user.entity;

import java.io.Serial;
import lombok.Data;
import lombok.EqualsAndHashCode;

import io.softa.framework.base.utils.PhoneUtils;
import io.softa.framework.orm.annotation.Field;
import io.softa.framework.orm.annotation.Index;
import io.softa.framework.orm.annotation.Model;
import io.softa.framework.orm.entity.AuditableModel;
import io.softa.framework.orm.enums.IdStrategy;
import io.softa.framework.orm.enums.WidgetType;

/**
 * A consultant: platform staff (implementation, support) who work inside customer tenants.
 *
 * <p>This row is the consultant's master record — name, email, mobile and the one switch over all
 * of their access. Each tenant the platform authorizes them into ({@link ConsultantAuthorization})
 * holds a {@link UserAccount} of its own for them, carrying a copy of the name, the mobile and the
 * email; the copies are what the consultant signs in with, exactly as an employee does, and they
 * are rewritten whenever this row changes. There is no account in the platform's own tenant.
 *
 * <p>A consultant who is also an employee somewhere has that tenant's ordinary account besides:
 * another account, with nothing here pointing at it. The same mobile verified at sign-in offers
 * both kinds side by side.
 *
 * <p><b>Why {@code active} is a plain field and not {@code activeControl}.</b> Framework active
 * control would gate every query on this model — but a tenant's audit log has to name a consultant
 * as the actor of what they did months ago, including one who has since been disabled. Access is
 * decided in one place instead ({@code ConsultantService.grantStands}).
 */
@Data
@EqualsAndHashCode(callSuper = true)
@Model(
        idStrategy = IdStrategy.DISTRIBUTED_LONG
)
@Index(indexName = "uk_consultant_profile_email", fields = {"email"}, unique = true,
        message = "This email is already used by another consultant profile.")
@Index(indexName = "uk_consultant_profile_mobile", fields = {"mobile"}, unique = true,
        message = "This mobile is already used by another consultant profile.")
public class ConsultantProfile extends AuditableModel {

    @Serial
    private static final long serialVersionUID = 1L;

    @Field(label = "ID")
    private Long id;

    @Field(label = "Name", required = true, length = 128,
            description = "Shown as the name of the consultant's account in every authorized tenant")
    private String fullName;

    @Field(required = true, length = 256,
            description = "Lowercase. Written onto the consultant's account in each authorized tenant, "
                    + "except where another account of that tenant already has the address")
    private String email;

    @Field(required = true, widgetType = WidgetType.PHONE, pattern = PhoneUtils.E164,
            constraintMessage = PhoneUtils.E164_MESSAGE,
            description = "Written onto the consultant's account in each authorized tenant")
    private String mobile;

    @Field(required = true, label = "Status",
            description = "Enabled / Disabled. Disabled stops entry to EVERY authorized tenant at "
                    + "once, without touching the grants — so re-enabling restores exactly the "
                    + "access that was there, with each grant's own dates still deciding")
    private Boolean active;
}
