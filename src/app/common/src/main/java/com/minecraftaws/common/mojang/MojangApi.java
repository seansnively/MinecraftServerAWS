package com.minecraftaws.common.mojang;

import java.io.IOException;
import java.util.Optional;

/** The public, unauthenticated Mojang endpoints the app needs. */
public interface MojangApi {

    /** Newest release in the version manifest, with the URL of its version JSON. */
    record Release(String id, String url, String sha1) {}

    /** A Java Edition profile: dashed UUID and correctly-cased name. */
    record Profile(String uuid, String name) {}

    Release latestRelease() throws IOException;

    /** {@code javaVersion.majorVersion} of a release (the Java the server jar needs). */
    int requiredJavaMajor(Release release) throws IOException;

    /** Looks up a username; empty if no such Java Edition account. */
    Optional<Profile> profile(String username) throws IOException;
}
