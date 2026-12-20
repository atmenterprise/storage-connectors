package uk.appsthatmatter.storage.connector.api.descriptor;

import uk.appsthatmatter.storage.connector.api.config.ConfigSchema;
import uk.appsthatmatter.storage.connector.api.credential.CredentialMaterial;
import uk.appsthatmatter.storage.connector.api.internal.Identifiers;

import java.util.Objects;

/**
 * A way of supplying secrets, for example S3 {@code access-keys} or an SFTP {@code private-key}.
 * Hosts collect, encrypt and later decrypt the fields, then pass them to the connector as
 * {@link CredentialMaterial.Secrets} with this kind's id.
 */
public record CredentialKind(String id, String displayName, ConfigSchema fields) {
    public CredentialKind {
        Identifiers.requireId(id, "credential kind id");
        Objects.requireNonNull(displayName, "displayName");
        fields = fields == null ? ConfigSchema.EMPTY : fields;
    }
}
