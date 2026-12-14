package io.softa.starter.user.service.impl;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.base.security.PasswordUtils;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.service.CacheService;
import io.softa.framework.orm.service.ModelService;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.entity.UserCredential;
import io.softa.starter.user.service.UserCredentialService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * An account's password belongs to that account alone: stored in its tenant, counted and locked
 * against it, removed with it.
 */
class UserCredentialServiceTest {

    private static final Long TENANT = 3L;
    private static final Long ACCOUNT = 100L;
    private static final Long ROW = 55L;
    private static final String PASSWORD = "Str0ngPass";

    /** SHA-512 over salt + "Str0ngPass", in hex — as an earlier release stored it. */
    private static final String LEGACY_SALT = "0123456789abcdef0123456789abcdef";
    private static final String LEGACY_HASH = "11e2c4325ec46e77f568ed57613b0f319e8e6f853bf6518db74c91d5a6ab0a4b"
            + "c9b2069f527f37b552612943c9a37c236826761f0151944bd2b52f12e06e3964";

    @SuppressWarnings("unchecked")
    private final ModelService<Long> modelService = mock(ModelService.class);
    private final CacheService cacheService = mock(CacheService.class);
    private final UserCredentialServiceImpl service = spy(new UserCredentialServiceImpl(cacheService));

    UserCredentialServiceTest() {
        ReflectionTestUtils.setField(service, "modelService", modelService);
    }

    private static UserAccount account() {
        UserAccount account = new UserAccount();
        account.setId(ACCOUNT);
        account.setTenantId(TENANT);
        return account;
    }

    private static UserCredential stored(String hash, String salt) {
        UserCredential credential = new UserCredential();
        credential.setId(ROW);
        credential.setTenantId(TENANT);
        credential.setAccountId(ACCOUNT);
        credential.setPassword(hash);
        credential.setPasswordSalt(salt);
        return credential;
    }

    private void rowIs(UserCredential credential) {
        doReturn(Optional.ofNullable(credential)).when(service).searchOne(any(Filters.class));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ArgumentCaptor<Map<String, Object>> fields() {
        return (ArgumentCaptor) ArgumentCaptor.forClass(Map.class);
    }

    // ── comparing ────────────────────────────────────────────────────

    @Test
    void noCredential_neverMatches() {
        assertThat(service.matchesPassword(null, PASSWORD)).isFalse();
        assertThat(service.matchesPassword(stored(null, null), PASSWORD)).isFalse();
        verifyNoInteractions(modelService);
    }

    @Test
    void aCurrentHash_matches_withoutAWrite() {
        assertThat(service.matchesPassword(stored(PasswordUtils.hash(PASSWORD), null), PASSWORD)).isTrue();
        assertThat(service.matchesPassword(stored(PasswordUtils.hash(PASSWORD), null), "Wr0ngPass")).isFalse();
        verifyNoInteractions(modelService);
    }

    @Test
    void anOldHash_matches_andIsStoredAgainInTheCurrentScheme_onlyWhileItIsStillTheRowsHash() {
        UserCredential credential = stored(LEGACY_HASH, LEGACY_SALT);
        ArgumentCaptor<Filters> where = ArgumentCaptor.forClass(Filters.class);
        ArgumentCaptor<Map<String, Object>> written = fields();
        when(modelService.updateByFilter(eq("UserCredential"), where.capture(), written.capture())).thenReturn(1);

        assertThat(service.matchesPassword(credential, PASSWORD)).isTrue();

        assertThat(written.getValue()).containsOnlyKeys("password", "passwordSalt");
        assertThat(written.getValue()).containsEntry("passwordSalt", null);
        String upgraded = (String) written.getValue().get("password");
        assertThat(PasswordUtils.matches(PASSWORD, upgraded, null)).isTrue();
        assertThat(PasswordUtils.needsRehash(upgraded)).isFalse();
        assertThat(where.getValue().toString())
                .contains("[\"id\",\"=\"," + ROW + "]")
                .contains("[\"password\",\"=\",\"" + LEGACY_HASH + "\"]");
        assertThat(credential.getPassword()).isEqualTo(upgraded);
        assertThat(credential.getPasswordSalt()).isNull();
    }

    @Test
    void aWrongPassword_neverMatches_andNeverWrites_inEitherScheme() {
        assertThat(service.matchesPassword(stored(LEGACY_HASH, LEGACY_SALT), "Str0ngPasS")).isFalse();
        assertThat(service.matchesPassword(stored(PasswordUtils.hash(PASSWORD), null), "Str0ngPasS")).isFalse();

        verifyNoInteractions(modelService);
    }

    @Test
    void anEmptyPassword_neverMatches_andNeverWrites() {
        UserCredential credential = stored(LEGACY_HASH, LEGACY_SALT);

        assertThat(service.matchesPassword(credential, "")).isFalse();
        assertThat(service.matchesPassword(credential, "   ")).isFalse();
        assertThat(service.matchesPassword(credential, null)).isFalse();

        verifyNoInteractions(modelService);
    }

    @Test
    void theStoredHashFitsInItsColumn() throws Exception {
        // The type default for a String field is 64 characters. The hash is longer (87 today, 128 for
        // a row still in the old SHA-512 scheme), so a column declared without a length would
        // truncate every password on write.
        int declared = UserCredential.class.getDeclaredField("password")
                .getAnnotation(io.softa.framework.orm.annotation.Field.class).length();

        assertThat(PasswordUtils.hash(PASSWORD).length()).isGreaterThan(64).isLessThanOrEqualTo(declared);
        assertThat(LEGACY_HASH.length()).isLessThanOrEqualTo(declared);
    }

    // ── storing ──────────────────────────────────────────────────────

    @Test
    void aFirstPassword_createsTheRow_inTheAccountsTenant() {
        rowIs(null);
        ArgumentCaptor<UserCredential> created = ArgumentCaptor.forClass(UserCredential.class);
        doReturn(ROW).when(service).createOne(created.capture());

        service.setPassword(account(), PASSWORD);

        assertThat(created.getValue().getTenantId()).isEqualTo(TENANT);
        assertThat(created.getValue().getAccountId()).isEqualTo(ACCOUNT);
        assertThat(PasswordUtils.matches(PASSWORD, created.getValue().getPassword(), null)).isTrue();
        assertThat(created.getValue().getInitialPassword()).isFalse();
        verify(cacheService).clear("login:pwd-failures:account:" + ACCOUNT);
    }

    @Test
    void aDeploymentWithoutTenants_storesAPasswordForAnAccountWithNone() {
        // Its accounts carry no tenant, and the model layer adds no tenant condition there: no tenant is no error.
        rowIs(null);
        ArgumentCaptor<UserCredential> created = ArgumentCaptor.forClass(UserCredential.class);
        doReturn(ROW).when(service).createOne(created.capture());
        UserAccount withoutTenant = account();
        withoutTenant.setTenantId(null);

        service.setPassword(withoutTenant, PASSWORD);

        assertThat(created.getValue().getTenantId()).isNull();
        assertThat(created.getValue().getAccountId()).isEqualTo(ACCOUNT);
    }

    @Test
    void aNewPassword_replacesTheHash_endsTheLock_andIsNoLongerInitial() {
        UserCredential locked = stored(PasswordUtils.hash("0ldPassword"), null);
        locked.setPasswordLockedUntil(LocalDateTime.now().plusMinutes(10));
        locked.setInitialPassword(true);
        rowIs(locked);
        ArgumentCaptor<Map<String, Object>> written = fields();

        service.setPassword(account(), PASSWORD);

        verify(modelService).updateOne(eq("UserCredential"), written.capture());
        assertThat(written.getValue()).containsEntry("id", ROW)
                .containsEntry("passwordSalt", null)
                .containsEntry("passwordLockedUntil", null)
                .containsEntry("initialPassword", false);
        assertThat(PasswordUtils.matches(PASSWORD, (String) written.getValue().get("password"), null)).isTrue();
        verify(service, never()).createOne(any(UserCredential.class));
    }

    @Test
    void aPasswordSomeoneChooses_isHeldToTheStrengthRules() {
        assertThatThrownBy(() -> service.setPassword(account(), "weak"))
                .isInstanceOf(BusinessException.class).hasMessageContaining("requirements");
        verify(service, never()).createOne(any(UserCredential.class));
        verifyNoInteractions(modelService);
    }

    @Test
    void anInitialPassword_isMarkedInitial_andNotHeldToTheRulesForAChoice() {
        rowIs(null);
        ArgumentCaptor<UserCredential> created = ArgumentCaptor.forClass(UserCredential.class);
        doReturn(ROW).when(service).createOne(created.capture());

        // Upper case and digits only: generated, not chosen.
        LocalDateTime expiresAt = LocalDateTime.of(2026, 12, 21, 10, 0);
        service.setInitialPassword(account(), "M6QD-3HXT-9KVB", expiresAt);

        assertThat(created.getValue().getInitialPassword()).isTrue();
        assertThat(created.getValue().getInitialPasswordExpiresAt()).isEqualTo(expiresAt);
        assertThat(PasswordUtils.matches("M6QD-3HXT-9KVB", created.getValue().getPassword(), null)).isTrue();
    }

    @Test
    void clearingThePassword_removesTheRow_andTheFailureCount() {
        doReturn(true).when(service).deleteByFilters(any(Filters.class));

        service.clearPassword(ACCOUNT);

        ArgumentCaptor<Filters> where = ArgumentCaptor.forClass(Filters.class);
        verify(service).deleteByFilters(where.capture());
        assertThat(where.getValue().toString()).contains("[\"accountId\",\"=\"," + ACCOUNT + "]");
        verify(cacheService).clear("login:pwd-failures:account:" + ACCOUNT);
    }

    // ── counting and locking ─────────────────────────────────────────

    @Test
    void wrongPasswords_areCountedPerAccount_andTheTenthLocks() {
        UserCredential credential = stored(PasswordUtils.hash(PASSWORD), null);
        when(cacheService.increment(eq("login:pwd-failures:account:" + ACCOUNT), anyLong())).thenReturn(9L, 10L);

        assertThat(service.recordPasswordFailure(credential)).isEqualTo(9);
        verifyNoInteractions(modelService);
        assertThat(service.isPasswordLocked(credential)).isFalse();

        assertThat(service.recordPasswordFailure(credential)).isEqualTo(UserCredentialService.FAILURES_BEFORE_LOCK);

        ArgumentCaptor<Map<String, Object>> written = fields();
        verify(modelService).updateOne(eq("UserCredential"), written.capture());
        // The lock alone: never the hash that was read with the row.
        assertThat(written.getValue()).containsOnlyKeys("id", "passwordLockedUntil");
        assertThat(service.isPasswordLocked(credential)).isTrue();
        verify(cacheService).clear("login:pwd-failures:account:" + ACCOUNT);
    }

    @Test
    void aLockThatRanOut_isNotALock() {
        UserCredential credential = stored(PasswordUtils.hash(PASSWORD), null);
        credential.setPasswordLockedUntil(LocalDateTime.now().minusSeconds(1));

        assertThat(service.isPasswordLocked(credential)).isFalse();
        assertThat(service.isPasswordLocked(null)).isFalse();
    }

    @Test
    void theRosterBadges_areReadForThePageOfAccounts() {
        UserCredential locked = stored("x", null);
        locked.setAccountId(1L);
        locked.setPasswordLockedUntil(LocalDateTime.now().plusMinutes(5));
        UserCredential initial = stored("x", null);
        initial.setAccountId(2L);
        initial.setInitialPassword(true);
        UserCredential plain = stored("x", null);
        plain.setAccountId(3L);
        doReturn(List.of(locked, initial, plain)).when(service).searchList(any(Filters.class));

        assertThat(service.findPasswordLockedAccounts(List.of(1L, 2L, 3L))).containsExactly(1L);
        assertThat(service.findInitialPasswordAccounts(List.of(1L, 2L, 3L))).containsExactly(2L);
        assertThat(service.findPasswordLockedAccounts(List.of())).isEmpty();
    }

    @Test
    void anInitialPassword_isExpiredFromItsExpiryOn_andOneSetBeforeExpiryExistedNeverIs() {
        UserCredential expired = stored("x", null);
        expired.setAccountId(1L);
        expired.setInitialPassword(true);
        expired.setInitialPasswordExpiresAt(LocalDateTime.now().minusMinutes(1));
        UserCredential live = stored("x", null);
        live.setAccountId(2L);
        live.setInitialPassword(true);
        live.setInitialPasswordExpiresAt(LocalDateTime.now().plusDays(3));
        UserCredential old = stored("x", null);
        old.setAccountId(3L);
        old.setInitialPassword(true);
        // A password the holder chose has no expiry to pass, even with a stale date on it.
        UserCredential chosen = stored("x", null);
        chosen.setAccountId(4L);
        chosen.setInitialPasswordExpiresAt(LocalDateTime.now().minusDays(1));
        doReturn(List.of(expired, live, old, chosen)).when(service).searchList(any(Filters.class));

        assertThat(service.findExpiredInitialPasswordAccounts(List.of(1L, 2L, 3L, 4L))).containsExactly(1L);
        assertThat(service.findExpiredInitialPasswordAccounts()).containsExactly(1L);
        assertThat(service.findExpiredInitialPasswordAccounts(List.of())).isEmpty();
    }

    @Test
    void aSignInThatNamesNoPassword_countsDownAndLocksLikeARealOne() {
        when(cacheService.increment(anyString(), anyLong())).thenReturn(10L);
        doAnswer(inv -> null).when(cacheService).save(anyString(), any(), anyInt());

        assertThat(service.recordUnknownFailure("ACME01\nE0042")).isEqualTo(10);

        ArgumentCaptor<String> lockKey = ArgumentCaptor.forClass(String.class);
        verify(cacheService).save(lockKey.capture(), eq("1"), eq(UserCredentialService.LOCK_MINUTES * 60));
        // Hashed: the key must not be a list of what was guessed.
        assertThat(lockKey.getValue()).startsWith("login:pwd-lock:unknown:").doesNotContain("ACME01");
        when(cacheService.hasKey(lockKey.getValue())).thenReturn(true);
        assertThat(service.isUnknownLocked("ACME01\nE0042")).isTrue();
        assertThat(service.isUnknownLocked("ACME01\nE0043")).isFalse();
        assertThat(service.isUnknownLocked(" ")).isFalse();
    }
}
