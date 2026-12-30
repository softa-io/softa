package io.softa.starter.user.controller;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import io.softa.framework.base.config.SystemConfig;
import io.softa.framework.base.exception.IllegalArgumentException;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.domain.Page;
import io.softa.framework.orm.service.ModelService;
import io.softa.starter.user.entity.UserRoleRel;
import io.softa.starter.user.service.RoleService;
import io.softa.starter.user.service.UserRoleRelService;
import io.softa.starter.user.service.UserRosterScope;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Every account of a tenant can be reached, however many there are: by its id, or by walking the pages. */
class UserRefsPagingTest {

    @SuppressWarnings("unchecked")
    private final ModelService<Long> modelService = mock(ModelService.class);
    private final UserRoleRelService userRoleRelService = mock(UserRoleRelService.class);
    private final UserAccessController controller = new UserAccessController(modelService, null, null,
            new UserRosterScope(mock(RoleService.class), userRoleRelService), userRoleRelService);

    @BeforeEach
    void multiTenantDeployment() {
        SystemConfig config = new SystemConfig();
        config.setEnableMultiTenancy(true);
        SystemConfig.env = config;
        when(modelService.searchPage(eq("UserAccount"), any(FlexQuery.class), any()))
                .thenAnswer(call -> call.getArgument(2));
    }

    @AfterEach
    void tearDown() {
        SystemConfig.env = null;
    }

    @Test
    void theAccountsNamedAreReadByIdAndStillWithoutConsultants() {
        when(modelService.searchList(eq("UserAccount"), any(FlexQuery.class)))
                .thenReturn(List.of(Map.of("id", 7L, "username", "ada")));

        assertThat(controller.listUserRefs(List.of(7L, 8L), "ignored", 5L, null, null).getData())
                .singleElement().satisfies(ref -> assertThat(ref.id()).isEqualTo(7L));

        ArgumentCaptor<FlexQuery> sent = ArgumentCaptor.forClass(FlexQuery.class);
        verify(modelService).searchList(eq("UserAccount"), sent.capture());
        assertThat(String.valueOf(sent.getValue().getFilters()))
                .contains("7", "8", "consultantId").doesNotContain("ignored");
        verifyNoInteractions(userRoleRelService);
    }

    @Test
    void namingNobodyIsNotNamingEverybody() {
        assertThat(controller.listUserRefs(List.of(), null, null, null, null).getData()).isEmpty();
        verifyNoInteractions(modelService);
    }

    @Test
    void moreThanOneCallReturnsIsRefusedRatherThanCutShort() {
        // Ids ride in the query string, so fewer of them fit in one call than rows in one page.
        assertThatThrownBy(() -> controller.listUserRefs(Collections.nCopies(201, 1L), null, null, null, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.listUserRefs(null, null, null, 1, 1001))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> controller.listUserRefs(null, null, null, 1, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aKeywordLooksInTheNameUserNameEmailAndMobileOfTheAskedPage() {
        controller.listUserRefs(null, " ada ", null, 3, 50);

        Sent sent = sent();
        assertThat(sent.filters()).contains("preferredName", "username", "email", "mobile", "ada", "consultantId")
                .doesNotContain(" ada ");
        assertThat(sent.page().getPageNumber()).isEqualTo(3);
        assertThat(sent.page().getPageSize()).isEqualTo(50);
    }

    @Test
    void aRoleNarrowsThePagesToItsHolders() {
        UserRoleRel rel = new UserRoleRel();
        rel.setUserId(77L);
        when(userRoleRelService.searchList(any(Filters.class))).thenReturn(List.of(rel));

        controller.listUserRefs(null, "ada", 5L, 1, 50);

        assertThat(sent().filters()).contains("77", "ada", "consultantId");
    }

    @Test
    void aRoleNobodyHoldsFindsNobody() {
        when(userRoleRelService.searchList(any(Filters.class))).thenReturn(List.of());

        controller.listUserRefs(null, null, 5L, 1, 50);

        assertThat(sent().filters()).contains("-1");
    }

    @Test
    void withNoParametersItIsTheFirstFullPage() {
        controller.listUserRefs(null, null, null, null, null);

        Sent sent = sent();
        assertThat(sent.page().getPageNumber()).isEqualTo(1);
        assertThat(sent.page().getPageSize()).isEqualTo(1000);
    }

    private record Sent(String filters, Page<Map<String, Object>> page) {
    }

    @SuppressWarnings("unchecked")
    private Sent sent() {
        ArgumentCaptor<FlexQuery> query = ArgumentCaptor.forClass(FlexQuery.class);
        ArgumentCaptor<Page<Map<String, Object>>> page = ArgumentCaptor.forClass(Page.class);
        verify(modelService).searchPage(eq("UserAccount"), query.capture(), page.capture());
        return new Sent(String.valueOf(query.getValue().getFilters()), page.getValue());
    }
}
