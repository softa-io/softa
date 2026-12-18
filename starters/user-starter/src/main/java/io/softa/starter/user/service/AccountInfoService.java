package io.softa.starter.user.service;

import java.util.Map;

import org.springframework.web.multipart.MultipartFile;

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

    /**
     * The signed-in person changes what their account is called — its Preferred Name, which is the
     * account's own: the record the application took it from is not written. Never blank, an account
     * is always called something; not for a consultant's account, whose name is the consultant's.
     *
     * @return the name as stored
     */
    String changeMyPreferredName(String preferredName);

    /**
     * Replace the signed-in account's photo with an uploaded picture.
     *
     * <p>The general upload ({@code /file/uploadFileToField}) asks for UPDATE on the account model,
     * which an ordinary employee does not hold; this one needs no grant because it can only ever
     * reach the caller's own row.
     *
     * @param file a JPG, PNG, WEBP or BMP picture
     */
    void changeMyPhoto(MultipartFile file);
}
