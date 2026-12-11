package io.softa.starter.user.service;

import java.util.Map;

import io.softa.framework.base.context.UserInfo;
import io.softa.starter.user.dto.MyProfileDTO;

/**
 * What the platform knows about the signed-in account: who it is shown as, in which tenant, in what
 * language and timezone. Everything here is the account's own — the same person's account in
 * another tenant has its own name, photo and preferences.
 */
public interface AccountInfoService {

    /**
     * The account's {@link UserInfo}, from cache when it is there.
     *
     * @throws io.softa.framework.base.exception.BusinessException when there is no such account
     */
    UserInfo getUserInfo(Long accountId);

    /** The signed-in account's {@link UserInfo}. */
    UserInfo getMyUserInfo();

    /** Drop the cached {@link UserInfo}; every write to an account calls this. */
    void evictUserInfo(Long accountId);

    /** Fill in the photo's download link, built for the account that will open it. */
    UserInfo withPhotoUrl(UserInfo userInfo);

    /** The signed-in account's own profile: name, sign-in contacts, photo, language, timezone, density. */
    Map<String, Object> getMyProfile();

    /** Save the part of the profile the person may change. */
    void saveMyProfile(MyProfileDTO profile);
}
