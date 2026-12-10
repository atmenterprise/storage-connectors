package uk.appsthatmatter.storage.connector.api.storage;

import java.util.Objects;

/**
 * The canonical place a connection points at, so hosts can tell when two connections overlap.
 *
 * @param namespace identifies the storage system, for example {@code mount} or {@code s3:<endpoint>/<bucket>}
 * @param path      the root within that namespace, using {@code /} separators; empty for the whole namespace
 * @param mounted   whether {@code path} is a host filesystem path
 */
public record StorageLocation(String namespace, String path, boolean mounted) {
    public StorageLocation {
        Objects.requireNonNull(namespace, "namespace");
        path = path == null ? "" : path;
    }
}
