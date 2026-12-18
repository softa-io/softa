package io.softa.starter.user.service.impl;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import io.softa.framework.base.constant.RedisConstant;
import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.base.context.UserInfo;
import io.softa.framework.base.exception.BaseException;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.exception.ExternalException;
import io.softa.framework.base.exception.SystemException;
import io.softa.framework.base.utils.Assert;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.dto.FileInfo;
import io.softa.framework.orm.enums.ConvertType;
import io.softa.framework.orm.enums.FileType;
import io.softa.framework.orm.file.FileOpenKeys;
import io.softa.framework.orm.meta.ModelManager;
import io.softa.framework.orm.service.CacheService;
import io.softa.framework.orm.service.FileService;
import io.softa.framework.orm.service.ModelService;
import io.softa.framework.orm.service.TenantInfoService;
import io.softa.framework.orm.service.UserInfoService;
import io.softa.framework.orm.utils.FileUtils;
import io.softa.framework.base.utils.LambdaUtils;
import io.softa.starter.user.dto.MyProfileDTO;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.service.AccountInfoService;
import io.softa.starter.user.service.UserAccountService;

/**
 * Builds {@link UserInfo} from the account row and nothing else.
 */
@Slf4j
@Service
public class AccountInfoServiceImpl implements AccountInfoService, UserInfoService {

    private static final String MODEL = UserAccount.class.getSimpleName();

    /** What {@link #getMyProfile} serves; nothing else of the row leaves through it. */
    /** The width of {@code UserAccount.preferredName}. */
    static final int PREFERRED_NAME_MAX = 128;

    private static final List<String> PROFILE_FIELDS = List.of(
            LambdaUtils.getAttributeName(UserAccount::getId),
            LambdaUtils.getAttributeName(UserAccount::getPreferredName),
            LambdaUtils.getAttributeName(UserAccount::getUsername),
            LambdaUtils.getAttributeName(UserAccount::getEmail),
            LambdaUtils.getAttributeName(UserAccount::getMobile),
            LambdaUtils.getAttributeName(UserAccount::getPhotoId),
            LambdaUtils.getAttributeName(UserAccount::getLanguage),
            LambdaUtils.getAttributeName(UserAccount::getTimezone),
            LambdaUtils.getAttributeName(UserAccount::getDensity));

    @Autowired
    private CacheService cacheService;

    @Autowired
    private FileOpenKeys fileOpenKeys;

    @Autowired(required = false)
    private TenantInfoService tenantInfoService;

    @Autowired
    @Lazy
    private UserAccountService accountService;

    @Autowired
    private ModelService<Long> modelService;

    @Autowired
    private FileService fileService;

    @Override
    public UserInfo getUserInfo(Long accountId) {
        String key = RedisConstant.USER_INFO + accountId;
        UserInfo userInfo = cacheService.get(key, UserInfo.class);
        if (userInfo == null) {
            UserAccount account = accountService.getById(accountId).orElseThrow(
                    () -> new BusinessException("User account not found for user ID: " + accountId));
            userInfo = this.build(account);
            cacheService.save(key, userInfo, RedisConstant.ONE_MONTH);
        }
        return userInfo;
    }

    @Override
    public UserInfo getMyUserInfo() {
        return asSelf(() -> this.getUserInfo(ContextHolder.getContext().getUserId()));
    }

    /**
     * {@inheritDoc}
     *
     * <p>Called per request by the context filter, before there is a tenant to scope the read to,
     * so the account is read across tenants. An account that cannot be turned into a
     * {@link UserInfo} is answered with null, which the filter reads as "no such user".
     */
    @Override
    public UserInfo loadUserInfo(Long userId) {
        if (userId == null) {
            return null;
        }
        Context context = ContextHolder.cloneContext();
        context.setCrossTenant(true);
        context.setSkipPermissionCheck(true);
        try {
            return ContextHolder.callWith(context, () -> this.getUserInfo(userId));
        } catch (ExternalException | SystemException e) {
            log.error("loadUserInfo — failed to build UserInfo for userId={}", userId, e);
            return null;
        } catch (BaseException e) {
            log.warn("loadUserInfo — cannot build UserInfo for userId={}: {}", userId, e.getMessage());
            return null;
        }
    }

    @Override
    public void evictUserInfo(Long accountId) {
        if (accountId != null) {
            cacheService.clear(RedisConstant.USER_INFO + accountId);
        }
    }

    private UserInfo build(UserAccount account) {
        UserInfo userInfo = new UserInfo();
        userInfo.setUserId(account.getId());
        userInfo.setName(account.getPreferredName());
        userInfo.setLanguage(account.getLanguage());
        userInfo.setTimezone(account.getTimezone());
        userInfo.setTenantId(account.getTenantId());
        // A password lock closes one door, not the account: the session stays.
        userInfo.setActive(AccountStatus.ACTIVE == account.getStatus() || AccountStatus.LOCKED == account.getStatus());
        this.requireActiveTenant(account);
        userInfo.setTenantName(tenantInfoService == null ? null
                : tenantInfoService.getTenantName(account.getTenantId()));
        userInfo.setPhotoId(account.getPhotoId());
        return userInfo;
    }

    private void requireActiveTenant(UserAccount account) {
        if (!ModelManager.isMultiTenantControl()) {
            return;
        }
        Assert.notNull(account.getTenantId(), "UserAccount(id = {0}) has no tenant.", account.getId());
        Assert.notNull(tenantInfoService,
                "Multi-tenant control is enabled but no TenantInfoService is available; "
                        + "ensure tenant-starter is on the classpath.");
        Assert.isTrue(tenantInfoService.isTenantActive(account.getTenantId()),
                "Tenant with tenantId {0} is not active", account.getTenantId());
    }

    @Override
    public UserInfo withPhotoUrl(UserInfo userInfo) {
        if (userInfo != null) {
            userInfo.setPhotoUrl(userInfo.getPhotoId() == null || userInfo.getUserId() == null ? null
                    : fileOpenKeys.userUrl(userInfo.getPhotoId(), userInfo.getUserId(), false));
        }
        return userInfo;
    }

    @Override
    public Map<String, Object> getMyProfile() {
        return asSelf(() -> {
            FlexQuery query = new FlexQuery(PROFILE_FIELDS,
                    new Filters().eq(UserAccount::getId, ContextHolder.getContext().getUserId()));
            query.setConvertType(ConvertType.REFERENCE);
            return modelService.searchOne(MODEL, query)
                    .orElseThrow(() -> new BusinessException("Current user not found."));
        });
    }

    @Override
    public void saveMyProfile(MyProfileDTO profile) {
        asSelf(() -> {
            Long accountId = ContextHolder.getContext().getUserId();
            // A map, so that a null is written: taking the photo away is a save like any other.
            Map<String, Object> row = new HashMap<>();
            row.put(LambdaUtils.getAttributeName(UserAccount::getId), accountId);
            row.put(LambdaUtils.getAttributeName(UserAccount::getPhotoId), profile.photoId());
            row.put(LambdaUtils.getAttributeName(UserAccount::getLanguage), profile.language());
            row.put(LambdaUtils.getAttributeName(UserAccount::getTimezone), profile.timezone());
            row.put(LambdaUtils.getAttributeName(UserAccount::getDensity), profile.density());
            modelService.updateOne(MODEL, row);
            this.evictUserInfo(accountId);
            return null;
        });
    }

    @Override
    public String changeMyPreferredName(String preferredName) {
        String name = StringUtils.trimToNull(preferredName);
        Assert.notTrue(name == null, "Enter your preferred name.");
        Assert.isTrue(name.length() <= PREFERRED_NAME_MAX,
                "Preferred Name can be at most {0} characters.", PREFERRED_NAME_MAX);
        return asSelf(() -> {
            Long accountId = ContextHolder.getContext().getUserId();
            UserAccount account = accountService.getById(accountId)
                    .orElseThrow(() -> new BusinessException("Current user not found."));
            // A consultant's accounts all carry the consultant's name; it is not this account's to change.
            Assert.isTrue(account.getConsultantId() == null,
                    "A consultant's name is changed by the platform administrator.");
            Map<String, Object> row = new HashMap<>();
            row.put(LambdaUtils.getAttributeName(UserAccount::getId), accountId);
            row.put(LambdaUtils.getAttributeName(UserAccount::getPreferredName), name);
            modelService.updateOne(MODEL, row);
            this.evictUserInfo(accountId);
            return name;
        });
    }

    @Override
    public void changeMyPhoto(MultipartFile file) {
        Assert.notTrue(file == null || file.isEmpty(), "The photo to upload cannot be empty.");
        Assert.isTrue(FileType.COMPATIBLE_IMAGE_TYPE.contains(FileUtils.getActualFileType(file)),
                "A photo must be a JPG, PNG, WEBP or BMP picture.");
        asSelf(() -> {
            Long accountId = ContextHolder.getContext().getUserId();
            String photoField = LambdaUtils.getAttributeName(UserAccount::getPhotoId);
            FileInfo uploaded = fileService.uploadFile(MODEL, accountId, photoField, file);
            Map<String, Object> row = new HashMap<>();
            row.put(LambdaUtils.getAttributeName(UserAccount::getId), accountId);
            row.put(photoField, uploaded.getFileId());
            modelService.updateOne(MODEL, row);
            this.evictUserInfo(accountId);
            return null;
        });
    }

    /** A person reads and writes their own row whatever their roles grant on the account model. */
    private static <T> T asSelf(java.util.function.Supplier<T> action) {
        Context context = ContextHolder.cloneContext();
        context.setSkipPermissionCheck(true);
        return ContextHolder.callWith(context, action::get);
    }
}
