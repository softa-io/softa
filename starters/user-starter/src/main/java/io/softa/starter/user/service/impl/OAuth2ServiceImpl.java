package io.softa.starter.user.service.impl;

import java.util.Optional;
import com.nimbusds.jwt.JWTClaimsSet;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import io.softa.framework.base.constant.StringConstant;
import io.softa.framework.base.context.UserInfo;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.utils.Assert;
import io.softa.framework.base.utils.LambdaUtils;
import io.softa.framework.orm.dto.FileInfo;
import io.softa.framework.orm.service.FileService;
import io.softa.starter.user.constant.AccountErrorCodes;
import io.softa.starter.user.config.OAuthProperties;
import io.softa.starter.user.dto.*;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.OAuthProvider;
import io.softa.starter.user.oauth2.GoogleProvider;
import io.softa.starter.user.oauth2.LinkedInProvider;
import io.softa.starter.user.oauth2.TikTokProvider;
import io.softa.starter.user.oauth2.XProvider;
import io.softa.starter.user.service.OAuth2Service;
import io.softa.starter.user.service.UserAccountService;
import io.softa.starter.user.service.UserAuthProviderService;
import io.softa.starter.user.service.AccountInfoService;
import io.softa.starter.user.util.TokenVerifierUtil;

@Slf4j
@Service
public class OAuth2ServiceImpl implements OAuth2Service {

    @Autowired
    private OAuthProperties oAuthProperties;

    @Autowired
    private UserAccountService accountService;

    @Autowired
    private FileService fileService;

    @Autowired
    private AccountInfoService accountInfoService;

    @Autowired
    private UserAuthProviderService authProviderService;

    @Autowired
    private GoogleProvider googleProvider;

    @Autowired
    private TikTokProvider tikTokProvider;

    @Autowired
    private XProvider xProvider;

    @Autowired
    private LinkedInProvider linkedInProvider;

    /**
     * The user name of an account made for a third-party identity.
     *
     * @param provider         the third party
     * @param providerUsername the name the third party knows them by (optional)
     * @param email            their email there (optional)
     * @param providerId       their id there
     */
    public String generateSocialUsername(OAuthProvider provider, String providerUsername, String email,
            String providerId) {
        // Priority: email > provider username > provider id
        String providerName = provider.getProvider().toLowerCase();
        if (StringUtils.isNotBlank(email)) {
            return providerName + "_" + email.split("@")[0];
        } else if (StringUtils.isNotBlank(providerUsername)) {
            return providerName + "_" + providerUsername;
        } else {
            return providerName + "_" + providerId;
        }
    }

    /**
     * Somebody as a third party has just vouched for them.
     *
     * @param providerUser what the third party returned, kept with the link
     * @param username     the user name of an account made for them
     * @param displayName  the name to show on an account made for them
     * @param photoUrl     their picture there (optional)
     */
    record ThirdPartyIdentity(OAuthProvider provider, String providerId, Object providerUser,
                                      String username, String displayName, String photoUrl) {
    }

    /**
     * Who a verified third-party identity signs in as: the account it is linked to. The caller
     * opens the session, which is where the account's status and its tenant's are checked — and it
     * opens it with no proven mobile or email, so moving to another tenant asks for a code first.
     *
     * <p>An identity linked to no account is refused, unless {@code social-oauth.auto-register} is
     * on; then an account is made for it and linked — where multi-tenancy is off. In a multi-tenant
     * deployment {@code registerNewUser} refuses whatever the switch says.
     */
    UserInfo signIn(ThirdPartyIdentity identity) {
        Optional<Long> linked = authProviderService.getUserIdByAuthProvider(identity.provider(), identity.providerId());
        if (linked.isPresent()) {
            return accountInfoService.getUserInfo(linked.get());
        }
        if (!oAuthProperties.isAutoRegister()) {
            throw AccountErrorCodes.refusal(AccountErrorCodes.SOCIAL_NOT_LINKED,
                    "No account is linked to this " + identity.provider().getProvider() + " account.");
        }
        UserInfo userInfo = accountService.registerNewUser(UserAccountDTO.forSocialRegistration(
                identity.username(), identity.displayName(), this.photoFrom(identity.photoUrl())));
        authProviderService.addAuthProvider(userInfo.getUserId(), identity.provider(), identity.providerId(),
                identity.providerUser());
        return userInfo;
    }

    /**
     * Their picture at the third party, stored as the new account's photo. One that cannot be
     * fetched or stored leaves the account without a photo: signing up must not fail over a picture.
     */
    private Long photoFrom(String photoUrl) {
        if (StringUtils.isBlank(photoUrl) || !(photoUrl.startsWith(StringConstant.HTTP_PREFIX)
                || photoUrl.startsWith(StringConstant.HTTPS_PREFIX))) {
            return null;
        }
        try {
            FileInfo fileInfo = fileService.uploadFromUrl(UserAccount.class.getSimpleName(), null,
                    LambdaUtils.getAttributeName(UserAccount::getPhotoId), photoUrl);
            return fileInfo == null ? null : fileInfo.getFileId();
        } catch (Exception e) {
            log.error("Failed to upload photo from URL: {}", photoUrl, e);
            return null;
        }
    }

    /**
     * Apple Login
     *
     * @param idToken Apple id_token
     * @return Session ID
     */
    @Override
    public UserInfo loginByApple(String idToken) {
        return this.signIn(this.appleIdentity(idToken));
    }

    private ThirdPartyIdentity appleIdentity(String idToken) {
        try {
            JWTClaimsSet claims = TokenVerifierUtil.verifyAppleIdToken(idToken,
                    oAuthProperties.getApple().getClientId());

            // Extract user info to DTO
            AppleUserInfoDTO appleUserInfo = AppleUserInfoDTO.fromClaims(claims);

            // Check if email is verified
            if (Boolean.FALSE.equals(appleUserInfo.getEmailVerified())) {
                log.warn("New Apple user is not verified: {}", appleUserInfo.getEmail());
            }

            return new ThirdPartyIdentity(OAuthProvider.APPLE, appleUserInfo.getId(), appleUserInfo,
                    generateSocialUsername(OAuthProvider.APPLE, null, appleUserInfo.getEmail(), appleUserInfo.getId()),
                    appleUserInfo.getEmail(), null);
        } catch (Exception e) {
            throw new BusinessException("Apple login failed: {0}", e.getMessage(), e);
        }
    }

    /**
     * Login by OAuth2 Credential
     *
     * @param oAuthCredential OAuth credential
     * @return UserInfo
     */
    @Override
    public UserInfo loginByOAuth2(OAuthCredential oAuthCredential) {
        return this.signIn(switch (oAuthCredential.getProvider()) {
            case GOOGLE -> {
                Assert.isTrue(oAuthProperties.getGoogle().isEnable(), "Google OAuth is not enabled");
                yield googleIdentity(oAuthCredential);
            }
            case TIKTOK -> {
                Assert.isTrue(oAuthProperties.getTiktok().isEnable(), "TikTok OAuth is not enabled");
                yield tikTokIdentity(oAuthCredential);
            }
            case X -> {
                Assert.isTrue(oAuthProperties.getX().isEnable(), "X OAuth is not enabled");
                yield xIdentity(oAuthCredential);
            }
            case LINKED_IN -> {
                Assert.isTrue(oAuthProperties.getLinkedin().isEnable(), "LinkedIn OAuth is not enabled");
                yield linkedInIdentity(oAuthCredential);
            }
            default -> throw new BusinessException("Unsupported OAuth provider: " + oAuthCredential.getProvider());
        });
    }

    /**
     * Login by Google OAuth2
     *
     * @param oAuthCredential oauth credential
     * @return who the third party says this is
     */
    private ThirdPartyIdentity googleIdentity(OAuthCredential oAuthCredential) {
        try {
            // 1. Exchange OAuth Credential for tokens (contains access_token and id_token)
            GoogleTokenResponseDTO tokenResponse = googleProvider.exchangeCodeForTokens(oAuthCredential);

            // 2. Verify and parse ID Token to get user info
            JWTClaimsSet claims = TokenVerifierUtil.verifyGoogleIdToken(
                    tokenResponse.getIdToken(), oAuthProperties.getGoogle().getClientId());

            // Extract user info to DTO
            GoogleUserInfoDTO googleUserInfo = GoogleUserInfoDTO.fromClaims(claims);
            String googleId = googleUserInfo.getId();
            String name = googleUserInfo.getName();
            String email = googleUserInfo.getEmail();
            // Check if email is verified
            if (Boolean.FALSE.equals(googleUserInfo.getEmailVerified())) {
                log.warn("New Google user is not verified: {}", googleUserInfo.getEmail());
            }

            return new ThirdPartyIdentity(OAuthProvider.GOOGLE, googleId, googleUserInfo,
                    generateSocialUsername(OAuthProvider.GOOGLE, null, email, name), name, googleUserInfo.getPicture());
        } catch (Exception e) {
            throw new BusinessException("Google login failed: {0}", e.getMessage(), e);
        }
    }

    /**
     * TikTok OAuth2 Login
     *
     * @param oAuthCredential OAuth credential
     * @return who the third party says this is
     */
    private ThirdPartyIdentity tikTokIdentity(OAuthCredential oAuthCredential) {
        try {
            // 1. Exchange TikTok code for tokens
            TikTokTokenResponseDTO tokenResponse = tikTokProvider.exchangeTikTokCodeForTokens(oAuthCredential);

            // 2. Get user info using access token
            TikTokUserInfoDTO tikTokUserInfo = tikTokProvider.getTikTokUserInfo(tokenResponse.getAccessToken());

            String openId = tikTokUserInfo.getOpenId();
            String displayName = tikTokUserInfo.getDisplayName();
            String photoUrl = tikTokUserInfo.getAvatarUrl100();

            // Check if email is verified
            if (Boolean.FALSE.equals(tikTokUserInfo.getIsVerified())) {
                log.warn("New TikTok user is not verified: {}", displayName);
            }

            return new ThirdPartyIdentity(OAuthProvider.TIKTOK, openId, tikTokUserInfo,
                    generateSocialUsername(OAuthProvider.TIKTOK, null, null, displayName), displayName, photoUrl);
        } catch (Exception e) {
            throw new BusinessException("TikTok login failed: {0}", e.getMessage(), e);
        }
    }

    /**
     * X (Twitter) OAuth2 Login
     *
     * @param oAuthCredential OAuth credential
     * @return who the third party says this is
     */
    private ThirdPartyIdentity xIdentity(OAuthCredential oAuthCredential) {
        try {
            // 1. Exchange X code for tokens
            XTokenResponseDTO tokenResponse = xProvider.exchangeXCodeForTokens(oAuthCredential);

            // 2. Get user info using access token
            XUserInfoDTO xUserInfo = xProvider.getXUserInfo(tokenResponse.getAccessToken());
            String xUserId = xUserInfo.getId();
            String username = xUserInfo.getUsername();
            String name = xUserInfo.getName();
            String profileImageUrl = xUserInfo.getProfileImageUrl();

            // Check if user is verified
            if (Boolean.FALSE.equals(xUserInfo.getVerified())) {
                log.warn("New X user is not verified: {}", name);
            }

            return new ThirdPartyIdentity(OAuthProvider.X, xUserId, xUserInfo,
                    generateSocialUsername(OAuthProvider.X, username, null, name), name, profileImageUrl);
        } catch (Exception e) {
            throw new BusinessException("X login failed: {0}", e.getMessage(), e);
        }
    }

    /**
     * LinkedIn OAuth2 Login
     *
     * @param oAuthCredential OAuth credential
     * @return who the third party says this is
     */
    private ThirdPartyIdentity linkedInIdentity(OAuthCredential oAuthCredential) {
        try {
            // 1. Exchange LinkedIn code for tokens
            LinkedInTokenResponseDTO tokenResponse = linkedInProvider.exchangeLinkedInCodeForTokens(oAuthCredential);

            // 2. Get user info using access token
            String accessToken = tokenResponse.getAccessToken();
            LinkedInUserInfoDTO linkedInUserInfo = linkedInProvider.getLinkedInUserInfo(accessToken);
            String linkedInId = linkedInUserInfo.getSub();
            String name = linkedInUserInfo.getName();
            String email = linkedInUserInfo.getEmail();
            String photoUrl = linkedInUserInfo.getPicture();

            // LinkedIn doesn't provide email verification status in this API
            log.info("LinkedIn user logged in: {}", name);

            return new ThirdPartyIdentity(OAuthProvider.LINKED_IN, linkedInId, linkedInUserInfo,
                    generateSocialUsername(OAuthProvider.LINKED_IN, null, email, name), name, photoUrl);
        } catch (Exception e) {
            throw new BusinessException("LinkedIn login failed: {0}", e.getMessage(), e);
        }
    }

}
