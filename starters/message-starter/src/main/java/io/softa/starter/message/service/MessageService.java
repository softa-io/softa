package io.softa.starter.message.service;

import java.util.List;

import io.softa.framework.base.message.MessageScope;

import io.softa.starter.message.inbox.dto.SendInboxDTO;
import io.softa.starter.message.mail.dto.SendMailDTO;
import io.softa.starter.message.sms.dto.SendSmsDTO;

/**
 * The single application-facing facade for submitting messages.
 * <p>
 * Mail and SMS are stored as PENDING send records and delivered asynchronously
 * by the delivery loop, which renders the template, chooses the server or
 * provider and charges the monthly quota on the first attempt — so a send that
 * cannot go out as configured still has its record, FAILED with the reason.
 * Acceptance throws only for what the caller got wrong (no recipient, a
 * malformed address or number, no content and no template), and does so
 * before writing anything. Inbox notifications are persisted immediately.
 * Every method joins the caller's transaction; a surrounding rollback cancels
 * the whole submission. Batch methods are atomic and preserve input order in
 * their returned record IDs.
 * <p>
 * A send record belongs to the caller's tenant, whatever the scope: the scope
 * picks the template and the servers, the tenant is whom the send is filed
 * under and whose monthly quota it draws on — a platform notice about a
 * tenant's account is that tenant's send. To send for another tenant — from a
 * scheduled job, or an anonymous link that names its tenant — make the call
 * inside {@code ContextUtils.inTenantContext(tenantId, …)}. A send from a
 * context with no tenant (a login code for someone in several companies) is
 * filed under the platform tier.
 */
public interface MessageService {

    /** Submit one email message. */
    Long sendMail(SendMailDTO message);

    /** Submit 1..500 independent email messages atomically. */
    List<Long> sendMailBatch(List<SendMailDTO> messages);

    /** Submit one SMS message for one phone number. */
    Long sendSms(SendSmsDTO message);

    /** Submit 1..500 independent SMS messages atomically. */
    List<Long> sendSmsBatch(List<SendSmsDTO> messages);

    /**
     * Refuse a mail of {@code scope} that could not go out as things are configured now — no send
     * server for the caller's tenant and none on the platform to relay it. Writes nothing.
     * <p>
     * For a caller that must tell its user straight away whether a message can leave: acceptance
     * does not check this, delivery does, and its answer is only on the record. Anything delivery
     * alone can learn (a rejected recipient, a bounce, a used-up quota) is not checked here.
     *
     * @throws io.softa.framework.base.exception.BusinessException naming what is missing
     */
    void requireMailRoute(MessageScope scope);

    /**
     * The SMS counterpart of {@link #requireMailRoute}: refuse a number that does not parse, or whose
     * country no enabled route serves. Writes nothing.
     *
     * @throws io.softa.framework.base.exception.BusinessException naming what is missing
     */
    void requireSmsRoute(String phoneNumber);

    /**
     * Whether an SMS can be sent to {@code phoneNumber} now: it is a number {@link #sendSms} accepts
     * (country code included, the right number of digits for its country), and an enabled route
     * serves its country. For a screen about to text a code to a number the person just typed, so it
     * can tell them before sending instead of sending into a country nobody routed. {@link #sendSms}
     * does not refuse such a number: routing is read at delivery, and the record fails there.
     */
    boolean canSendSms(String phoneNumber);

    /**
     * Whether the template {@code templateCode} can be texted to {@code phoneNumber} now:
     * {@link #canSendSms(String)}, and the number's country has an active template of that code. A
     * country is sent its own template or nothing — there is no falling back to another country's — so
     * a routed country without the template gets a record that fails, and nothing on the phone.
     */
    boolean canSendSms(String phoneNumber, String templateCode);

    /**
     * Whether the template {@code templateCode}, texted to {@code phoneNumber} now, carries
     * {@code variable}: {@link #canSendSms(String, String)}, and the text of the country's template has
     * that placeholder. For a message that is only worth sending with something in it — a link to join
     * by: where carriers block links the country's template is written without one, and the text
     * arrives saying to look elsewhere.
     */
    boolean smsCarries(String phoneNumber, String templateCode, String variable);

    /** Persist one inbox notification for one recipient. */
    Long sendInbox(SendInboxDTO message);

    /** Persist 1..500 independent inbox notifications atomically. */
    List<Long> sendInboxBatch(List<SendInboxDTO> messages);
}
