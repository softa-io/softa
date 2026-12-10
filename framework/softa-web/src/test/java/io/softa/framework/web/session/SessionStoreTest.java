package io.softa.framework.web.session;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.web.MockHttpServletRequest;

import io.softa.framework.base.constant.BaseConstant;
import io.softa.framework.base.constant.RedisConstant;
import io.softa.framework.base.exception.JSONException;
import io.softa.framework.orm.service.CacheService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Sessions are indexed by account, slide on use, and announce every removal.
 */
class SessionStoreTest {

    private static final Long ACCOUNT = 100L;
    private static final Long PROFILE = 7L;

    private final CacheService cacheService = mock(CacheService.class);
    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    private final SessionStore store = new SessionStore(cacheService, publisher);

    private static SessionRecord record(Long accountId) {
        return new SessionRecord(accountId, PROFILE, 1L, "ios", "1.2.0", null, null, LocalDateTime.now());
    }

    private void live(String sessionId, Long accountId, long secondsLeft) {
        when(cacheService.get(RedisConstant.SESSION + sessionId, SessionRecord.class)).thenReturn(record(accountId));
        when(cacheService.getExpire(RedisConstant.SESSION + sessionId)).thenReturn(secondsLeft);
        when(cacheService.clear(List.of(RedisConstant.SESSION + sessionId))).thenReturn(1L);
    }

    @Test
    void create_writesTheRecordForSevenDays_andIndexesItUnderTheAccount() {
        String sessionId = store.create(ACCOUNT, PROFILE, 1L, "android", "1.0.0", "Pixel 8", "15");

        ArgumentCaptor<Object> value = ArgumentCaptor.forClass(Object.class);
        verify(cacheService).save(eq(RedisConstant.SESSION + sessionId), value.capture(), eq(RedisConstant.ONE_WEEK));
        SessionRecord saved = (SessionRecord) value.getValue();
        assertThat(saved.accountId()).isEqualTo(ACCOUNT);
        assertThat(saved.profileId()).isEqualTo(PROFILE);
        assertThat(saved.platform()).isEqualTo("android");
        assertThat(saved.deviceModel()).isEqualTo("Pixel 8");
        assertThat(saved.osVersion()).isEqualTo("15");
        verify(cacheService).addToSet("account-sessions:" + ACCOUNT, sessionId, RedisConstant.ONE_WEEK);
    }

    @Test
    void touch_slidesOnlyOnceLessThanSixDaysAreLeft() {
        live("fresh", ACCOUNT, RedisConstant.ONE_WEEK - 60);
        store.touch("fresh");
        // At most one Redis write a day for an active client.
        verify(cacheService, never()).expire(anyString(), anyInt());
        verify(publisher, never()).publishEvent(any(SessionRenewedEvent.class));

        live("aging", ACCOUNT, RedisConstant.ONE_DAY * 5L);
        assertThat(store.touch("aging")).isPresent();
        verify(cacheService).expire(RedisConstant.SESSION + "aging", RedisConstant.ONE_WEEK);
        verify(cacheService).expire("account-sessions:" + ACCOUNT, RedisConstant.ONE_WEEK);
        // Announced once per slide, so a copy of "this session is alive" can follow it.
        verify(publisher).publishEvent(org.mockito.ArgumentMatchers.<SessionRenewedEvent>argThat(
                event -> event.sessionId().equals("aging") && event.session().accountId().equals(ACCOUNT)));
    }

    @Test
    void aValueOfAnEarlierShape_readsAsExpired() {
        // Earlier releases stored the bare account id; the release clears them, and a straggler
        // must not take the request down.
        when(cacheService.get(RedisConstant.SESSION + "legacy", SessionRecord.class))
                .thenThrow(new JSONException("cannot deserialize"));

        assertThat(store.touch("legacy")).isEmpty();
        verify(cacheService).clear(RedisConstant.SESSION + "legacy");
    }

    @Test
    void aRedisFailure_isNotTakenForAnUnreadableSession() {
        // A timeout says nothing about the session; deleting it would log a valid user out.
        when(cacheService.get(RedisConstant.SESSION + "s1", SessionRecord.class))
                .thenThrow(new IllegalStateException("Redis command timed out"));

        assertThatThrownBy(() -> store.touch("s1")).isInstanceOf(IllegalStateException.class);
        verify(cacheService, never()).clear(RedisConstant.SESSION + "s1");
    }

    @Test
    void create_dropsSessionsThatExpiredOnTheirOwnFromTheIndex() {
        when(cacheService.getSetMembers("account-sessions:" + ACCOUNT)).thenReturn(java.util.Set.of("gone", "alive"));
        when(cacheService.hasKey(RedisConstant.SESSION + "alive")).thenReturn(true);

        store.create(ACCOUNT, 7L, 1L, null, null, null, null);

        verify(cacheService).removeFromSet("account-sessions:" + ACCOUNT, "gone");
        verify(cacheService, never()).removeFromSet("account-sessions:" + ACCOUNT, "alive");
    }

    @Test
    void revoke_removesTheSessionAndItsIndexEntry_andAnnouncesWhy() {
        live("s1", ACCOUNT, 100);

        assertThat(store.revoke("s1", SessionRevokeReason.LOGOUT)).isTrue();

        verify(cacheService).clear(List.of(RedisConstant.SESSION + "s1"));
        verify(cacheService).removeFromSet("account-sessions:" + ACCOUNT, "s1");
        ArgumentCaptor<SessionRevokedEvent> event = ArgumentCaptor.forClass(SessionRevokedEvent.class);
        verify(publisher).publishEvent(event.capture());
        assertThat(event.getValue().reason()).isEqualTo(SessionRevokeReason.LOGOUT);
        assertThat(event.getValue().session().accountId()).isEqualTo(ACCOUNT);
    }

    @Test
    void revokeAccount_endsEverySessionButTheOneKept() {
        when(cacheService.getSetMembers("account-sessions:" + ACCOUNT)).thenReturn(Set.of("keep", "a", "b", "gone"));
        live("keep", ACCOUNT, 100);
        live("a", ACCOUNT, 100);
        live("b", ACCOUNT, 100);

        int revoked = store.revokeAccount(ACCOUNT, "keep", SessionRevokeReason.KICKED_BY_OTHER_DEVICE);

        assertThat(revoked).isEqualTo(2);
        verify(cacheService).clear(List.of(RedisConstant.SESSION + "a"));
        verify(cacheService).clear(List.of(RedisConstant.SESSION + "b"));
        verify(cacheService, never()).clear(List.of(RedisConstant.SESSION + "keep"));
        // A member that had already expired is dropped from the index, without an event.
        verify(cacheService).removeFromSet("account-sessions:" + ACCOUNT, "gone");
    }

    @Test
    void theApp_isReadFromTheHeaderOnly_evenWhenItAlsoCarriesACookie() {
        // An iOS URLSession keeps cookies unless told not to: the header is what counts.
        MockHttpServletRequest app = new MockHttpServletRequest();
        app.addHeader(SessionStore.APP_PLATFORM_HEADER, "ios");
        app.addHeader(BaseConstant.SESSION_ID_HEADER, "from-header");
        app.setCookies(new jakarta.servlet.http.Cookie(BaseConstant.SESSION_ID, "from-cookie"));
        assertThat(SessionStore.sessionIdOf(app)).isEqualTo("from-header");

        MockHttpServletRequest appWithCookieOnly = new MockHttpServletRequest();
        appWithCookieOnly.addHeader(SessionStore.APP_VERSION_HEADER, "1.0.0");
        appWithCookieOnly.setCookies(new jakarta.servlet.http.Cookie(BaseConstant.SESSION_ID, "from-cookie"));
        assertThat(SessionStore.sessionIdOf(appWithCookieOnly)).isNull();
        verify(publisher, never()).publishEvent(any());
    }

    @Test
    void web_isReadFromTheCookieOnly_aHeaderIsIgnored() {
        MockHttpServletRequest web = new MockHttpServletRequest();
        web.setCookies(new jakarta.servlet.http.Cookie(BaseConstant.SESSION_ID, "from-cookie"));
        web.addHeader(BaseConstant.SESSION_ID_HEADER, "from-header");
        assertThat(SessionStore.sessionIdOf(web)).isEqualTo("from-cookie");

        MockHttpServletRequest headerOnly = new MockHttpServletRequest();
        headerOnly.addHeader(BaseConstant.SESSION_ID_HEADER, "from-header");
        assertThat(SessionStore.sessionIdOf(headerOnly)).isNull();
        assertThat(SessionStore.sessionIdOf(new MockHttpServletRequest())).isNull();
    }

    @Test
    void aSessionServesOnlyTheKindOfClientItWasIssuedTo() {
        SessionRecord appSession = new SessionRecord(ACCOUNT, 7L, 1L, "ios", "1.0.0", null, null, LocalDateTime.now());
        SessionRecord webSession = new SessionRecord(ACCOUNT, 7L, 1L, null, null, null, null, LocalDateTime.now());
        MockHttpServletRequest app = new MockHttpServletRequest();
        app.addHeader(SessionStore.APP_PLATFORM_HEADER, "android");
        MockHttpServletRequest web = new MockHttpServletRequest();

        assertThat(SessionStore.sameClient(appSession, app)).isTrue();
        assertThat(SessionStore.sameClient(webSession, web)).isTrue();
        assertThat(SessionStore.sameClient(webSession, app)).isFalse();
        assertThat(SessionStore.sameClient(appSession, web)).isFalse();
        // Only a version said, no platform: still the APP, on both sides.
        SessionRecord versionOnly = new SessionRecord(ACCOUNT, 7L, 1L, null, "1.0.0", null, null, LocalDateTime.now());
        assertThat(versionOnly.isApp()).isTrue();
    }

    @Test
    void endingASessionForAnUnavailableOrg_leavesAMarkForAsLongAsTheSessionHadLeft_otherReasonsDoNot() {
        // Ended by HR or the leaving-date job while nobody was calling: the next request may come
        // hours later, and must still be told the organisation is closed, not that the session ran out.
        live("frozen", ACCOUNT, RedisConstant.ONE_WEEK);
        live("loggedOut", ACCOUNT, RedisConstant.ONE_WEEK);
        when(cacheService.getExpire("session:frozen")).thenReturn(5L * RedisConstant.ONE_DAY);

        store.revoke("frozen", SessionRevokeReason.ORG_UNAVAILABLE);
        store.revoke("loggedOut", SessionRevokeReason.LOGOUT);

        verify(cacheService).save(eq(SessionStore.ORG_UNAVAILABLE_SESSIONS + "frozen"), any(SessionRecord.class),
                eq(5 * RedisConstant.ONE_DAY));
        verify(cacheService, never()).save(eq(SessionStore.ORG_UNAVAILABLE_SESSIONS + "loggedOut"), any(), anyInt());
    }

    @Test
    void theMark_keepsAMinuteForRequestsInFlight_andAFullLifetimeWhenTheSessionsTimeIsUnknown() {
        live("almostOut", ACCOUNT, RedisConstant.ONE_WEEK);
        live("noExpiry", ACCOUNT, RedisConstant.ONE_WEEK);
        when(cacheService.getExpire("session:almostOut")).thenReturn(5L);
        when(cacheService.getExpire("session:noExpiry")).thenReturn(-1L);

        store.revoke("almostOut", SessionRevokeReason.ORG_UNAVAILABLE);
        store.revoke("noExpiry", SessionRevokeReason.ORG_UNAVAILABLE);

        verify(cacheService).save(eq(SessionStore.ORG_UNAVAILABLE_SESSIONS + "almostOut"), any(SessionRecord.class),
                eq(RedisConstant.ONE_MINUTES));
        verify(cacheService).save(eq(SessionStore.ORG_UNAVAILABLE_SESSIONS + "noExpiry"), any(SessionRecord.class),
                eq(SessionStore.TTL_SECONDS));
    }

    @Test
    void aSecondRevokeOfTheSameSession_doesNotStretchTheMarkToAFullLifetime() {
        // Two requests read the session before either removes it. The first marks it for the time
        // the session had left and takes the key; the second then finds the key gone. Marking again
        // with "unknown" would rewrite the mark to a fresh session's week.
        live("raced", ACCOUNT, RedisConstant.ONE_WEEK);
        when(cacheService.getExpire("session:raced")).thenReturn(-2L);

        store.revoke("raced", SessionRevokeReason.ORG_UNAVAILABLE);

        verify(cacheService, never()).save(eq(SessionStore.ORG_UNAVAILABLE_SESSIONS + "raced"), any(), anyInt());
    }

    @Test
    void endedForUnavailableOrg_readsTheMark() {
        when(cacheService.get(SessionStore.ORG_UNAVAILABLE_SESSIONS + "frozen", SessionRecord.class))
                .thenReturn(record(ACCOUNT));

        assertThat(store.endedForUnavailableOrg("frozen")).map(SessionRecord::profileId).contains(PROFILE);
        assertThat(store.endedForUnavailableOrg("other")).isEmpty();
        assertThat(store.endedForUnavailableOrg(null)).isEmpty();
    }

    @Test
    void twoRequestsRevokingTheSameSession_announceItOnce() {
        live("s1", ACCOUNT, 100);
        // The second caller read the session too, but its delete found the key already gone.
        when(cacheService.clear(List.of(RedisConstant.SESSION + "s1"))).thenReturn(1L, 0L);

        assertThat(store.revoke("s1", SessionRevokeReason.ORG_UNAVAILABLE)).isTrue();
        assertThat(store.revoke("s1", SessionRevokeReason.ORG_UNAVAILABLE)).isFalse();

        verify(publisher).publishEvent(any(SessionRevokedEvent.class));
    }

    @Test
    void aMark_isIndexedUnderItsPerson_soACredentialChangeCanTakeThemAllBack() {
        live("frozen", ACCOUNT, RedisConstant.ONE_WEEK);
        store.revoke("frozen", SessionRevokeReason.ORG_UNAVAILABLE);
        verify(cacheService).addToSet(SessionStore.ORG_UNAVAILABLE_BY_PERSON + PROFILE, "frozen", SessionStore.TTL_SECONDS);

        when(cacheService.getSetMembers(SessionStore.ORG_UNAVAILABLE_BY_PERSON + PROFILE)).thenReturn(Set.of("frozen"));
        when(cacheService.clear(List.of(SessionStore.ORG_UNAVAILABLE_SESSIONS + "frozen"))).thenReturn(1L);

        assertThat(store.clearOrgUnavailableMarks(PROFILE)).isEqualTo(1);
        verify(cacheService).clear(List.of(SessionStore.ORG_UNAVAILABLE_SESSIONS + "frozen"));
        verify(cacheService).removeFromSet(SessionStore.ORG_UNAVAILABLE_BY_PERSON + PROFILE, "frozen");
        assertThat(store.clearOrgUnavailableMarks(null)).isZero();
    }

    @Test
    void clearingAPersonsMarks_keepsTheIndexEntryOfASessionMarkedMeanwhile() {
        // The index as Redis holds it: "frozen" when read, "later" marked right after the read and before the clear.
        // Deleting the whole index would lose "later", and the next credential change would no longer find its mark.
        String personKey = SessionStore.ORG_UNAVAILABLE_BY_PERSON + PROFILE;
        Set<String> index = new java.util.HashSet<>(Set.of("frozen"));
        when(cacheService.getSetMembers(personKey)).thenAnswer(invocation -> {
            Set<String> read = Set.copyOf(index);
            index.add("later");
            return read;
        });
        org.mockito.Mockito.doAnswer(invocation -> index.remove(invocation.<String>getArgument(1)))
                .when(cacheService).removeFromSet(org.mockito.ArgumentMatchers.eq(personKey), anyString());
        org.mockito.Mockito.doAnswer(invocation -> {
            index.clear();
            return null;
        }).when(cacheService).clear(personKey);

        store.clearOrgUnavailableMarks(PROFILE);

        assertThat(index).containsExactly("later");
        verify(cacheService).clear(List.of(SessionStore.ORG_UNAVAILABLE_SESSIONS + "frozen"));
    }

    @Test
    void aSignOutThatTakesTheSession_takesAMarkARacingRevokeLeftWithIt() {
        // An org-unavailable revoke marked the session, then a sign-out removed it first: the session ended because
        // the person signed out, and presenting it must not offer the other companies.
        live("signedOut", ACCOUNT, RedisConstant.ONE_WEEK);

        assertThat(store.revoke("signedOut", SessionRevokeReason.LOGOUT)).isTrue();

        verify(cacheService).clear(List.of(SessionStore.ORG_UNAVAILABLE_SESSIONS + "signedOut",
                SessionStore.ORG_UNAVAILABLE_REENTRY + "signedOut"));
    }

    @Test
    void anOrgUnavailableRevoke_keepsTheMarkItWrote() {
        live("frozen", ACCOUNT, RedisConstant.ONE_WEEK);

        store.revoke("frozen", SessionRevokeReason.ORG_UNAVAILABLE);

        verify(cacheService, never()).clear(SessionStore.ORG_UNAVAILABLE_SESSIONS + "frozen");
        verify(cacheService, never()).clear(List.of(SessionStore.ORG_UNAVAILABLE_SESSIONS + "frozen",
                SessionStore.ORG_UNAVAILABLE_REENTRY + "frozen"));
    }

    @Test
    void anEndedSession_offersReentryForAMinuteOnly_whileTheMarkKeepsTheTimeItHadLeft() {
        // The mark says why for days; the sign-in token into the person's other companies is offered
        // only to whoever presents the session in the minute after it ended — the person who was using it.
        live("frozen", ACCOUNT, RedisConstant.ONE_WEEK);
        when(cacheService.getExpire("session:frozen")).thenReturn(5L * RedisConstant.ONE_DAY);

        store.revoke("frozen", SessionRevokeReason.ORG_UNAVAILABLE);

        verify(cacheService).save(eq(SessionStore.ORG_UNAVAILABLE_SESSIONS + "frozen"), any(SessionRecord.class),
                eq(5 * RedisConstant.ONE_DAY));
        verify(cacheService).save(SessionStore.ORG_UNAVAILABLE_REENTRY + "frozen", "1", RedisConstant.ONE_MINUTES);
    }

    @Test
    void reentryOpen_readsTheWindow() {
        when(cacheService.get(SessionStore.ORG_UNAVAILABLE_REENTRY + "fresh")).thenReturn("1");

        assertThat(store.reentryOpen("fresh")).isTrue();
        assertThat(store.reentryOpen("later")).isFalse();
        assertThat(store.reentryOpen(null)).isFalse();
    }

    @Test
    void aRaceThatFindsTheSessionGone_opensNoWindowEither() {
        live("raced", ACCOUNT, RedisConstant.ONE_WEEK);
        when(cacheService.getExpire("session:raced")).thenReturn(-2L);

        store.revoke("raced", SessionRevokeReason.ORG_UNAVAILABLE);

        verify(cacheService, never()).save(eq(SessionStore.ORG_UNAVAILABLE_REENTRY + "raced"), any(), anyInt());
    }

    @Test
    void aCredentialChange_closesTheWindowWithTheMarks() {
        when(cacheService.getSetMembers(SessionStore.ORG_UNAVAILABLE_BY_PERSON + PROFILE)).thenReturn(Set.of("frozen"));

        store.clearOrgUnavailableMarks(PROFILE);

        verify(cacheService).clear(List.of(SessionStore.ORG_UNAVAILABLE_REENTRY + "frozen"));
    }
}
