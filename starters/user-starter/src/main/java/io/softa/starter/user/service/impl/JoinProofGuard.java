package io.softa.starter.user.service.impl;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.security.HashUtils;
import io.softa.framework.base.utils.RandomUtils;
import io.softa.framework.orm.service.CacheService;

/**
 * The proof that a /join caller passed the verification code, carried to the anonymous step that
 * follows it.
 *
 * <p>POST /login/confirmJoin has no session. The invitation token alone must not be enough to
 * accept it: the link lands in a mailbox, and whoever reads that mailbox would activate the account
 * and be signed in to it without ever holding the invitation's mobile or email. verifyJoinCode mints
 * the proof only once a code actually passed, and confirmJoin refuses without one naming THIS
 * invitation.
 *
 * <p>Stored hashed, keyed by its own digest, the way the invitation token is: a cache dump then
 * yields nothing replayable. The value names the invitation by its token hash, so a proof minted
 * for one link cannot be spent on another. It lives 15 minutes — long enough to read the page and
 * press Join, short enough that an abandoned tab is not a standing credential — and confirmJoin
 * consumes it on success so the completed flow leaves nothing behind.
 */
@Component
@RequiredArgsConstructor
public class JoinProofGuard {

    /** Same entropy as the invitation token; it stands in for the code that was just passed. */
    private static final int PROOF_BYTES = 32;
    private static final int PROOF_TTL_SECONDS = 15 * 60;
    /** One wording for a missing, an expired and another invitation's proof alike. */
    static final String REFUSAL = "Verify the code sent to your contact first.";

    private final CacheService cacheService;

    private static String key(String proof) {
        return "join:proof:" + HashUtils.sha256Hex(proof);
    }

    private static String channelKey(String proof) {
        return "join:proof-channel:" + HashUtils.sha256Hex(proof);
    }

    /**
     * Mint a proof for an invitation whose code just passed.
     *
     * @param channel {@code mobile} or {@code email}: which of the invitation's contacts was proven.
     *                The session the join opens is a session of that identifier.
     */
    public String mint(String rawToken, String channel) {
        String proof = RandomUtils.randomString(PROOF_BYTES);
        cacheService.save(key(proof), HashUtils.sha256Hex(rawToken), PROOF_TTL_SECONDS);
        cacheService.save(channelKey(proof), channel, PROOF_TTL_SECONDS);
        return proof;
    }

    /**
     * The channel a proof was earned through — for this invitation. Null when the proof is unknown,
     * has expired, or was minted for another invitation: a proof says nothing about a link it was
     * not earned on.
     */
    public String channelOf(String proof, String rawToken) {
        return this.mintedFor(proof, rawToken) ? cacheService.get(channelKey(proof)) : null;
    }

    /** Refuse unless the proof was minted for this invitation and is still live. */
    public void require(String proof, String rawToken) {
        if (!this.mintedFor(proof, rawToken)) {
            throw new BusinessException(REFUSAL);
        }
    }

    private boolean mintedFor(String proof, String rawToken) {
        String held = StringUtils.isBlank(proof) || StringUtils.isBlank(rawToken)
                ? null : cacheService.get(key(proof));
        return held != null && held.equals(HashUtils.sha256Hex(rawToken));
    }

    /** Spend the proof: the join it authorized is done. */
    public void consume(String proof) {
        if (StringUtils.isNotBlank(proof)) {
            cacheService.clear(key(proof));
            cacheService.clear(channelKey(proof));
        }
    }
}
