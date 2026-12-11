package io.softa.starter.user.event;

/**
 * An account's mobile is now a new number — its holder changed it ({@code POST /me/mobile/confirm})
 * or HR reset it (Reset User, {@code resetWorkContacts}). Fired once for each account the change
 * was written to ({@code UserAccountService.changeMobile}): the one signed in or reset, and — when
 * its holder asked for it — the accounts in other tenants that held the old number.
 *
 * <p>For the application to bring its own copies of the number up to date, such as the personal phone
 * on the employee record linked to {@code accountId}. Published synchronously, inside that account's
 * transaction and in its tenant ({@code ContextUtils.inTenantContext}: that tenant only, permission
 * checks off, whoever made the change kept for the change log): a plain {@code @EventListener} reads
 * and writes in the right tenant, and an exception it throws undoes the change for that account
 * alone.
 *
 * <p>Not fired for an account nobody has joined yet: its mobile is the invitation's, which follows
 * the employee record the other way.
 *
 * @param tenantId    tenant of the account
 * @param accountId   the account — the user id that tenant's records link to
 * @param loginMobile the new mobile, E.164
 */
public record LoginMobileChangedEvent(Long tenantId, Long accountId, String loginMobile) {
}
