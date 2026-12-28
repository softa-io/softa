package io.softa.starter.user.service;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import io.softa.framework.orm.constant.ModelConstant;
import io.softa.framework.orm.enums.FilterType;
import io.softa.framework.base.enums.Operator;
import io.softa.framework.base.exception.BusinessException;
import io.softa.framework.orm.domain.FilterUnit;
import io.softa.framework.orm.domain.Filters;
import io.softa.starter.user.entity.UserInvitation;

/**
 * Where the Reset Password link an administrator created for an account stands, for the account list's
 * Password Reset Link column and its filter.
 *
 * <p>Read off the link each time, never kept on the account: a link runs out on a clock nothing writes
 * to, so a stored copy would read Not used long after it stopped working.
 */
@Component
@RequiredArgsConstructor
public class PasswordResetLinks {

    /** {@code UserAccount.passwordResetLink}. */
    public static final String FIELD = "passwordResetLink";

    /** Created, not used, and still inside its expiry. */
    public static final String NOT_USED = "NotUsed";

    /** Ran out without being used. */
    public static final String EXPIRED = "Expired";

    private static final Set<String> STATES = Set.of(NOT_USED, EXPIRED);

    /** No account has this id: a filter no row matches. */
    private static final Long NO_ACCOUNT = -1L;

    private final UserInvitationService invitationService;

    /** Each account's link — {@link #NOT_USED} or {@link #EXPIRED}; an account with neither is left out. */
    public Map<Long, String> statesOf(Collection<Long> accountIds) {
        Map<Long, String> states = new HashMap<>();
        LocalDateTime now = LocalDateTime.now();
        for (UserInvitation link : invitationService.outstandingResetLinks(accountIds)) {
            if (link.getUserId() != null) {
                // One link an account. Were there ever two, the one that still works is the one to show.
                states.merge(link.getUserId(), stateOf(link, now),
                        (first, second) -> NOT_USED.equals(first) ? first : second);
            }
        }
        return states;
    }

    /**
     * The filters with every condition on the link's state said on the account's id instead: the state
     * is no column, so the query cannot read it. Filters that do not name it are returned as they are.
     */
    public Filters rewrite(Filters filters) {
        if (Filters.isEmpty(filters) || !Filters.containsField(filters, FIELD)) {
            return filters;
        }
        Filters rewritten = filters.deepCopy();
        // Read once for the whole tree, and only when the filters name the state.
        rewriteNode(rewritten, statesOf(null));
        return rewritten;
    }

    private void rewriteNode(Filters node, Map<Long, String> states) {
        if (FilterType.TREE.equals(node.getType())) {
            node.getChildren().forEach(child -> rewriteNode(child, states));
            return;
        }
        FilterUnit unit = node.getFilterUnit();
        if (unit == null || !FIELD.equals(unit.getField())) {
            return;
        }
        Operator operator = unit.getOperator();
        boolean matching = Operator.EQUAL.equals(operator) || Operator.IN.equals(operator)
                || Operator.IS_SET.equals(operator);
        boolean excluding = Operator.NOT_EQUAL.equals(operator) || Operator.NOT_IN.equals(operator)
                || Operator.IS_NOT_SET.equals(operator);
        if (!matching && !excluding) {
            throw new BusinessException("Password Reset Link can only be filtered by Not used or Expired.");
        }
        Set<String> wanted = Operator.IS_SET.equals(operator) || Operator.IS_NOT_SET.equals(operator)
                ? STATES : wantedOf(unit.getValue());
        List<Long> accounts = states.entrySet().stream().filter(entry -> wanted.contains(entry.getValue()))
                .map(Map.Entry::getKey).sorted().toList();
        if (matching) {
            node.setFilterUnit(new FilterUnit(ModelConstant.ID, Operator.IN, accounts.isEmpty() ? List.of(NO_ACCOUNT) : accounts));
        } else {
            // Excluding none leaves every account: said as a condition every row meets, so the tree keeps its shape.
            node.setFilterUnit(accounts.isEmpty() ? new FilterUnit(ModelConstant.ID, Operator.IS_SET, null)
                    : new FilterUnit(ModelConstant.ID, Operator.NOT_IN, accounts));
        }
    }

    private static Set<String> wantedOf(Object value) {
        Collection<?> values = value instanceof Collection<?> many ? many : List.of(Objects.requireNonNullElse(value, ""));
        Set<String> wanted = values.stream().map(String::valueOf).collect(Collectors.toSet());
        if (wanted.isEmpty() || !STATES.containsAll(wanted)) {
            throw new BusinessException("Password Reset Link can only be filtered by Not used or Expired.");
        }
        return wanted;
    }

    private static String stateOf(UserInvitation link, LocalDateTime now) {
        return link.getExpiresAt() == null || link.getExpiresAt().isAfter(now) ? NOT_USED : EXPIRED;
    }
}
