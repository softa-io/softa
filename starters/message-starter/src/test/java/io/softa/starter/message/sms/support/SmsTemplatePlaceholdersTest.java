package io.softa.starter.message.sms.support;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** What a template's text carries is read off its placeholders: each name once, in order. */
class SmsTemplatePlaceholdersTest {

    @Test
    void theNamesInsideThePlaceholders_eachOnce_inTheOrderTheyAppear() {
        assertEquals(List.of("companyName", "link", "expiryDays"), SmsTemplatePlaceholders.of(
                "{{companyName}} has invited you: {{ link }} within {{expiryDays}} days. {{companyName}}"));
    }

    @Test
    void aTextWithNoPlaceholder_carriesNothing() {
        assertEquals(List.of(), SmsTemplatePlaceholders.of("Check your email to accept."));
        assertEquals(List.of(), SmsTemplatePlaceholders.of(""));
        assertEquals(List.of(), SmsTemplatePlaceholders.of(null));
    }

    /** A word that merely reads "link", or braces that are not a placeholder, is not the variable. */
    @Test
    void onlyAPlaceholderCounts() {
        assertEquals(List.of(), SmsTemplatePlaceholders.of("Ask your administrator for the link. {link} {{ }}"));
        assertEquals(List.of("signingLink"), SmsTemplatePlaceholders.of("Sign here: {{signingLink}}"));
    }
}
