package dev.skillsgateway.server.admin;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** The request checks every bulk settings endpoint shares, so their 422 contract cannot drift. */
public final class BulkRequests {

    private BulkRequests() {}

    /**
     * The named marketplaces, blanks refused and duplicates folded. A name given twice would be two
     * ledger entries for one decision, which is the shape a bulk endpoint exists to avoid.
     */
    public static List<String> distinctNames(List<String> requested) {
        if (requested == null || requested.isEmpty()) {
            throw unprocessable("the 'marketplaces' field must name at least one marketplace");
        }
        LinkedHashSet<String> names = new LinkedHashSet<>();
        for (String name : requested) {
            if (name == null || name.isBlank()) {
                throw unprocessable("a marketplace name in 'marketplaces' is blank");
            }
            names.add(name.trim());
        }
        return List.copyOf(names);
    }

    /** A wire name the gateway does not know is a request it can carry out no part of, so 422. */
    public static <T> T parse(Supplier<T> parser) {
        try {
            return parser.get();
        } catch (IllegalArgumentException e) {
            throw unprocessable(e.getMessage());
        }
    }

    public static ResponseStatusException unprocessable(String message) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, message);
    }
}
