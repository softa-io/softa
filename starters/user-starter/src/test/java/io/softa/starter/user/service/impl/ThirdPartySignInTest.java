package io.softa.starter.user.service.impl;

import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.config.SystemConfig;
import io.softa.framework.base.context.UserInfo;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.orm.dto.FileInfo;
import io.softa.framework.orm.service.FileService;
import io.softa.starter.user.config.OAuthProperties;
import io.softa.starter.user.constant.AccountErrorCodes;
import io.softa.starter.user.dto.UserAccountDTO;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;
import io.softa.starter.user.enums.OAuthProvider;
import io.softa.starter.user.service.AccountInfoService;
import io.softa.starter.user.service.UserAuthProviderService;
import io.softa.starter.user.service.impl.OAuth2ServiceImpl.ThirdPartyIdentity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Who a third party's word signs in.
 *
 * <p>A third party vouches for one identity of its own, and that identity is linked to one account
 * — one tenant's. So a sign-in through it enters that account and no other; the session it opens
 * carries no proven mobile or email, which is why moving to another tenant from it asks for a code.
 * An identity linked to nothing is refused. {@code social-oauth.auto-register} makes an account for
 * it instead — where multi-tenancy is off; with it on, nothing says whose tenant the account would
 * be, and the refusal stands whatever the switch says.
 */
class ThirdPartySignInTest {

    private static final Object GOOGLE_USER = Map.of("sub", "g-1");

    private final OAuthProperties properties = new OAuthProperties();
    private final UserAuthProviderService links = mock(UserAuthProviderService.class);
    private final AccountInfoService accountInfo = mock(AccountInfoService.class);
    private final FileService fileService = mock(FileService.class);
    private final UserAccountServiceImpl accountService = spy(new UserAccountServiceImpl());
    private final AccountRows accounts = AccountRows.behind(accountService);
    private final OAuth2ServiceImpl oauth = new OAuth2ServiceImpl();
    private SystemConfig previousEnv;

    @BeforeEach
    void wire() {
        previousEnv = SystemConfig.env;
        multiTenancy(false);
        AccountServiceTestSupport.quiet(accountService);
        ReflectionTestUtils.setField(accountService, "accountInfoService", accountInfo);
        ReflectionTestUtils.setField(oauth, "oAuthProperties", properties);
        ReflectionTestUtils.setField(oauth, "authProviderService", links);
        ReflectionTestUtils.setField(oauth, "accountInfoService", accountInfo);
        ReflectionTestUtils.setField(oauth, "accountService", accountService);
        ReflectionTestUtils.setField(oauth, "fileService", fileService);
        when(accountInfo.getUserInfo(any())).thenAnswer(call -> {
            UserInfo userInfo = new UserInfo();
            userInfo.setUserId(call.getArgument(0));
            return userInfo;
        });
        when(links.getUserIdByAuthProvider(any(), anyString())).thenReturn(Optional.empty());
    }

    @AfterEach
    void restore() {
        SystemConfig.env = previousEnv;   // a static — do not leak it into the next test class
    }

    private static void multiTenancy(boolean on) {
        SystemConfig config = new SystemConfig();
        config.setEnableMultiTenancy(on);
        SystemConfig.env = config;
    }

    private static ThirdPartyIdentity google(String photoUrl) {
        return new ThirdPartyIdentity(OAuthProvider.GOOGLE, "g-1", GOOGLE_USER, "google_ada", "Ada Lovelace", photoUrl);
    }

    // ── linked ───────────────────────────────────────────────────────

    @Test
    void aLinkedIdentity_signsInAsTheAccountItIsLinkedTo() {
        when(links.getUserIdByAuthProvider(OAuthProvider.GOOGLE, "g-1")).thenReturn(Optional.of(500L));

        assertThat(oauth.signIn(google(null)).getUserId()).isEqualTo(500L);
        assertThat(accounts.all()).isEmpty();
        verify(links, never()).addAuthProvider(any(), any(), any(), any());
    }

    @Test
    void aLinkedIdentity_signsIn_whateverTheSwitchSays_andInAMultiTenantDeploymentToo() {
        multiTenancy(true);
        properties.setAutoRegister(true);
        when(links.getUserIdByAuthProvider(OAuthProvider.GOOGLE, "g-1")).thenReturn(Optional.of(500L));

        assertThat(oauth.signIn(google(null)).getUserId()).isEqualTo(500L);
        assertThat(accounts.all()).isEmpty();
    }

    // ── linked to nothing ────────────────────────────────────────────

    @Test
    void anUnlinkedIdentity_isRefused_andNoAccountIsMade() {
        assertThatThrownBy(() -> oauth.signIn(google(null)))
                .isInstanceOf(BusinessException.class)
                .hasMessage("No account is linked to this Google account.")
                .satisfies(e -> assertThat(((BusinessException) e).getErrorCode())
                        .isEqualTo(AccountErrorCodes.SOCIAL_NOT_LINKED));
        assertThat(accounts.all()).isEmpty();
        verify(links, never()).addAuthProvider(any(), any(), any(), any());
    }

    @Test
    void theSwitchIsOffUnlessSet() {
        assertThat(new OAuthProperties().isAutoRegister()).isFalse();
    }

    // ── auto-register ────────────────────────────────────────────────

    @Test
    void withTheSwitchOn_anUnlinkedIdentityGetsAnAccount_andIsLinkedToIt() {
        properties.setAutoRegister(true);

        UserInfo signedIn = oauth.signIn(google(null));

        assertThat(accounts.all()).hasSize(1);
        UserAccount made = accounts.all().get(0);
        assertThat(signedIn.getUserId()).isEqualTo(made.getId());
        assertThat(made.getUsername()).isEqualTo("google_ada");
        assertThat(made.getPreferredName()).isEqualTo("Ada Lovelace");
        assertThat(made.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        // The third party's word is its way in: no mobile, no email, no password.
        assertThat(made.getMobile()).isNull();
        assertThat(made.getEmail()).isNull();
        verify(links).addAuthProvider(made.getId(), OAuthProvider.GOOGLE, "g-1", GOOGLE_USER);
    }

    @Test
    void theirPictureThere_becomesTheAccountsPhoto() {
        properties.setAutoRegister(true);
        FileInfo stored = new FileInfo();
        stored.setFileId(77L);
        when(fileService.uploadFromUrl(eq("UserAccount"), isNull(), eq("photoId"), eq("https://pics.example/ada.png")))
                .thenReturn(stored);

        oauth.signIn(google("https://pics.example/ada.png"));

        assertThat(accounts.all().get(0).getPhotoId()).isEqualTo(77L);
    }

    @Test
    void aPictureThatCannotBeFetched_leavesTheAccountWithoutOne_andTheSignInStands() {
        properties.setAutoRegister(true);
        when(fileService.uploadFromUrl(any(), any(), any(), anyString())).thenThrow(new IllegalStateException("404"));

        oauth.signIn(google("https://pics.example/gone.png"));

        assertThat(accounts.all()).hasSize(1);
        assertThat(accounts.all().get(0).getPhotoId()).isNull();
    }

    @Test
    void whatIsNotAWebAddress_isNotFetched() {
        properties.setAutoRegister(true);

        oauth.signIn(google("file:///etc/passwd"));

        verify(fileService, never()).uploadFromUrl(any(), any(), any(), any());
        assertThat(accounts.all().get(0).getPhotoId()).isNull();
    }

    @Test
    void inAMultiTenantDeployment_theSwitchMakesNoAccount_nothingSaysWhoseTenantItWouldBe() {
        multiTenancy(true);
        properties.setAutoRegister(true);

        assertThatThrownBy(() -> oauth.signIn(google(null)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Self-registration is disabled in multi-tenant mode");
        assertThat(accounts.all()).isEmpty();
        verify(links, never()).addAuthProvider(any(), any(), any(), any());
    }

    @Test
    void registeringOneself_needsAUserName() {
        assertThatThrownBy(() -> accountService.registerNewUser(UserAccountDTO.forSocialRegistration(" ", "Ada", null)))
                .hasMessageContaining("Username cannot be blank");
        assertThat(accounts.all()).isEmpty();
    }

    // ── the user name of an account made for an identity ─────────────

    @Test
    void theUserName_isTheProvidersNameAndTheBestHandleItGave() {
        assertThat(oauth.generateSocialUsername(OAuthProvider.GOOGLE, "ada_l", "ada@example.com", "g-1"))
                .isEqualTo("google_ada");
        assertThat(oauth.generateSocialUsername(OAuthProvider.X, "ada_l", null, "x-1")).isEqualTo("x_ada_l");
        assertThat(oauth.generateSocialUsername(OAuthProvider.APPLE, null, null, "a-1")).isEqualTo("apple_a-1");
    }
}
