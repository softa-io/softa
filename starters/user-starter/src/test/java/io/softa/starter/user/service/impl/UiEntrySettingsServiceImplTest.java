package io.softa.starter.user.service.impl;

import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.exception.VersionException;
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
    void theFirstChangeCreatesTheRow() {
        set("trip", false);

        ArgumentCaptor<UiEntrySettings> row = ArgumentCaptor.forClass(UiEntrySettings.class);
        verify(service).createOne(row.capture());
        assertThat(hiddenIn(row.getValue())).containsExactly("trip");
    }

    @Test
    void oneEntryChangesAndTheOthersStay() {
        stored(Set.of("trip", "badge"));

        set("trip", true);

        UiEntrySettings written = updated();
        assertThat(hiddenIn(written)).containsExactly("badge");
        assertThat(written.getId()).isEqualTo(9L);
        assertThat(written.getVersion()).as("written at the version it was read at").isEqualTo(3L);
        verify(service, never()).createOne(any(UiEntrySettings.class));
    }

    @Test
    void whatAlreadyStandsIsNotWrittenAgain() {
        stored(Set.of("trip"));

        set("trip", false);
        set("badge", true);

        verify(service, never()).updateOne(any(UiEntrySettings.class));
    }

    /** The page does not list it, so nobody can name it; losing it would show it again after an upgrade. */
    @Test
    void anEntryHiddenBeforeADowngradeStaysHidden() {
        stored(Set.of("shop", "trip"));

        set("badge", false);

        assertThat(hiddenIn(updated())).containsExactlyInAnyOrder("shop", "trip", "badge");
    }

    @Test
    void anEntryTheCatalogueDroppedIsForgotten() {
        stored(Set.of("gone"));

        set("trip", false);

        assertThat(hiddenIn(updated())).containsExactly("trip");
    }

    @Test
    void anEntryNotOfferedOrNotNamedIsRefused() {
        assertThatThrownBy(() -> set("shop", false)).isInstanceOf(BusinessException.class)
                .hasMessageContaining("shop");
        assertThatThrownBy(() -> set("nonsense", true)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> set(null, false)).isInstanceOf(BusinessException.class);
        verify(service, never()).createOne(any(UiEntrySettings.class));
    }

    /** Written at the version it was read at: the other administrator's change is read, and this one put on top. */
    @Test
    void aRowChangedMeanwhileIsReadAgainAndWrittenOnce() {
        stored(Set.of("trip"));
        org.mockito.Mockito.doAnswer(first -> {
            stored(Set.of("trip", "help"));
            doReturn(true).when(service).updateOne(any(UiEntrySettings.class));
            throw new VersionException("changed");
        }).when(service).updateOne(any(UiEntrySettings.class));

        set("badge", false);

        ArgumentCaptor<UiEntrySettings> rows = ArgumentCaptor.forClass(UiEntrySettings.class);
        verify(service, org.mockito.Mockito.times(2)).updateOne(rows.capture());
        assertThat(hiddenIn(rows.getValue())).containsExactlyInAnyOrder("trip", "help", "badge");
    }

    @Test
    void aRowCreatedMeanwhileIsUpdatedInstead() {
        org.mockito.Mockito.doAnswer(first -> {
            stored(Set.of("help"));
            throw new DuplicateKeyException("uk_ui_entry_settings_tenant");
        }).when(service).createOne(any(UiEntrySettings.class));

        set("trip", false);

        assertThat(hiddenIn(updated())).containsExactlyInAnyOrder("help", "trip");
    }

    @Test
    void aRowThatKeepsChangingIsGivenUpOn() {
        stored(Set.of("trip"));
        org.mockito.Mockito.doThrow(new VersionException("changed")).when(service).updateOne(any(UiEntrySettings.class));

        assertThatThrownBy(() -> set("badge", false)).isInstanceOf(BusinessException.class)
                .hasMessageContaining("try again");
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
        // Read afresh each time, as from the database.
        org.mockito.Mockito.doAnswer(read -> {
            if (hidden == null) {
                return List.of();
            }
            UiEntrySettings row = new UiEntrySettings();
            row.setId(9L);
            row.setVersion(3L);
            row.setHiddenEntryIds(JsonUtils.objectToJsonNode(hidden));
            return List.of(row);
        }).when(service).searchList(any(Filters.class));
    }

    private void set(String entryId, boolean visible) {
        inTenant(() -> {
            service.setVisible(entryId, visible);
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
