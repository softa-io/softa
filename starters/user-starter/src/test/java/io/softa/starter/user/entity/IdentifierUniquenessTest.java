package io.softa.starter.user.entity;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.softa.framework.orm.annotation.Index;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What names one account, at the database.
 *
 * <p>Within one tenant a user name, an email and a mobile each name one account: a sign-in by
 * tenant code and user name, or a code sent to a mobile or an email, must land on exactly one row
 * of the tenant. Across tenants nothing is unique — the same person's accounts in two tenants hold
 * the same number, and a second customer's hire must never fail on a first customer's data.
 *
 * <p>Asserted here because the annotations are the only place the rule exists: dropping one
 * compiles, passes every behavioural test, and only shows up as two people one code signs in.
 */
class IdentifierUniquenessTest {

    private static List<Index> indexesOf(Class<?> type) {
        return Arrays.asList(type.getAnnotationsByType(Index.class));
    }

    private static Index named(Class<?> type, String indexName) {
        return indexesOf(type).stream()
                .filter(index -> index.indexName().equals(indexName))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        type.getSimpleName() + " has no index named " + indexName
                                + " — see this test's javadoc for why it has to exist."));
    }

    @Test
    void theEmailIsUniqueWithinATenant_notGlobally() {
        Index email = named(UserAccount.class, "uk_user_account_tenant_email");
        assertThat(email.unique()).isTrue();
        // Order matters: (tenantId, email), so the index also serves a lookup within one tenant.
        assertThat(email.fields()).containsExactly("tenantId", "email");
    }

    @Test
    void theMobileIsUniqueWithinATenant() {
        Index mobile = named(UserAccount.class, "uk_user_account_tenant_mobile");
        assertThat(mobile.unique()).isTrue();
        assertThat(mobile.fields()).containsExactly("tenantId", "mobile");
    }

    @Test
    void theUserNameIsUniqueWithinATenant() {
        Index username = named(UserAccount.class, "uk_user_account_tenant_username");
        assertThat(username.unique()).isTrue();
        assertThat(username.fields()).containsExactly("tenantId", "username");
    }

    @Test
    void nothingAboutAnAccountIsUniqueAcrossTenants() {
        assertThat(indexesOf(UserAccount.class)).filteredOn(Index::unique)
                .allMatch(index -> Arrays.asList(index.fields()).contains("tenantId"));
    }

    @Test
    void whatAClosedAccountLeftWith_isOutsideEveryUniqueIndex() {
        // previousEmail / previousMobile: kept for display, and for a re-hire to fall back on. Were they
        // indexed, the next hire given the mailbox or the number would be refused.
        assertThat(indexesOf(UserAccount.class)).filteredOn(Index::unique)
                .noneMatch(index -> Arrays.asList(index.fields()).contains("previousEmail")
                        || Arrays.asList(index.fields()).contains("previousMobile"));
    }
}
