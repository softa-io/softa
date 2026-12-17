package io.softa.starter.file.excel.imports;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;

/**
 * Lets an application widen how a to-one lookup column is matched, for the related models it names.
 *
 * <p>A lookup column ({@code deptId.code}) matches its cell against the related model's field exactly,
 * after trimming. Some masters are commonly written more than one way — a group known by its number as
 * well as its name, a list value typed in another case, a value copied out of another system with its
 * spacing changed — and an exact match turns every such spelling into a failed row. An adapter declared
 * as a Spring bean rewrites those spellings to the stored value before the lookup runs, so the row
 * resolves as if the stored value had been typed.
 *
 * <p>Only the related models an adapter {@linkplain #supports supports} are affected. With no adapter
 * for a model its columns match exactly as before; dropdowns and exports never consult adapters, so a
 * template still offers and writes the stored values. A spelling the adapter cannot map is left as it
 * was typed and reported as not found, which is also how a value the adapter deliberately refuses (an
 * inactive one, say) is to be treated: leave it unmapped.
 *
 * <p>Applies to to-one lookups (many-to-one), not to to-many columns or a one-to-one sub-record's fields.
 * When several adapters support a model, the first one Spring orders first is used.
 */
public interface RelationLookupValueAdapter {

    /**
     * Whether this adapter rewrites cells looked up in {@code relatedModel} by {@code lookupFields}.
     *
     * @param relatedModel the model the column's relation points at
     * @param lookupFields the related model's fields the column group matches on, in column order,
     *                     e.g. {@code ["name"]}
     */
    boolean supports(String relatedModel, List<String> lookupFields);

    /**
     * The stored values to match by, for the key tuples the file holds.
     *
     * <p>Called once per column group per import with every distinct tuple — once per country for a
     * related model partitioned by country ({@code @Model(multiCountry)}) — so an implementation can
     * read its master once a call. Each tuple holds the trimmed cell values in {@code lookupFields}
     * order. A tuple left out of the result, or mapped to {@code null}, is matched as typed.
     *
     * @param country the country the tuples' rows belong to, in which the lookup then matches them: a
     *                spelling means that country's row, whatever it means in another. {@code null} for a
     *                model not partitioned by country, and for rows whose country is not known, which
     *                are matched within the caller's countries
     * @return the canonical tuple for each key it can map, in the same field order
     */
    Map<List<Object>, List<Object>> canonicalKeys(String relatedModel, List<String> lookupFields,
                                                  @Nullable String country, Collection<List<Object>> keys);

    /**
     * The failure message for a tuple that matched nothing, or {@code null} for the import's default
     * ({@code "<label> not found: <value>"}).
     *
     * @param subject the column's label as the default message names it
     * @param keyValues the tuple as typed, trimmed
     */
    default @Nullable String notFoundMessage(String subject, List<Object> keyValues) {
        return null;
    }
}
