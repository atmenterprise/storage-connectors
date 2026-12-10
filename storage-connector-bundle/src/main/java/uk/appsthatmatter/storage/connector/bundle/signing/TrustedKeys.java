package uk.appsthatmatter.storage.connector.bundle.signing;

import uk.appsthatmatter.storage.connector.bundle.BundleException;

import java.security.PublicKey;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/** The public keys a host accepts for bundle and catalog signatures. */
public final class TrustedKeys {
    public static final TrustedKeys NONE = new TrustedKeys(List.of());
    private static final Pattern PEM_BLOCK = Pattern.compile(
            "-----BEGIN PUBLIC KEY-----.*?-----END PUBLIC KEY-----", Pattern.DOTALL);

    private final Map<String, PublicKey> keys = new LinkedHashMap<>();

    public TrustedKeys(Collection<PublicKey> publicKeys) {
        publicKeys.forEach(key -> keys.put(Ed25519Keys.keyId(key), key));
    }

    /**
     * Parses PEM blocks, or comma- or whitespace-separated base64 keys, for example from
     * {@code KOONJ_CONNECTOR_TRUSTED_KEYS}.
     */
    public static TrustedKeys parse(String text) throws BundleException {
        if (text == null || text.isBlank()) return NONE;
        var parsed = new java.util.ArrayList<PublicKey>();
        var blocks = PEM_BLOCK.matcher(text);
        boolean pem = false;
        while (blocks.find()) {
            pem = true;
            parsed.add(Ed25519Keys.publicKey(blocks.group()));
        }
        if (!pem) {
            for (String item : text.split("[,\\s]+")) {
                if (!item.isBlank()) parsed.add(Ed25519Keys.publicKey(item));
            }
        }
        return new TrustedKeys(parsed);
    }

    public Optional<PublicKey> find(String keyId) {
        return Optional.ofNullable(keys.get(keyId));
    }

    public Collection<String> keyIds() { return List.copyOf(keys.keySet()); }

    public boolean isEmpty() { return keys.isEmpty(); }
}
