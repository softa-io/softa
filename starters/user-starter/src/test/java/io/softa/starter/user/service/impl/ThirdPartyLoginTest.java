package io.softa.starter.user.service.impl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.web.session.SessionErrorCodes;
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

    @Test
    void aFrozenAccount_isRefusedAsUnavailable() {
        ada.setStatus(AccountStatus.FROZEN);

        assertThat(catchThrowableOfType(BusinessException.class,
                () -> world.service.authenticateByThirdParty(100L, LoginMethod.GOOGLE)).getErrorCode())
                .isEqualTo(SessionErrorCodes.ORG_UNAVAILABLE);
    }
}
