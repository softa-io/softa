package io.softa.starter.user.service.impl;

import org.apache.commons.lang3.StringUtils;

import io.softa.starter.user.constant.AccountErrorCodes;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserCredential;
import io.softa.starter.user.enums.LoginEvent;
import io.softa.starter.user.service.UserCredentialService;

/**
 * The current password asked for by a signed-in account's holder — to change it, or to prove it is
 * them before a sensitive change — checked on the same terms as signing in.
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
     * @param refusal what a wrong password is told; the attempts-left warning is appended to it
     */
    static void require(UserCredentialService credentialService, LoginHistoryRecorder history,
                        UserAccount account, String password, String refusal) {
        UserCredential credential = credentialService.findByAccount(account.getId())
                .filter(held -> StringUtils.isNotBlank(held.getPassword())).orElse(null);
        if (credential == null) {
            // Nothing to count against, and nothing a guess could learn: the account's own holder is asking.
            throw AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_INCORRECT, refusal);
        }
        // Lock checked BEFORE the password, so "locked" versus "incorrect" cannot confirm a guess.
        if (credentialService.isPasswordLocked(credential)) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_LOCKED,
                    LoginServiceImpl.lockedWhileSignedInMessage());
        }
        // Counted BEFORE the password is compared (see countPasswordAttempt): one past the budget, taken by
        // attempts in flight at the same moment, is refused as the lock refuses it, uncompared.
        long failures = credentialService.countPasswordAttempt(credential);
        if (failures > UserCredentialService.FAILURES_BEFORE_LOCK) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_LOCKED,
                    LoginServiceImpl.lockedWhileSignedInMessage());
        }
        if (!credentialService.matchesPassword(credential, password)) {
            if (failures >= UserCredentialService.FAILURES_BEFORE_LOCK) {
                credentialService.lockPassword(credential, failures);
                history.record(LoginEvent.LOCKED, account.getId(), account.getTenantId(), null, null, null);
                throw AccountErrorCodes.refusal(AccountErrorCodes.PASSWORD_LOCKED,
                        LoginServiceImpl.lockedWhileSignedInMessage());
            }
            throw LoginServiceImpl.wrongPassword(refusal, failures);
        }
        credentialService.clearPasswordFailures(account.getId());
    }
}
