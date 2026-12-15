package io.softa.starter.tenant.validation;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.softa.framework.orm.enums.AccessType;
import io.softa.framework.orm.service.validation.WriteContext;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A tenant code is stored upper case however it is written — people type it to sign in, and the lookup
 * upper-cases what they typed. The validator runs at the write root, so the list update, the import and
 * a direct service call store it the same way the Tenant Info form does.
 */
class TenantCodeWriteValidatorTest {

    private final TenantCodeWriteValidator validator = new TenantCodeWriteValidator();

    @Test
    void onlyTenantInfo() {
        assertThat(validator.supports("TenantInfo")).isTrue();
        assertThat(validator.supports("Company")).isFalse();
    }

    @Test
    void aCreatedCodeIsStoredTrimmedAndUpperCase() {
        Map<String, Object> row = new HashMap<>(Map.of("code", " acme-01 ", "name", "Acme"));
        validator.validateCreate(WriteContext.of("TenantInfo", AccessType.CREATE, row, null));
        assertThat(row).containsEntry("code", "ACME-01").containsEntry("name", "Acme");
    }

    @Test
    void anUpdatedCodeIsStoredUpperCase_whateverPathSentIt() {
        Map<String, Object> stored = Map.of("id", 7L, "code", "OLD");
        Map<String, Object> patch = new HashMap<>(Map.of("id", 7L, "code", "Acme01"));
        Map<String, Object> merged = new HashMap<>(stored);
        merged.putAll(patch);
        validator.validateUpdate(WriteContext.of("TenantInfo", AccessType.UPDATE, merged, patch, stored));
        assertThat(patch).containsEntry("code", "ACME01");
        assertThat(merged).containsEntry("code", "ACME01");
    }

    @Test
    void anUpdateWithoutACode_aCodeAlreadyUpperCase_andABlankOneAreLeftAlone() {
        Map<String, Object> noCode = new HashMap<>(Map.of("id", 7L, "name", "Acme"));
        validator.validateUpdate(WriteContext.of("TenantInfo", AccessType.UPDATE, noCode, Map.of("id", 7L, "code", "ACME")));
        assertThat(noCode).doesNotContainKey("code");

        Map<String, Object> upper = new HashMap<>(Map.of("code", "ACME"));
        validator.validateCreate(WriteContext.of("TenantInfo", AccessType.CREATE, upper, null));
        assertThat(upper).containsEntry("code", "ACME");

        // Blank is the required check's to refuse, not something to rewrite.
        Map<String, Object> blank = new HashMap<>(Map.of("code", "  "));
        validator.validateCreate(WriteContext.of("TenantInfo", AccessType.CREATE, blank, null));
        assertThat(blank).containsEntry("code", "  ");
    }
}
