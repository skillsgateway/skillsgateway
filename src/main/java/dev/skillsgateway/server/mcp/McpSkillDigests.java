package dev.skillsgateway.server.mcp;

import io.github.reqstool.annotations.Requirements;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectLoader;
import org.eclipse.jgit.lib.ObjectReader;

/** A file's size and SHA-256 as a client verifies them (GW_FACADE_0037), streamed from the blob. */
final class McpSkillDigests {

    private static final int BUFFER = 64 * 1024;

    private McpSkillDigests() {}

    /** The file at {@code repositoryPath}, its size from the object and its digest from a stream of it. */
    @Requirements({"GW_FACADE_0037"})
    static McpSkillIndex.SkillFile file(ObjectReader reader, String repositoryPath, ObjectId blob) throws IOException {
        ObjectLoader loader = reader.open(blob, Constants.OBJ_BLOB);
        MessageDigest sha256 = sha256();
        try (InputStream content = loader.openStream()) {
            byte[] buffer = new byte[BUFFER];
            for (int read = content.read(buffer); read >= 0; read = content.read(buffer)) {
                sha256.update(buffer, 0, read);
            }
        }
        return new McpSkillIndex.SkillFile(repositoryPath, blob, loader.getSize(), format(sha256.digest()));
    }

    static String format(byte[] digest) {
        return "sha256:" + HexFormat.of().formatHex(digest);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is a required JDK algorithm", e);
        }
    }
}
