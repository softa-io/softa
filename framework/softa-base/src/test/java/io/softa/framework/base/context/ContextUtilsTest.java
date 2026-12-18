package io.softa.framework.base.context;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * The windows that move work to another tenant, or across all of them, must not take the caller's
 * companies and countries along. Those sets describe the caller in the caller's own tenant; carried
 * into another one, the per-country narrowing hid every row of a country the caller does not work in —
 * a platform operator backfilling a tenant found none of its pay groups. The window that stays in the
 * caller's own tenant keeps them, and the caller's own context is untouched once a window closes.
 */
class ContextUtilsTest {

    private static final Long PLATFORM_TENANT_ID = -1L;
    private static final Long CUSTOMER_TENANT_ID = 892L;

    @Test
    void inTenantContextDropsTheCallersCompaniesAndCountries() {
        Context inside = ContextHolder.callWith(platformOperator(),
                () -> ContextUtils.inTenantContext(CUSTOMER_TENANT_ID, ContextHolder::getContext));

        assertThat(inside.getTenantId()).isEqualTo(CUSTOMER_TENANT_ID);
        assertThat(inside.getGrantedCompanyIds()).isNull();
        assertThat(inside.getGrantedCountries()).isNull();
        assertThat(inside.getCompanyCountry()).isNull();
        assertThat(inside.isSkipPermissionCheck()).isTrue();
        assertThat(inside.isCrossTenant()).isFalse();
        // The initiator stays on record for audit.
        assertThat(inside.getUserId()).isEqualTo(1L);
    }

    @Test
    void inSystemContextDropsTheCallersCompaniesAndCountries() {
        Context inside = ContextHolder.callWith(platformOperator(),
                () -> ContextUtils.inSystemContext(ContextHolder::getContext));

        assertThat(inside.getTenantId()).isNull();
        assertThat(inside.getGrantedCompanyIds()).isNull();
        assertThat(inside.getGrantedCountries()).isNull();
        assertThat(inside.getCompanyCountry()).isNull();
        assertThat(inside.isCrossTenant()).isTrue();
        assertThat(inside.getUserId()).isEqualTo(1L);
    }

    @Test
    void withoutPermissionChecksKeepsTheCallersCompaniesAndCountries() {
        Context inside = ContextHolder.callWith(platformOperator(),
                () -> ContextUtils.withoutPermissionChecks(ContextHolder::getContext));

        assertThat(inside.getTenantId()).isEqualTo(PLATFORM_TENANT_ID);
        assertThat(inside.getGrantedCompanyIds()).containsExactly(11L);
        assertThat(inside.getGrantedCountries()).containsExactly("CN");
        assertThat(inside.getCompanyCountry()).isEqualTo("CN");
        assertThat(inside.isSkipPermissionCheck()).isTrue();
    }

    @Test
    void theCallersContextIsUntouchedOnceTheWindowCloses() {
        Context after = ContextHolder.callWith(platformOperator(), () -> {
            ContextUtils.inTenantContext(CUSTOMER_TENANT_ID, () -> { });
            ContextUtils.inSystemContext(() -> { });
            return ContextHolder.getContext();
        });

        assertThat(after.getTenantId()).isEqualTo(PLATFORM_TENANT_ID);
        assertThat(after.getGrantedCompanyIds()).containsExactly(11L);
        assertThat(after.getGrantedCountries()).containsExactly("CN");
        assertThat(after.getCompanyCountry()).isEqualTo("CN");
        assertThat(after.isSkipPermissionCheck()).isFalse();
    }

    /** A platform operator whose own tenant has one company, in a country no customer tenant uses here. */
    private static Context platformOperator() {
        Context context = new Context();
        context.setUserId(1L);
        context.setTenantId(PLATFORM_TENANT_ID);
        context.setGrantedCompanyIds(Set.of(11L));
        context.setGrantedCountries(Set.of("CN"));
        context.setCompanyCountry("CN");
        return context;
    }
}
