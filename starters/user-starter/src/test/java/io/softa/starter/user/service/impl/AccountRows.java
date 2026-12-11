package io.softa.starter.user.service.impl;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

import io.softa.framework.base.context.ContextHolder;
import io.softa.framework.orm.domain.FilterUnit;
import io.softa.framework.orm.domain.Filters;
import io.softa.framework.orm.enums.FilterType;
import io.softa.framework.orm.enums.LogicOperator;
import io.softa.starter.user.entity.UserAccount;
import io.softa.starter.user.enums.AccountStatus;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doAnswer;

/**
 * The account table of a test, held in memory behind a spied {@link UserAccountServiceImpl}.
 *
 * <p>The account rules are questions asked of the table — is this number another account's in this
 * tenant, which closed account left with it — so a test says which rows exist and the service finds
 * them with the filters it really builds. A stub that answers every search with one fixed list would
 * pass whatever the filter asked for.
 *
 * <p>Every read is across tenants, as the service's own are; a filter narrows by tenant when the
 * rule is a tenant's.
 */
final class AccountRows {

    private final List<UserAccount> rows = new ArrayList<>();
    private long nextId = 1000;

    private AccountRows() {
    }

    /** Puts an empty table behind the spy: its reads search it, its writes land in it. */
    static AccountRows behind(UserAccountServiceImpl spy) {
        AccountRows table = new AccountRows();
        doAnswer(call -> table.matching(call.getArgument(0))).when(spy).searchList(any(Filters.class));
        doAnswer(call -> table.byId(call.getArgument(0))).when(spy).getById(any());
        doAnswer(call -> table.insert(call.getArgument(0))).when(spy).createOne(any(UserAccount.class));
        // The rows handed out are the stored ones, so a write has nothing left to copy.
        doAnswer(call -> true).when(spy).updateOne(any(UserAccount.class));
        doAnswer(call -> true).when(spy).updateOne(any(UserAccount.class), anyBoolean());
        return table;
    }

    /** Adds an account; {@code more} sets whatever the test is about. */
    UserAccount add(Long id, Long tenantId, AccountStatus status, Consumer<UserAccount> more) {
        UserAccount account = new UserAccount();
        account.setId(id);
        account.setTenantId(tenantId);
        account.setStatus(status);
        more.accept(account);
        rows.add(account);
        return account;
    }

    List<UserAccount> all() {
        return List.copyOf(rows);
    }

    private Long insert(UserAccount account) {
        account.setId(nextId++);
        if (account.getTenantId() == null && ContextHolder.existContext()) {
            account.setTenantId(ContextHolder.getContext().getTenantId());
        }
        rows.add(account);
        return account.getId();
    }

    private Optional<UserAccount> byId(Object id) {
        return rows.stream().filter(account -> Objects.equals(account.getId(), id)).findFirst();
    }

    private List<UserAccount> matching(Filters filters) {
        return rows.stream().filter(account -> matches(filters, account)).toList();
    }

    /** Whether a row of any model passes the filter, read through its getters. */
    static boolean matches(Filters filters, Object account) {
        if (filters == null || FilterType.EMPTY.equals(filters.getType())) {
            return true;
        }
        if (FilterType.TREE.equals(filters.getType())) {
            boolean any = LogicOperator.OR.equals(filters.getLogicOperator());
            return any
                    ? filters.getChildren().stream().anyMatch(child -> matches(child, account))
                    : filters.getChildren().stream().allMatch(child -> matches(child, account));
        }
        FilterUnit unit = filters.getFilterUnit();
        Object held = read(account, unit.getField());
        Object asked = unit.getValue();
        return switch (unit.getOperator()) {
            case EQUAL -> same(held, asked);
            case NOT_EQUAL -> !same(held, asked);
            case IN -> ((Collection<?>) asked).stream().anyMatch(one -> same(held, one));
            case NOT_IN -> ((Collection<?>) asked).stream().noneMatch(one -> same(held, one));
            // A prefix match folds case, as the ORM's does; the value is a LIKE literal, its
            // wildcards arrive escaped.
            case START_WITH -> held != null && held.toString().toLowerCase()
                    .startsWith(asked.toString().replace("\\", "").toLowerCase());
            case IS_SET -> held != null;
            case IS_NOT_SET -> held == null;
            default -> throw new UnsupportedOperationException("AccountRows does not evaluate " + unit);
        };
    }

    private static boolean same(Object held, Object asked) {
        if (held instanceof Number a && asked instanceof Number b) {
            return a.longValue() == b.longValue();
        }
        return Objects.equals(held, asked);
    }

    private static Object read(Object row, String field) {
        try {
            Method getter = row.getClass().getMethod("get" + Character.toUpperCase(field.charAt(0)) + field.substring(1));
            return getter.invoke(row);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(row.getClass().getSimpleName() + " has no readable field " + field, e);
        }
    }
}
