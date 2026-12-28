package io.softa.starter.user.service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.softa.framework.base.enums.Operator;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.orm.domain.Filters;
import io.softa.starter.user.entity.UserInvitation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The account list's Password Reset Link column: Not used while the link an administrator created still
 * works, Expired once it ran out unused, and nothing otherwise. The state is read off the link, so a
 * filter on it is said on the accounts it names before any query runs.
 */
class PasswordResetLinksTest {

    private final UserInvitationService invitations = mock(UserInvitationService.class);
    private final PasswordResetLinks links = new PasswordResetLinks(invitations);

    private static UserInvitation link(long accountId, LocalDateTime expiresAt) {
        UserInvitation link = new UserInvitation();
        link.setUserId(accountId);
        link.setExpiresAt(expiresAt);
        return link;
    }

    private void outstanding(UserInvitation... rows) {
        when(invitations.outstandingResetLinks(null)).thenReturn(List.of(rows));
    }

    @Test
    void aLinkStillInsideItsExpiryIsNotUsed_andOnePastItIsExpired() {
        LocalDateTime now = LocalDateTime.now();
        when(invitations.outstandingResetLinks(List.of(1L, 2L, 3L))).thenReturn(List.of(
                link(1L, now.plusDays(1)), link(2L, now.minusMinutes(1))));

        assertThat(links.statesOf(List.of(1L, 2L, 3L)))
                .isEqualTo(Map.of(1L, PasswordResetLinks.NOT_USED, 2L, PasswordResetLinks.EXPIRED));
    }

    @Test
    void filtersThatDoNotNameTheLinkAreLeftAlone_andReadNothing() {
        Filters filters = new Filters().eq("status", "Active");

        assertThat(links.rewrite(filters)).isSameAs(filters);
        assertThat(links.rewrite(null)).isNull();
        verify(invitations, never()).outstandingResetLinks(null);
    }

    @Test
    void notUsedBecomesTheAccountsWhoseLinkStillWorks() {
        LocalDateTime now = LocalDateTime.now();
        outstanding(link(7L, now.plusDays(2)), link(5L, now.plusHours(1)), link(9L, now.minusDays(1)));
        Filters filters = new Filters().eq(PasswordResetLinks.FIELD, PasswordResetLinks.NOT_USED);

        Filters rewritten = links.rewrite(filters);

        assertThat(rewritten).isEqualTo(new Filters().in("id", List.of(5L, 7L)));
        // The caller's own filters are not changed under them.
        assertThat(filters).isEqualTo(new Filters().eq(PasswordResetLinks.FIELD, PasswordResetLinks.NOT_USED));
    }

    @Test
    void expiredKeepsItsPlaceBesideTheOtherConditions() {
        LocalDateTime now = LocalDateTime.now();
        outstanding(link(7L, now.plusDays(2)), link(9L, now.minusDays(1)));
        Filters filters = Filters.and(new Filters().eq("status", "Active"),
                new Filters().eq(PasswordResetLinks.FIELD, PasswordResetLinks.EXPIRED));

        assertThat(links.rewrite(filters)).isEqualTo(
                Filters.and(new Filters().eq("status", "Active"), new Filters().in("id", List.of(9L))));
    }

    @Test
    void aStateNoAccountIsInMatchesNoAccount() {
        outstanding();

        Filters rewritten = links.rewrite(new Filters().eq(PasswordResetLinks.FIELD, PasswordResetLinks.EXPIRED));

        assertThat(rewritten).isEqualTo(new Filters().in("id", List.of(-1L)));
    }

    @Test
    void withAndWithoutALinkAreAnsweredToo() {
        LocalDateTime now = LocalDateTime.now();
        outstanding(link(7L, now.plusDays(2)), link(9L, now.minusDays(1)));

        assertThat(links.rewrite(new Filters().isSet(PasswordResetLinks.FIELD)))
                .isEqualTo(new Filters().in("id", List.of(7L, 9L)));
        assertThat(links.rewrite(new Filters().isNotSet(PasswordResetLinks.FIELD)))
                .isEqualTo(new Filters().notIn("id", List.of(7L, 9L)));
        assertThat(links.rewrite(new Filters().ne(PasswordResetLinks.FIELD, PasswordResetLinks.NOT_USED)))
                .isEqualTo(new Filters().notIn("id", List.of(7L)));
    }

    @Test
    void excludingAStateNoAccountIsInLeavesEveryAccount() {
        outstanding();

        assertThat(links.rewrite(new Filters().isNotSet(PasswordResetLinks.FIELD)))
                .isEqualTo(new Filters().isSet("id"));
    }

    @Test
    void anythingElseAskedOfTheLinkIsRefused() {
        outstanding();

        assertThatThrownBy(() -> links.rewrite(new Filters().eq(PasswordResetLinks.FIELD, "Used")))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> links.rewrite(Filters.of(PasswordResetLinks.FIELD, Operator.CONTAINS, "Not")))
                .isInstanceOf(BusinessException.class);
    }
}
