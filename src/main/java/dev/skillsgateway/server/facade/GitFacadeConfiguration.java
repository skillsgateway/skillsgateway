package dev.skillsgateway.server.facade;

import dev.skillsgateway.server.auth.MarketplaceReach;
import dev.skillsgateway.server.config.SkillsGatewayProperties;
import dev.skillsgateway.server.persistence.MarketplaceName;
import dev.skillsgateway.server.persistence.MarketplaceRepository;
import dev.skillsgateway.server.storage.GitStorage;
import dev.skillsgateway.server.storage.ServedCommits;
import io.github.reqstool.annotations.Requirements;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.eclipse.jgit.errors.RepositoryNotFoundException;
import org.eclipse.jgit.http.server.GitServlet;
import org.eclipse.jgit.http.server.resolver.AsIsFileService;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.PreUploadHook;
import org.eclipse.jgit.transport.RefFilter;
import org.eclipse.jgit.transport.ServiceMayNotContinueException;
import org.eclipse.jgit.transport.UploadPack;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.util.UriUtils;

@Configuration
public class GitFacadeConfiguration {

    private static final String SERVED_REF = GitStorage.SERVED_REF;

    /** The marketplace {@link #resolvePublished} resolved, for the upload pack built on the same request. */
    private static final String MARKETPLACE_ATTRIBUTE = GitFacadeConfiguration.class.getName() + ".marketplace";

    /**
     * What the facade puts on the wire, stated rather than inherited (GW_FACADE_0016).
     *
     * <p>{@code UploadPack} advertises every reference the repository holds unless told otherwise,
     * and under the default {@code RequestPolicy.ADVERTISED} every advertised tip is a legal
     * {@code want}. So the served surface was whatever happened to be in the repository: the
     * catalog's {@code refs/catalog/*} scaffolding, and any staging reference publication needs
     * before it commits to serving something. An allowlist makes the surface a decision.
     *
     * <p>Two namespaces belong on it. {@code refs/heads/main} is the served tip. Snapshot
     * references are advertised deliberately — an approved snapshot stays fetchable by name even
     * once a later approval supersedes it, which is why {@code GitStorage.unpublish} removes both
     * when a snapshot is revoked. Nothing else is served, and a reference the gateway uses to build
     * what it serves is not the same thing as a reference it serves.
     *
     * <p>{@code HEAD} stays: it is in the map the filter receives, and a clone reads it to learn
     * which branch to check out. Dropping it leaves a client that can fetch but cannot clone.
     */
    private static final RefFilter SERVED_REFS = refs -> {
        Map<String, Ref> served = new LinkedHashMap<>();
        refs.forEach((name, ref) -> {
            if (Constants.HEAD.equals(name) || GitStorage.isServedRef(name)) {
                served.put(name, ref);
            }
        });
        return served;
    };

    private final GitStorage storage;
    private final FetchAuditHook auditHook;
    private final MarketplaceRepository marketplaceRepository;
    private final SkillsGatewayProperties properties;
    private final MarketplaceReach reach;

    public GitFacadeConfiguration(
            GitStorage storage,
            FetchAuditHook auditHook,
            MarketplaceRepository marketplaceRepository,
            SkillsGatewayProperties properties,
            MarketplaceReach reach) {
        this.storage = storage;
        this.auditHook = auditHook;
        this.marketplaceRepository = marketplaceRepository;
        this.properties = properties;
        this.reach = reach;
    }

    /** Read-only by construction: receive-pack is disabled, so pushes are impossible. */
    @Bean
    @Requirements({"GW_FACADE_0001", "GW_FACADE_0002"})
    public ServletRegistrationBean<GitServlet> gitServlet() {
        GitServlet servlet = new GitServlet();
        // Smart HTTP only: a plain-file GET would bypass the served-ref filter, the want policy and
        // the fetch ledger, all of which hang off upload-pack.
        servlet.setAsIsFileService(AsIsFileService.DISABLED);
        servlet.setRepositoryResolver(this::resolvePublished);
        servlet.setUploadPackFactory(this::createUploadPack);
        servlet.setReceivePackFactory(null);
        return new ServletRegistrationBean<>(servlet, "/git/*");
    }

    /** The facade only ever opens published repositories; quarantine is unreachable from here. */
    @Requirements({
        "GW_FACADE_0002",
        "GW_AUTH_0006",
        "GW_AUTH_0094",
        "GW_INGEST_0034",
        "GW_INGEST_0063",
        "GW_FACADE_0036"
    })
    Repository resolvePublished(HttpServletRequest request, String name)
            throws RepositoryNotFoundException, ServiceMayNotContinueException {
        String marketplace = name.endsWith(".git") ? name.substring(0, name.length() - 4) : name;
        if (!MarketplaceName.isValid(marketplace)) {
            throw new RepositoryNotFoundException(name);
        }
        // Reach (GW_AUTH_0006, GW_AUTH_0094), before the storage lookup: an out-of-reach request gets
        // the same not-found a nonexistent marketplace gets, so a scoped credential cannot probe what
        // else the gateway governs. The rule is the one MCP and the revocation check ask.
        if (!reach.permits(auditHook.currentAuthentication(), marketplace)) {
            throw new RepositoryNotFoundException(name);
        }
        // Only a registered, live marketplace is served (GW_INGEST_0034), whatever its storage still
        // holds: removal withdraws through revocation, and this is what keeps "removed" meaning "not
        // served" when an unpublish failed or an approval raced the removal. The virtual catalog is
        // the one served repository that is not a marketplace row.
        boolean catalog = marketplace.equals(properties.catalog().name());
        if (!catalog && marketplaceRepository.findByName(marketplace).isEmpty()) {
            throw new RepositoryNotFoundException(name);
        }
        // A disabled catalog is no longer rebuilt, so what its repository holds stops tracking
        // revocations: it is not served at all while disabled (GW_FACADE_0036).
        if (catalog && !properties.catalog().enabled()) {
            throw new RepositoryNotFoundException(name);
        }
        Optional<Repository> serving;
        try {
            serving = storage.publishedIfServing(marketplace);
        } catch (IOException e) {
            throw new ServiceMayNotContinueException(e.getMessage(), e);
        }
        Repository repository = serving.orElseThrow(() -> new RepositoryNotFoundException(name));
        request.setAttribute(MARKETPLACE_ATTRIBUTE, marketplace);
        // Decoded, as the request was routed: an encoded one must not escape the ledger.
        String path = UriUtils.decode(request.getRequestURI(), StandardCharsets.UTF_8);
        if (path.endsWith("/info/refs")) {
            String sha;
            try {
                ObjectId main = repository.resolve(SERVED_REF);
                sha = main == null ? null : ServedCommits.upstreamOf(repository, main);
            } catch (IOException e) {
                throw new ServiceMayNotContinueException(e.getMessage(), e);
            }
            auditHook.record(
                    request.getRemoteAddr(), auditHook.currentPrincipal(), marketplace, "info-refs", SERVED_REF, sha);
        }
        return repository;
    }

    @Requirements({"GW_FACADE_0016"})
    UploadPack createUploadPack(HttpServletRequest request, Repository repository) {
        UploadPack uploadPack = new UploadPack(repository);
        uploadPack.setRefFilter(SERVED_REFS);
        String marketplace = (String) request.getAttribute(MARKETPLACE_ATTRIBUTE);
        uploadPack.setPreUploadHook(
                new AuditingPreUploadHook(request.getRemoteAddr(), auditHook.currentPrincipal(), marketplace));
        return uploadPack;
    }

    /**
     * Which advertised ref a transferred {@code want} resolves to (GW_FACADE_0018), or {@code null} when
     * none does.
     *
     * <p>{@code PreUploadHook} is handed object ids, not ref names, and JGit exposes no
     * {@code want-ref} line to it, so this mapping is the only derivation available — and it is
     * taken over the set {@link #SERVED_REFS} already filtered, so the ledger cannot name a
     * reference the facade did not advertise.
     *
     * <p><b>The tip wins the ambiguity.</b> While a snapshot is current, {@code refs/heads/main}
     * and its {@code refs/snapshots/<sha>} are the same commit, so a clone and a fetch by name send
     * an identical want list; no rule can separate them. Recording the tip keeps every entry that
     * is already correct correct, and confines the new value to the case that is wrong today — a
     * want that is <em>not</em> the tip, which can only have come from a snapshot reference the
     * marketplace no longer serves through main. {@code HEAD} is advertised and points at the tip
     * too, so this branch subsumes it and the ledger names the branch rather than the symref.
     *
     * <p><b>No match records nothing.</b> Under the default {@code RequestPolicy.ADVERTISED} every
     * want is an advertised tip, so this is unreachable through the servlet — but falling back to a
     * constant is the defect this replaces. A column whose purpose is to say what was asked for has
     * to be able to say it does not know; {@code sha} still pins the delivered content exactly.
     */
    @Requirements({"GW_FACADE_0018"})
    static String wantedRef(Map<String, Ref> advertised, ObjectId want) {
        Ref tip = advertised.get(SERVED_REF);
        if (tip != null && want.equals(tip.getObjectId())) {
            return SERVED_REF;
        }
        // Exactly one snapshot reference can match, since each serves a commit of its own, naming its
        // snapshot; min() makes the answer independent of map ordering rather than of that invariant.
        return advertised.entrySet().stream()
                .filter(entry -> entry.getKey().startsWith(GitStorage.SNAPSHOT_REF_PREFIX))
                .filter(entry -> want.equals(entry.getValue().getObjectId()))
                .map(Map.Entry::getKey)
                .min(Comparator.naturalOrder())
                .orElse(null);
    }

    private final class AuditingPreUploadHook implements PreUploadHook {

        private final String source;
        private final String principal;
        private final String marketplace;

        AuditingPreUploadHook(String source, String principal, String marketplace) {
            this.source = source;
            this.principal = principal;
            this.marketplace = marketplace;
        }

        private String upstream(UploadPack up, ObjectId want) {
            try {
                return ServedCommits.upstreamOf(up.getRepository(), want);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Override
        public void onBeginNegotiateRound(UploadPack up, Collection<? extends ObjectId> wants, int cntOffered) {
            // only pack sends are audited
        }

        @Override
        public void onEndNegotiateRound(
                UploadPack up, Collection<? extends ObjectId> wants, int cntCommon, int cntNotFound, boolean ready) {
            // only pack sends are audited
        }

        @Override
        @Requirements({"GW_AUDIT_0001", "GW_FACADE_0018"})
        public void onSendPack(
                UploadPack up, Collection<? extends ObjectId> wants, Collection<? extends ObjectId> haves) {
            Map<String, Ref> advertised = up.getAdvertisedRefs();
            for (ObjectId want : wants) {
                String ref = advertised == null ? null : wantedRef(advertised, want);
                // The ledger names the approved commit (GW_FACADE_0045).
                auditHook.record(source, principal, marketplace, "upload-pack", ref, upstream(up, want));
            }
        }
    }
}
