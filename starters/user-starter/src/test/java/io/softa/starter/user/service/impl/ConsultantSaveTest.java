package io.softa.starter.user.service.impl;

import java.util.List;

import org.junit.jupiter.api.Test;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.starter.user.dto.ConsultantProfileDTO;
import io.softa.starter.user.entity.ConsultantAuthorization;
import io.softa.starter.user.entity.ConsultantProfile;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;

import static io.softa.starter.user.service.impl.ConsultantWorld.ACME;
import static io.softa.starter.user.service.impl.ConsultantWorld.BETA;
import static io.softa.starter.user.service.impl.ConsultantWorld.form;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The consultant profile is the master copy of a consultant's name, email and mobile: the platform's
 * form writes it, and what it writes reaches every account the consultant holds.
 */
class ConsultantSaveTest {

    private final ConsultantWorld world = new ConsultantWorld();

    // ── creating ─────────────────────────────────────────────────────

    @Test
    void aNewConsultant_isStoredWithTheCanonicalEmailAndMobile_andEnabled() {
        Long id = world.consultants.save(form(null, " Ada Lovelace ", "Ada@Advisers.com", "+65 9123-4567"));

        ConsultantProfile stored = world.profiles.getFirst();
        assertThat(stored.getId()).isEqualTo(id);
        assertThat(stored.getFullName()).isEqualTo("Ada Lovelace");
        // What a code sent at sign-in is looked up by: a number stored as typed is one no code finds.
        assertThat(stored.getEmail()).isEqualTo("ada@advisers.com");
        assertThat(stored.getMobile()).isEqualTo("+6591234567");
        assertThat(stored.getActive()).isTrue();
        // Authorized nowhere yet: there is no account, in the platform's tenant or anywhere else.
        assertThat(world.accounts.all()).isEmpty();
    }

    @Test
    void aNewConsultant_mayBeCreatedDisabled() {
        ConsultantProfileDTO form = form(null, "Ada", "ada@advisers.com", "+6591234567");
        form.setActive(false);

        world.consultants.save(form);

        assertThat(world.profiles.getFirst().getActive()).isFalse();
    }

    @Test
    void theEmailOrTheMobileOfAnotherConsultant_isRefused_namingWhichOne() {
        world.consultant("Bob", "bob@advisers.com", "+6590000001");

        assertThatThrownBy(() -> world.consultants.save(form(null, "Ada", "BOB@advisers.com", "+6591234567")))
                .isInstanceOf(BusinessException.class)
                .hasMessage("This email is already used by another consultant profile.");
        assertThatThrownBy(() -> world.consultants.save(form(null, "Ada", "ada@advisers.com", "+65 9000 0001")))
                .isInstanceOf(BusinessException.class)
                .hasMessage("This mobile is already used by another consultant profile.");
        assertThat(world.profiles).hasSize(1);
    }

    @Test
    void anEmployeeSomewhereWithTheSameMobile_isAnotherAccount_neitherFoundNorTouched() {
        UserAccount employee = world.employee(100L, ACME, "+6591234567", "ada@acme.com");

        world.consultants.save(form(null, "Ada", "ada@advisers.com", "+6591234567"));

        // The consultant is made; the employee's account is as it was, and is not the consultant's.
        assertThat(world.profiles).hasSize(1);
        assertThat(employee.getConsultantId()).isNull();
        assertThat(employee.getEmail()).isEqualTo("ada@acme.com");
        verify(world.accountService, never()).updateOne(any(UserAccount.class), anyBoolean());
    }

    @Test
    void nameEmailAndMobile_areAllRequired() {
        assertThatThrownBy(() -> world.consultants.save(form(null, " ", "ada@advisers.com", "+6591234567")))
                .hasMessage("Name is required");
        assertThatThrownBy(() -> world.consultants.save(form(null, "Ada", " ", "+6591234567")))
                .hasMessage("Please enter a valid email address");
        assertThatThrownBy(() -> world.consultants.save(form(null, "Ada", "ada@advisers.com", null)))
                .hasMessage("Mobile is required");
    }

    @Test
    void aConsultantBeingCreated_hasNoGrantToChangeOrRevoke() {
        ConsultantProfileDTO form = form(null, "Ada", "ada@advisers.com", "+6591234567");
        ConsultantProfileDTO.AuthorizationPatch patch = new ConsultantProfileDTO.AuthorizationPatch();
        patch.setDelete(List.of(5L));
        form.setAuthorizations(patch);

        assertThatThrownBy(() -> world.consultants.save(form))
                .hasMessage("A consultant being created has no authorization to revoke.");
    }

    @Test
    void theGrantsInTheForm_areAppliedInTheSameSave() {
        ConsultantProfileDTO form = form(null, "Ada", "ada@advisers.com", "+6591234567");
        ConsultantProfileDTO.AuthorizationRow row = new ConsultantProfileDTO.AuthorizationRow();
        row.setTenantId(ACME);
        ConsultantProfileDTO.AuthorizationPatch patch = new ConsultantProfileDTO.AuthorizationPatch();
        patch.setCreate(List.of(row));
        form.setAuthorizations(patch);

        Long id = world.consultants.save(form);

        assertThat(world.grants).singleElement().extracting(ConsultantAuthorization::getConsultantId).isEqualTo(id);
        assertThat(world.accounts.all()).singleElement().extracting(UserAccount::getMobile).isEqualTo("+6591234567");
    }

    // ── editing ──────────────────────────────────────────────────────

    @Test
    void anIdThatNamesNoConsultant_isRefused() {
        assertThatThrownBy(() -> world.consultants.save(form(404L, "Ada", "ada@advisers.com", "+6591234567")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("No consultant profile exists");
    }

    @Test
    void aFormSavedAsItWasOpened_rewritesNoAccount_andSignsNobodyOut() {
        ConsultantProfile ada = world.consultant("Ada", "ada@advisers.com", "+6591234567");
        world.authorize(ada, ACME, null);
        clearInvocations(world.accountService, world.sessions, world.accountInfo);

        world.consultants.save(form(ada.getId(), "Ada", "ada@advisers.com", "+6591234567"));

        verify(world.accountService, never()).updateOne(any(UserAccount.class), anyBoolean());
        verify(world.sessions, never()).revokeAccount(anyLong(), any(), any());
        verify(world.accountInfo, never()).evictUserInfo(anyLong());
    }

    @Test
    void aNewName_reachesEveryAccount_andEndsNoSession() {
        ConsultantProfile ada = world.consultant("Ada", "ada@advisers.com", "+6591234567");
        world.authorize(ada, ACME, null);
        world.authorize(ada, BETA, null);
        clearInvocations(world.sessions);

        world.consultants.save(form(ada.getId(), "Ada Lovelace", "ada@advisers.com", "+6591234567"));

        assertThat(world.accounts.all()).extracting(UserAccount::getPreferredName)
                .containsExactly("Ada Lovelace", "Ada Lovelace");
        // The cached user info carries the name; what signs her in did not change.
        verify(world.accountInfo).evictUserInfo(world.accountOf(ada, ACME).getId());
        verify(world.accountInfo).evictUserInfo(world.accountOf(ada, BETA).getId());
        verify(world.sessions, never()).revokeAccount(anyLong(), any(), any());
    }

    @Test
    void aNewMobile_reachesEveryOpenAccount_andEndsTheirSessions_butNotTheOneMakingTheChange() {
        ConsultantProfile ada = world.consultant("Ada", "ada@advisers.com", "+6591234567");
        world.authorize(ada, ACME, null);
        world.authorize(ada, BETA, null);
        when(world.sessions.currentSessionId()).thenReturn("this-session");

        world.consultants.save(form(ada.getId(), "Ada", "ada@advisers.com", "+6598765432"));

        assertThat(ada.getMobile()).isEqualTo("+6598765432");
        assertThat(world.accounts.all()).extracting(UserAccount::getMobile)
                .containsExactly("+6598765432", "+6598765432");
        verify(world.sessions).revokeAccount(world.accountOf(ada, ACME).getId(), "this-session",
                SessionRevokeReason.LOGIN_IDENTIFIER_CHANGED);
        verify(world.sessions).revokeAccount(world.accountOf(ada, BETA).getId(), "this-session",
                SessionRevokeReason.LOGIN_IDENTIFIER_CHANGED);
    }

    @Test
    void aClosedAccount_isLeftAsItClosed_andAFrozenOneWithoutAGrantIsKeptCurrent() {
        ConsultantProfile ada = world.consultant("Ada", "ada@advisers.com", "+6591234567");
        world.revoke(ada, world.authorize(ada, ACME, null));
        ConsultantAuthorization beta = world.authorize(ada, BETA, null);
        world.accountOf(ada, BETA).setStatus(AccountStatus.FROZEN);
        world.revoke(ada, beta);

        world.consultants.save(form(ada.getId(), "Ada", "ada@advisers.com", "+6598765432"));

        UserAccount closed = world.accountOf(ada, ACME);
        assertThat(closed.getStatus()).isEqualTo(AccountStatus.DEACTIVATED);
        assertThat(closed.getMobile()).isNull();
        assertThat(closed.getPreviousMobile()).isEqualTo("+6591234567");
        // Suspended by the tenant, so the revoke left it alone — it still holds a number, and that
        // number must stay the consultant's.
        assertThat(world.accountOf(ada, BETA).getMobile()).isEqualTo("+6598765432");
    }

    @Test
    void aMobileAnotherAccountOfAnAuthorizedTenantHas_isRefused_namingTheTenant() {
        ConsultantProfile ada = world.consultant("Ada", "ada@advisers.com", "+6591234567");
        world.authorize(ada, ACME, null);
        world.employee(100L, ACME, "+6598765432", null);

        assertThatThrownBy(() -> world.consultants.save(form(ada.getId(), "Ada", "ada@advisers.com", "+6598765432")))
                .isInstanceOf(BusinessException.class)
                .hasMessage("An account in Acme already uses this mobile number, so the consultant cannot use it there.");
    }

    @Test
    void aNewEmail_isWrittenWhereItIsFree_andLeftOffWhereAnotherAccountHasIt() {
        ConsultantProfile ada = world.consultant("Ada", "ada@advisers.com", "+6591234567");
        world.authorize(ada, ACME, null);
        world.authorize(ada, BETA, null);
        world.employee(100L, BETA, "+6590000009", "Ada.L@advisers.com");

        world.consultants.save(form(ada.getId(), "Ada", "ada.l@advisers.com", "+6591234567"));

        assertThat(world.accountOf(ada, ACME).getEmail()).isEqualTo("ada.l@advisers.com");
        // Not the old address either: a mailbox she no longer names must stop opening the account.
        assertThat(world.accountOf(ada, BETA).getEmail()).isNull();
        verify(world.sessions).revokeAccount(eq(world.accountOf(ada, BETA).getId()), any(),
                eq(SessionRevokeReason.LOGIN_IDENTIFIER_CHANGED));
    }

    @Test
    void anEditThatDoesNotMentionTheSwitch_leavesItWhereItIs() {
        ConsultantProfile ada = world.consultant("Ada", "ada@advisers.com", "+6591234567");
        ada.setActive(false);

        world.consultants.save(form(ada.getId(), "Ada L.", "ada@advisers.com", "+6591234567"));

        assertThat(ada.getActive()).isFalse();
    }
}
