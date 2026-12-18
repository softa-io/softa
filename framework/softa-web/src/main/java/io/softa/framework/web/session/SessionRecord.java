package io.softa.framework.web.session;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * What a session stands for: one account in one tenant, how its holder signed in, and the client it
 * was issued to.
 *
 * <p>Stored as the value of {@code session:{sessionId}}.
 *
 * <p>{@code provenIdentifier} is what lets a session reach beyond its own account. A verification code
 * proves that a mobile number or an email address is in the holder's hands, and that opens every
 * account registered with it, in any tenant; a password proves one account and nothing more. So a
 * session that carries an identifier may switch to the other accounts registered with it, and one that
 * carries none has to prove one first.
 *
 * @param accountId  the account the session enters
 * @param tenantId   the account's tenant
 * @param loginMethod how the holder signed in — the login module's own name for it (password, SMS code,
 *                   email code, …); null on a session issued before it was recorded
 * @param provenIdentifier the mobile number (E.164) or email address a verification code has proven
 *                   to be the holder's, at sign-in or since; null when none has been
 * @param platform   {@code ios} / {@code android} for the APP, null for Web and H5
 * @param appVersion APP version from {@code X-App-Version}, null for Web and H5
 * @param deviceModel device model from {@code X-Device-Model}, null when the client does not send it
 * @param osVersion  operating system version from {@code X-OS-Version}, null when the client does not send it
 * @param issuedAt   when the session was issued
 */
public record SessionRecord(Long accountId, Long tenantId, String loginMethod, String provenIdentifier,
                            String platform, String appVersion, String deviceModel, String osVersion,
                            LocalDateTime issuedAt) implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * Whether the session was issued to the APP: it named its platform or its version when it signed
     * in. A session issued before either was recorded reads as Web's.
     */
    public boolean isApp() {
        return platform != null || appVersion != null;
    }

    /** This session, now carrying an identifier a verification code has just proven. */
    public SessionRecord withProvenIdentifier(String identifier) {
        return new SessionRecord(accountId, tenantId, loginMethod, identifier,
                platform, appVersion, deviceModel, osVersion, issuedAt);
    }
}
