package io.softa.starter.user.controller;

import java.util.List;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.softa.framework.web.controller.EntityController;
import io.softa.framework.web.response.ApiResponse;
import io.softa.starter.user.dto.UiEntrySaveRequest;
import io.softa.starter.user.dto.UiEntryView;
import io.softa.starter.user.entity.UiEntrySettings;
import io.softa.starter.user.service.UiEntrySettingsService;

/** Which user interface entries the tenant hides from everyone in it. */
@Tag(name = "UiEntrySettings")
@RestController
@RequestMapping("/UiEntrySettings")
public class UiEntrySettingsController extends EntityController<UiEntrySettingsService, UiEntrySettings, Long> {

    @GetMapping("/current")
    @Operation(summary = "The entries this tenant may hide, in order, and whether each shows")
    public ApiResponse<List<UiEntryView>> current() {
        return ApiResponse.success(service.offered());
    }

    @PostMapping("/save")
    @Operation(summary = "Hide exactly the entries named, from everyone in the tenant; the endpoints stay open")
    public ApiResponse<Void> save(@RequestBody UiEntrySaveRequest body) {
        service.save(body.hiddenEntryIds());
        return ApiResponse.success();
    }
}
