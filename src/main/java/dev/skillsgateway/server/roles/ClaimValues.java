package dev.skillsgateway.server.roles;

import io.github.reqstool.annotations.Requirements;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The one reading of an identity-provider claim into the values a table is matched against, shared
 * by role mapping and marketplace reach so the two can never disagree about what a token carries
 * (GW_AUTH_0061, GW_AUTH_0094).
 *
 * <p>Values are taken as delivered: never trimmed, never case-folded, a delimited string never
 * split. A list contributes its string elements, a lone string itself, and any other shape nothing.
 * The claim name may be a dotted path, so a provider that nests membership needs no adapter.
 */
public final class ClaimValues {

    private ClaimValues() {}

    /** The claim's values, in delivery order, without duplicates; empty when the claim is absent. */
    @Requirements({"GW_AUTH_0061"})
    public static Set<String> of(Map<String, Object> claims, String claim) {
        Object value = resolve(claims, List.of(claim.split("\\.")));
        Set<String> values = new LinkedHashSet<>();
        if (value instanceof Collection<?> collection) {
            for (Object element : collection) {
                if (element instanceof String text) {
                    values.add(text);
                }
            }
        } else if (value instanceof String text) {
            values.add(text);
        }
        return values;
    }

    /** Walks the dotted claim path; null when any segment is missing or not an object. */
    static Object resolve(Map<String, Object> claims, List<String> path) {
        Object current = claims;
        for (String segment : path) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            current = map.get(segment);
        }
        return current;
    }
}
