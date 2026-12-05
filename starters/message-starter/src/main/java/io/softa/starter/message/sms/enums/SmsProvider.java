package io.softa.starter.message.sms.enums;

import com.fasterxml.jackson.annotation.JsonValue;
import io.softa.framework.base.annotation.OptionItem;
import io.softa.framework.base.annotation.OptionSet;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * Supported SMS provider types.
 * <p>
 * {@code registeredTemplatesOnly} marks a provider that sends only templates registered with it,
 * by the id it issued, and is given the variables rather than the rendered text: Aliyun Mainland
 * and Tencent Cloud. Routing skips such a provider for a template row that has no registered
 * template id for it; every other provider sends the rendered text.
 */
@Getter
@AllArgsConstructor
@OptionSet(label = "SMS Provider")
public enum SmsProvider {
    @OptionItem(description = "Twilio SMS API")
    TWILIO("Twilio"),
    @OptionItem(description = "Infobip SMS API")
    INFOBIP("Infobip"),
    @OptionItem(description = "Bird (MessageBird) SMS API")
    BIRD("Bird"),
    @OptionItem(label = "CM", description = "CM.com SMS API")
    CM("CM"),
    @OptionItem(description = "Sinch SMS API")
    SINCH("Sinch"),
    @OptionItem(label = "Aliyun Mainland",
            description = "Alibaba Cloud SMS (SendSms): templates approved with Aliyun, for Chinese mainland numbers")
    ALIYUN("Aliyun", true),
    @OptionItem(label = "Aliyun Global",
            description = "Alibaba Cloud Global SMS (SendMessageToGlobe): plain text, outside the Chinese mainland")
    ALIYUN_GLOBAL("AliyunGlobal"),
    @OptionItem(description = "Tencent Cloud SMS")
    TENCENT("Tencent", true),
    @OptionItem(label = "ClickSend", description = "ClickSend SMS API")
    CLICKSEND("ClickSend"),
    @OptionItem(label = "BytePlus", description = "BytePlus Messaging SMS API")
    BYTEPLUS("BytePlus"),
    @OptionItem(label = "OneWaySMS", description = "OneWaySMS HTTP API (api.aspx)")
    ONEWAYSMS("OneWaySMS");

    @JsonValue
    private final String code;

    /** Sends only templates registered with the provider (by their id), never the rendered text. */
    private final boolean registeredTemplatesOnly;

    SmsProvider(String code) {
        this(code, false);
    }
}
