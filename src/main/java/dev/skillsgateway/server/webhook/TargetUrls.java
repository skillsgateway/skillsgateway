package dev.skillsgateway.server.webhook;

import io.github.reqstool.annotations.Requirements;
import java.net.URI;
import java.net.URISyntaxException;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** What the gateway accepts in, and repeats of, a delivery target's URL. */
public final class TargetUrls {

    private TargetUrls() {}

    /** A credential in the URL would be shown to readers of the subscriber and the ledger. */
    @Requirements({"GW_AUDIT_0012"})
    public static void requireNoUserinfo(String url) {
        int authority = url.indexOf("://");
        if (authority >= 0) {
            int slash = url.indexOf('/', authority + 3);
            if (url.substring(authority + 3, slash < 0 ? url.length() : slash).indexOf('@') >= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "url must not embed a credential");
            }
        }
    }

    /** The host alone: a path or query can hold a credential. */
    public static String host(String url) {
        try {
            String host = url == null ? null : new URI(url).getHost();
            return host == null ? "unknown" : host;
        } catch (URISyntaxException e) {
            return "unknown";
        }
    }
}
