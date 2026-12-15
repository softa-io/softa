package io.softa.starter.tenant.util;

import java.util.Locale;

/**
 * The shape of a tenant code, in one place.
 *
 * <p>A tenant code is something a person types: it is the first of the three fields of a password
 * sign-in (tenant code, user name, password). So it is short and has little to get wrong — 3 to 20
 * letters, digits and hyphens — and it is stored in one case, upper. A code typed in any case, with spaces
 * around it, names the same tenant: every write ({@code TenantCodeWriteValidator}, at the write root)
 * and every lookup goes through {@link #normalize}.
 */
public final class TenantCodes {

    /**
     * What may be typed, for {@code @Field(pattern = ...)} — either case, because the same pattern is
     * applied by the form before a value is submitted, and a person types a code as they please. The
     * stored value is the upper-case form of it.
     */
    public static final String PATTERN = "^[A-Za-z0-9-]{3,20}$";

    public static final String MESSAGE =
            "A tenant code is 3 to 20 letters, digits and hyphens, with no spaces or other punctuation.";

    private TenantCodes() {
    }

    /**
     * A typed code as it is stored and looked up: trimmed, upper case. Says nothing about whether it
     * is well-formed — {@link #isWellFormed} does. Null for null or blank.
     */
    public static String normalize(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        return code.trim().toUpperCase(Locale.ROOT);
    }

    /** Whether {@code code} has the shape of a tenant code. */
    public static boolean isWellFormed(String code) {
        return code != null && code.matches(PATTERN);
    }
}
