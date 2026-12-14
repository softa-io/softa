package io.softa.starter.user.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.softa.framework.base.constant.BaseConstant;
import io.softa.framework.base.context.UserInfo;
import io.softa.framework.base.enums.ResponseCode;
import io.softa.framework.base.enums.SystemUser;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.exception.UserNotFoundException;
import io.softa.framework.orm.annotation.SwitchUser;
import io.softa.framework.web.response.ApiResponse;
import io.softa.framework.web.session.SessionErrorCodes;
import io.softa.framework.web.session.SessionRecord;
import io.softa.framework.web.session.SessionRevokeReason;
import io.softa.framework.web.session.SessionStore;
import io.softa.framework.web.utils.CookieUtils;
import io.softa.starter.user.dto.*;
import io.softa.starter.user.service.LoginService;
import io.softa.starter.user.service.impl.LoginHistoryRecorder;
import io.softa.starter.user.service.UserInvitationService;
import io.softa.starter.user.service.AccountInfoService;
import io.softa.starter.user.service.OAuth2Service;
import io.softa.starter.user.util.ClientInfo;
import io.softa.starter.user.enums.LoginMethod;

/**
 * Login Controller
 * login, register, forget password, reset password, force-reset password
 *
 * <p>Every token these endpoints take (pre-auth, invitation) travels in the request body, never in
 * the URL: a query string is copied into access logs, proxies and browser history, and each of
 * these tokens mints a session or binds a person — the invite link itself is the one unavoidable
 * URL carrier, and the follow-up calls must not repeat it.
 */
@Slf4j
@Tag(name = "Login")
@RestController
@RequestMapping("/login")
public class LoginController {

    @Autowired
    private LoginService loginService;

    /** The /join endpoints delegate the token work to the invitation service. */
    @Autowired
    private UserInvitationService invitationService;

    /** Builds the session payload once an account is chosen. */
    @Autowired
    private AccountInfoService accountInfoService;

    @Autowired
    private OAuth2Service oAuth2Service;

    /** Reads the session behind an authenticated call, and drops the one a switch replaces. */
    @Autowired
    private SessionStore sessionStore;

    @Autowired
    private LoginHistoryRecorder loginHistory;

    /**
     * Login by Apple ID
     * Set cookie with session id
     */
    @PostMapping("/loginByApple")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<UserInfo> loginByApple(@RequestBody @Valid AppleLoginDTO appleLoginDTO,
                    HttpServletResponse response) {
        UserInfo userInfo = oAuth2Service.loginByApple(appleLoginDTO.getToken());
        // A third party vouched for one account: no mobile or email was proven to this server.
        String sessionId = loginService.openSession(userInfo.getUserId(), LoginMethod.APPLE_ID, null);
        CookieUtils.setCookie(response, BaseConstant.SESSION_ID, sessionId);
        return ApiResponse.success(accountInfoService.withPhotoUrl(userInfo));
    }

    /**
     * Login by OAuth2
     * Set cookie with session id
     */
    @PostMapping("/loginByOAuth2")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<UserInfo> loginByOAuth2(@RequestBody @Valid OAuthCredential oAuthCredential,
            HttpServletResponse response) {
        UserInfo userInfo = oAuth2Service.loginByOAuth2(oAuthCredential);
        String sessionId = loginService.openSession(userInfo.getUserId(),
                thirdPartyMethod(oAuthCredential), null);
        CookieUtils.setCookie(response, BaseConstant.SESSION_ID, sessionId);
        return ApiResponse.success(accountInfoService.withPhotoUrl(userInfo));
    }

    /**
     * Login by email verification code
     * Set cookie with session id
     */
    @PostMapping("/loginByEmailCode")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<AuthenticationResult> loginByEmail(@RequestBody @Valid EmailCodeDTO emailCodeDTO,
            HttpServletResponse response) {
        return this.issueOrAskForCompany(
                loginService.authenticateByCode(emailCodeDTO.getEmail(), emailCodeDTO.getVerificationCode()), response);
    }

    /**
     * Login by mobile verification code
     * Set cookie with session id
     */
    @PostMapping("/loginByMobileCode")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<AuthenticationResult> loginByMobileCode(@RequestBody @Valid MobileCodeDTO mobileCodeDTO,
            HttpServletResponse response) {
        return this.issueOrAskForCompany(
                loginService.authenticateByCode(mobileCodeDTO.getMobile(), mobileCodeDTO.getVerificationCode()),
                response);
    }

    @PostMapping("/sendEmailCode")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<Void> sendEmailCode(@RequestBody @Valid SendEmailCodeDTO body) {
        loginService.sendEmailCode(body.getEmail());
        return ApiResponse.success();
    }

    @PostMapping("/sendMobileCode")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<Void> sendMobileCode(@RequestBody @Valid SendMobileCodeDTO body) {
        loginService.sendMobileCode(body.getMobile());
        return ApiResponse.success();
    }


    /**
     * Sign in to one tenant's account with its user name and password. The tenant code says whose
     * user name it is.
     */
    @PostMapping("/loginByPassword")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<AuthenticationResult> loginByPassword(@RequestBody @Valid IdentifierPasswordDTO dto,
            HttpServletResponse response) {
        return this.issueOrAskForCompany(
                loginService.authenticateByPassword(dto.getTenantCode(), dto.getUsername(), dto.getPassword()),
                response);
    }

    /**
     * The /join landing check — may this token proceed, and if not, why.
     *
     * <p>Public by necessity: whoever opened the link has no session yet. It reveals only masked
     * contacts and the company name, so a leaked token yields recognition, not usable details.
     */
    @Operation(summary = "Check an invitation link and return what the join page should show")
    @PostMapping("/joinEntry")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<JoinEntry> joinEntry(@RequestBody @Valid JoinTokenDTO dto) {
        return ApiResponse.success(invitationService.inspectJoinToken(dto.getToken()));
    }

    /**
     * Send a verification code to the channel the invitation names, without the caller ever seeing
     * the address. The join page only has masked contacts, so it cannot use the plaintext
     * send-code endpoints — and it must not, or a leaked link would become an address oracle.
     */
    @Operation(summary = "Send a verification code to the invitation's own email or mobile")
    @PostMapping("/sendJoinCode")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<Void> sendJoinCode(@RequestBody @Valid JoinCodeRequestDTO dto) {
        loginService.sendJoinCode(dto.getToken(), dto.getChannel());
        return ApiResponse.success();
    }

    @Operation(summary = "Verify the join code: the invitation's own mobile or email is in the caller's hands")
    @PostMapping("/verifyJoinCode")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<JoinVerification> verifyJoinCode(@RequestBody @Valid VerifyJoinCodeDTO dto) {
        return ApiResponse.success(
                loginService.verifyJoinCode(dto.getToken(), dto.getChannel(), dto.getVerificationCode()));
    }

    @Operation(summary = "Accept the invitation: activate the account and sign in to it")
    @PostMapping("/confirmJoin")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<AuthenticationResult> confirmJoin(@RequestBody @Valid ConfirmJoinDTO dto,
            HttpServletResponse response) {
        return this.issueOrAskForCompany(loginService.confirmJoin(dto.getToken(), dto.getProof()), response);
    }

    /**
     * Open the session when the sign-in resolved to an account; otherwise hand the result back as it
     * is — a choice of tenant, or an administrator-set password to replace first.
     */
    private ApiResponse<AuthenticationResult> issueOrAskForCompany(AuthenticationResult result,
            HttpServletResponse response) {
        if (result.isResolved()) {
            result = handOver(result, loginService.openSession(result), response);
        }
        return ApiResponse.success(result);
    }

    /**
     * Hand a new session to its client the one way that client carries it: the APP gets it in the
     * body and sends it back as {@code X-Session-Id}; Web and H5 get the cookie, which page scripts
     * cannot read, and never a copy in the body. The APP gets no cookie either: it keeps none, and a
     * cookie it did keep would be ignored (see {@link SessionStore#sessionIdOf}).
     */
    private static AuthenticationResult handOver(AuthenticationResult result, String sessionId,
                                                 HttpServletResponse response) {
        if (ClientInfo.current().isApp()) {
            return result.withSessionToken(sessionId);
        }
        CookieUtils.setCookie(response, BaseConstant.SESSION_ID, sessionId);
        return result;
    }

    @Operation(summary = "Replace an administrator-set password with the sign-in token, then enter the account")
    @PostMapping("/setFirstPassword")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<AuthenticationResult> setFirstPassword(@RequestBody @Valid LoginSetFirstPasswordDTO dto,
            HttpServletRequest request, HttpServletResponse response) {
        // Signed in already when the step came from a switch of tenant: that session is the one left.
        String previousSessionId = SessionStore.sessionIdOf(request);
        SessionRecord previous = previousSessionId == null ? null
                : sessionStore.peek(previousSessionId)
                        .filter(session -> SessionStore.sameClient(session, request)).orElse(null);
        ApiResponse<AuthenticationResult> answer = this.issueOrAskForCompany(
                loginService.setFirstPassword(dto.getAuthToken(), dto.getNewPassword()), response);
        UserInfo entered = answer.getData().userInfo();
        if (previous != null && entered != null && !previous.accountId().equals(entered.getUserId())) {
            sessionStore.revoke(previousSessionId, SessionRevokeReason.SWITCHED_TENANT);
            loginHistory.recordSwitch(previous.accountId(), entered.getUserId(), entered.getTenantId());
        }
        return answer;
    }

    @Operation(summary = "List the accounts the sign-in token's mobile or email opens")
    @PostMapping("/listTenants")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<List<AccountOption>> listTenants(@RequestBody @Valid AuthTokenDTO dto) {
        return ApiResponse.success(loginService.listTenants(dto.getAuthToken()));
    }

    /**
     * Enter one company, issuing the session.
     *
     * <p>The service verifies the account really belongs to this person before returning its
     * account id — naming someone else's would otherwise mint a session in a company the caller
     * is not a member of.
     */
    @Operation(summary = "Enter the chosen company and issue the session")
    @PostMapping("/selectTenant")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<AuthenticationResult> selectTenant(@RequestBody @Valid SelectTenantDTO dto,
            HttpServletResponse response) {
        // The person is read from the token inside the service, never from the request. Same
        // response shape as the authentication endpoints, so the client has one contract to handle.
        return this.issueOrAskForCompany(
                loginService.selectTenant(dto.getAuthToken(), dto.getAccountId()), response);
    }

    /**
     * The accounts the session's proven mobile or email opens. A session that has proven neither —
     * it signed in with a password — is answered {@code SWITCH_NEEDS_VERIFICATION}, with the
     * account's own contacts to send a code to; {@code SWITCH_UNAVAILABLE} when it has none.
     */
    @Operation(summary = "List the tenants the signed-in session can switch to")
    @GetMapping("/myTenants")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<List<AccountOption>> myTenants(HttpServletRequest request) {
        return ApiResponse.success(loginService.myTenants(this.sessionOf(request, this.sessionIdOf(request))));
    }

    @Operation(summary = "Send a code to the signed-in account's own mobile or email, to prove it before switching")
    @PostMapping("/sendSwitchCode")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<Void> sendSwitchCode(@RequestBody @Valid SwitchCodeDTO dto, HttpServletRequest request) {
        loginService.sendSwitchCode(this.sessionOf(request, this.sessionIdOf(request)), dto.getChannel());
        return ApiResponse.success();
    }

    @Operation(summary = "Verify that code; the session may then switch for as long as the sign-in lasts")
    @PostMapping("/verifySwitchCode")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<List<AccountOption>> verifySwitchCode(@RequestBody @Valid SwitchCodeDTO dto,
            HttpServletRequest request) {
        String sessionId = this.sessionIdOf(request);
        return ApiResponse.success(loginService.verifySwitchCode(sessionId, this.sessionOf(request, sessionId),
                dto.getChannel(), dto.getVerificationCode()));
    }

    /**
     * Move the session to another account its proven mobile or email opens.
     *
     * <p>The new session is opened before the old one is ended: a switch that is refused leaves the
     * person where they were. The identifier is carried over, so the new session can switch again.
     */
    @Operation(summary = "Switch the signed-in session to another tenant")
    @PostMapping("/switchTenant")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<AuthenticationResult> switchTenant(@RequestBody @Valid SwitchTenantDTO dto,
            HttpServletRequest request, HttpServletResponse response) {
        String previousSessionId = this.sessionIdOf(request);
        SessionRecord previous = this.sessionOf(request, previousSessionId);
        AuthenticationResult result = loginService.switchTenant(previous, dto.getAccountId());
        if (!result.isResolved()) {
            // The account there still holds an administrator-set password. The person stays where
            // they are and replaces it first; setFirstPassword is what moves them.
            return ApiResponse.success(result);
        }
        String sessionId = loginService.openSession(result);
        sessionStore.revoke(previousSessionId, SessionRevokeReason.SWITCHED_TENANT);
        loginHistory.recordSwitch(previous.accountId(), result.userInfo().getUserId(),
                result.userInfo().getTenantId());
        return ApiResponse.success(handOver(result, sessionId, response));
    }

    /**
     * Leave the tenant for the tenant list. The session ends either way; what comes back is the
     * list and a sign-in token when the session had proven a mobile or an email, and
     * {@code signInRequired} when it had not — a password opened that one account, so there is no
     * list to go back to.
     */
    @Operation(summary = "Leave the current tenant and return to the tenant list")
    @PostMapping("/leaveTenant")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<AuthenticationResult> leaveTenant(HttpServletRequest request,
                                                         HttpServletResponse response) {
        String sessionId = this.sessionIdOf(request);
        AuthenticationResult result = loginService.leaveTenant(this.sessionOf(request, sessionId));
        sessionStore.revoke(sessionId, SessionRevokeReason.LEFT_TENANT);
        CookieUtils.clearCookie(response, BaseConstant.SESSION_ID);
        return ApiResponse.success(result);
    }

    /**
     * The session id this request carries, read the way {@code ContextBuilder} reads it — the
     * {@code X-Session-Id} header for the APP, the cookie for Web — so these endpoints authenticate
     * the same way every other endpoint does.
     *
     * <p>Read here rather than taken from the Context on purpose. {@code /login/**} is anonymous at
     * the context filter and public in the permission gate, so an UNAUTHENTICATED caller reaches
     * these handlers and the bound Context carries no userId at all. Assuming the framework had
     * gated them would make both endpoints answer for whoever asked.
     */
    private String sessionIdOf(HttpServletRequest request) {
        String sessionId = SessionStore.sessionIdOf(request);
        if (sessionId == null) {
            throw sessionExpired("Session ID is missing");
        }
        return sessionId;
    }

    /**
     * The live session behind a request. These endpoints run outside the session filter (they act
     * on the session itself), so the two checks the filter makes are made here: the session exists,
     * and it is presented by the kind of client it was issued to.
     */
    private SessionRecord sessionOf(HttpServletRequest request, String sessionId) {
        SessionRecord session = sessionStore.peek(sessionId)
                .orElseThrow(() -> sessionExpired("Invalid session ID"));
        if (!SessionStore.sameClient(session, request)) {
            throw sessionExpired("This session belongs to another kind of client.");
        }
        return session;
    }

    /** How a third-party sign-in is recorded on the session and in the login history. */
    private static LoginMethod thirdPartyMethod(OAuthCredential credential) {
        return switch (credential.getProvider()) {
            case APPLE -> LoginMethod.APPLE_ID;
            case GOOGLE -> LoginMethod.GOOGLE;
            case TIKTOK -> LoginMethod.TIKTOK;
            case X -> LoginMethod.X;
            case LINKED_IN -> LoginMethod.LINKEDIN;
        };
    }

    private static UserNotFoundException sessionExpired(String message) {
        UserNotFoundException e = new UserNotFoundException(message);
        e.withErrorCode(SessionErrorCodes.SESSION_EXPIRED);
        return e;
    }

    @Operation(summary = "Mail a password-reset link for the account with this email in the named tenant")
    @PostMapping("/forgetPassword")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<Void> forgotPassword(@RequestBody @Valid ForgotPasswordDTO forgotPasswordDTO) {
        loginService.forgetPassword(forgotPasswordDTO.getTenantCode(), forgotPasswordDTO.getEmail());
        return ApiResponse.success();
    }

    @Operation(summary = "Reset the password of one tenant's account with a verification code")
    @PostMapping("/resetPasswordByCode")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<Void> resetPasswordByCode(@RequestBody @Valid ResetPasswordByCodeDTO dto) {
        loginService.resetPasswordByCode(dto.getTenantCode(), dto.getIdentifier(), dto.getVerificationCode(),
                dto.getNewPassword());
        return ApiResponse.success();
    }

    @Operation(summary = "Check a password-reset code without spending it; answers the accounts, one per "
            + "organization, whose password it can set — the person picks one")
    @PostMapping("/checkResetCode")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<List<ResettableAccount>> checkResetCode(@RequestBody @Valid CheckResetCodeDTO dto) {
        return ApiResponse.success(loginService.checkResetCode(dto.getIdentifier(), dto.getVerificationCode()));
    }

    @PostMapping("/resetPassword")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<Void> resetPassword(@RequestBody @Valid ResetPasswordDTO resetPasswordDTO) {
        loginService.resetPassword(resetPasswordDTO.getToken(), resetPasswordDTO.getNewPassword());
        return ApiResponse.success();
    }

    /**
     * Validate an invitation / reset token for the public set-password page (greets the holder with
     * the email; never reveals why an invalid token failed).
     */
    @PostMapping("/inviteInfo")
    @SwitchUser(SystemUser.REGISTERED_USER)
    public ApiResponse<InvitationInfo> inviteInfo(@RequestBody @Valid InviteInfoDTO body) {
        return ApiResponse.success(loginService.inviteInfo(body.getToken()));
    }

}