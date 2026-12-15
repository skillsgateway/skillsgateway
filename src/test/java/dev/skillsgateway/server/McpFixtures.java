package dev.skillsgateway.server;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.yaml.snakeyaml.Yaml;

/** Upstream content for the MCP suites, and the reference answers read straight from git. */
final class McpFixtures {

    private McpFixtures() {}

    static String skill(String name, String extraFrontmatter, String body) {
        return "---\nname: " + name + "\ndescription: The " + name + " skill, for the MCP suites.\n" + extraFrontmatter
                + "---\n# " + name + "\n\n" + body + "\n";
    }

    /** Writes the files (bytes as given) into the upstream work tree and commits them. */
    static void commit(Path upstream, Map<String, byte[]> files) throws IOException, GitAPIException {
        try (Git git = Git.open(upstream.toFile())) {
            for (Map.Entry<String, byte[]> file : files.entrySet()) {
                Path path = upstream.resolve(file.getKey());
                Files.createDirectories(path.getParent());
                Files.write(path, file.getValue());
            }
            git.add().addFilepattern(".").call();
            PersonIdent ident = new PersonIdent("Test", "test@example.com");
            git.commit()
                    .setMessage("mcp fixture")
                    .setAuthor(ident)
                    .setCommitter(ident)
                    .setSign(false)
                    .call();
        }
    }

    /** Every file under {@code directory} at {@code sha}, relative to it, with its bytes. */
    static Map<String, byte[]> filesUnder(Path upstream, String sha, String directory) throws IOException {
        Map<String, byte[]> files = new TreeMap<>();
        try (Repository repository = Git.open(upstream.toFile()).getRepository();
                RevWalk walk = new RevWalk(repository);
                TreeWalk tree = new TreeWalk(repository)) {
            RevCommit commit = walk.parseCommit(ObjectId.fromString(sha));
            tree.addTree(commit.getTree());
            tree.setRecursive(true);
            String prefix = directory + "/";
            while (tree.next()) {
                if (tree.getPathString().startsWith(prefix)) {
                    files.put(
                            tree.getPathString().substring(prefix.length()),
                            repository.open(tree.getObjectId(0)).getBytes());
                }
            }
        }
        return files;
    }

    static Optional<byte[]> blob(Path upstream, String sha, String path) throws IOException {
        try (Repository repository = Git.open(upstream.toFile()).getRepository();
                RevWalk walk = new RevWalk(repository)) {
            RevCommit commit = walk.parseCommit(ObjectId.fromString(sha));
            try (TreeWalk tree = TreeWalk.forPath(repository, path, commit.getTree())) {
                return tree == null
                        ? Optional.empty()
                        : Optional.of(repository.open(tree.getObjectId(0)).getBytes());
            }
        }
    }

    static String sha256(byte[] bytes) {
        try {
            return "sha256:"
                    + HexFormat.of()
                            .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The YAML frontmatter of a SKILL.md, parsed the way a host parses it to compare with an entry. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> frontmatter(byte[] skillMarkdown) {
        String text = new String(skillMarkdown, java.nio.charset.StandardCharsets.UTF_8);
        String[] parts = text.split("(?m)^---\\s*$", 3);
        return (Map<String, Object>) new Yaml().load(parts[1]);
    }
}
