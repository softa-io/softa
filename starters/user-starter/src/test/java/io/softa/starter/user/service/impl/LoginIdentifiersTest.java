package io.softa.starter.user.service.impl;

import org.junit.jupiter.api.Test;

import io.softa.starter.user.util.LoginIdentifiers;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * One spelling for a mobile or an email, wherever it is stored, looked up or hashed.
 *
 * <p>What is typed at sign-in, what an account stores and what the attempt counters hash have to be
 * the same string, or an identifier cannot be found by a spelling of itself — and where the three
 * disagreed, the disagreement was an existence oracle at the login form (see
 * {@link PasswordLoginTest}).
 */
class LoginIdentifiersTest {

    @Test
    void normalisation_trimsAndLowercases_andLeavesADialCodeMobileAlone() {
        assertThat(LoginIdentifiers.normalize("  NOBODY@Acme.com ")).isEqualTo("nobody@acme.com");
        assertThat(LoginIdentifiers.normalize(" +6591234567 ")).isEqualTo("+6591234567");
        assertThat(LoginIdentifiers.normalize("   ")).isNull();
        assertThat(LoginIdentifiers.normalize(null)).isNull();
    }

    @Test
    void aMobileTypedWithSeparators_isTheSameIdentifierAsTheBareNumber() {
        // "+65 9123-4567" is how a person types the number; "+6591234567" is how the identity was
        // seeded. One number, and a code sent to either must find the same identity.
        assertThat(LoginIdentifiers.normalize("+65 9123-4567")).isEqualTo("+6591234567");
        assertThat(LoginIdentifiers.normalize("+65\u00A09123\u00A04567")).isEqualTo("+6591234567");
        assertThat(LoginIdentifiers.normalize("9123 4567")).isEqualTo("91234567");
        // An email's internal space is not a separator: it names a different mailbox.
        assertThat(LoginIdentifiers.normalize("ada smith@acme.com")).isEqualTo("ada smith@acme.com");
    }

    @Test
    void loginSpellings_areTheCanonicalFormAndTheTypedOne_forAMobileOnly() {
        assertThat(LoginIdentifiers.loginSpellings("+65 9123-4567"))
                .containsExactly("+6591234567", "+65 9123-4567");
        assertThat(LoginIdentifiers.loginSpellings(" +6591234567 ")).containsExactly("+6591234567");
        // Nothing inside an email was ever folded, so it has exactly one stored spelling.
        assertThat(LoginIdentifiers.loginSpellings(" ALICE@acme.com")).containsExactly("alice@acme.com");
        assertThat(LoginIdentifiers.loginSpellings("  ")).isEmpty();
        assertThat(LoginIdentifiers.workContactSpellings(" +65 9123-4567 "))
                .containsExactly("+6591234567", "+65 9123-4567");
        assertThat(LoginIdentifiers.workContactSpellings(" Ada@Acme.com ")).containsExactly("Ada@Acme.com");
    }

    @Test
    void aMobileTypedWithItsTrunkPrefix_isTheSameIdentifierAsTheStandardNumber() {
        // A New Zealander types 021 after +64, as they write it at home; the stored number has no 0.
        assertThat(LoginIdentifiers.normalize("+64 021 123 4678")).isEqualTo("+64211234678");
        assertThat(LoginIdentifiers.normalize("+64211234678")).isEqualTo("+64211234678");
        // Looked up as the standard number first; a row stored with the 0, before numbers had one spelling, is
        // still found by typing it as stored.
        assertThat(LoginIdentifiers.loginSpellings("+64 021 123 4678"))
                .containsExactly("+64211234678", "+640211234678", "+64 021 123 4678");
        assertThat(LoginIdentifiers.workContactSpellings("+640211234678"))
                .containsExactly("+64211234678", "+640211234678");
    }

    @Test
    void theStandardNumber_alsoFindsARowStillStoredWithTheTrunkPrefix() {
        // Typed without the 0, a row written before the one-spelling rule ("+640211234678") is asked for too, so
        // sign-in finds it and a claim or a work contact on the same number sees it as taken.
        assertThat(LoginIdentifiers.loginSpellings("+64211234678")).containsExactly("+64211234678", "+640211234678");
        assertThat(LoginIdentifiers.workContactSpellings("+64 21 123 4678"))
                .containsExactly("+64211234678", "+640211234678", "+64 21 123 4678");
        // No trunk prefix in Singapore: nothing extra to ask for.
        assertThat(LoginIdentifiers.loginSpellings("+6591234567")).containsExactly("+6591234567");
    }
}
