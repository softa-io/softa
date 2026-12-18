package io.softa.starter.user.service.impl;

import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;

import io.softa.framework.base.security.HashUtils;
import io.softa.framework.base.utils.RandomUtils;
import io.softa.framework.orm.service.CacheService;
import io.softa.starter.user.constant.AccountErrorCodes;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.util.LoginIdentifiers;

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
 *
 * <p>It also names the address the code went to, as a digest. Until somebody joins, HR may correct the
 * account's mobile or email — after a code sent to the wrong one was already passed. A proof that named
 * only the channel would then vouch for the corrected address: whoever held the wrong number would join
 * the account, and their session would count the right number as theirs, opening its accounts in every
 * other tenant. The join is refused unless the address proven is the account's now.
 */
@Component
@RequiredArgsConstructor
public class JoinProofGuard {

    /** Same entropy as the invitation token; it stands in for the code that was just passed. */
    private static final int PROOF_BYTES = 32;
    private static final int PROOF_TTL_SECONDS = 15 * 60;
    /** One wording for a missing, an expired and another invitation's proof alike. */
    static final String REFUSAL = "Verify the code sent to your contact first.";
    /** The account's mobile or email was changed after the code to the old one was passed. */
    static final String ADDRESS_CHANGED = "This invitation's mobile or email has changed since you verified it. "
            + "Reload the page and verify the code sent to it now.";

    private final CacheService cacheService;

    private static String key(String proof) {
        return "join:proof:" + HashUtils.sha256Hex(proof);
    }

    private static String channelKey(String proof) {
        return "join:proof-channel:" + HashUtils.sha256Hex(proof);
    }

    private static String addressKey(String proof) {
        return "join:proof-address:" + HashUtils.sha256Hex(proof);
    }

    /** An address as the proof keeps it: one spelling, hashed. Null for none. */
    private static String digest(String address) {
        String normalized = LoginIdentifiers.normalize(address);
        return normalized == null ? null : HashUtils.sha256Hex(normalized);
    }

    /**
     * Mint a proof for an invitation whose code just passed.
     *
     * @param channel {@code mobile} or {@code email}: which of the invitation's contacts was proven.
     *                The session the join opens is a session of that identifier.
     * @param address the mobile or email the code was sent to and passed for
     */
    public String mint(String rawToken, String channel, String address) {
        String proof = RandomUtils.randomString(PROOF_BYTES);
        cacheService.save(key(proof), HashUtils.sha256Hex(rawToken), PROOF_TTL_SECONDS);
        cacheService.save(channelKey(proof), channel, PROOF_TTL_SECONDS);
        cacheService.save(addressKey(proof), digest(address), PROOF_TTL_SECONDS);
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

    /**
     * Refuse unless the proof was minted for this invitation, is still live, and proved the address the
     * account holds now on the channel it was earned through.
     */
    public void require(String proof, String rawToken, UserAccount account) {
        String channel = this.channelOf(proof, rawToken);
        if (channel == null) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.JOIN_NEEDS_VERIFICATION, REFUSAL);
        }
        String now = digest("mobile".equals(channel) ? account.getMobile() : account.getEmail());
        if (now == null || !now.equals(cacheService.get(addressKey(proof)))) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.JOIN_NEEDS_VERIFICATION, ADDRESS_CHANGED);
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
            cacheService.clear(addressKey(proof));
        }
    }
}
