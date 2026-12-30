package io.softa.starter.user.controller;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.orm.meta.ModelManager;
import io.softa.starter.user.service.UserAccountService;
import io.softa.starter.user.service.UserCredentialService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * A closed account's email and mobile are returned empty, as they are stored, and what it closed with
 * under its own names: the list is filtered and sorted by the stored columns, so a row found by "email is
 * not set" must not show an email.
 */
class UserAccountClosedContactsTest {

    @Test
    void aClosedRowIsReturnedAsStored() {
        UserAccountService service = mock(UserAccountService.class);
        UserCredentialService credentials = mock(UserCredentialService.class);
        when(credentials.findPasswordLockedAccounts(any())).thenReturn(Set.of());
        UserAccountController controller = new UserAccountController();
        ReflectionTestUtils.setField(controller, "service", service);
        ReflectionTestUtils.setField(controller, "credentialService", credentials);
        Map<String, Object> closed = new HashMap<>();
        closed.put("id", 2L);
        closed.put("email", null);
        closed.put("mobile", null);
        closed.put("previousEmail", "ada@acme.com");
        closed.put("previousMobile", "+6591234567");

        try (MockedStatic<ModelManager> models = mockStatic(ModelManager.class)) {
            models.when(() -> ModelManager.existModel(anyString())).thenReturn(false);
            ReflectionTestUtils.invokeMethod(controller, "stampDerived", new ArrayList<>(List.of(closed)));
        }

        assertThat(closed).containsEntry("email", null).containsEntry("mobile", null)
                .containsEntry("previousEmail", "ada@acme.com").containsEntry("previousMobile", "+6591234567");
        verifyNoInteractions(service);
    }
}
