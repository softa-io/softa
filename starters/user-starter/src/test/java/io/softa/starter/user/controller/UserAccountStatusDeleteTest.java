package io.softa.starter.user.controller;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.config.SystemConfig;
import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.enums.Operator;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.service.ModelService;
import io.softa.framework.orm.utils.IdUtils;
import io.softa.framework.web.dto.BulkUpdateParams;
import io.softa.starter.user.service.PermissionCacheInvalidator;
import io.softa.starter.user.service.RoleService;
import io.softa.starter.user.service.UserAccountService;
import io.softa.starter.user.service.UserRoleRelService;
import io.softa.starter.user.service.UserRosterScope;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * An account's status moves only through its operations, and an account is never deleted.
 */
class UserAccountStatusDeleteTest {

    @SuppressWarnings("unchecked")
    private final ModelService<Long> modelService = mock(ModelService.class);
    private final UserAccountService service = mock(UserAccountService.class);
    private final UserAccountController controller = new UserAccountController();

    @BeforeEach
    void wire() {
        SystemConfig config = new SystemConfig();
        config.setEnableMultiTenancy(true);
        SystemConfig.env = config;
        ReflectionTestUtils.setField(controller, "modelService", modelService);
        ReflectionTestUtils.setField(controller, "service", service);
        when(service.updateKeepingJoinedContacts(any(), any()))
                .thenAnswer(call -> call.<Supplier<?>>getArgument(1).get());
        ReflectionTestUtils.setField(controller, "permissionCacheInvalidator", mock(PermissionCacheInvalidator.class));
        ReflectionTestUtils.setField(controller, "rosterScope",
                new UserRosterScope(mock(RoleService.class), mock(UserRoleRelService.class)));
    }

    @AfterEach
    void tearDown() {
        SystemConfig.env = null;
    }

    private static <T> T asTenantAdmin(Supplier<T> body) {
        Context ctx = new Context();
        ctx.setTenantId(2L);
        ctx.setUserId(1L);
        return ContextHolder.callWith(ctx, body::get);
    }

    // ─── status ───

    @Test
    void aBulkEditCannotSetTheStatus() {
        // The reported case: a Pending account bulk-edited to Active, with nobody behind it.
        BulkUpdateParams params = new BulkUpdateParams();
        params.setFilters(Filters.of("id", Operator.IN, List.of(5L)));
        params.setValues(new HashMap<>(Map.of("status", "Active")));

        asTenantAdmin(() -> {
            assertThatThrownBy(() -> controller.updateByFilter(params))
                    .hasMessageContaining("only through its actions");
            return null;
        });
        verify(modelService, never()).updateByFilter(eq("UserAccount"), any(), anyMap());
    }

    @Test
    void anEditOfOneAccountCannotSetTheStatus() {
        Map<String, Object> row = new HashMap<>(Map.of("id", 5L, "status", "Active"));
        try (MockedStatic<IdUtils> ids = Mockito.mockStatic(IdUtils.class)) {
            asTenantAdmin(() -> {
                assertThatThrownBy(() -> controller.updateOne(row))
                        .hasMessageContaining("only through its actions");
                assertThatThrownBy(() -> controller.updateList(List.of(new HashMap<>(row))))
                        .hasMessageContaining("only through its actions");
                return null;
            });
        }
        verify(modelService, never()).updateOne(eq("UserAccount"), anyMap());
        verify(modelService, never()).updateList(eq("UserAccount"), any());
    }

    // ─── what the account closed with ───

    @Test
    @SuppressWarnings("unchecked")
    void anEditCannotSayWhatAClosedAccountReopensAs() {
        // Undoing a termination gives these back: written from a form, a closed account would reopen Active
        // with nobody having joined it, or with a mobile of the editor's choosing.
        Map<String, Object> row = new HashMap<>(Map.of("id", 5L, "preferredName", "Ada",
                "closedStatus", "Active", "previousEmail", "me@x.com", "previousMobile", "+6591234567"));
        BulkUpdateParams params = new BulkUpdateParams();
        params.setFilters(Filters.of("id", Operator.IN, List.of(5L)));
        params.setValues(new HashMap<>(row));
        params.getValues().remove("id");
        Map<String, Object> listed = new HashMap<>(row);
        Map<String, Object> fetched = new HashMap<>(row);
        Map<String, Object> listFetched = new HashMap<>(row);
        // The account is on the caller's roster: the rule under test is what the write may carry.
        when(modelService.searchList(eq("UserAccount"), any(FlexQuery.class))).thenReturn(List.of(Map.of("id", 5L)));
        when(modelService.count(eq("UserAccount"), any(Filters.class))).thenReturn(1L);
        try (MockedStatic<IdUtils> ids = Mockito.mockStatic(IdUtils.class)) {
            asTenantAdmin(() -> {
                controller.updateOne(row);
                controller.updateOneAndFetch(fetched);
                controller.updateList(List.of(listed));
                controller.updateListAndFetch(List.of(listFetched));
                controller.updateByFilter(params);
                return null;
            });
        }
        for (Map<String, Object> written : List.of(row, fetched, listed, listFetched, params.getValues())) {
            assertThat(written).containsEntry("preferredName", "Ada")
                    .doesNotContainKeys("closedStatus", "previousEmail", "previousMobile");
        }
        verify(modelService).updateOne(eq("UserAccount"), anyMap());
    }

    // ─── delete ───

    @Test
    void noAccountIsDeleted() {
        assertThatThrownBy(() -> controller.deleteById(5L)).hasMessageContaining("not deleted");
        assertThatThrownBy(() -> controller.deleteByIds(List.of(5L, 6L))).hasMessageContaining("not deleted");
        verify(modelService, never()).deleteById(eq("UserAccount"), any());
        verify(modelService, never()).deleteByIds(eq("UserAccount"), any());
    }
}
