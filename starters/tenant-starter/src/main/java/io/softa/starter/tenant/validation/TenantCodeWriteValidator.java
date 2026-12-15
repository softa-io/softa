package io.softa.starter.tenant.validation;

import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import io.softa.framework.orm.service.validation.ModelWriteValidator;
import io.softa.framework.orm.service.validation.WriteContext;
import io.softa.starter.tenant.entity.TenantInfo;
import io.softa.starter.tenant.util.TenantCodes;

/**
 * A tenant code is stored in one case, upper, whatever case it was typed in and whichever way it is
 * written — the Tenant Info form, a list update, an import, a flow node or a direct service call. A
 * password sign-in looks the tenant up by the upper-case form of what was typed, so a code stored in
 * lower case would match nothing: that tenant could neither sign in with a password nor recover one.
 *
 * <p>This only puts what was sent in its stored form, trimmed and upper case. Whether that is a
 * well-formed code is the field's own pattern, and a blank one is the required check; neither is
 * repeated here.
 */
@Component
@Order(100)
public class TenantCodeWriteValidator implements ModelWriteValidator {

    private static final String MODEL = TenantInfo.class.getSimpleName();
    private static final String CODE = "code";

    @Override
    public boolean supports(String modelName) {
        return MODEL.equals(modelName);
    }

    @Override
    public void validateCreate(WriteContext ctx) {
        storeUpperCase(ctx);
    }

    @Override
    public void validateUpdate(WriteContext ctx) {
        storeUpperCase(ctx);
    }

    private static void storeUpperCase(WriteContext ctx) {
        if (ctx.patch().get(CODE) instanceof String code) {
            String stored = TenantCodes.normalize(code);
            if (stored != null && !stored.equals(code)) {
                ctx.canonicalize(CODE, stored);
            }
        }
    }
}
