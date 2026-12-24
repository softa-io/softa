package io.softa.starter.user.service.impl;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.utils.PhoneUtils;
import io.softa.starter.message.service.MessageService;
import io.softa.starter.user.constant.AccountErrorCodes;

/**
 * Says so, before a verification code is texted, when the number's country cannot be texted one — no
 * SMS route, or no verification-code template of its own — instead of leaving the person waiting for a
 * code that never comes.
 *
 * <p>Two limits keep this from telling anyone anything about an account, and every caller keeps them:
 * <ul>
 *   <li><b>The number's country only.</b> The answer is the same for every number of a country,
 *       anybody's or nobody's.</li>
 *   <li><b>Before anyone is looked up, and before the send is counted.</b> Asked after the lookup it
 *       would be reached only for a number that is somebody's, and that difference is the oracle the
 *       sign-in entry points are built not to be.</li>
 * </ul>
 * Only "cannot be texted a code" is said. A quota that ran out or a send that failed happens after an account was
 * found, and stays unsaid.
 */
final class SmsCodeRoute {

    /** The text a code goes out in. A country is sent its own template of it, or no code at all. */
    static final String TEMPLATE_CODE = "user.verification-code";

    private SmsCodeRoute() {
    }

    /**
     * Refuse with {@link AccountErrorCodes#SMS_UNAVAILABLE} when {@code mobile} is a well-formed number
     * of a country a code cannot be texted to. A value that is not a well-formed number is not this check's to
     * refuse: the step's own validation answers it, as before.
     */
    static void require(MessageService messageService, String mobile) {
        String number = wellFormed(mobile);
        if (number != null && !messageService.canSendSms(number, TEMPLATE_CODE)) {
            String dialCode = PhoneUtils.split(number).map(PhoneUtils.Parts::countryCode).orElse("");
            throw (BusinessException) new BusinessException(
                    "Verification codes cannot be texted to +{0} numbers yet.", dialCode)
                    .withErrorCode(AccountErrorCodes.SMS_UNAVAILABLE)
                    .withErrorDetail("dialCode", dialCode);
        }
    }

    /**
     * Whether a code can be texted to {@code mobile}: a well-formed number of a routed country that has
     * a verification-code template.
     */
    static boolean reaches(MessageService messageService, String mobile) {
        String number = wellFormed(mobile);
        return number != null && messageService.canSendSms(number, TEMPLATE_CODE);
    }

    /**
     * Whether the template {@code templateCode}, texted to {@code mobile}, carries {@code variable}: a
     * well-formed number of a routed country whose own template of that code has the placeholder.
     */
    static boolean carries(MessageService messageService, String mobile, String templateCode, String variable) {
        String number = wellFormed(mobile);
        return number != null && messageService.smsCarries(number, templateCode, variable);
    }

    /** The dial code of {@code mobile}, digits only; empty when it is not a well-formed number. */
    static String dialCodeOf(String mobile) {
        String number = wellFormed(mobile);
        return number == null ? "" : PhoneUtils.split(number).map(PhoneUtils.Parts::countryCode).orElse("");
    }

    private static String wellFormed(String mobile) {
        if (mobile == null || mobile.isBlank()) {
            return null;
        }
        try {
            return PhoneUtils.toE164(mobile);
        } catch (BusinessException e) {
            return null;
        }
    }
}
