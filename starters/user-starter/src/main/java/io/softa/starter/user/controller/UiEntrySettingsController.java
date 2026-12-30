package io.softa.starter.user.controller;

import java.util.List;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.exception.PermissionException;
import io.softa.framework.web.response.ApiResponse;
import io.softa.starter.user.dto.UiEntryVisibilityRequest;
import io.softa.starter.user.dto.UiEntryView;
import io.softa.starter.user.service.UiEntrySettingsService;

/**
 * Which user interface entries the tenant hides from everyone in it, and the only way to that setting.
 *
 * <p>Deliberately not an {@code EntityController}, and more than that: Spring resolves any
 * {@code /UiEntrySettings/<x>} this class does not declare to {@code ModelController}'s templated
 * {@code /{modelName}/<x>}, which writes the row as given — past the check that an entry is one the tenant is
 * offered, and past the version the two endpoints below write at. So each generic endpoint is declared here too,
 * and refused.
 */
@Tag(name = "UiEntrySettings")
@RestController
@RequestMapping("/UiEntrySettings")
@RequiredArgsConstructor
public class UiEntrySettingsController {

    private final UiEntrySettingsService service;

    @GetMapping("/current")
    @Operation(summary = "The entries this tenant may hide, in order, and whether each shows")
    public ApiResponse<List<UiEntryView>> current() {
        return ApiResponse.success(service.offered());
    }

    @PostMapping("/setVisible")
    @Operation(summary = "Show one entry, or hide it from everyone in the tenant; the endpoints behind it stay open")
    public ApiResponse<Void> setVisible(@RequestBody UiEntryVisibilityRequest body) {
        if (body.visible() == null) {
            throw new BusinessException("Say whether the entry is to show.");
        }
        service.setVisible(body.entryId(), body.visible());
        return ApiResponse.success();
    }

    private static final String ONLY_HERE = "Entry settings are read and changed only through current and setVisible.";

    /** The generic model endpoints, refused: see the class comment. Pinned by a test against ModelController. */
    @GetMapping({"/getCopyableFields", "/getCreateAccess", "/getDefaultValues", "/getRelationUnmaskedFields",
            "/getUnmaskedField", "/getUnmaskedFields"})
    public ApiResponse<Void> refuseGenericRead() {
        throw new PermissionException(ONLY_HERE);
    }

    /** The generic model endpoints, refused: see the class comment. Pinned by a test against ModelController. */
    @PostMapping({"/createList", "/createListAndFetch", "/createOne", "/createOneAndFetch",
            "/copyById", "/copyByIdAndFetch", "/copyByIds", "/copyByIdsAndFetch",
            "/count", "/getById", "/getByIds", "/getRecordAccess", "/searchList", "/searchName", "/searchPage", "/searchPivot",
            "/searchRelationPage",
            "/searchSimpleAgg", "/onChange/{fieldName}",
            "/updateByFilter", "/updateList", "/updateListAndFetch", "/updateOne", "/updateOneAndFetch",
            "/deleteById", "/deleteByIds"})
    public ApiResponse<Void> refuseGenericWrite() {
        throw new PermissionException(ONLY_HERE);
    }
}
