package io.softa.starter.user.controller;

import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.orm.service.CacheService;
import io.softa.starter.user.dto.HiddenUiEntries;
import io.softa.starter.user.dto.UiContext;
import io.softa.starter.user.service.AccountInfoService;
import io.softa.starter.user.service.MyCredentialService;
import io.softa.starter.user.service.UiEntrySettingsService;
import io.softa.starter.user.service.impl.UiContextBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** {@code GET /me/uiContext} leaves out what the tenant hides, and only from its answer. */
class MeControllerHiddenEntriesTest {

    private final CacheService cache = mock(CacheService.class);
    private final UiContextBuilder builder = mock(UiContextBuilder.class);
    private final UiEntrySettingsService entries = mock(UiEntrySettingsService.class);

    private static UiContext snapshot(String... roleCodes) {
        UiContext ui = new UiContext();
        ui.setRoleCodes(Set.of(roleCodes));
        ui.setNavigations(Set.of("home", "home.trip", "home.leave"));
        ui.setPermissions(Set.of("trip.view", "leave.view"));
        return ui;
    }

    private void hiding() {
        when(entries.hidden()).thenReturn(new HiddenUiEntries(Set.of("trip", "badge"),
                Set.of("home.trip", "home.notMine"), Set.of("trip.view")));
    }

    @SuppressWarnings("unchecked")
    private UiContext uiContext() {
        MeController controller = new MeController(cache, builder, mock(ObjectProvider.class),
                mock(ObjectProvider.class), mock(MyCredentialService.class), mock(AccountInfoService.class), entries);
        Context ctx = new Context();
        ctx.setTenantId(1L);
        ctx.setUserId(2L);
        return ContextHolder.callWith(ctx, () -> controller.uiContext().getData());
    }

    private static void assertTripIsHidden(UiContext ui) {
        assertThat(ui.getNavigations()).containsExactlyInAnyOrder("home", "home.leave");
        assertThat(ui.getPermissions()).containsExactly("leave.view");
        assertThat(ui.getHiddenEntries()).containsExactlyInAnyOrder("trip", "badge");
        // Only what the caller's own roles grant: a role editor counts these as theirs.
        assertThat(ui.getHiddenNavigations()).containsExactly("home.trip");
    }

    @Test
    void hiddenFromAnAnswerReadFromTheCacheWhichIsLeftAsItIs() {
        when(cache.get(anyString(), eq(UiContext.class))).thenReturn(snapshot("EMPLOYEE"));
        hiding();

        assertTripIsHidden(uiContext());
        verify(cache, never()).save(anyString(), any());
    }

    @Test
    void hiddenFromAnAnswerBuiltOnAColdCache() {
        when(builder.build(anyLong())).thenReturn(snapshot("EMPLOYEE"));
        hiding();

        assertTripIsHidden(uiContext());
    }

    @Test
    void hiddenFromTheTenantsAdministratorToo() {
        when(cache.get(anyString(), eq(UiContext.class))).thenReturn(snapshot("TENANT_ADMIN"));
        hiding();

        assertTripIsHidden(uiContext());
    }

    @Test
    void nothingIsHiddenFromThePlatformAdministrator() {
        when(cache.get(anyString(), eq(UiContext.class))).thenReturn(snapshot("SUPER_ADMIN"));
        hiding();

        UiContext ui = uiContext();

        assertThat(ui.getNavigations()).contains("home.trip");
        assertThat(ui.getHiddenEntries()).isNull();
        verify(entries, never()).hidden();
    }

    @Test
    void withNothingHiddenTheAnswerIsTheSnapshots() {
        when(cache.get(anyString(), eq(UiContext.class))).thenReturn(snapshot("EMPLOYEE"));
        when(entries.hidden()).thenReturn(HiddenUiEntries.NONE);

        UiContext ui = uiContext();

        assertThat(ui.getNavigations()).containsExactlyInAnyOrder("home", "home.trip", "home.leave");
        assertThat(ui.getPermissions()).containsExactlyInAnyOrder("trip.view", "leave.view");
        assertThat(ui.getHiddenEntries()).isEmpty();
        assertThat(ui.getHiddenNavigations()).isEmpty();
    }
}
