package io.softa.starter.user.service.impl;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.exception.BusinessException;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.service.UserCredentialService;
import io.softa.starter.user.service.UserRoleRelService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

/**
 * Creating an account for somebody a tenant takes on.
 *
 * <p>An account belongs to one tenant and to nothing wider: its user name, its email and its mobile
 * each name one account of that tenant, and another tenant's use of the same email or number is
 * another account — the same person's second tenant, or somebody else, and the create does not need
 * to know which. The one thing a create looks back for is the closed account a leaver left with the
 * same number, which is reopened rather than doubled.
 */
class NewAccountTest {

    private static final Long ACME = 2L;
    private static final Long GLOBEX = 3L;
    private static final String EMAIL = "ada@acme.com";
    private static final String MOBILE = "+6591234567";

    private final UserAccountServiceImpl accountService = spy(new UserAccountServiceImpl());
    private final AccountRows accounts = AccountRows.behind(accountService);
    private final UserRoleRelService roleRelService = mock(UserRoleRelService.class);
    private final UserCredentialService credentialService;

    NewAccountTest() {
        AccountServiceTestSupport.quiet(accountService);
        ReflectionTestUtils.setField(accountService, "roleRelService", roleRelService);
        credentialService = (UserCredentialService) ReflectionTestUtils.getField(accountService, "credentialService");
    }

    private UserAccount createInAcme(String username, String email, String mobile, String fullName) {
        Context ctx = new Context();
        ctx.setTenantId(ACME);
        return ContextHolder.callWith(ctx, () -> accountService.registerInvitedUser(username, email, mobile, fullName));
    }

    private String refusalInAcme(String username, String email, String mobile) {
        Context ctx = new Context();
        ctx.setTenantId(ACME);
        return ContextHolder.callWith(ctx, () -> accountService.newAccountRefusal(username, email, mobile));
    }

    @Test
    void aNewAccountIsPending_withWhatItWasGiven_andNobodyIsContacted() {
        UserAccount created = createInAcme("E001", " Ada@Acme.com ", MOBILE, "Ada Lovelace");

        assertThat(created.getId()).isNotNull();
        assertThat(created.getTenantId()).isEqualTo(ACME);
        assertThat(created.getStatus()).isEqualTo(AccountStatus.PENDING);
        assertThat(created.getUsername()).isEqualTo("E001");
        // Trimmed and lowercased: the unique index then sees one mailbox whatever case HR typed.
        assertThat(created.getEmail()).isEqualTo("ada@acme.com");
        assertThat(created.getMobile()).isEqualTo(MOBILE);
        assertThat(created.getPreferredName()).isEqualTo("Ada Lovelace");
        // No password is set for it: it gets one from its holder, or from an administrator.
        verify(credentialService, never()).setPassword(any(), any());
    }

    @Test
    void anEmployeeWithNoMobileAndNoEmail_stillGetsAnAccount_underTheirUserName() {
        UserAccount created = createInAcme("E002", null, null, null);

        assertThat(created.getStatus()).isEqualTo(AccountStatus.PENDING);
        assertThat(created.getEmail()).isNull();
        assertThat(created.getMobile()).isNull();
        // Shown under whatever identifies it when no name was given.
        assertThat(created.getPreferredName()).isEqualTo("E002");
    }

    @Test
    void anAccountWithNoWayIn_isRefused() {
        assertThat(refusalInAcme(" ", null, "")).contains("user name, an email or a mobile");
        assertThatThrownBy(() -> createInAcme(null, null, null, "Ada"))
                .isInstanceOf(BusinessException.class);
        assertThat(accounts.all()).isEmpty();
    }

    @Test
    void theSameEmailOrMobileInAnotherTenant_isAnotherAccount_andNoObstacle() {
        accounts.add(50L, GLOBEX, AccountStatus.ACTIVE, other -> {
            other.setEmail(EMAIL);
            other.setMobile(MOBILE);
            other.setUsername("E001");
        });

        assertThat(refusalInAcme("E001", EMAIL, MOBILE)).isNull();
        UserAccount created = createInAcme("E001", EMAIL, MOBILE, "Ada");

        // A second account, in this tenant; the other tenant's is untouched.
        assertThat(created.getId()).isNotEqualTo(50L);
        assertThat(created.getTenantId()).isEqualTo(ACME);
        assertThat(accounts.all()).hasSize(2);
    }

    @Test
    void anEmailAnotherAccountOfTheTenantHas_isRefused_whateverItsCase() {
        accounts.add(50L, ACME, AccountStatus.INVITED, other -> other.setEmail("Ada@Acme.com"));

        assertThat(refusalInAcme(null, "ada@ACME.com", null)).isEqualTo(UserAccountServiceImpl.EMAIL_USED);
        assertThatThrownBy(() -> createInAcme(null, "ada@ACME.com", null, "Ada"))
                .isInstanceOf(BusinessException.class).hasMessage(UserAccountServiceImpl.EMAIL_USED);
    }

    @Test
    void aMobileAnotherAccountOfTheTenantHas_isRefused() {
        accounts.add(50L, ACME, AccountStatus.FROZEN, other -> other.setMobile(MOBILE));

        assertThat(refusalInAcme(null, null, MOBILE)).isEqualTo("Mobile already exists: " + MOBILE);
    }

    @Test
    void aUserNameAnotherAccountOfTheTenantHas_isRefused_evenAClosedOne() {
        // A closed account keeps its user name: it is still that employee record's.
        accounts.add(50L, ACME, AccountStatus.DEACTIVATED, other -> other.setUsername("E001"));

        assertThat(refusalInAcme("E001", EMAIL, null)).isEqualTo("User name already exists: E001");
    }

    @Test
    void aConsultantHoldingTheContact_isNamedAsOne() {
        // Consultants are hidden from the roster, so "already exists" would send HR looking for a
        // row they cannot see.
        accounts.add(50L, ACME, AccountStatus.ACTIVE, other -> {
            other.setMobile(MOBILE);
            other.setConsultantId(9L);
        });

        assertThat(refusalInAcme(null, null, MOBILE)).isEqualTo(UserAccountServiceImpl.CONSULTANT_HERE);
    }

    @Test
    void whatAClosedAccountLeftWith_blocksNobody() {
        // Closing moved its email and mobile aside: the mailbox goes to the next hire.
        accounts.add(50L, ACME, AccountStatus.DEACTIVATED, other -> {
            other.setPreviousEmail(EMAIL);
            other.setUsername("E001");
        });

        UserAccount created = createInAcme("E009", EMAIL, null, "Grace");

        assertThat(created.getId()).isNotEqualTo(50L);
        assertThat(created.getEmail()).isEqualTo(EMAIL);
    }

    @Test
    void aCreateWithTheNumberALeaverClosedWith_isANewAccount_andTheClosedOneStaysTheLeavers() {
        // The number may be someone else's by now: recycled, or shared in a family. Reopening the row
        // would hand them the leaver's documents, notifications and requests. Only a re-hire, naming
        // the account through its employee, reopens it.
        UserAccount closed = accounts.add(50L, ACME, AccountStatus.DEACTIVATED, other -> {
            other.setPreviousMobile(MOBILE);
            other.setUsername("E001");
        });

        assertThat(refusalInAcme("E077", EMAIL, MOBILE)).isNull();
        UserAccount created = createInAcme("E077", EMAIL, MOBILE, "Ada Lovelace");

        assertThat(created).isNotSameAs(closed);
        assertThat(created.getStatus()).isEqualTo(AccountStatus.PENDING);
        assertThat(created.getMobile()).isEqualTo(MOBILE);
        assertThat(accounts.all()).hasSize(2);
        assertThat(closed.getStatus()).isEqualTo(AccountStatus.DEACTIVATED);
        assertThat(closed.getPreviousMobile()).isEqualTo(MOBILE);
        assertThat(closed.getUsername()).isEqualTo("E001");
        verify(credentialService, never()).clearPassword(50L);
    }

    @Test
    void aClosedConsultantAccountThatLeftWithTheNumber_isThePlatforms_andAnEmployeeIsNotHiredIntoIt() {
        UserAccount consultants = accounts.add(50L, ACME, AccountStatus.DEACTIVATED, other -> {
            other.setConsultantId(9L);
            other.setPreviousMobile(MOBILE);
        });

        UserAccount created = createInAcme("E077", EMAIL, MOBILE, "Ada Lovelace");

        // A second row: the consultant's stays closed, and still the consultant's.
        assertThat(created).isNotSameAs(consultants);
        assertThat(consultants.getStatus()).isEqualTo(AccountStatus.DEACTIVATED);
        assertThat(consultants.getPreviousMobile()).isEqualTo(MOBILE);
        // Nor by the re-hire action on the row itself.
        assertThatThrownBy(() -> accountService.rehire(50L))
                .isInstanceOf(BusinessException.class).hasMessageContaining("consultant's account");
    }
}
