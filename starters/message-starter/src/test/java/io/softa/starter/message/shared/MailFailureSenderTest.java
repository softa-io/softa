package io.softa.starter.message.shared;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import io.softa.starter.message.mail.entity.MailSendRecord;
import io.softa.starter.message.mail.enums.MailSendStatus;
import io.softa.starter.message.mail.service.impl.MailSendRecordServiceImpl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;

/**
 * A failed SMTP attempt writes the sender it used together with its error, so a refusal such as
 * "not allowed to send from this address" and the address shown on the record come from the same
 * attempt. A failure that sent nothing passes no sender and leaves the stored one — it also marks the
 * record as prepared, so it is never cleared.
 */
class MailFailureSenderTest {

    private MailSendRecordServiceImpl service;
    private ArgumentCaptor<Map<String, Object>> patch;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        service = spy(new MailSendRecordServiceImpl());
        patch = ArgumentCaptor.forClass(Map.class);
        doReturn(true).when(service).updateVersioned(patch.capture());
        MailSendRecord stored = new MailSendRecord();
        stored.setRetryCount(1);
        doReturn(Optional.of(stored)).when(service).getById(7L);
    }

    @Test
    void aRetryRecordsTheSenderWithTheError() {
        service.markRetry(7L, 3L, "SMTP_501", "not allowed to send from this address",
                LocalDateTime.now(), "system@example.com");

        assertEquals(MailSendStatus.RETRY, patch.getValue().get("status"));
        assertEquals(2, patch.getValue().get("retryCount"));
        assertEquals("SMTP_501", patch.getValue().get("errorCode"));
        assertEquals("system@example.com", patch.getValue().get("fromAddress"));
    }

    @Test
    void aTerminalFailureRecordsTheSenderWithTheError() {
        service.markFailed(7L, 3L, "SMTP_501", "refused", "system@example.com");
        assertEquals(MailSendStatus.FAILED, patch.getValue().get("status"));
        assertEquals("system@example.com", patch.getValue().get("fromAddress"));

        service.markDeadLetter(7L, 4L, "SMTP_421", "try later", "notify@example.com");
        assertEquals(MailSendStatus.DEAD_LETTER, patch.getValue().get("status"));
        assertEquals("notify@example.com", patch.getValue().get("fromAddress"));
    }

    @Test
    void aFailureWithoutASenderLeavesTheStoredOne() {
        service.markRetry(7L, 3L, "MANUAL_RETRY", "Manually requeued for delivery", LocalDateTime.now());
        assertFalse(patch.getValue().containsKey("fromAddress"));

        service.markFailed(7L, 3L, "SEND_LIMIT_DAILY_EXCEEDED", "limit", " ");
        assertFalse(patch.getValue().containsKey("fromAddress"));

        service.markDeadLetter(7L, 3L, "X", "y");
        assertFalse(patch.getValue().containsKey("fromAddress"));
    }
}
