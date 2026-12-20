package uk.appsthatmatter.storage.connector.api.credential;

import uk.appsthatmatter.storage.connector.api.descriptor.CredentialKind;
import uk.appsthatmatter.storage.connector.api.internal.Identifiers;

import java.util.Map;
import java.util.Objects;

/**
 * Credentials for one connection, already resolved by the host. Connectors never see wrapping keys, KMS or
 * secret stores: they get only the values, and only through {@link Secrets#current()}.
 */
public sealed interface CredentialMaterial {
    /** No credentials: the connector uses the host's own filesystem identity. */
    record None() implements CredentialMaterial {}

    /** An ambient identity such as {@code aws-default-chain}, which the connector resolves itself. */
    record Identity(String mode) implements CredentialMaterial {
        public Identity {
            Identifiers.requireId(mode, "identity mode");
        }
    }

    /**
     * Secret values of a declared {@link CredentialKind}. Connectors call {@link #current()} whenever they need
     * the values, rather than keeping them, so hosts can rotate and expire them.
     */
    record Secrets(String kind, SecretSource source) implements CredentialMaterial {
        public Secrets {
            Identifiers.requireId(kind, "credential kind");
            Objects.requireNonNull(source, "source");
        }

        public Map<String, String> current() {
            Map<String, String> values = source.current();
            if (values == null) throw new CredentialUnavailableException("Storage credentials are unavailable");
            return values;
        }

        public String require(String field) {
            String value = current().get(field);
            if (value == null || value.isEmpty()) {
                throw new CredentialUnavailableException("Storage credentials are missing '" + field + "'");
            }
            return value;
        }

        @Override
        public String toString() { return "Secrets[kind=" + kind + ", values=<redacted>]"; }
    }

    /**
     * Supplies the current values. May be called often and from several threads; hosts cache and refresh.
     * Throws {@link CredentialUnavailableException} when the values cannot be obtained.
     */
    @FunctionalInterface
    interface SecretSource {
        Map<String, String> current();
    }

    static CredentialMaterial none() { return new None(); }

    static CredentialMaterial identity(String mode) { return new Identity(mode); }

    static CredentialMaterial secrets(String kind, Map<String, String> values) {
        Map<String, String> copy = Map.copyOf(values);
        return new Secrets(kind, () -> copy);
    }

    static CredentialMaterial secrets(String kind, SecretSource source) { return new Secrets(kind, source); }
}
