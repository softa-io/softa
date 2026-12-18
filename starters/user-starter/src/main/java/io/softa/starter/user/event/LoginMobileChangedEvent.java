package io.softa.starter.user.event;

/**
 * A person's login mobile is now a new number — they changed it themselves
 * ({@code POST /me/mobile/confirm}) or HR reset it (Reset User, {@code resetWorkContacts}). Fired once
 * for each company the person has joined (Active, Frozen or Locked), by
 * {@code UserAccountService.followLoginMobile}, which puts the number on each of those accounts too.
 *
 * <p>For the application to bring its own copies of the number up to date, such as the personal phone
 * on the employee record linked to {@code accountId}. Published synchronously, inside the change's
 * transaction and in the account's tenant ({@code ContextUtils.inTenantContext}: that tenant only,
 * permission checks off, whoever made the change kept for the change log): a plain
 * {@code @EventListener} reads and writes in the right company, and an exception it throws undoes the
 * change.
 *
 * <p>Accounts not joined yet are not told: their mobile is the invitation's, which follows the employee
 * record the other way. Nor is a number taken away: when a login mobile is cleared, records keep the
 * number they had.
 *
 * @param tenantId    tenant of the account
 * @param accountId   the person's account in that tenant — the user id that tenant's records link to
 * @param loginMobile the new login mobile, E.164
 */
public record LoginMobileChangedEvent(Long tenantId, Long accountId, String loginMobile) {
}
