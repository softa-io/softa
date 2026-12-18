package io.softa.starter.user.service.impl;

import io.softa.starter.user.constant.AccountErrorCodes;
import io.softa.starter.user.entity.UserIdentity;
import io.softa.starter.user.enums.LoginEvent;
import io.softa.starter.user.service.UserIdentityService;

/**
 * The current password asked for by a signed-in person — to change it, or to prove it is them
 * before a sensitive change — checked on the same terms as signing in.
 *
 * <p>Same lock, same counter: refused while the password is locked, a wrong one counts toward the
 * lock, a right one clears the count. A check of its own would be a second door onto the same
 * password with no limit on it — someone holding a signed-in session could guess the password
 * there without end, and the lock that stops them at the login screen would never trip.
 */
final class CurrentPasswordCheck {

    private CurrentPasswordCheck() {
    }

    /**
     * <p>A lock it brings on is the person's, not this company's: the password is shared by every company they
     * work in, and signing in is refused at all of them. So it is recorded as a lock at the sign-in screen is, to
     * each of those companies, not only to the one the session is in.
     *
     * @param refusal what a wrong password is told; the attempts-left warning is appended to it
     */
    static void require(UserIdentityService identityService, LoginHistoryRecorder history,
                        UserIdentity identity, String password, String refusal) {
        // Lock checked BEFORE the password, so "locked" versus "incorrect" cannot confirm a guess.
        if (identityService.isPasswordLocked(identity)) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_LOCKED, LoginServiceImpl.lockedMessage());
        }
        if (!identityService.matchesPassword(identity, password)) {
            long failures = identityService.recordPasswordFailure(identity);
            if (failures >= UserIdentityService.FAILURES_BEFORE_LOCK) {
                history.record(LoginEvent.LOCKED, identity.getProfileId(), null, null, null, null, null);
                throw AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_LOCKED, LoginServiceImpl.lockedMessage());
            }
            throw LoginServiceImpl.wrongPassword(refusal, failures);
        }
        identityService.clearPasswordFailures(identity.getId());
    }
}
