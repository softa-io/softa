package io.softa.starter.user.service.impl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.web.session.SessionErrorCodes;
import io.softa.starter.user.dto.AccountOption;
import io.softa.starter.user.dto.AuthenticationResult;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.LoginMethod;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.verify;

/**
 * Signing in through a third party: the identity is linked to one account, and that account is
 * answered like any other sign-in's — entered, or first asked to replace an initial password.
 */
class ThirdPartyLoginTest {

    private static final Long ACME = 1L;

    private final LoginServiceHarness world = new LoginServiceHarness();
    private UserAccount ada;

    @BeforeEach
    void setUp() {
        world.tenant(ACME, "ACME");
        ada = world.account(100L, ACME, "E0042", "+6591234567", "ada@acme.com");
    }

    @AfterEach
    void tearDown() {
        world.close();
    }

    @Test
    void theLinkedAccount_isEntered_withNothingProvenButTheThirdParty() {
        AuthenticationResult entered = world.service.authenticateByThirdParty(100L, LoginMethod.GOOGLE);

        assertThat(entered.isResolved()).isTrue();
        assertThat(entered.userInfo().getUserId()).isEqualTo(100L);
        assertThat(entered.proof().method()).isEqualTo(LoginMethod.GOOGLE);
        assertThat(entered.proof().identifier()).isNull();
    }

    /**
     * HR set an initial password for Ada and she signs in with Google. The password is still one
     * somebody else has seen, so she replaces it before she is let in — as with a code or the
     * password itself — rather than being turned away with nowhere to replace it.
     */
    @Test
    void anAccountStillOnItsInitialPassword_replacesItFirst_andIsThenEnteredByTheThirdParty() {
        world.password(ada, "M6QD-3HXT-9KVB").setInitialPassword(true);
        ada.setPreferredName("Ada Lovelace");

        AuthenticationResult pending = world.service.authenticateByThirdParty(100L, LoginMethod.APPLE_ID);

        assertThat(pending.isResolved()).isFalse();
        assertThat(pending.mustSetPassword()).isTrue();
        assertThat(pending.authToken()).isNotBlank();
        assertThat(pending.accountName()).isEqualTo("Ada Lovelace");
        assertThat(pending.accountUsername()).isEqualTo("E0042");
        assertThat(pending.tenants()).extracting(AccountOption::tenantCode).containsExactly("ACME");

        AuthenticationResult entered = world.service.setFirstPassword(pending.authToken(), "N3w-Passw0rd!");

        verify(world.credentialService).setPassword(ada, "N3w-Passw0rd!");
        assertThat(entered.userInfo().getUserId()).isEqualTo(100L);
        assertThat(entered.proof().method()).isEqualTo(LoginMethod.APPLE_ID);
        assertThat(entered.proof().identifier()).isNull();
    }

    /** Refused before a new password is asked for: replacing it would lead nowhere. */
    @Test
    void aFrozenAccount_isRefusedAsUnavailable_evenOnItsInitialPassword() {
        world.password(ada, "M6QD-3HXT-9KVB").setInitialPassword(true);
        ada.setStatus(AccountStatus.FROZEN);

        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.authenticateByThirdParty(100L, LoginMethod.GOOGLE)).getErrorCode())
                .isEqualTo(SessionErrorCodes.ORG_UNAVAILABLE);
    }
}
