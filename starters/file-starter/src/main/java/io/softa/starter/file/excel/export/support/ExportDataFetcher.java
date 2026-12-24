package io.softa.starter.file.excel.export.support;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import io.softa.framework.base.constant.BaseConstant;
import io.softa.framework.base.exception.IllegalArgumentException;
import io.softa.framework.base.utils.SpringContextUtils;
import io.softa.framework.base.utils.StringTools;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.domain.Page;
import io.softa.framework.orm.enums.AccessType;
import io.softa.framework.orm.service.AccessScope;
import io.softa.framework.orm.service.ModelService;
import io.softa.framework.orm.service.PermissionService;
import io.softa.framework.base.exception.PermissionException;
import io.softa.starter.file.support.ImportExportSwitch;

@Component
public class ExportDataFetcher {

    @Autowired
    private ModelService<?> modelService;

    @Autowired
    private PermissionService permissionService;

    @Autowired(required = false)
    private List<ExportRowProcessor> rowProcessors = List.of();

    /**
     * Query export rows page by page, apply the model's {@link ExportRowProcessor}s, then the custom export
     * handler if configured.
     *
     * <p>Read as an {@link AccessType#EXPORT}: the rows an export reaches are those of the roles that
     * may export the model, which need not be every row the caller may look at on screen.
     */
    public List<Map<String, Object>> fetchRows(String modelName, String handlerName, FlexQuery flexQuery) {
        assertMayExport(modelName);
        // Every export comes through here; the fields it reads may reach other models.
        ImportExportSwitch.assertFieldsExportable(modelName, flexQuery.getFields());
        Page<Map<String, Object>> page = Page.ofCursorPage(BaseConstant.MAX_BATCH_SIZE);
        List<Map<String, Object>> exportedRows = new ArrayList<>();
        // searchPage writes the access-scoped filters back into the query: each page starts from the export's own.
        Filters exportFilters = flexQuery.getFilters();
        do {
            flexQuery.setFilters(exportFilters);
            Page<Map<String, Object>> current = page;
            page = AccessScope.callAs(AccessType.EXPORT, modelName, () -> modelService.searchPage(modelName, flexQuery, current));
            if (!page.getRows().isEmpty()) {
                exportedRows.addAll(page.getRows());
            }
        } while (page.toNext());
        for (ExportRowProcessor processor : rowProcessors) {
            if (processor.supports(modelName)) {
                processor.process(modelName, exportedRows);
            }
        }
        executeCustomHandler(handlerName, exportedRows);
        return exportedRows;
    }

    /**
     * Refuse an export of a model the caller holds no export of. The export endpoints serve every model,
     * so holding one model's export opened them for all, and the rest were read under no role: an empty
     * file, rather than the refusal it should have been. A model that turned the file module off is
     * refused first, whoever asks ({@link ImportExportSwitch}).
     */
    public void assertMayExport(String modelName) {
        ImportExportSwitch.assertExportable(modelName);
        if (!permissionService.hasModelExportGrant(modelName)) {
            throw new PermissionException("You are not permitted to export {0}.", modelName);
        }
    }

    private void executeCustomHandler(String handlerName, List<Map<String, Object>> rows) {
        if (StringUtils.isBlank(handlerName)) {
            return;
        }
        if (!StringTools.isBeanName(handlerName)) {
            throw new IllegalArgumentException("The name of custom export handler `{0}` is invalid.", handlerName);
        }
        try {
            CustomExportHandler handler = SpringContextUtils.getBean(handlerName, CustomExportHandler.class);
            handler.handleExportData(rows);
        } catch (NoSuchBeanDefinitionException e) {
            throw new IllegalArgumentException("The custom export handler `{0}` is not found.", handlerName);
        }
    }
}
