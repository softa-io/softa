package io.softa.starter.user.service.impl;

import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.constant.RedisConstant;
import io.softa.framework.base.context.UserInfo;
import io.softa.framework.base.enums.Language;
import io.softa.framework.base.enums.Timezone;
import io.softa.framework.base.context.Context;
import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.orm.domain.FlexQuery;
import io.softa.framework.orm.dto.FileInfo;
import io.softa.framework.orm.service.CacheService;
import io.softa.framework.orm.service.FileService;
import io.softa.framework.orm.service.ModelService;
import io.softa.framework.orm.service.TenantInfoService;
import io.softa.starter.user.dto.MyProfileDTO;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.service.UserAccountService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import io.softa.framework.base.config.SystemConfig;
import org.junit.jupiter.api.AfterEach;

/**
 * What a session knows about its user comes from the account row — name, language, time zone and
 * photo are the account's own, per tenant — and a person reads and writes their own row whatever
 * their roles grant on the account model.
 */
class AccountInfoServiceImplTest {

    private static final Long ACCOUNT = 100L;

    private final CacheService cache = mock(CacheService.class);
    private final UserAccountService accountService = mock(UserAccountService.class);
    private final TenantInfoService tenants = mock(TenantInfoService.class);
    @SuppressWarnings("unchecked")
    private final ModelService<Long> modelService = mock(ModelService.class);
    private final FileService fileService = mock(FileService.class);
    private final AccountInfoServiceImpl service = new AccountInfoServiceImpl();
    private final UserAccount account = new UserAccount();
    private final SystemConfig previousConfig = SystemConfig.env;

    @AfterEach
    void tearDown() {
        SystemConfig.env = previousConfig;
    }

    AccountInfoServiceImplTest() {
        SystemConfig config = new SystemConfig();
        config.setEnableMultiTenancy(true);
        SystemConfig.env = config;
        when(tenants.isTenantActive(1L)).thenReturn(true);
        ReflectionTestUtils.setField(service, "cacheService", cache);
        ReflectionTestUtils.setField(service, "accountService", accountService);
        ReflectionTestUtils.setField(service, "tenantInfoService", tenants);
        ReflectionTestUtils.setField(service, "modelService", modelService);
        ReflectionTestUtils.setField(service, "fileService", fileService);
        account.setId(ACCOUNT);
        account.setTenantId(1L);
        account.setPreferredName("Ada L");
        account.setLanguage(Language.ZH_CN);
        account.setTimezone(Timezone.UTC_P_08_00);
        account.setPhotoId(55L);
        account.setStatus(AccountStatus.ACTIVE);
        when(accountService.getById(ACCOUNT)).thenReturn(Optional.of(account));
        when(tenants.getTenantName(1L)).thenReturn("Acme");
    }

    private static <T> T signedIn(java.util.function.Supplier<T> action) {
        Context context = new Context();
        context.setUserId(ACCOUNT);
        context.setTenantId(1L);
        return ContextHolder.callWith(context, action::get);
    }

    @Test
    void theUserInfo_isBuiltFromTheAccountRow_andCached() {
        UserInfo userInfo = service.getUserInfo(ACCOUNT);

        assertThat(userInfo.getUserId()).isEqualTo(ACCOUNT);
        assertThat(userInfo.getTenantId()).isEqualTo(1L);
        assertThat(userInfo.getName()).isEqualTo("Ada L");
        assertThat(userInfo.getLanguage()).isEqualTo(Language.ZH_CN);
        assertThat(userInfo.getTimezone()).isEqualTo(Timezone.UTC_P_08_00);
        assertThat(userInfo.getPhotoId()).isEqualTo(55L);
        assertThat(userInfo.getTenantName()).isEqualTo("Acme");
        verify(cache).save(RedisConstant.USER_INFO + ACCOUNT, userInfo, RedisConstant.ONE_MONTH);
    }

    @Test
    void aCachedUserInfo_isServedWithoutReadingTheAccount() {
        UserInfo cached = new UserInfo();
        when(cache.get(RedisConstant.USER_INFO + ACCOUNT, UserInfo.class)).thenReturn(cached);

        assertThat(service.getUserInfo(ACCOUNT)).isSameAs(cached);
        verify(accountService, never()).getById(any());
    }

    @Test
    void aPasswordLock_leavesTheSessionUsable_aFrozenAccountDoesNot() {
        account.setStatus(AccountStatus.LOCKED);
        assertThat(service.getUserInfo(ACCOUNT).getActive()).isTrue();

        account.setStatus(AccountStatus.FROZEN);
        assertThat(service.getUserInfo(ACCOUNT).getActive()).isFalse();
    }

    @Test
    void theContextFilter_isAnsweredNull_forAnAccountThatIsGone() {
        // A closed tenant is the filter's own check, made per request (ContextBuilder): this
        // lookup runs across tenants and only says whether there is a user to build a context for.
        when(accountService.getById(7L)).thenReturn(Optional.empty());

        assertThat(service.loadUserInfo(7L)).isNull();
        assertThat(service.loadUserInfo(null)).isNull();
        assertThat(service.loadUserInfo(ACCOUNT)).isNotNull();
    }

    @Test
    void readingMyOwnProfile_isNotSubjectToMyRoles_andServesOnlyTheProfileFields() {
        when(modelService.searchOne(anyString(), any(FlexQuery.class))).thenAnswer(inv -> {
            assertThat(ContextHolder.getContext().isSkipPermissionCheck()).isTrue();
            return Optional.of(Map.of("id", ACCOUNT));
        });

        signedIn(service::getMyProfile);

        ArgumentCaptor<FlexQuery> query = ArgumentCaptor.forClass(FlexQuery.class);
        verify(modelService).searchOne(eq("UserAccount"), query.capture());
        assertThat(query.getValue().getFields())
                .contains("preferredName", "username", "mobile", "email", "language", "timezone", "photoId", "density")
                .doesNotContain("status", "consultantId", "tenantId");
        assertThat(query.getValue().getFilters().toString()).contains("id").contains(String.valueOf(ACCOUNT));
    }

    @Test
    @SuppressWarnings("unchecked")
    void savingMyProfile_writesNulls_soAPhotoTakenAwayIsGone_andTheCachedUserInfoIsDropped() {
        when(modelService.updateOne(anyString(), any(Map.class))).thenAnswer(inv -> {
            assertThat(ContextHolder.getContext().isSkipPermissionCheck()).isTrue();
            return true;
        });

        signedIn(() -> {
            service.saveMyProfile(new MyProfileDTO(null, Language.EN_US, Timezone.UTC_P_08_00, null));
            return null;
        });

        ArgumentCaptor<Map<String, Object>> row = ArgumentCaptor.forClass(Map.class);
        verify(modelService).updateOne(eq("UserAccount"), row.capture());
        // Its own row, and nothing but the four settings: a caller cannot name another account.
        assertThat(row.getValue()).containsOnlyKeys("id", "photoId", "language", "timezone", "density")
                .containsEntry("id", ACCOUNT).containsEntry("photoId", null).containsEntry("language", Language.EN_US);
        verify(cache).clear(RedisConstant.USER_INFO + ACCOUNT);
    }

    /** The name is the account's own: its holder changes it on their own row, and nowhere else. */
    @Test
    @SuppressWarnings("unchecked")
    void changingMyPreferredName_writesMyOwnRow_whateverMyRolesGrant_andDropsTheCachedUserInfo() {
        when(modelService.updateOne(eq("UserAccount"), any(Map.class))).thenAnswer(inv -> {
            assertThat(ContextHolder.getContext().isSkipPermissionCheck()).isTrue();
            return true;
        });

        assertThat(signedIn(() -> service.changeMyPreferredName("  Addie "))).isEqualTo("Addie");

        ArgumentCaptor<Map<String, Object>> row = ArgumentCaptor.forClass(Map.class);
        verify(modelService).updateOne(eq("UserAccount"), row.capture());
        assertThat(row.getValue()).containsOnly(Map.entry("id", ACCOUNT), Map.entry("preferredName", "Addie"));
        verify(cache).clear(RedisConstant.USER_INFO + ACCOUNT);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aPreferredName_isNeverBlank_norLongerThanItsColumn_norAConsultantsToChange() {
        assertThatThrownBy(() -> signedIn(() -> service.changeMyPreferredName("  ")))
                .hasMessageContaining("Enter your preferred name");
        assertThatThrownBy(() -> signedIn(() -> service.changeMyPreferredName("x".repeat(129))))
                .hasMessageContaining("at most 128 characters");

        // A consultant's accounts carry the consultant's name.
        account.setConsultantId(9L);
        assertThatThrownBy(() -> signedIn(() -> service.changeMyPreferredName("Addie")))
                .hasMessageContaining("platform administrator");

        verify(modelService, never()).updateOne(anyString(), any(Map.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void changingMyPhoto_storesThePictureOnMyOwnRow_whateverMyRolesGrant() {
        MockMultipartFile picture = new MockMultipartFile("file", "me.png", "image/png", PNG_BYTES);
        FileInfo stored = new FileInfo();
        stored.setFileId(77L);
        when(fileService.uploadFile(eq("UserAccount"), eq(ACCOUNT), eq("photoId"), any())).thenReturn(stored);
        when(modelService.updateOne(anyString(), any(Map.class))).thenAnswer(inv -> {
            assertThat(ContextHolder.getContext().isSkipPermissionCheck()).isTrue();
            return true;
        });

        signedIn(() -> {
            service.changeMyPhoto(picture);
            return null;
        });

        ArgumentCaptor<Map<String, Object>> row = ArgumentCaptor.forClass(Map.class);
        verify(modelService).updateOne(eq("UserAccount"), row.capture());
        // The photo and nothing else: language and timezone are not this call's to clear.
        assertThat(row.getValue()).containsOnlyKeys("id", "photoId")
                .containsEntry("id", ACCOUNT).containsEntry("photoId", 77L);
        verify(cache).clear(RedisConstant.USER_INFO + ACCOUNT);
    }

    @Test
    void changingMyPhoto_refusesAFileThatIsNotAPicture_beforeAnythingIsStored() {
        MockMultipartFile document = new MockMultipartFile("file", "cv.pdf", "application/pdf",
                "%PDF-1.4\n%%EOF".getBytes(java.nio.charset.StandardCharsets.US_ASCII));

        assertThatThrownBy(() -> signedIn(() -> {
            service.changeMyPhoto(document);
            return null;
        })).hasMessageContaining("A photo must be a JPG, PNG, WEBP or BMP picture.");

        verify(fileService, never()).uploadFile(anyString(), any(), anyString(), any());
        verify(modelService, never()).updateOne(anyString(), any());
    }

    /** The smallest PNG: a signature and one transparent pixel, enough for content sniffing. */
    private static final byte[] PNG_BYTES = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==");
}
