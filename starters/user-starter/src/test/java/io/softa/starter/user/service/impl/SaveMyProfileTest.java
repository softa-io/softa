package io.softa.starter.user.service.impl;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.orm.service.CacheService;
import io.softa.starter.user.dto.UserProfileDTO;
import io.softa.starter.user.entity.UserProfile;
import io.softa.starter.user.enums.UserLayoutDensity;
import io.softa.starter.user.service.UserAccountService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

/** What the person saves on their own profile is what their profile then holds. */
class SaveMyProfileTest {

    private final UserProfileServiceImpl profileService = spy(new UserProfileServiceImpl());

    SaveMyProfileTest() {
        ReflectionTestUtils.setField(profileService, "accountService", mock(UserAccountService.class));
        ReflectionTestUtils.setField(profileService, "cacheService", mock(CacheService.class));
        UserProfile stored = new UserProfile();
        stored.setId(7L);
        stored.setDensity(UserLayoutDensity.DEFAULT);
        doReturn(stored).when(profileService).getCurrentUserProfile();
        doReturn(true).when(profileService).updateOne(any(UserProfile.class), anyBoolean());
    }

    @Test
    void theDensityChosen_isSaved() {
        // It used to be dropped: the page said it was saved, then showed the old density again once
        // it read the profile back.
        UserProfileDTO dto = new UserProfileDTO();
        dto.setDensity(UserLayoutDensity.COMPACT);

        profileService.saveMyProfile(dto);

        ArgumentCaptor<UserProfile> written = ArgumentCaptor.forClass(UserProfile.class);
        verify(profileService).updateOne(written.capture(), eq(false));
        assertThat(written.getValue().getDensity()).isEqualTo(UserLayoutDensity.COMPACT);
    }
}
