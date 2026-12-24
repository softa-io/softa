package io.softa.starter.message.sms.support;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The variables an SMS template's text is filled with: the names inside its <code>{{ name }}</code>
 * placeholders, each once, in the order they first appear.
 *
 * <p>What a text carries differs by country — a carrier that blocks links gets a template with no link
 * in it — so whether a message can do its job in a country is read off that country's template, here,
 * instead of being stated a second time somewhere it could disagree with what is sent.
 */
public final class SmsTemplatePlaceholders {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([A-Za-z_][\\w.]*)\\s*}}");

    private SmsTemplatePlaceholders() {
    }

    /** The variable names in {@code content}; empty for a blank text or one with no placeholder. */
    public static List<String> of(String content) {
        if (content == null || content.isEmpty()) {
            return List.of();
        }
        Set<String> names = new LinkedHashSet<>();
        Matcher matcher = PLACEHOLDER.matcher(content);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return List.copyOf(names);
    }
}
