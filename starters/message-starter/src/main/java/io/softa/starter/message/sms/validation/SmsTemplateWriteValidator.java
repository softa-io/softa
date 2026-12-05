package io.softa.starter.message.sms.validation;

import java.io.Serializable;
import java.util.List;
import java.util.Set;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import io.softa.framework.base.context.ContextUtils;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.service.validation.ModelWriteValidator;
import io.softa.framework.orm.service.validation.WriteContext;
import io.softa.starter.message.sms.entity.SmsTemplate;
import io.softa.starter.message.sms.service.SmsTemplateService;
import io.softa.starter.message.template.VariableSetRules;
import io.softa.starter.message.template.TemplateUsage;
import io.softa.starter.referencedata.service.CountryRegionService;

/**
 * An SMS template that names the set of template variables it is written against
 * ({@code variableSetName}) may only use the variables that set has — on every write path: the
 * template page, import, seed loading, a direct service call. A name the set does not have would be
 * sent to the person as the literal {@code {{ name }}}.
 *
 * <p>Checked on create, and on an update that touches the set or the content. A template that names
 * no set is not checked. The same rule as a mail template's ({@link VariableSetRules}), and like
 * it the set is fixed once saved; an SMS has no control flow, so there is nothing else to check.
 *
 * <p>A row is one country's version of a template, and two more rules follow from that:
 * <ul>
 *   <li>its country must be one the country table knows — {@code regionCode} is a relation onto the
 *       code-as-id {@code CountryRegion}, which renders the picker but does not make the database refuse
 *       a code that is not there;</li>
 *   <li>the rows of one code that name a set name the same one: a caller passes one set of variables
 *       for a code, whatever the country, so a row written against another set would go out with its
 *       {@code {{ names }}} unfilled. A row naming no set yet is not held to it, so a set can still be
 *       added row by row (a seed loads one row at a time).</li>
 * </ul>
 */
@Component
@Order(150)
public class SmsTemplateWriteValidator implements ModelWriteValidator {

    static final String MODEL = "SmsTemplate";
    static final String CODE = "code";
    static final String REGION_CODE = "regionCode";
    static final String VARIABLE_SET_NAME = "variableSetName";
    static final String CONTENT = "content";

    private static final Set<String> CHECKED = Set.of(VARIABLE_SET_NAME, CONTENT);

    private final VariableSetRules variableSetRules;

    private final CountryRegionService countryRegionService;

    private final SmsTemplateService templateService;

    public SmsTemplateWriteValidator(VariableSetRules variableSetRules, CountryRegionService countryRegionService,
                                     SmsTemplateService templateService) {
        this.variableSetRules = variableSetRules;
        this.countryRegionService = countryRegionService;
        this.templateService = templateService;
    }

    @Override
    public boolean supports(String modelName) {
        return MODEL.equals(modelName);
    }

    @Override
    public void validateCreate(WriteContext ctx) {
        check(ctx);
        checkRegionCode(ctx);
        checkSameSetAcrossCountries(ctx);
    }

    @Override
    public void validateUpdate(WriteContext ctx) {
        if (ctx.patch().containsKey(VARIABLE_SET_NAME)) {
            VariableSetRules.changedSetProblem(ctx.originalRow(), ctx.patch().get(VARIABLE_SET_NAME))
                    .ifPresent(problem -> ctx.reject(VARIABLE_SET_NAME, problem));
        }
        if (ctx.patch().keySet().stream().anyMatch(CHECKED::contains)) {
            check(ctx);
        }
        if (ctx.patch().containsKey(REGION_CODE)) {
            checkRegionCode(ctx);
        }
        if (ctx.patch().containsKey(CODE) || ctx.patch().containsKey(VARIABLE_SET_NAME)) {
            checkSameSetAcrossCountries(ctx);
        }
    }

    private void checkRegionCode(WriteContext ctx) {
        // A missing value is the required check's to report; this rule is about a value that is there.
        if (!(ctx.row().get(REGION_CODE) instanceof String code) || code.isBlank()) {
            return;
        }
        if (countryRegionService.findByCode(code.trim()).isEmpty()) {
            ctx.reject(REGION_CODE, "Unknown country/region code " + code.trim()
                    + ". Load the country/region reference data first.");
        }
    }

    private void checkSameSetAcrossCountries(WriteContext ctx) {
        String set = text(ctx.row().get(VARIABLE_SET_NAME));
        String code = text(ctx.row().get(CODE));
        if (set == null || code == null) {
            return;
        }
        Filters sameCode = new Filters().eq(SmsTemplate::getCode, code);
        Serializable id = ctx.id();
        if (id != null) {
            sameCode.ne(SmsTemplate::getId, id);
        }
        // Platform configuration, read whoever writes the row (a seed load runs as the platform).
        List<SmsTemplate> others = ContextUtils.withoutPermissionChecks(() -> templateService.searchList(sameCode));
        others.stream()
                .filter(other -> text(other.getVariableSetName()) != null && !set.equals(text(other.getVariableSetName())))
                .findFirst()
                .ifPresent(other -> ctx.reject(VARIABLE_SET_NAME, "Template '" + code + "' is written against "
                        + "the template variables '" + text(other.getVariableSetName()) + "' in its "
                        + other.getRegionCode() + " row: every country's row of a template takes the same "
                        + "variables, because the sender passes one set for the code."));
    }

    private static String text(Object value) {
        return value == null || value.toString().isBlank() ? null : value.toString().trim();
    }

    private void check(WriteContext ctx) {
        Object variableSetName = ctx.row().get(VARIABLE_SET_NAME);
        Object content = ctx.row().get(CONTENT);
        TemplateUsage usage = TemplateUsage.ofText(content == null ? null : content.toString());
        for (String problem : variableSetRules.problems(variableSetName == null ? null : variableSetName.toString(), usage)) {
            ctx.reject(VARIABLE_SET_NAME, problem);
        }
    }
}
