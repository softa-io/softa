package io.softa.starter.user.service.impl;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.orm.domain.Filters;
import io.softa.starter.user.dto.ConsultantRowDTO;
import io.softa.starter.user.entity.ConsultantProfile;

import static io.softa.starter.user.service.impl.ConsultantWorld.ACME;
import static io.softa.starter.user.service.impl.ConsultantWorld.BETA;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * The platform's Consultant Profiles list, and the question a tenant's audit log asks about its
 * actors.
 */
class ConsultantListTest {

    private final ConsultantWorld world = new ConsultantWorld();

    // ── the list ─────────────────────────────────────────────────────

    @Test
    void eachRowIsTheConsultant_withTheTenantsWhoseGrantCoversToday() {
        ConsultantProfile ada = world.consultant("Ada Lovelace", "ada@advisers.com", "+6591234567");
        world.authorize(ada, ACME, null);
        world.authorize(ada, BETA, LocalDate.of(2026, 12, 10));

        ConsultantRowDTO row = world.consultants.list(null).getFirst();

        assertThat(row.getId()).isEqualTo(ada.getId());
        assertThat(row.getFullName()).isEqualTo("Ada Lovelace");
        assertThat(row.getEmail()).isEqualTo("ada@advisers.com");
        assertThat(row.getMobile()).isEqualTo("+6591234567");
        assertThat(row.getActive()).isTrue();
        // Beta's grant ended yesterday: the badges agree with the tenant list she would see.
        assertThat(row.getAuthorizedTenants()).singleElement()
                .satisfies(badge -> {
                    assertThat(badge.getTenantId()).isEqualTo(ACME);
                    assertThat(badge.getTenantName()).isEqualTo("Acme");
                });
    }

    @Test
    void aDisabledConsultant_showsNoTenant_thoughTheGrantsAreKept() {
        ConsultantProfile ada = world.consultant("Ada", "ada@advisers.com", "+6591234567");
        world.authorize(ada, ACME, null);
        ada.setActive(false);

        assertThat(world.consultants.list(null).getFirst().getAuthorizedTenants()).isEmpty();
    }

    @Test
    void aConsultantAuthorizedNowhere_isStillListed() {
        world.consultant("Ada", "ada@advisers.com", "+6591234567");

        assertThat(world.consultants.list("")).singleElement()
                .extracting(ConsultantRowDTO::getAuthorizedTenants).isEqualTo(List.of());
    }

    @Test
    void theNewestConsultantComesFirst() {
        world.consultant("Ada", "ada@advisers.com", "+6591234567");
        world.consultant("Bob", "bob@advisers.com", "+6590000001");

        assertThat(world.consultants.list(null)).extracting(ConsultantRowDTO::getFullName)
                .containsExactly("Bob", "Ada");
    }

    @Test
    void theSearch_matchesNameOrEmail_caseAside() {
        world.consultant("Ada Lovelace", "ada@advisers.com", "+6591234567");
        world.consultant("Bob", "bob@partners.com", "+6590000001");

        assertThat(world.consultants.list("LOVE")).extracting(ConsultantRowDTO::getFullName)
                .containsExactly("Ada Lovelace");
        assertThat(world.consultants.list(" partners ")).extracting(ConsultantRowDTO::getFullName)
                .containsExactly("Bob");
        assertThat(world.consultants.list("nobody")).isEmpty();
    }

    @Test
    void thePageCostsTwoReads_howeverManyConsultantsItShows() {
        for (int i = 0; i < 5; i++) {
            ConsultantProfile each = world.consultant("C" + i, "c" + i + "@advisers.com", "+659000000" + i);
            world.authorize(each, ACME, null);
            world.authorize(each, BETA, null);
        }
        clearInvocations(world.consultants, world.authorizationService, world.accountService);

        world.consultants.list(null);

        verify(world.authorizationService, times(1)).searchList(any(Filters.class));
        verify(world.accountService, times(0)).searchList(any(Filters.class));
    }

    // ── who changed this tenant's data ───────────────────────────────

    private Map<Long, String> actorsAskedFrom(Long tenantId, List<Long> accountIds) {
        Context context = new Context();
        context.setTenantId(tenantId);
        return ContextHolder.callWith(context, () -> world.consultants.consultantActors(accountIds));
    }

    @Test
    void aConsultantsAccount_isNamedByTheConsultantsEmail_andAnEmployeesIsLeftOut() {
        ConsultantProfile ada = world.consultant("Ada", "ada@advisers.com", "+6591234567");
        world.authorize(ada, ACME, null);
        Long consultantAccount = world.accountOf(ada, ACME).getId();
        world.employee(100L, ACME, "+6590000001", "eve@acme.com");

        assertThat(actorsAskedFrom(ACME, List.of(consultantAccount, 100L)))
                .containsExactly(Map.entry(consultantAccount, "ada@advisers.com"));
    }

    @Test
    void theEmailIsTheProfiles_soAClosedAccountAndOneWithoutAnEmailAreStillNamed() {
        ConsultantProfile ada = world.consultant("Ada", "ada@advisers.com", "+6591234567");
        // In Acme another account has her address, so hers carries none.
        world.employee(100L, ACME, "+6590000001", "ada@advisers.com");
        world.authorize(ada, ACME, null);
        // In Beta her grant was revoked: the account is closed, its email moved aside.
        world.revoke(ada, world.authorize(ada, BETA, null));

        assertThat(actorsAskedFrom(ACME, List.of(world.accountOf(ada, ACME).getId())))
                .containsValue("ada@advisers.com");
        assertThat(actorsAskedFrom(BETA, List.of(world.accountOf(ada, BETA).getId())))
                .containsValue("ada@advisers.com");
    }

    @Test
    void aTenantIsAnsweredAboutItsOwnAccountsOnly() {
        ConsultantProfile ada = world.consultant("Ada", "ada@advisers.com", "+6591234567");
        world.authorize(ada, ACME, null);
        Long inAcme = world.accountOf(ada, ACME).getId();

        // Beta posting Acme's account id learns nothing about Acme's consultants.
        assertThat(actorsAskedFrom(BETA, List.of(inAcme))).isEmpty();
        // The platform's own read spans tenants.
        assertThat(actorsAskedFrom(null, List.of(inAcme))).containsKey(inAcme);
    }

    @Test
    void theLookupIsAPageOfActors_notAWayToWalkTheAccountTable() {
        List<Long> tooMany = new ArrayList<>();
        for (long id = 1; id <= 501; id++) {
            tooMany.add(id);
        }

        assertThatThrownBy(() -> world.consultants.consultantActors(tooMany))
                .hasMessageContaining("At most 500 actors");
        assertThat(world.consultants.consultantActors(List.of())).isEmpty();
        assertThat(world.consultants.consultantActors(null)).isEmpty();
    }
}
