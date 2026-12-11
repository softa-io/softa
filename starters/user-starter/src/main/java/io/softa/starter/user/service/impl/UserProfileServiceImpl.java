package io.softa.starter.user.service.impl;

import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.softa.framework.base.constant.StringConstant;
import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.context.UserInfo;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.utils.Assert;
import io.softa.framework.orm.annotation.SkipPermissionCheck;
import io.softa.framework.orm.dto.FileInfo;
import io.softa.framework.orm.service.FileService;
import io.softa.framework.orm.service.impl.EntityServiceImpl;
import io.softa.framework.base.utils.LambdaUtils;
import io.softa.starter.user.dto.UserProfileDTO;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserIdentity;
import io.softa.starter.user.entity.UserProfile;
import io.softa.starter.user.service.AccountInfoService;
import io.softa.starter.user.service.UserAccountService;
import io.softa.starter.user.service.UserIdentityService;
import io.softa.starter.user.service.UserProfileService;
import io.softa.starter.user.util.LoginIdentifiers;

/**
 * The person-level record. Being removed with its last callers; see {@link UserProfileService}.
 */
@Slf4j
@Service
public class UserProfileServiceImpl extends EntityServiceImpl<UserProfile, Long> implements UserProfileService {

    @Autowired
    private FileService fileService;

    @Autowired
    @Lazy
    private UserAccountService accountService;

    @Autowired
    private UserIdentityService identityService;

    @Autowired
    private AccountInfoService accountInfoService;

    private UserProfile buildUserProfile(UserProfileDTO profileInfo) {
        Context context = ContextHolder.getContext();
        UserProfile userProfile = new UserProfile();
        userProfile.setFullName(profileInfo.getFullName());
        userProfile.setChineseName(profileInfo.getChineseName());
        userProfile.setGender(profileInfo.getGender());
        userProfile.setBirthDate(profileInfo.getBirthDate());
        userProfile.setBirthTime(profileInfo.getBirthTime());
        userProfile.setBirthCity(profileInfo.getBirthCity());
        userProfile.setPhotoId(profileInfo.getPhotoId());
        userProfile.setLanguage(Optional.ofNullable(profileInfo.getLanguage()).orElse(context.getLanguage()));
        userProfile.setTimezone(Optional.ofNullable(profileInfo.getTimezone()).orElse(context.getTimezone()));
        return userProfile;
    }

    @SkipPermissionCheck
    @Override
    @Transactional
    public UserInfo registerUserProfile(Long userId, UserProfileDTO profileDTO) {
        UserProfile userProfile = this.buildUserProfile(profileDTO);
        userProfile.setUserId(userId);
        UserAccount account = accountService.getById(userId).orElseThrow(
                () -> new BusinessException(
                        "Account " + userId + " not found — a profile cannot be registered before its account."));
        Long profileId = this.createOne(userProfile);
        account.setProfileId(profileId);
        accountService.updateOne(account);
        UserIdentity identity = new UserIdentity();
        identity.setProfileId(profileId);
        identity.setLoginMobile(claimable(account.getMobile(), profileId));
        identityService.createOne(identity);
        accountInfoService.evictUserInfo(userId);
        return accountInfoService.getUserInfo(userId);
    }

    @SkipPermissionCheck
    @Override
    @Transactional
    public UserInfo linkAccountToPerson(Long userId, Long profileId) {
        Assert.notNull(userId, "userId is required to link an account to a person.");
        Assert.notNull(profileId, "profileId is required to link an account to a person.");
        UserAccount account = accountService.getById(userId).orElseThrow(
                () -> new BusinessException(
                        "Account " + userId + " not found — it must exist before being linked."));
        this.getById(profileId).orElseThrow(() -> new BusinessException("Person " + profileId + " not found."));
        account.setProfileId(profileId);
        accountService.updateOne(account);
        accountInfoService.evictUserInfo(userId);
        return accountInfoService.getUserInfo(userId);
    }

    private String claimable(String contact, Long profileId) {
        String value = LoginIdentifiers.normalize(contact);
        return value != null && identityService.isIdentifierClaimable(value, profileId) ? value : null;
    }

    @SkipPermissionCheck
    @Override
    @Transactional
    public Long createPersonForJoin(String identifier) {
        identifier = LoginIdentifiers.normalize(identifier);
        Assert.notBlank(identifier, "An identifier is required to create a person.");
        UserProfile profile = new UserProfile();
        Long profileId = this.createOne(profile);
        UserIdentity identity = new UserIdentity();
        identity.setProfileId(profileId);
        if (identifier.contains("@")) {
            identity.setLoginEmail(identifier);
        } else {
            identity.setLoginMobile(identifier);
        }
        identityService.createOne(identity);
        return profileId;
    }

    @Override
    public FileInfo fetchPhotoFromURL(String photoUrl, Long profileId) {
        if (StringUtils.isNotBlank(photoUrl) && (
                photoUrl.startsWith(StringConstant.HTTP_PREFIX)
                        || photoUrl.startsWith(StringConstant.HTTPS_PREFIX))) {
            String fieldName = LambdaUtils.getAttributeName(UserProfile::getPhotoId);
            try {
                return fileService.uploadFromUrl(this.modelName, profileId, fieldName, photoUrl);
            } catch (Exception e) {
                log.error("Failed to upload photo from URL: {}", photoUrl, e);
            }
        }
        return null;
    }
}
