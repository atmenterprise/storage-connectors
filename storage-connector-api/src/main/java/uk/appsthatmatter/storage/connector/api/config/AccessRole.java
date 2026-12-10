package uk.appsthatmatter.storage.connector.api.config;

/** What the host intends to do with a connection. Connectors use it to decide which access to verify. */
public enum AccessRole {
    READ, WRITE, READ_WRITE;

    public boolean reads() { return this != WRITE; }

    public boolean writes() { return this != READ; }
}
