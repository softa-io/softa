package io.softa.starter.user.service.impl;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.softa.framework.base.utils.JsonUtils;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.service.ModelService;
import io.softa.starter.user.dto.HiddenUiEntries;
import io.softa.starter.user.entity.Permission;
import io.softa.starter.user.entity.UiEntry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class UiEntryCatalogTest {

    private UiEntryCatalog catalog;

    @SuppressWarnings({"rawtypes", "unchecked"})
    @BeforeEach
    void setUp() {
        ModelService modelService = mock(ModelService.class);
        when(modelService.searchList(eq("UiEntry"), any(FlexQuery.class), eq(UiEntry.class))).thenReturn(List.of(
                entry("trip", List.of("nav.trip"), null, List.of("trip.balance")),
                entry("trip-balance", null, List.of("trip.balance"), null),
                entry("badge", null, null, null)));
        when(modelService.searchList(eq("Permission"), any(FlexQuery.class), eq(Permission.class))).thenReturn(List.of(
                permission("trip.view", "nav.trip"), permission("trip.balance", "nav.trip"),
                permission("trips.view", "nav.trips")));
        catalog = new UiEntryCatalog(modelService);
    }

    @Test
    void anEntryHidesThePermissionsUnderItsNavigationsLessTheExcluded() {
        catalog.build();
        HiddenUiEntries hidden = catalog.hiding(List.of("trip"));

        assertThat(hidden.navigationIds()).containsExactly("nav.trip");
        assertThat(hidden.permissionIds()).containsExactly("trip.view");
    }

    @Test
    void anEntryMayNamePermissionsWithoutANavigation() {
        catalog.build();
        HiddenUiEntries hidden = catalog.hiding(List.of("trip-balance"));

        assertThat(hidden.navigationIds()).isEmpty();
        assertThat(hidden.permissionIds()).containsExactly("trip.balance");
    }

    /** One entry's exclusion is about that entry: hidden with the entry that names it, the permission goes. */
    @Test
    void entriesHiddenTogetherAddUp() {
        catalog.build();
        assertThat(catalog.hiding(List.of("trip", "trip-balance")).permissionIds())
                .containsExactlyInAnyOrder("trip.view", "trip.balance");
    }

    @Test
    void anEntryMayBeOnlyACodeAndAnUnknownOneIsIgnored() {
        catalog.build();
        HiddenUiEntries hidden = catalog.hiding(List.of("badge", "gone"));

        assertThat(hidden.entryIds()).containsExactly("badge");
        assertThat(hidden.navigationIds()).isEmpty();
        assertThat(hidden.permissionIds()).isEmpty();
    }

    @Test
    void entriesKeepTheirOrder() {
        catalog.build();
        assertThat(catalog.entries()).extracting(UiEntry::getId).containsExactly("trip", "trip-balance", "badge");
    }

    @Test
    void readBeforeItIsBuiltItRefuses() {
        assertThatThrownBy(() -> catalog.entries()).isInstanceOf(IllegalStateException.class);
    }

    private static UiEntry entry(String id, List<String> navigations, List<String> permissions, List<String> excluded) {
        UiEntry e = new UiEntry();
        e.setId(id);
        e.setNavigationIds(navigations == null ? null : JsonUtils.objectToJsonNode(navigations));
        e.setPermissionIds(permissions == null ? null : JsonUtils.objectToJsonNode(permissions));
        e.setExcludedPermissionIds(excluded == null ? null : JsonUtils.objectToJsonNode(excluded));
        return e;
    }

    private static Permission permission(String id, String navigationId) {
        Permission p = new Permission();
        p.setId(id);
        p.setNavigationId(navigationId);
        return p;
    }
}
