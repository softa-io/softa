package io.softa.starter.file.controller;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import org.springframework.util.CollectionUtils;

import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.utils.Assert;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.Page;
import io.softa.framework.orm.enums.ConvertType;
import io.softa.framework.orm.service.ModelService;
import io.softa.framework.orm.service.PermissionService;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.dto.FileInfo;
import io.softa.framework.web.controller.EntityController;
import io.softa.framework.web.dto.CountParams;
import io.softa.framework.web.dto.CountResult;
import io.softa.framework.web.dto.QueryParams;
import io.softa.framework.web.dto.SearchListParams;
import io.softa.framework.web.dto.SearchNameParams;
import io.softa.framework.web.response.ApiResponse;
import io.softa.framework.orm.annotation.DataMask;
import io.softa.starter.file.entity.ImportTemplate;
import io.softa.starter.file.entity.ImportTemplateField;
import io.softa.starter.file.excel.imports.ImportFieldAccess;
import io.softa.starter.file.excel.imports.ImportRowProcessors;
import io.softa.starter.file.excel.imports.ImportSettings;
import io.softa.starter.file.support.ImportExportSwitch;
import io.softa.starter.file.support.ImportTemplateCountryScope;
import io.softa.starter.file.support.ImportTemplateDisplayOrder;
import io.softa.starter.file.support.TemplateScope;
import io.softa.starter.file.service.ImportService;
import io.softa.starter.file.service.ImportTemplateService;

/**
 * ImportTemplateController
 */
@Tag(name = "Import Template")
@RestController
@RequestMapping("/ImportTemplate")
public class ImportTemplateController extends EntityController<ImportTemplateService, ImportTemplate, Long> {

    private static final String MODEL = ImportTemplate.class.getSimpleName();

    @Autowired
    private ImportService importService;

    @Autowired
    private ModelService<Long> modelService;

    @Autowired
    private ImportFieldAccess importFieldAccess;

    @Autowired
    private PermissionService permissionService;

    /** Empty until wired, so a controller built by hand answers as one with no processors. */
    @Autowired
    private ImportRowProcessors importRowProcessors = new ImportRowProcessors(List.of());

    /**
     * Typed shadow of the generic {@code /ImportTemplate/searchPage}, narrowed to the caller's
     * countries the same way {@link #listByModel} is.
     *
     * <p>The template list is a configuration screen, and a configuration screen shows what the caller
     * may configure: their own countries' templates plus the ones that apply everywhere. The model is
     * not on the country axis — a template with no country is the common case and must stay visible —
     * so the ORM's own narrowing leaves it alone, and the generic endpoint would list every country's
     * templates to everyone. Spring routes here over the templated {@code /{modelName}/searchPage}
     * because the literal path is more specific.
     */
    @Operation(summary = "searchPage", description = "Page of import templates, narrowed to the caller's countries "
            + "plus the templates that apply to every country.")
    @PostMapping("/searchPage")
    @DataMask
    public ApiResponse<Page<Map<String, Object>>> searchPage(@RequestBody(required = false) QueryParams queryParams) {
        if (queryParams == null) {
            queryParams = new QueryParams();
        }
        FlexQuery flexQuery = QueryParams.convertParamsToFlexQuery(queryParams);
        flexQuery.setFilters(withCountryScope(flexQuery.getFilters()));
        Page<Map<String, Object>> page = Page.of(queryParams.getPageNumber(), queryParams.getPageSize());
        return ApiResponse.success(modelService.searchPage(MODEL, flexQuery, page));
    }

    /** Typed shadow of the generic {@code /ImportTemplate/searchList} — same narrowing as {@link #searchPage}. */
    @Operation(summary = "searchList", description = "List of import templates, narrowed to the caller's countries "
            + "plus the templates that apply to every country.")
    @PostMapping("/searchList")
    @DataMask
    public ApiResponse<List<Map<String, Object>>> searchList(@RequestBody(required = false) SearchListParams searchListParams) {
        FlexQuery flexQuery = SearchListParams.convertParamsToFlexQuery(searchListParams);
        flexQuery.setFilters(withCountryScope(flexQuery.getFilters()));
        return ApiResponse.success(modelService.searchList(MODEL, flexQuery));
    }

    /**
     * Typed shadow of the generic {@code /ImportTemplate/searchName} — the reference picker behind a
     * "Template" filter or field (an import history row names its template). Same narrowing as the
     * list, so the picker offers only what the list shows.
     */
    @Operation(summary = "searchName", description = "Import templates by display name, narrowed to the caller's "
            + "countries plus the templates that apply to every country.")
    @PostMapping("/searchName")
    @DataMask
    public ApiResponse<List<Map<String, Object>>> searchName(@RequestBody(required = false) SearchNameParams searchNameParams) {
        SearchNameParams params = searchNameParams == null ? new SearchNameParams() : searchNameParams;
        FlexQuery flexQuery = params.toFlexQuery();
        flexQuery.setFilters(withCountryScope(flexQuery.getFilters()));
        return ApiResponse.success(modelService.searchName(MODEL, flexQuery, params.toPage()));
    }

    /** Typed shadow of the generic {@code /ImportTemplate/count} — the total a narrowed page reports. */
    @Operation(summary = "count", description = "Count of import templates, narrowed like the list.")
    @PostMapping("/count")
    @DataMask
    public ApiResponse<CountResult> count(@RequestBody(required = false) CountParams countParams) {
        if (countParams == null) {
            countParams = new CountParams();
        }
        ContextHolder.getContext().setEffectiveDate(countParams.getEffectiveDate());
        Filters filters = withCountryScope(countParams.getFilters());
        CountResult result = new CountResult();
        List<String> groupBy = countParams.getGroupBy();
        if (!CollectionUtils.isEmpty(groupBy)) {
            Assert.allNotBlank(groupBy, "`groupBy` cannot contain empty value: {0}", groupBy);
            FlexQuery flexQuery = new FlexQuery(filters, countParams.getOrders());
            flexQuery.setFields(new HashSet<>(groupBy));
            flexQuery.setGroupBy(groupBy);
            flexQuery.setConvertType(ConvertType.TYPE_CAST);
            result.setGroups(modelService.searchList(MODEL, flexQuery));
        } else {
            result.setTotal(modelService.count(MODEL, filters));
        }
        return ApiResponse.success(result);
    }

    /** The caller's filters AND the country scope; the filters alone when there is nothing to narrow by. */
    Filters withCountryScope(Filters filters) {
        return ImportTemplateCountryScope.withCountryScope(filters);
    }

    /**
     * The import rule and unique key every import of the model runs under, when an import row processor
     * fixes them; null when the template or the import wizard decides.
     *
     * <p>For the import dialog: a fixed rule and key are shown as set by the import instead of offered as
     * choices, so a file mapped by hand cannot be matched differently from one imported by template. The
     * answer is configuration, read by whoever may open the dialog, like the template list.
     *
     * @param modelName model name
     * @return the fixed settings, or null
     */
    @Operation(summary = "getImportSettings", description = "The import rule and unique key an import row "
            + "processor fixes for the model's imports; null when they are left to the template or the wizard.")
    @PostMapping(value = "/getImportSettings")
    public ApiResponse<ImportSettings> getImportSettings(@RequestParam String modelName) {
        return ApiResponse.success(importRowProcessors.settingsOf(modelName));
    }

    /**
     * List the import templates of the specified model the caller may use, in display order.
     *
     * <p>Narrowed to the caller's countries plus the templates with no country (see
     * {@link ImportTemplateCountryScope}), and ordered by {@code sequence} ascending — a template with
     * no sequence after those with one — then by id, so the order is the same on every database.
     *
     * <p>A template of a model the caller may not import is left out: the list holds the templates of
     * the model's child models too, whose import is a permission of its own, and downloading or
     * submitting such a template is refused.
     *
     * @param modelName model name
     * @return list of import templates
     */
    @Operation(summary="listByModel", description = "List the import templates of the specified model, "
            + "narrowed to the caller's countries plus the templates that apply to every country, "
            + "without those of a model the caller may not import, ordered by sequence (unset last), then id.")
    @PostMapping(value = "/listByModel")
    public ApiResponse<List<ImportTemplate>> listByModel(@RequestParam String modelName) {
        Set<String> modelNames = TemplateScope.of(modelName, this::standaloneModelNames);
        Filters filters = new Filters().in(ImportTemplate::getModelName, modelNames);
        Filters countryScope = countryScope();
        if (countryScope != null) {
            filters.and(countryScope);
        }
        FlexQuery flexQuery = new FlexQuery(filters).expandSubQuery(ImportTemplate::getImportFields);
        List<ImportTemplate> templates = importable(inDisplayOrder(service.searchList(flexQuery)));
        // First the rule the import will run under: which columns the caller may write depends on it.
        templates.forEach(importRowProcessors::applySettings);
        // The dialog shows required what the import will require.
        templates.forEach(importRowProcessors::markRequiredColumns);
        templates.forEach(this::withoutUnwritableFields);
        return ApiResponse.success(templates);
    }

    /**
     * The templates whose model the caller may import, by the checks the template's download and its
     * import make. Each model is asked once, however many templates it has.
     */
    private List<ImportTemplate> importable(List<ImportTemplate> templates) {
        Set<String> importableModels = templates.stream()
                .map(ImportTemplate::getModelName)
                .distinct()
                .filter(model -> !ImportExportSwitch.isOff(model) && permissionService.hasModelImportGrant(model))
                .collect(Collectors.toSet());
        return templates.stream().filter(template -> importableModels.contains(template.getModelName())).toList();
    }

    /**
     * Leave out the columns the caller may not write, as the downloaded template does — so the dialog
     * does not list a column the file will not have, nor call one required that the caller cannot fill.
     */
    void withoutUnwritableFields(ImportTemplate template) {
        List<ImportTemplateField> fields = template.getImportFields();
        if (CollectionUtils.isEmpty(fields)) {
            return;
        }
        Set<String> withheld = importFieldAccess.withheld(template.getModelName(), template.getImportRule(),
                fields.stream().map(ImportTemplateField::getFieldName).toList());
        if (!withheld.isEmpty()) {
            template.setImportFields(fields.stream().filter(f -> !withheld.contains(f.getFieldName())).toList());
        }
    }

    /** See {@link ImportTemplateDisplayOrder}: the order every template listing shows. */
    static List<ImportTemplate> inDisplayOrder(List<ImportTemplate> templates) {
        return ImportTemplateDisplayOrder.inDisplayOrder(templates);
    }

    /** See {@link ImportTemplateCountryScope}: the same rule every template listing states. */
    Filters countryScope() {
        return ImportTemplateCountryScope.countryScope();
    }

    /**
     * Get the fileInfo of the import template by template ID.
     * The fileInfo contains the download URL.
     *
     * @param id template ID
     * @return import template fileInfo
     */
    @Operation(description = """
            Get the fileInfo of the import template by template ID.
            The fileInfo contains the download URL.""")
    @GetMapping("/getTemplateFile")
    public ApiResponse<FileInfo> getTemplateFile(@RequestParam(name = "id") Long id) {
        return ApiResponse.success(importService.getTemplateFile(id));
    }


    /** Models whose import templates belong only on their own page — see {@link TemplateScope}. */
    private Set<String> standaloneModelNames() {
        Filters standalone = new Filters().eq(ImportTemplate::getStandalone, true);
        return service.searchList(new FlexQuery(standalone)).stream()
                .map(ImportTemplate::getModelName)
                .collect(Collectors.toSet());
    }
}
