package io.softa.starter.user.dto;

/**
 * The outcome of verifying a join code: the invitation's own mobile or email is in the caller's
 * hands. Nothing about who they are elsewhere is looked up — the account they are joining is the
 * invitation's, and that is all a join concerns.
 *
 * @param proof single-use; {@code confirmJoin} accepts the invitation only with it
 */
public record JoinVerification(String proof) {
}
