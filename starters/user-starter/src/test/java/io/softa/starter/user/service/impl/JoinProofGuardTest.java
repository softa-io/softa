package io.softa.starter.user.service.impl;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.orm.service.CacheService;
import io.softa.starter.user.constant.AccountErrorCodes;
import io.softa.starter.user.entity.UserAccount;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The proof that an invitation's own mobile or email is in the caller's hands: good for the
 * invitation it was earned on, for the channel it was earned through and the address the code went to,
 * until it is spent.
 */
class JoinProofGuardTest {

    private final Map<String, Object> stored = new HashMap<>();
    private final CacheService cache = mock(CacheService.class);
    private final JoinProofGuard guard = new JoinProofGuard(cache);

    JoinProofGuardTest() {
        doAnswer(inv -> stored.put(inv.getArgument(0), inv.getArgument(1))).when(cache).save(anyString(), any(), anyInt());
        when(cache.get(anyString())).thenAnswer(inv -> (String) stored.get(inv.<String>getArgument(0)));
        doAnswer(inv -> stored.remove(inv.<String>getArgument(0))).when(cache).clear(anyString());
    }

    private static UserAccount holding(String mobile, String email) {
        UserAccount account = new UserAccount();
        account.setMobile(mobile);
        account.setEmail(email);
        return account;
    }

    @Test
    void aProof_standsForTheInvitationChannelAndAddressItWasEarnedOn() {
        String proof = guard.mint("link-a", "mobile", "+65 9123 4567");

        assertThatCode(() -> guard.require(proof, "link-a", holding("+6591234567", null))).doesNotThrowAnyException();
        assertThat(guard.channelOf(proof, "link-a")).isEqualTo("mobile");
        // Neither the link, the proof nor the address is kept as it was handed out.
        assertThat(stored.toString()).doesNotContain("link-a").doesNotContain(proof).doesNotContain("91234567");
    }

    @Test
    void itSaysNothingAboutAnotherInvitation() {
        String proof = guard.mint("link-a", "email", "ada@acme.com");

        assertThatThrownBy(() -> guard.require(proof, "link-b", holding(null, "ada@acme.com")))
                .isInstanceOf(BusinessException.class).hasMessage(JoinProofGuard.REFUSAL)
                // The code the join page reads to go back to its code step, rather than the sentence.
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(AccountErrorCodes.JOIN_NEEDS_VERIFICATION);
        assertThat(guard.channelOf(proof, "link-b")).isNull();
    }

    @Test
    void anAddressCorrectedAfterTheCodePassed_isNotVouchedFor() {
        // HR invited a wrong number, its holder passed the code, then HR put the employee's number on the
        // account: the proof is for the wrong number, not the corrected one.
        String proof = guard.mint("link-a", "mobile", "+6590000001");

        assertThatThrownBy(() -> guard.require(proof, "link-a", holding("+6591234567", null)))
                .isInstanceOf(BusinessException.class).hasMessage(JoinProofGuard.ADDRESS_CHANGED);
        assertThatThrownBy(() -> guard.require(proof, "link-a", holding(null, "ada@acme.com")))
                .hasMessage(JoinProofGuard.ADDRESS_CHANGED);
    }

    @Test
    void anEmail_isTheSameAddressInAnyCase() {
        String proof = guard.mint("link-a", "email", "ada@acme.com");

        assertThatCode(() -> guard.require(proof, "link-a", holding(null, "Ada@Acme.com"))).doesNotThrowAnyException();
    }

    @Test
    void aMissingOrMadeUpProof_isRefusedInTheSameWords() {
        for (String proof : new String[] {null, " ", "made-up"}) {
            assertThatThrownBy(() -> guard.require(proof, "link-a", holding("+6591234567", null)))
                    .hasMessage(JoinProofGuard.REFUSAL);
            assertThat(guard.channelOf(proof, "link-a")).isNull();
        }
    }

    @Test
    void onceSpent_itIsGone() {
        String proof = guard.mint("link-a", "mobile", "+6591234567");

        guard.consume(proof);

        assertThatThrownBy(() -> guard.require(proof, "link-a", holding("+6591234567", null)))
                .hasMessage(JoinProofGuard.REFUSAL);
        assertThat(guard.channelOf(proof, "link-a")).isNull();
        assertThat(stored).isEmpty();
    }
}
