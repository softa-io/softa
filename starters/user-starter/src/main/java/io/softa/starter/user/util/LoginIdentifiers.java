package io.softa.starter.user.util;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.apache.commons.lang3.StringUtils;

import io.softa.framework.base.utils.PhoneUtils;

/**
 * The one spelling a mobile or an email has where an account is found by it: trimmed, an email
 * lowercased, a mobile in its canonical E.164 form without the separators people type into it.
 *
 * <p>Applied wherever one is typed at sign-in, LOOKED UP or HASHED for an attempt counter, so that
 * the three can never disagree about which string was meant. They did disagree: the
 * unknown-identifier counter hashed the trimmed, lowercased form while the lookup queried the raw
 * one, so an identifier typed with a leading space always resolved to nobody. Seven guesses at
 * {@code " x"} then one at {@code "x"}: an unknown {@code x} counted to eight and showed the
 * countdown, a known one landed on its own fresh counter and did not — an existence oracle that no
 * collation setting could close, because the space never reached the database.
 *
 * <p>Lowercasing is what makes two spellings of one mailbox one address; for a mobile the
 * equivalent is {@link #collapseMobile}: {@code +65 9123-4567} and {@code +6591234567} are one
 * number. {@code UserAccount.email} keeps the case it was typed in and is compared case aside;
 * {@code UserAccount.mobile} is stored collapsed, so the equality queries on that column find one
 * number however it was typed. This lives in {@code util} because the invitation's
 * {@code JoinContacts} in {@code dto} must apply the identical rule, not a copy.
 */
public final class LoginIdentifiers {

    /**
     * What a phone number looks like once trimmed: a dial code, or nothing but digits and the
     * separators people put between them (space, hyphen, non-breaking space). An email never
     * matches, so its spaces — which would make it a different mailbox — are left alone.
     */
    private static final Pattern MOBILE_SHAPE = Pattern.compile("\\+.*|[0-9 \\-\\u00A0]+");
    private static final Pattern MOBILE_SEPARATORS = Pattern.compile("[ \\-\\u00A0]");

    private LoginIdentifiers() {
    }

    /**
     * The canonical form, or null for a blank input: an email lowercased; a mobile with its calling code in the
     * stored form ({@link PhoneUtils#canonical}) — separators dropped, and the trunk prefix typed after the calling
     * code dropped too, so "+64 021 123 4678" and "+64211234678" are one identifier; any other mobile-shaped value
     * with its separators dropped.
     */
    public static String normalize(String identifier) {
        String value = StringUtils.trimToNull(identifier);
        return value == null ? null : PhoneUtils.canonical(collapseMobile(value)).toLowerCase(Locale.ROOT);
    }

    /**
     * Trimmed and lowercased only — a mobile keeps the separators it was typed with. What a caller
     * hands the lookups when it wants {@link #loginSpellings} to include the typed spelling and not
     * just the canonical one; see there for why that spelling still matters.
     */
    public static String typedForm(String identifier) {
        String value = StringUtils.trimToNull(identifier);
        return value == null ? null : value.toLowerCase(Locale.ROOT);
    }

    /**
     * Every spelling a login identifier may be STORED under, canonical form first; empty for a blank.
     *
     * <p>Rows seeded before the separator fold hold a mobile as it was typed ("+65 9123-4567"), and
     * no migration rewrites them — ops SQL is out of band and may never run. A lookup that asked
     * only for the collapsed form would then miss exactly those rows: the person cannot sign in or
     * reset by mobile, /join on an unbound row mints a duplicate identity, and the shared-contact
     * guard misses a legacy holder. So a mobile is asked for under both the collapsed form and the
     * form it was typed in, which is what such a row was written as. An email has one spelling —
     * its canonical form — since nothing inside it was ever folded.
     */
    public static List<String> loginSpellings(String identifier) {
        String typed = typedForm(identifier);
        String canonical = normalize(identifier);
        // A row written before numbers were stored in one spelling may hold the trunk prefix ("+640211234678"):
        // it is asked for by that spelling too, whether the person typed the 0 or not.
        return spellings(canonical, trunkPrefixed(canonical), collapseMobile(typed), typed);
    }

    /**
     * The same set for a work contact ({@code UserAccount.email} / {@code mobile}): collapsed and
     * trimmed-as-typed, case kept. An email is matched case aside by its callers: rows written before
     * {@link #workContact} lowercased it keep the case HR typed.
     */
    public static List<String> workContactSpellings(String contact) {
        String trimmed = StringUtils.trimToNull(contact);
        String collapsed = collapseMobile(trimmed);
        String canonical = PhoneUtils.canonical(collapsed);
        return spellings(canonical, trunkPrefixed(canonical), collapsed, trimmed);
    }

    /** The trunk-prefixed spelling of a mobile ({@link PhoneUtils#withTrunkPrefix}), or null. */
    private static String trunkPrefixed(String canonical) {
        return canonical == null ? null : PhoneUtils.withTrunkPrefix(canonical).orElse(null);
    }

    private static List<String> spellings(String... forms) {
        return Stream.of(forms).filter(StringUtils::isNotBlank).distinct().toList();
    }

    /**
     * A work contact as an account column stores it: trimmed, an email in lowercase, a mobile without
     * the separators it was typed with. One spelling per mailbox, so the tenant's unique index on the
     * column sees "Ada@acme.com" and "ada@acme.com" as the one address they are.
     */
    public static String workContact(String contact) {
        String value = StringUtils.trimToNull(contact);
        return value != null && value.contains("@") ? value.toLowerCase(Locale.ROOT) : collapseMobile(value);
    }

    /**
     * A phone-shaped value with its internal spaces, hyphens and non-breaking spaces removed; any
     * other value (an email, a blank) unchanged. Case is never touched here, so the work-contact
     * columns can apply it without taking on the lowercasing that belongs to login identifiers only.
     */
    public static String collapseMobile(String value) {
        if (value == null || !MOBILE_SHAPE.matcher(value).matches()) {
            return value;
        }
        return MOBILE_SEPARATORS.matcher(value).replaceAll("");
    }
}
