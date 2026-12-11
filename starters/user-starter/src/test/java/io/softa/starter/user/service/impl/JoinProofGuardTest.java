package io.softa.starter.user.service.impl;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.orm.service.CacheService;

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
 * invitation it was earned on, for the channel it was earned through, until it is spent.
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

    @Test
    void aProof_standsForTheInvitationAndChannelItWasEarnedOn() {
        String proof = guard.mint("link-a", "mobile");

        assertThatCode(() -> guard.require(proof, "link-a")).doesNotThrowAnyException();
        assertThat(guard.channelOf(proof, "link-a")).isEqualTo("mobile");
        // Neither the link nor the proof is kept as it was handed out.
        assertThat(stored.toString()).doesNotContain("link-a").doesNotContain(proof);
    }

    @Test
    void itSaysNothingAboutAnotherInvitation() {
        String proof = guard.mint("link-a", "email");

        assertThatThrownBy(() -> guard.require(proof, "link-b"))
                .isInstanceOf(BusinessException.class).hasMessage(JoinProofGuard.REFUSAL);
        assertThat(guard.channelOf(proof, "link-b")).isNull();
    }

    @Test
    void aMissingOrMadeUpProof_isRefusedInTheSameWords() {
        for (String proof : new String[] {null, " ", "made-up"}) {
            assertThatThrownBy(() -> guard.require(proof, "link-a")).hasMessage(JoinProofGuard.REFUSAL);
            assertThat(guard.channelOf(proof, "link-a")).isNull();
        }
    }

    @Test
    void onceSpent_itIsGone() {
        String proof = guard.mint("link-a", "mobile");

        guard.consume(proof);

        assertThatThrownBy(() -> guard.require(proof, "link-a")).hasMessage(JoinProofGuard.REFUSAL);
        assertThat(guard.channelOf(proof, "link-a")).isNull();
        assertThat(stored).isEmpty();
    }
}
