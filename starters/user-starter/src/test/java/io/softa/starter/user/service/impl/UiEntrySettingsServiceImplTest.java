package io.softa.starter.user.service.impl;

import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.utils.JsonUtils;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.service.EntitlementService;
import io.softa.starter.user.dto.HiddenUiEntries;
import io.softa.starter.user.dto.UiEntryView;
import io.softa.starter.user.entity.UiEntry;
import io.softa.starter.user.entity.UiEntrySettings;
import io.softa.starter.user.util.JsonArrayUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The plan has {@code trip}; {@code shop} is outside it, and {@code badge} is offered all the same. */
class UiEntrySettingsServiceImplTest {

    private final UiEntryCatalog catalog = mock(UiEntryCatalog.class);
    private final EntitlementService entitlement = mock(EntitlementService.class);
    private UiEntrySettingsServiceImpl service;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        List<UiEntry> rows = List.of(entry("trip", "trip", null), entry("shop", "shop", false),
                entry("badge", "shop", true), entry("help", null, null));
        when(catalog.entries()).thenReturn(rows);
        when(catalog.contains(anyString()))
                .thenAnswer(i -> rows.stream().anyMatch(e -> e.getId().equals(i.getArgument(0))));
        when(entitlement.entitledModules(7L)).thenReturn(Set.of("trip"));
        ObjectProvider<EntitlementService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(entitlement);

        service = spy(new UiEntrySettingsServiceImpl());
        ReflectionTestUtils.setField(service, "catalog", catalog);
        ReflectionTestUtils.setField(service, "entitlementServiceProvider", provider);
        doReturn(1L).when(service).createOne(any(UiEntrySettings.class));
        doReturn(true).when(service).updateOne(any(UiEntrySettings.class));
        stored(null);
    }

    @Test
    void whatIsOfferedFollowsThePlanSaveForEntriesThatIgnoreItOrHaveNoModule() {
        stored(Set.of("trip"));

        assertThat(inTenant(service::offered)).extracting(UiEntryView::id, UiEntryView::visible)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("trip", false),
                        org.assertj.core.groups.Tuple.tuple("badge", true),
                        org.assertj.core.groups.Tuple.tuple("help", true));
    }

    @Test
    void theFirstSaveCreatesTheRow() {
        save(Set.of("trip"));

        ArgumentCaptor<UiEntrySettings> row = ArgumentCaptor.forClass(UiEntrySettings.class);
        verify(service).createOne(row.capture());
        assertThat(hiddenIn(row.getValue())).containsExactly("trip");
    }

    @Test
    void aLaterSaveReplacesTheListAndAnEmptyOneShowsEverything() {
        stored(Set.of("trip", "badge"));

        save(Set.of());

        assertThat(hiddenIn(updated())).isEmpty();
        verify(service, never()).createOne(any(UiEntrySettings.class));
    }

    /** The page does not list it, so the save cannot name it; losing it would show it again after an upgrade. */
    @Test
    void anEntryHiddenBeforeADowngradeStaysHidden() {
        stored(Set.of("shop", "trip"));

        save(Set.of("badge"));

        assertThat(hiddenIn(updated())).containsExactlyInAnyOrder("shop", "badge");
    }

    @Test
    void anEntryTheCatalogueDroppedIsForgotten() {
        stored(Set.of("gone"));

        save(Set.of("trip"));

        assertThat(hiddenIn(updated())).containsExactly("trip");
    }

    @Test
    void anEntryNotOfferedOrNoListAtAllIsRefused() {
        assertThatThrownBy(() -> save(Set.of("shop"))).isInstanceOf(BusinessException.class)
                .hasMessageContaining("shop");
        assertThatThrownBy(() -> save(Set.of("nonsense"))).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> save(null)).isInstanceOf(BusinessException.class);
        verify(service, never()).createOne(any(UiEntrySettings.class));
    }

    @Test
    void anApplicationWithoutEntriesIsNotAskedForItsSettings() {
        when(catalog.entries()).thenReturn(List.of());

        assertThat(inTenant(service::hidden)).isSameAs(HiddenUiEntries.NONE);
        verify(service, never()).searchList(any(Filters.class));
    }

    @Test
    void whatIsHiddenIsTheStoredEntriesWorth() {
        stored(Set.of("trip"));
        HiddenUiEntries worth = new HiddenUiEntries(Set.of("trip"), Set.of("nav.trip"), Set.of());
        when(catalog.hiding(anyCollection())).thenReturn(worth);

        assertThat(inTenant(service::hidden)).isSameAs(worth);
        verify(catalog).hiding(Set.of("trip"));
    }

    private void stored(Set<String> hidden) {
        UiEntrySettings row = new UiEntrySettings();
        row.setId(9L);
        row.setHiddenEntryIds(JsonUtils.objectToJsonNode(hidden == null ? Set.of() : hidden));
        doReturn(hidden == null ? List.of() : List.of(row)).when(service).searchList(any(Filters.class));
    }

    private void save(Set<String> hidden) {
        inTenant(() -> {
            service.save(hidden);
            return null;
        });
    }

    private UiEntrySettings updated() {
        ArgumentCaptor<UiEntrySettings> row = ArgumentCaptor.forClass(UiEntrySettings.class);
        verify(service).updateOne(row.capture());
        return row.getValue();
    }

    private static Set<String> hiddenIn(UiEntrySettings row) {
        return JsonArrayUtils.toStringSet(row.getHiddenEntryIds());
    }

    private static <T> T inTenant(Supplier<T> action) {
        Context ctx = new Context();
        ctx.setTenantId(7L);
        return ContextHolder.callWith(ctx, action::get);
    }

    private static UiEntry entry(String id, String moduleId, Boolean ignoresPlan) {
        UiEntry e = new UiEntry();
        e.setId(id);
        e.setModuleId(moduleId);
        e.setIgnoresPlan(ignoresPlan);
        return e;
    }
}
