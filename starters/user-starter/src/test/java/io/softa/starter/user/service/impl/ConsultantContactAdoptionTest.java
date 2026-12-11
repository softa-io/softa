package io.softa.starter.user.service.impl;

import org.junit.jupiter.api.Test;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.starter.user.entity.ConsultantProfile;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.event.LoginEmailChangedEvent;
import io.softa.starter.user.event.LoginMobileChangedEvent;
import io.softa.starter.user.service.ConsultantService;

import static io.softa.starter.user.service.impl.ConsultantWorld.ACME;
import static io.softa.starter.user.service.impl.ConsultantWorld.BETA;
import static io.softa.starter.user.service.impl.ConsultantWorld.GAMMA;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * A consultant's accounts are one identity. When the holder changes the mobile or the email of one
 * of them — the same self-service flow anyone uses — the profile takes the value and every other
 * consultant account of theirs follows; their account as an employee somewhere is another matter.
 */
class ConsultantContactAdoptionTest {

    private final ConsultantWorld world = new ConsultantWorld();
    private final ConsultantProfile ada = world.consultant("Ada", "ada@advisers.com", "+6591234567");

    /** The self-service flow has put the number on this account; now its listeners hear of it. */
    private UserAccount changedMobile(Long tenantId, String mobile) {
        UserAccount account = world.accountOf(ada, tenantId);
        account.setMobile(mobile);
        clearInvocations(world.accountService, world.sessions);
        world.consultants.adoptMobile(account.getId(), mobile);
        return account;
    }

    @Test
    void theMobileChangedOnOneAccount_becomesTheProfiles_andEveryOtherAccounts() {
        world.authorize(ada, ACME, null);
        world.authorize(ada, BETA, null);
        world.authorize(ada, GAMMA, null);

        UserAccount changed = changedMobile(ACME, "+6598765432");

        assertThat(ada.getMobile()).isEqualTo("+6598765432");
        assertThat(world.accountOf(ada, BETA).getMobile()).isEqualTo("+6598765432");
        assertThat(world.accountOf(ada, GAMMA).getMobile()).isEqualTo("+6598765432");
        // The others end their sessions: the old number may be somebody else's by now.
        verify(world.sessions).revokeAccount(eq(world.accountOf(ada, BETA).getId()), any(),
                eq(SessionRevokeReason.LOGIN_IDENTIFIER_CHANGED));
        verify(world.sessions).revokeAccount(eq(world.accountOf(ada, GAMMA).getId()), any(),
                eq(SessionRevokeReason.LOGIN_IDENTIFIER_CHANGED));
        // The account the change came from is the flow's own to finish: not rewritten, not signed out here.
        verify(world.accountService, never()).updateOne(eq(changed), anyBoolean());
        verify(world.sessions, never()).revokeAccount(eq(changed.getId()), any(), any());
    }

    @Test
    void herAccountAsAnEmployeeElsewhere_isNotTheConsultants_andDoesNotFollow() {
        world.authorize(ada, ACME, null);
        UserAccount employee = world.employee(100L, BETA, "+6591234567", "ada@beta.com");

        changedMobile(ACME, "+6598765432");

        // Whether it follows is her choice on the change page, not something the consultancy decides.
        assertThat(employee.getMobile()).isEqualTo("+6591234567");
    }

    @Test
    void aChangeOnAnEmployeesAccount_isNoConsultantsBusiness() {
        world.authorize(ada, ACME, null);
        UserAccount employee = world.employee(100L, BETA, "+6590000001", null);
        clearInvocations(world.accountService);

        world.consultants.adoptMobile(employee.getId(), "+6598765432");
        world.consultants.adoptEmail(employee.getId(), "new@beta.com");
        world.consultants.adoptMobile(null, "+6598765432");

        assertThat(ada.getMobile()).isEqualTo("+6591234567");
        assertThat(ada.getEmail()).isEqualTo("ada@advisers.com");
        verify(world.accountService, never()).updateOne(any(UserAccount.class), anyBoolean());
    }

    @Test
    void heardASecondTime_theSameValueChangesNothing() {
        world.authorize(ada, ACME, null);
        world.authorize(ada, BETA, null);
        changedMobile(ACME, "+6598765432");
        clearInvocations(world.accountService, world.sessions, world.consultants);

        // The change page also asked Beta's account to follow: it already has the number.
        world.consultants.adoptMobile(world.accountOf(ada, BETA).getId(), "+6598765432");

        verify(world.consultants, never()).updateOne(any(ConsultantProfile.class));
        verify(world.accountService, never()).updateOne(any(UserAccount.class), anyBoolean());
        verify(world.sessions, never()).revokeAccount(anyLong(), any(), any());
    }

    @Test
    void aNumberAnotherConsultantHas_isRefused_whichUndoesTheChangeThatAsked() {
        world.consultant("Bob", "bob@advisers.com", "+6598765432");
        world.authorize(ada, ACME, null);

        assertThatThrownBy(() -> world.consultants.adoptMobile(world.accountOf(ada, ACME).getId(), "+6598765432"))
                .isInstanceOf(BusinessException.class)
                .hasMessage("This mobile is already used by another consultant profile.");
        assertThat(ada.getMobile()).isEqualTo("+6591234567");
    }

    @Test
    void aNumberAnAccountOfAnotherAuthorizedTenantHas_isRefused() {
        world.authorize(ada, ACME, null);
        world.authorize(ada, BETA, null);
        world.employee(100L, BETA, "+6598765432", null);

        assertThatThrownBy(() -> world.consultants.adoptMobile(world.accountOf(ada, ACME).getId(), "+6598765432"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("An account in Beta already uses this mobile number");
    }

    @Test
    void theEmailChangedOnOneAccount_isCarriedTheSameWay_andLeftOffWhereItIsTaken() {
        world.authorize(ada, ACME, null);
        world.authorize(ada, BETA, null);
        world.authorize(ada, GAMMA, null);
        world.employee(100L, GAMMA, "+6590000001", "ada.l@advisers.com");
        UserAccount changed = world.accountOf(ada, ACME);
        changed.setEmail("ada.l@advisers.com");

        world.consultants.adoptEmail(changed.getId(), "Ada.L@advisers.com");

        assertThat(ada.getEmail()).isEqualTo("ada.l@advisers.com");
        assertThat(world.accountOf(ada, BETA).getEmail()).isEqualTo("ada.l@advisers.com");
        assertThat(world.accountOf(ada, GAMMA).getEmail()).isNull();
        // The mobile was not part of it.
        assertThat(world.accountOf(ada, GAMMA).getMobile()).isEqualTo("+6591234567");
    }

    // ── what the change page offers to update along with it ──────────

    @Test
    void askedFromAConsultantAccount_theOtherConsultantAccountsAreNotOffered_theyFollowAnyway() {
        world.authorize(ada, ACME, null);
        world.authorize(ada, BETA, null);
        UserAccount employee = world.employee(100L, GAMMA, "+6591234567", "ada@gamma.com");

        // The tick box decides one thing for her: whether her account as Gamma's employee follows.
        assertThat(world.accountService.listJoinedElsewhere(world.accountOf(ada, ACME), "+6591234567"))
                .containsExactly(employee);
    }

    @Test
    void askedFromHerEmployeeAccount_theConsultantAccountsAreOffered_likeAnyAccountTheNumberOpens() {
        world.authorize(ada, ACME, null);
        world.authorize(ada, BETA, null);
        UserAccount employee = world.employee(100L, GAMMA, "+6591234567", "ada@gamma.com");

        // Ticked, each follows through the ordinary change — and the first to change brings the
        // profile and the other along (theMobileChangedOnOneAccount_…).
        assertThat(world.accountService.listJoinedElsewhere(employee, "+6591234567"))
                .containsExactlyInAnyOrder(world.accountOf(ada, ACME), world.accountOf(ada, BETA));
    }

    @Test
    void theChangeEvents_areWhatTheConsultantModuleListensTo() {
        ConsultantService consultants = mock(ConsultantService.class);
        ConsultantContactListener listener = new ConsultantContactListener();
        org.springframework.test.util.ReflectionTestUtils.setField(listener, "consultantService", consultants);

        listener.onMobileChanged(new LoginMobileChangedEvent(ACME, 500L, "+6598765432"));
        listener.onEmailChanged(new LoginEmailChangedEvent(ACME, 500L, "ada.l@advisers.com"));

        verify(consultants).adoptMobile(500L, "+6598765432");
        verify(consultants).adoptEmail(500L, "ada.l@advisers.com");
    }
}
