package io.softa.starter.user.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * How long an initial password works (prefix {@code softa.user.initial-password}).
 *
 * <pre>
 * softa:
 *   user:
 *     initial-password:
 *       valid-days: 7
 * </pre>
 *
 * <p>One value for the whole platform, not a tenant setting. Each password keeps the expiry it was
 * given when it was set: changing this affects only the passwords set after.
 */
@Data
@Component
@ConfigurationProperties(prefix = "softa.user.initial-password")
public class InitialPasswordProperties {

    /**
     * Days an initial password works for, counted from when it is set. The same seven days as an
     * invitation link: both are handed to someone who has not signed in yet.
     */
    private int validDays = 7;
}
