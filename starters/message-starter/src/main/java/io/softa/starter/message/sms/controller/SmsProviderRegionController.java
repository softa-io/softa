package io.softa.starter.message.sms.controller;

import java.util.List;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.softa.framework.base.enums.SystemUser;
import io.softa.framework.orm.annotation.SwitchUser;
import io.softa.framework.web.controller.EntityController;
import io.softa.framework.web.response.ApiResponse;
import io.softa.starter.message.sms.dto.SmsSupportedRegionDTO;
import io.softa.starter.message.sms.entity.SmsProviderRegion;
import io.softa.starter.message.sms.service.SmsProviderRegionService;

/**
 * REST controller for SMS provider country-routing CRUD.
 */
@Tag(name = "SmsProviderRegion")
@RestController
@RequestMapping("/SmsProviderRegion")
public class SmsProviderRegionController
        extends EntityController<SmsProviderRegionService, SmsProviderRegion, Long> {

    @Operation(summary = "List the countries SMS can be sent to",
            description = "One row per country with an enabled route to an enabled provider: country code "
                    + "and dial code only. For dial-code pickers, to mark where a verification code can "
                    + "be texted before the person asks for one.")
    // Public, like /CountryRegion/listDialCodes which the same picker loads: the login screen marks
    // its dial codes before any session exists. Safe to open — it says which countries a code can be
    // texted to, which anyone learns by asking for one; nothing about providers, priorities, settings,
    // or any tenant (routing is the platform's and has no tenant column). It takes no parameter and
    // is served from one cache key, so it cannot be made to query on demand. It is a hint: every
    // place that texts a code still decides from the routes themselves.
    @SwitchUser(SystemUser.REGISTERED_USER)
    @GetMapping("/listSupportedRegions")
    public ApiResponse<List<SmsSupportedRegionDTO>> listSupportedRegions() {
        return ApiResponse.success(service.listSupportedRegions());
    }
}
