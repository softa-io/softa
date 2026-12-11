package io.softa.starter.user.event;

/**
 * An account's email is now a new address, changed by its holder ({@code POST /me/email/confirm}).
 * Fired once for each account the change was written to: the one signed in, and — when its holder
 * asked for it — the accounts in other tenants that held the old address.
 *
 * <p>For the application to bring its own copy of the address up to date, such as the work email on
 * the employee record linked to {@code accountId}. Published synchronously, inside that account's
 * transaction and in its tenant ({@code ContextUtils.inTenantContext}): a plain
 * {@code @EventListener} reads and writes in the right tenant, and an exception it throws undoes the
 * change for that account alone.
 *
 * <p>Not fired when the address came from the employee record in the first place
 * ({@code UserAccountService.syncEnterpriseEmail}): the record already holds it.
 *
 * @param tenantId  tenant of the account
 * @param accountId the account — the user id that tenant's records link to
 * @param email     the new address
 */
public record LoginEmailChangedEvent(Long tenantId, Long accountId, String email) {
}
