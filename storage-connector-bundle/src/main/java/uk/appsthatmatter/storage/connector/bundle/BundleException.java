package uk.appsthatmatter.storage.connector.bundle;

import java.io.IOException;

/** A bundle or catalog that is malformed, tampered with, untrusted or incompatible. */
public class BundleException extends IOException {
    public BundleException(String message) {
        super(message);
    }

    public BundleException(String message, Throwable cause) {
        super(message, cause);
    }
}
