package io.softa.starter.tenant.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TenantCodesTest {

    @Test
    void aTypedCodeIsTrimmedAndUpperCased() {
        assertThat(TenantCodes.normalize("  acme01 ")).isEqualTo("ACME01");
        assertThat(TenantCodes.normalize("ACME01")).isEqualTo("ACME01");
        assertThat(TenantCodes.normalize(null)).isNull();
        assertThat(TenantCodes.normalize("   ")).isNull();
    }

    @Test
    void aCodeIsThreeToTwentyLettersDigitsAndHyphens() {
        assertThat(TenantCodes.isWellFormed("ABC")).isTrue();
        assertThat(TenantCodes.isWellFormed("A".repeat(20))).isTrue();
        assertThat(TenantCodes.isWellFormed("2026CO")).isTrue();
        assertThat(TenantCodes.isWellFormed("QA-DEMO")).isTrue();

        assertThat(TenantCodes.isWellFormed("AB")).isFalse();
        assertThat(TenantCodes.isWellFormed("A".repeat(21))).isFalse();
        assertThat(TenantCodes.isWellFormed("ACME_CORP")).isFalse();
        assertThat(TenantCodes.isWellFormed("ACME CORP")).isFalse();
        assertThat(TenantCodes.isWellFormed("星辰科技")).isFalse();
        assertThat(TenantCodes.isWellFormed(null)).isFalse();
    }
}
