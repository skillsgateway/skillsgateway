package dev.skillsgateway.server.storage;

/** Told every commit ID the gateway serves in place of an upstream one (GW_FACADE_0045). */
@FunctionalInterface
public interface ServedCommitRecorder {

    ServedCommitRecorder NONE = (marketplace, upstream, served) -> {};

    void served(String marketplace, String upstream, String served);
}
