package uk.appsthatmatter.storage.connector.api.descriptor;

/** How an archived file is replaced at its original location. */
public enum StubStrategy {
    /** A symbolic link whose target is the archive reference. */
    SYMLINK,
    /** A small marker file next to, or in place of, the original. */
    STUB_FILE,
    /** The storage cannot hold stubs: archive copies files and leaves the originals. */
    NONE
}
