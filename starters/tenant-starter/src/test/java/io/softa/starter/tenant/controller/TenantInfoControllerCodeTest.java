package io.softa.starter.tenant.controller;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import io.softa.framework.base.utils.JsonUtils;
import io.softa.framework.orm.service.ModelService;
import io.softa.framework.orm.utils.IdUtils;
import io.softa.starter.tenant.provisioning.TenantProvisioningService;
import io.softa.starter.tenant.service.TenantSubscriptionPeriodService;
import io.softa.starter.tenant.service.impl.TenantInfoServiceImpl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;

/**
 * A tenant code edited on the Tenant Info form is stored upper case whatever case it was typed in —
 * people type it to sign in, and a lookup upper-cases what they typed.
 */
class TenantInfoControllerCodeTest {

    @SuppressWarnings("unchecked")
    private final ModelService<Long> modelService = mock(ModelService.class);
    private final TenantInfoController controller = new TenantInfoController(
            mock(TenantProvisioningService.class), mock(TenantInfoServiceImpl.class), modelService,
            mock(TenantSubscriptionPeriodService.class));

    private static TenantInfoController.TenantUpdateRequest payload(String json) {
        return JsonUtils.stringToObject(json, TenantInfoController.TenantUpdateRequest.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    void anEditedCodeIsStoredUpperCase() {
        try (MockedStatic<IdUtils> ids = mockStatic(IdUtils.class)) {
            controller.updateOne(payload("{\"id\": \"7\", \"code\": \" acme01 \"}"));

            ArgumentCaptor<Map<String, Object>> row = ArgumentCaptor.forClass(Map.class);
            verify(modelService).updateOne(eq("TenantInfo"), row.capture());
            assertThat(row.getValue()).containsEntry("code", "ACME01");
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void theFetchingVariantDoesTheSame_andAnUpdateWithoutACodeIsLeftAlone() {
        try (MockedStatic<IdUtils> ids = mockStatic(IdUtils.class)) {
            controller.updateOneAndFetch(payload("{\"id\": \"7\", \"code\": \"Acme01\"}"));
            controller.updateOne(payload("{\"id\": \"7\", \"name\": \"Acme\"}"));

            ArgumentCaptor<Map<String, Object>> fetched = ArgumentCaptor.forClass(Map.class);
            verify(modelService).updateOneAndFetch(eq("TenantInfo"), fetched.capture(),
                    org.mockito.ArgumentMatchers.any());
            assertThat(fetched.getValue()).containsEntry("code", "ACME01");
            ArgumentCaptor<Map<String, Object>> plain = ArgumentCaptor.forClass(Map.class);
            verify(modelService).updateOne(eq("TenantInfo"), plain.capture());
            assertThat(plain.getValue()).doesNotContainKey("code");
        }
    }
}
