package io.softa.starter.user.dto;

import java.util.List;

/**
 * Request and response bodies of the {@code /me/password/**}, {@code /me/mobile/**} and
 * {@code /me/email/**} endpoints: the signed-in account's holder changing their own password, mobile
 * or email, one proved step at a time.
 */
public final class MeCredentialRequests {

    private MeCredentialRequests() {
    }

    /** Where to send a code: {@code mobile} or {@code email} — the account's own. */
    public record ChannelBody(String channel) {
    }

    /** A verification code sent to the account's {@code mobile} (the default) or {@code email}. */
    public record CodeBody(String channel, String verificationCode) {
    }

    /** The ticket the step before handed out. */
    public record TicketBody(String ticket) {
    }

    /** A new password, with the ticket from verifying the code. */
    public record ChangePasswordBody(String ticket, String newPassword) {
    }

    /**
     * Proof it is the account's holder: {@code method} is {@code code} or {@code password}, with
     * {@code verificationCode} or {@code password} filled in. {@code channel} names the contact the
     * code was sent to ({@code mobile} or {@code email}) — needed when adding a contact, whose code
     * goes to the other one; omitted, it is the contact being replaced.
     */
    public record VerifyCurrentBody(String method, String verificationCode, String password, String channel) {
    }

    /**
     * The new mobile (with its country code) or the new email, with the ticket from proving it is the
     * holder ({@code verifyCurrent}) when it replaces one. Adding the account's first needs no ticket.
     */
    public record CheckNewBody(String ticket, String newValue) {
    }

    /** A code with the ticket of the step it belongs to. */
    public record TicketCodeBody(String ticket, String verificationCode) {
    }

    /**
     * The code sent to the new value, with the ticket from naming it. {@code sync} asks for the
     * accounts in other tenants that hold the old value to be changed too.
     */
    public record ConfirmBody(String ticket, String verificationCode, boolean sync) {
    }

    /** What a step hands to the next one. */
    public record TicketView(String ticket) {
    }

    /**
     * What naming the new value answers.
     *
     * @param ticket  for the resend, the old-value code and the confirm
     * @param sync    whether the change can be carried to other tenants: {@code None} — no other
     *                tenant holds the old value, offer nothing; {@code Ready} — tick and confirm;
     *                {@code NeedsOldCode} — the old value must be verified with a code first;
     *                {@code Unavailable} — it would have to be, and no code can be sent to it
     * @param tenants the other tenants, by name — only once the old value has been verified with a
     *                code; empty before
     */
    public record NewValueCheck(String ticket, String sync, List<String> tenants) {
    }

    /** The other tenants holding the old value, by name, once it has been verified. */
    public record OtherTenants(List<String> tenants) {
    }

    /**
     * How the change went in the other tenants. The signed-in account's own change succeeded, or
     * the call would have failed.
     *
     * @param synced  tenants whose account was changed too
     * @param skipped tenants whose account was left as it was
     */
    public record ChangeResult(List<String> synced, List<SkippedTenant> skipped) {
    }

    /**
     * A tenant the change was not carried to.
     *
     * @param tenantName the tenant
     * @param reason     {@code Taken} — another account there already holds the new value;
     *                   {@code Failed} — the change could not be made there for another reason
     */
    public record SkippedTenant(String tenantName, String reason) {
    }
}
