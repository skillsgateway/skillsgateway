package dev.skillsgateway.server.ingestion;

import io.github.reqstool.annotations.Requirements;
import tools.jackson.databind.JsonNode;

/**
 * A marketplace manifest's plugin {@code source}, parsed into the form it declares (GW_INGEST_0019).
 *
 * <p>The manifest's source field is polymorphic — a string for a repository-relative path, an
 * object carrying a type discriminator for everything else — so a check that only asks whether the
 * value is a string refuses every external source before its type is ever read, and cannot tell an
 * operator which type they declared. Parsing first makes the type the subject of the admission
 * decision, which is what lets {@link ExternalSourceAdmission} admit one type without loosening the
 * treatment of any other.
 *
 * <p>{@link #parse} is total: every input maps to a variant, with {@link Unrecognised} carrying the
 * reason rather than an exception, so the admission switch is exhaustive at compile time and no
 * input can fall through it.
 */
public sealed interface PluginSource {

    /** The name this form goes by in configuration; {@code null} for the forms that have none. */
    String typeName();

    /** A path inside the marketplace repository — the only form that needs no resolution. */
    record Local(String path) implements PluginSource {

        @Override
        public String typeName() {
            return "local";
        }

        /** Whether the path stays inside the marketplace repository. */
        public boolean isRepositoryRelative() {
            if (path == null
                    || path.isEmpty()
                    || path.contains("://")
                    || path.startsWith("/")
                    || path.startsWith("~")
                    // The component readers take a backslash literally, so they would skip the plugin.
                    || path.contains("\\")) {
                return false;
            }
            for (String segment : path.split("[/\\\\]")) {
                if ("..".equals(segment)) {
                    return false;
                }
            }
            return true;
        }
    }

    /** A GitHub {@code owner/repo} shorthand. */
    record GitHub(String ownerRepo) implements PluginSource {

        @Override
        public String typeName() {
            return "github";
        }

        /**
         * The URL the gateway would actually dereference, derived against the configured base. The
         * scheme and host checks are applied to this rather than to the shorthand, so a host
         * allowlist means what an operator thinks it means; and because the shorthand cannot
         * contain a host, this is the only place the host of a github source is ever decided.
         *
         * <p>The {@code owner/repo} shape is validated here so nothing can smuggle a second path
         * segment or a host into the expansion. A {@code .} or {@code ..} segment is refused
         * separately from the shape: both match the shape's character class, so {@code "../.."}
         * would otherwise expand to a URL whose path climbs above the base — nothing against a bare
         * {@code https://github.com}, and a traversal against an enterprise base with a path prefix.
         *
         * @param baseUrl {@code skills-gateway.ingestion.external-sources.github-base-url}
         * @return the clone URL, or {@code null} when the shorthand is not exactly owner and repo
         */
        public String cloneUrl(String baseUrl) {
            if (ownerRepo == null || !ownerRepo.matches("[A-Za-z0-9._-]+/[A-Za-z0-9._-]+")) {
                return null;
            }
            for (String segment : ownerRepo.split("/")) {
                if (".".equals(segment) || "..".equals(segment)) {
                    return null;
                }
            }
            if (baseUrl == null || baseUrl.isBlank()) {
                return null;
            }
            String base = baseUrl;
            while (base.endsWith("/")) {
                base = base.substring(0, base.length() - 1);
            }
            return base + "/" + ownerRepo;
        }
    }

    /** A git clone URL. */
    record GitUrl(String url) implements PluginSource {

        @Override
        public String typeName() {
            return "git";
        }
    }

    /** A git clone URL plus the subdirectory of it that holds the plugin. */
    record GitSubdir(String url, String path) implements PluginSource {

        @Override
        public String typeName() {
            return "git-subdir";
        }

        /**
         * Whether the path is a plain relative path in canonical form (GW_INGEST_0077.1): not empty,
         * not absolute, no backslash or control character (C0, DEL or C1), and no empty, {@code .} or {@code ..}
         * segment. Canonical form only, never normalised: resolving a path other than the one the
         * manifest wrote would make the gateway, not the manifest, decide what the plugin is.
         */
        public boolean isPlainRelativePath() {
            return pathDefect() == null;
        }

        /**
         * What is wrong with the path, for the violation, or {@code null} when it is plain. Names
         * the defect and never echoes the path: a control character in a violation would reach the
         * ledger, a portal page and a PostgreSQL column that refuses a NUL.
         */
        @Requirements({"GW_INGEST_0077.1"})
        public String pathDefect() {
            if (path == null || path.isEmpty()) {
                return "the path is empty";
            }
            if (path.startsWith("/")) {
                return "the path is absolute";
            }
            for (int i = 0; i < path.length(); i++) {
                char character = path.charAt(i);
                if (character == '\\') {
                    return "the path contains a backslash";
                }
                // C0, DEL and C1 (U+0080 to U+009F): a NEL is as much a line break as a LF.
                if (Character.isISOControl(character)) {
                    return "the path contains a control character";
                }
            }
            // -1 keeps trailing empty segments, so "a/" is refused rather than read as "a".
            for (String segment : path.split("/", -1)) {
                if (segment.isEmpty()) {
                    return "the path has an empty segment";
                }
                if (".".equals(segment) || "..".equals(segment)) {
                    return "the path has a '%s' segment".formatted(segment);
                }
            }
            return null;
        }
    }

    /** An npm package. Never admissible — see {@link ExternalSourceAdmission}. */
    record Npm(String packageName) implements PluginSource {

        @Override
        public String typeName() {
            return "npm";
        }
    }

    /** A downloadable archive. Never admissible — see {@link ExternalSourceAdmission}. */
    record Archive(String url) implements PluginSource {

        @Override
        public String typeName() {
            return "archive";
        }
    }

    /**
     * Anything the parser could not place: a value that is neither a string nor a discriminated
     * object, a type the gateway does not implement, or a known type missing the field it needs.
     * {@code detail} is what the violation message tells the operator.
     */
    record Unrecognised(String detail) implements PluginSource {

        @Override
        public String typeName() {
            return null;
        }
    }

    /**
     * A source the gateway understood and will not resolve. Separate from {@link Unrecognised}
     * because the two say different things to an operator: one is a form nobody recognises, this is
     * a form that was read correctly and is refused anyway — today, a source pinned to a {@code ref}
     * or a {@code sha} the gateway does not resolve at. Refusing it beats resolving the remote head
     * instead, which would serve a commit the manifest did not name and say nothing about it.
     */
    record Unsupported(String detail) implements PluginSource {

        @Override
        public String typeName() {
            return null;
        }
    }

    /**
     * Places a manifest's {@code source} value into one of the forms above. Never throws and never
     * returns {@code null}.
     */
    @Requirements({"GW_INGEST_0019"})
    static PluginSource parse(JsonNode source) {
        if (source == null || source.isNull()) {
            return new Unrecognised("no source");
        }
        if (source.isString()) {
            return new Local(source.asString(""));
        }
        if (!source.isObject()) {
            return new Unrecognised("a source that is neither a path nor an object");
        }
        JsonNode discriminator = source.get("source");
        if (discriminator == null || !discriminator.isString()) {
            return new Unrecognised("an object source with no \"source\" type");
        }
        String type = discriminator.asString("");
        String pinned = declaredPin(source);
        if (pinned != null) {
            return new Unsupported(
                    "a %s source pinned with \"%s\", which this gateway does not resolve at".formatted(type, pinned));
        }
        return switch (type) {
            case "github" ->
                field(source, "repo")
                        .<PluginSource>map(GitHub::new)
                        .orElseGet(() -> new Unrecognised("a github source with no \"repo\""));
            case "git", "url" ->
                field(source, "url")
                        .<PluginSource>map(GitUrl::new)
                        .orElseGet(() -> new Unrecognised("a %s source with no \"url\"".formatted(type)));
            case "git-subdir" ->
                field(source, "url")
                        .flatMap(url -> field(source, "path").<PluginSource>map(path -> new GitSubdir(url, path)))
                        .orElseGet(() -> new Unrecognised("a git-subdir source with no \"url\" and \"path\""));
            case "npm" ->
                field(source, "package")
                        .<PluginSource>map(Npm::new)
                        .orElseGet(() -> new Unrecognised("an npm source with no \"package\""));
            case "archive" ->
                field(source, "url")
                        .<PluginSource>map(Archive::new)
                        .orElseGet(() -> new Unrecognised("an archive source with no \"url\""));
            default -> new Unrecognised("source type '%s'".formatted(type));
        };
    }

    /**
     * Which pin the source declared, or {@code null}. The manifest format lets a plugin entry name
     * a {@code ref} or a 40-character {@code sha}; this gateway resolves at the remote's default
     * branch head, so a declared pin is refused rather than quietly ignored.
     */
    private static String declaredPin(JsonNode source) {
        for (String field : new String[] {"sha", "ref"}) {
            JsonNode value = source.get(field);
            if (value != null && !value.isNull()) {
                return field;
            }
        }
        return null;
    }

    private static java.util.Optional<String> field(JsonNode object, String name) {
        JsonNode value = object.get(name);
        return value != null && value.isString() && !value.asString("").isBlank()
                ? java.util.Optional.of(value.asString(""))
                : java.util.Optional.empty();
    }
}
