package io.softa.starter.user.service.impl;

import org.junit.jupiter.api.Test;

import io.softa.framework.base.exception.BusinessException;
import io.softa.starter.message.service.MessageService;
import io.softa.starter.user.constant.AccountErrorCodes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A code is not texted into a country nothing routes to: the step says so, with a code of its own and
 * the dial code, so every screen can offer the way out that fits it.
 */
class SmsCodeRouteTest {

    private final MessageService messages = mock(MessageService.class);

    @Test
    void aNumberOfARoutedCountryPasses() {
        when(messages.canSendSms(eq("+6591234567"), anyString())).thenReturn(true);

        assertThatCode(() -> SmsCodeRoute.require(messages, "+65 9123 4567")).doesNotThrowAnyException();
        assertThat(SmsCodeRoute.reaches(messages, "+65 9123 4567")).isTrue();
    }

    @Test
    void aNumberOfACountryWithNoRoute_isRefusedWithItsOwnCodeAndTheDialCode() {
        when(messages.canSendSms(eq("+60123456789"), anyString())).thenReturn(false);

        Throwable refusal = catchThrowable(() -> SmsCodeRoute.require(messages, "+60123456789"));

        assertThat(refusal).isInstanceOf(BusinessException.class).hasMessageContaining("+60");
        assertThat(((BusinessException) refusal).getErrorCode()).isEqualTo(AccountErrorCodes.SMS_UNAVAILABLE);
        assertThat(((BusinessException) refusal).getErrorDetails()).containsEntry("dialCode", "60");
        assertThat(SmsCodeRoute.reaches(messages, "+60123456789")).isFalse();
    }

    /** A routed country with no verification-code template is texted nothing: the code asks for that template. */
    @Test
    void aCodeIsAskedOfTheCountrysOwnVerificationTemplate() {
        when(messages.canSendSms("+8613800138000", "user.verification-code")).thenReturn(false);
        when(messages.canSendSms("+6591234567", "user.verification-code")).thenReturn(true);

        assertThat(SmsCodeRoute.reaches(messages, "+8613800138000")).isFalse();
        assertThat(SmsCodeRoute.reaches(messages, "+6591234567")).isTrue();
        verify(messages, never()).canSendSms(anyString());
    }

    @Test
    void whetherATextCarriesAVariable_isAskedOfAWellFormedNumber() {
        when(messages.smsCarries("+6591234567", "user.invitation", "link")).thenReturn(true);

        assertThat(SmsCodeRoute.carries(messages, "+65 9123 4567", "user.invitation", "link")).isTrue();
        assertThat(SmsCodeRoute.carries(messages, "+60123456789", "user.invitation", "link")).isFalse();
        assertThat(SmsCodeRoute.carries(messages, "12345", "user.invitation", "link")).isFalse();
        assertThat(SmsCodeRoute.dialCodeOf("+60123456789")).isEqualTo("60");
        assertThat(SmsCodeRoute.dialCodeOf("12345")).isEmpty();
    }

    @Test
    void whatIsNotAWellFormedNumber_isNotRefusedHere_andReachesNothing() {
        // The step's own validation answers a malformed value; saying "+ numbers cannot be texted"
        // about it would be the wrong sentence.
        assertThatCode(() -> SmsCodeRoute.require(messages, "12345")).doesNotThrowAnyException();
        assertThatCode(() -> SmsCodeRoute.require(messages, null)).doesNotThrowAnyException();
        assertThat(SmsCodeRoute.reaches(messages, "12345")).isFalse();
        assertThat(SmsCodeRoute.reaches(messages, " ")).isFalse();
        verify(messages, never()).canSendSms(anyString(), anyString());
    }
}
