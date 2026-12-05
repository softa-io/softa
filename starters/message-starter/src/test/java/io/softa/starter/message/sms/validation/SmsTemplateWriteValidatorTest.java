package io.softa.starter.message.sms.validation;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.softa.framework.base.annotation.TemplateVariableSet;
import io.softa.framework.orm.enums.AccessType;
import io.softa.framework.orm.meta.TemplateVariableSetRegistry;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.service.validation.WriteContext;
import io.softa.starter.message.sms.entity.SmsTemplate;
import io.softa.starter.message.sms.service.SmsTemplateService;
import io.softa.starter.message.template.VariableSetRules;
import io.softa.starter.referencedata.entity.CountryRegion;
import io.softa.starter.referencedata.service.CountryRegionService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SmsTemplateWriteValidatorTest {

    @TemplateVariableSet(name = "test.sms-code")
    public record SmsCode(String code, int expiryMinutes) {
    }

    private SmsTemplateWriteValidator validator;
    private SmsTemplateService templates;

    @BeforeEach
    void setUp() {
        TemplateVariableSetRegistry.register(Set.of(SmsCode.class));
        CountryRegionService countries = mock(CountryRegionService.class);
        when(countries.findByCode(any())).thenReturn(Optional.empty());
        when(countries.findByCode("SG")).thenReturn(Optional.of(new CountryRegion()));
        when(countries.findByCode("MY")).thenReturn(Optional.of(new CountryRegion()));
        templates = mock(SmsTemplateService.class);
        validator = new SmsTemplateWriteValidator(new VariableSetRules(), countries, templates);
    }

    private static SmsTemplate stored(String regionCode, String variableSetName) {
        SmsTemplate template = new SmsTemplate();
        template.setCode("user.verification-code");
        template.setRegionCode(regionCode);
        template.setVariableSetName(variableSetName);
        return template;
    }

    @AfterEach
    void clear() {
        TemplateVariableSetRegistry.register(Set.of());
    }

    private static Map<String, Object> row(Object... keyValues) {
        Map<String, Object> row = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            row.put((String) keyValues[i], keyValues[i + 1]);
        }
        return row;
    }

    @Test
    void appliesToSmsTemplatesOnly() {
        assertThat(validator.supports("SmsTemplate")).isTrue();
        assertThat(validator.supports("MailTemplate")).isFalse();
    }

    @Test
    void contentUsingTheSetsVariablesPasses() {
        WriteContext ctx = WriteContext.of("SmsTemplate", AccessType.CREATE, row("code", "user.verification-code",
                "variableSetName", "test.sms-code", "content", "Code {{ code }}, valid {{expiryMinutes}} min."), null);
        validator.validateCreate(ctx);
        assertThat(ctx.hasErrors()).isFalse();
    }

    @Test
    void aVariableTheSetDoesNotHaveIsRefused() {
        WriteContext ctx = WriteContext.of("SmsTemplate", AccessType.CREATE, row("code", "user.verification-code",
                "variableSetName", "test.sms-code", "content", "Code {{ codee }}"), null);
        validator.validateCreate(ctx);
        assertThat(ctx.errors()).singleElement().satisfies(error -> {
            assertThat(error.field()).isEqualTo("variableSetName");
            assertThat(error.message()).contains("Unknown variable: codee");
        });
    }

    @Test
    void aTemplateWithoutASetIsNotChecked() {
        WriteContext ctx = WriteContext.of("SmsTemplate", AccessType.CREATE,
                row("code", "x", "content", "{{ anything }}"), null);
        validator.validateCreate(ctx);
        assertThat(ctx.hasErrors()).isFalse();
    }

    @Test
    void anUpdateIsCheckedOnlyWhenItTouchesTheSetOrTheContent() {
        Map<String, Object> stored = row("code", "x", "variableSetName", "test.sms-code", "content", "{{ gone }}",
                "name", "Old");
        Map<String, Object> renamed = new HashMap<>(stored);
        renamed.put("name", "New");
        WriteContext rename = WriteContext.of("SmsTemplate", AccessType.UPDATE, renamed, row("name", "New"), stored);
        validator.validateUpdate(rename);
        assertThat(rename.hasErrors()).isFalse();

        Map<String, Object> edited = new HashMap<>(stored);
        edited.put("content", "{{ gone }} again");
        WriteContext edit = WriteContext.of("SmsTemplate", AccessType.UPDATE, edited,
                row("content", "{{ gone }} again"), stored);
        validator.validateUpdate(edit);
        assertThat(edit.hasErrors()).isTrue();
    }

    // ---- one row per country ----

    @Test
    void aCountryTheCountryTableDoesNotKnowIsRefused() {
        WriteContext ctx = WriteContext.of("SmsTemplate", AccessType.CREATE,
                row("code", "x", "regionCode", "XX", "content", "hi"), null);
        validator.validateCreate(ctx);
        assertThat(ctx.errors()).singleElement().satisfies(error -> {
            assertThat(error.field()).isEqualTo("regionCode");
            assertThat(error.message()).contains("Unknown country/region code XX");
        });
    }

    @Test
    void anotherCountrysRowOfTheCodeWrittenAgainstAnotherSetIsRefused() {
        when(templates.searchList(any(Filters.class))).thenReturn(List.of(stored("SG", "test.other")));
        WriteContext ctx = WriteContext.of("SmsTemplate", AccessType.CREATE, row("code", "user.verification-code",
                "regionCode", "MY", "variableSetName", "test.sms-code", "content", "Code {{ code }}"), null);
        validator.validateCreate(ctx);
        assertThat(ctx.errors()).singleElement().satisfies(error -> {
            assertThat(error.field()).isEqualTo("variableSetName");
            assertThat(error.message()).contains("'test.other' in its SG row");
        });
    }

    @Test
    void theSameSetOrNoneOnTheOtherCountriesRowsPasses() {
        when(templates.searchList(any(Filters.class))).thenReturn(List.of(stored("SG", "test.sms-code"), stored("NZ", null)));
        WriteContext ctx = WriteContext.of("SmsTemplate", AccessType.CREATE, row("code", "user.verification-code",
                "regionCode", "MY", "variableSetName", "test.sms-code", "content", "Code {{ code }}"), null);
        validator.validateCreate(ctx);
        assertThat(ctx.hasErrors()).isFalse();
    }

    @Test
    void anUpdateOfTheContentOnlyDoesNotLookAtTheOtherCountries() {
        Map<String, Object> original = row("id", 1L, "code", "user.verification-code", "regionCode", "MY",
                "variableSetName", "test.sms-code", "content", "Code {{ code }}");
        Map<String, Object> patch = row("id", 1L, "content", "Your code {{ code }}");
        Map<String, Object> merged = new HashMap<>(original);
        merged.putAll(patch);
        WriteContext ctx = WriteContext.of("SmsTemplate", AccessType.UPDATE, merged, patch, original);
        validator.validateUpdate(ctx);
        assertThat(ctx.hasErrors()).isFalse();
        verify(templates, never()).searchList(any(Filters.class));
    }
}
