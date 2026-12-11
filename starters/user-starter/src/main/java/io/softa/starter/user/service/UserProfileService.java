package io.softa.starter.user.service;

import io.softa.framework.base.context.UserInfo;
import io.softa.framework.orm.dto.FileInfo;
import io.softa.framework.orm.service.EntityService;
import io.softa.starter.user.dto.UserProfileDTO;
import io.softa.starter.user.entity.UserProfile;

/**
 * The person-level record. Being removed: what an account shows now comes from the account itself
 * ({@link AccountInfoService}); what is left here goes with its last callers.
 */
public interface UserProfileService extends EntityService<UserProfile, Long> {

    UserInfo registerUserProfile(Long userId, UserProfileDTO profileDTO);

    UserInfo linkAccountToPerson(Long userId, Long profileId);

    Long createPersonForJoin(String identifier);

    FileInfo fetchPhotoFromURL(String photoUrl, Long profileId);
}
