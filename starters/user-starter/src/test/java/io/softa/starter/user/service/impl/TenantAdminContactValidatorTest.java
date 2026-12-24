package io.softa.starter.user.service.impl;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.enums.AccessType;
import io.softa.framework.orm.service.ModelService;
import io.softa.framework.orm.service.validation.WriteContext;
import io.softa.framework.orm.service.validation.WriteValidationException;
import io.softa.starter.message.service.MessageService;
import io.softa.starter.user.enums.AccountStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A tenant administrator's account always has somewhere a verification code can reach — an email,
 * or a mobile of a country codes are texted to: the role is not granted to an account without one,
 * and the last one is not taken from an account that holds it.
 */
class TenantAdminContactValidatorTest {

    private static final long ADMIN_ROLE = 1L;
    private static final long HR_ROLE = 2L;
    private static final long ACCOUNT = 100L;

    private final AdministratorAccounts administrators = mock(AdministratorAccounts.class);
    @SuppressWarnings("unchecked")
    private final ModelService<Long> modelService = mock(ModelService.class);
    private final MessageService messageService = mock(MessageService.class);
    private final TenantAdminContactValidator validator =
            new TenantAdminContactValidator(administrators, modelService, messageService);

    /** A number of a country no route serves. */
    private static final String UNROUTED = "+8613800138000";

    TenantAdminContactValidatorTest() {
        when(administrators.isTenantAdminRole(ADMIN_ROLE)).thenReturn(true);
        when(messageService.canSendSms(anyString(), anyString())).thenReturn(true);
        when(messageService.canSendSms(startsWith("+86"), anyString())).thenReturn(false);
    }

    private void stored(String mobile, String email) {
        Map<String, Object> row = new HashMap<>();
        row.put("mobile", mobile);
        row.put("email", email);
        when(modelService.searchList(eq("UserAccount"), any(FlexQuery.class))).thenReturn(List.of(row));
    }

    private static Map<String, Object> grant(Object userId, Object roleId) {
        Map<String, Object> row = new HashMap<>();
        row.put("userId", userId);
        row.put("roleId", roleId);
        return row;
    }

    private List<WriteValidationException.FieldError> granting(Object userId, Object roleId) {
        WriteContext ctx = WriteContext.of("UserRoleRel", AccessType.CREATE, grant(userId, roleId), null);
        validator.validateCreate(ctx);
        return ctx.errors();
    }

    private static Map<String, Object> account(String mobile, String email, Object status) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", ACCOUNT);
        row.put("mobile", mobile);
        row.put("email", email);
        row.put("status", status);
        return row;
    }

    /** An update of the stored account by {@code patch}. */
    private List<WriteValidationException.FieldError> updating(Map<String, Object> stored, Map<String, Object> patch) {
        Map<String, Object> merged = new HashMap<>(stored);
        merged.putAll(patch);
        WriteContext ctx = WriteContext.of("UserAccount", AccessType.UPDATE, merged, patch, stored);
        validator.validateUpdate(ctx);
        return ctx.errors();
    }

    private static Map<String, Object> patch(String field, Object value) {
        Map<String, Object> patch = new HashMap<>();
        patch.put(field, value);
        return patch;
    }

    @Test
    void itWatchesTheGrantsAndTheAccounts() {
        assertThat(validator.supports("UserRoleRel")).isTrue();
        assertThat(validator.supports("UserAccount")).isTrue();
        assertThat(validator.supports("Role")).isFalse();
    }

    // ── granting the role ────────────────────────────────────────────

    @Test
    void theRoleIsNotGrantedToAnAccountWithNoMobileAndNoEmail_itCouldNeverSignIn() {
        stored(null, " ");

        assertThat(granting(ACCOUNT, ADMIN_ROLE)).singleElement().satisfies(error -> {
            assertThat(error.field()).isEqualTo("userId");
            assertThat(error.message()).isEqualTo(TenantAdminContactValidator.GRANT_NEEDS_CONTACT);
        });
    }

    @Test
    void eitherOneIsEnough() {
        stored("+6591234567", null);
        assertThat(granting(ACCOUNT, ADMIN_ROLE)).isEmpty();

        stored(null, "ada@acme.com");
        assertThat(granting(ACCOUNT, ADMIN_ROLE)).isEmpty();
    }

    @Test
    void aMobileNoCodeCanBeTextedTo_isNotEnoughByItself() {
        stored(UNROUTED, null);
        assertThat(granting(ACCOUNT, ADMIN_ROLE)).singleElement().satisfies(error ->
                assertThat(error.message()).isEqualTo(TenantAdminContactValidator.GRANT_NEEDS_CONTACT));

        stored(UNROUTED, "ada@acme.com");
        assertThat(granting(ACCOUNT, ADMIN_ROLE)).isEmpty();
    }

    @Test
    void anyOtherRole_isNoBusinessOfThis_andTheAccountIsNotRead() {
        assertThat(granting(ACCOUNT, HR_ROLE)).isEmpty();

        verify(modelService, never()).searchList(any(), any(FlexQuery.class));
    }

    @Test
    void idsArriveAsStringsFromAClient_andAreReadTheSame() {
        stored(null, null);

        assertThat(granting("100", "1")).hasSize(1);
    }

    @Test
    void aGrantNamingNoAccountOrNoRole_isLeftToTheChecksThatSaySo() {
        assertThat(granting(null, ADMIN_ROLE)).isEmpty();
        assertThat(granting(ACCOUNT, null)).isEmpty();
    }

    @Test
    void anAccountThatDoesNotExist_isLeftToTheChecksThatSaySo() {
        when(modelService.searchList(eq("UserAccount"), any(FlexQuery.class))).thenReturn(List.of());

        assertThat(granting(ACCOUNT, ADMIN_ROLE)).isEmpty();
    }

    @Test
    void oneRoleGrantedToMany_isLookedUpOnce() {
        stored("+6591234567", null);
        Map<String, Object> scratch = new HashMap<>();
        for (long userId = 100; userId < 105; userId++) {
            Map<String, Object> row = grant(userId, ADMIN_ROLE);
            validator.validateCreate(WriteContext.of("UserRoleRel", AccessType.CREATE, row, row, null, scratch));
        }

        verify(administrators, times(1)).isTenantAdminRole(ADMIN_ROLE);
    }

    @Test
    void aGrantMovedOntoTheRole_isCheckedLikeANewOne() {
        stored(null, null);
        Map<String, Object> merged = grant(ACCOUNT, ADMIN_ROLE);
        WriteContext ctx = WriteContext.of("UserRoleRel", AccessType.UPDATE, merged, patch("roleId", ADMIN_ROLE),
                grant(ACCOUNT, HR_ROLE));

        validator.validateUpdate(ctx);

        assertThat(ctx.errors()).hasSize(1);
    }

    // ── keeping one ──────────────────────────────────────────────────

    @Test
    void anAdministratorsLastWayIn_cannotBeCleared() {
        when(administrators.isTenantAdmin(ACCOUNT)).thenReturn(true);

        assertThat(updating(account("+6591234567", null, AccountStatus.ACTIVE), patch("mobile", null)))
                .singleElement().satisfies(error -> {
                    assertThat(error.field()).isEqualTo("mobile");
                    assertThat(error.message()).isEqualTo(TenantAdminContactValidator.MUST_KEEP_CONTACT);
                });
        assertThat(updating(account(null, "ada@acme.com", "Active"), patch("email", "")))
                .singleElement().satisfies(error -> assertThat(error.field()).isEqualTo("email"));
    }

    @Test
    void oneOfTwoMayGo() {
        when(administrators.isTenantAdmin(ACCOUNT)).thenReturn(true);

        assertThat(updating(account("+6591234567", "ada@acme.com", AccountStatus.ACTIVE), patch("mobile", null)))
                .isEmpty();
    }

    @Test
    void theEmailCannotGo_whenTheMobileLeftIsOneNoCodeCanBeTextedTo() {
        when(administrators.isTenantAdmin(ACCOUNT)).thenReturn(true);

        assertThat(updating(account(UNROUTED, "ada@acme.com", AccountStatus.ACTIVE), patch("email", null)))
                .singleElement().satisfies(error -> {
                    assertThat(error.field()).isEqualTo("email");
                    assertThat(error.message()).isEqualTo(TenantAdminContactValidator.MUST_KEEP_CONTACT);
                });
        // Nor may a number a code reaches be swapped for one it does not.
        assertThat(updating(account("+6591234567", null, AccountStatus.ACTIVE), patch("mobile", UNROUTED)))
                .singleElement().satisfies(error -> assertThat(error.field()).isEqualTo("mobile"));
    }

    @Test
    void anAccountNoCodeReachedAlready_isNotMadeWorseByAnEdit() {
        when(administrators.isTenantAdmin(ACCOUNT)).thenReturn(true);

        assertThat(updating(account(UNROUTED, null, AccountStatus.ACTIVE), patch("mobile", "+8613900139000")))
                .isEmpty();
    }

    @Test
    void anOrdinaryAccount_mayLoseBoth_itHasAUserNameAndAPassword() {
        assertThat(updating(account("+6591234567", null, AccountStatus.ACTIVE), patch("mobile", null))).isEmpty();
    }

    @Test
    void closingTheAccount_movesBothAside_andThatIsNotThis() {
        when(administrators.isTenantAdmin(ACCOUNT)).thenReturn(true);
        Map<String, Object> closing = new HashMap<>();
        closing.put("mobile", null);
        closing.put("email", null);
        closing.put("status", AccountStatus.DEACTIVATED);

        assertThat(updating(account("+6591234567", "ada@acme.com", AccountStatus.ACTIVE), closing)).isEmpty();
        // As its stored code too.
        closing.put("status", "Deactivated");
        assertThat(updating(account("+6591234567", "ada@acme.com", AccountStatus.ACTIVE), closing)).isEmpty();
    }

    @Test
    void anAccountThatAlreadyHadNeither_isNotMadeWorseByAnEdit() {
        when(administrators.isTenantAdmin(ACCOUNT)).thenReturn(true);

        assertThat(updating(account(null, null, AccountStatus.ACTIVE), patch("mobile", " "))).isEmpty();
    }

    @Test
    void aWriteThatTouchesNeither_asksNothing() {
        assertThat(updating(account(null, null, AccountStatus.ACTIVE), patch("preferredName", "Ada"))).isEmpty();

        verify(administrators, never()).isTenantAdmin(anyLong());
    }
}
