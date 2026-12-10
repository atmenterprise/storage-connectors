package uk.appsthatmatter.storage.connector.bundle.signing;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import uk.appsthatmatter.storage.connector.bundle.BundleException;

import java.io.IOException;
import java.security.PrivateKey;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/** A detached Ed25519 signature over the exact bytes of a JSON document, stored as {@code <name>.sig}. */
public record DetachedSignature(String algorithm, String keyId, byte[] signature) {
    private static final ObjectMapper JSON = new ObjectMapper();

    public static DetachedSignature sign(PrivateKey key, byte[] data) throws BundleException {
        return new DetachedSignature(Ed25519Keys.ALGORITHM, Ed25519Keys.keyId(Ed25519Keys.publicKeyOf(key)),
                Ed25519Keys.sign(key, data));
    }

    /** Returns the signing key id when a trusted key verifies {@code data}; throws otherwise. */
    public String verify(byte[] data, TrustedKeys trusted) throws BundleException {
        if (!Ed25519Keys.ALGORITHM.equals(algorithm)) throw new BundleException("Unsupported signature algorithm " + algorithm);
        var key = trusted.find(keyId).orElseThrow(() ->
                new BundleException("Signed by key " + keyId + ", which is not trusted"));
        if (!Ed25519Keys.verify(key, data, signature)) throw new BundleException("Signature does not match");
        return keyId;
    }

    public byte[] toBytes() throws IOException {
        Map<String, String> tree = new LinkedHashMap<>();
        tree.put("algorithm", algorithm);
        tree.put("keyId", keyId);
        tree.put("signature", Base64.getEncoder().encodeToString(signature));
        return JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(tree);
    }

    public static DetachedSignature parse(byte[] bytes) throws BundleException {
        try {
            JsonNode root = JSON.readTree(bytes);
            return new DetachedSignature(root.path("algorithm").asText(), root.path("keyId").asText(),
                    Base64.getDecoder().decode(root.path("signature").asText()));
        } catch (IOException | IllegalArgumentException failure) {
            throw new BundleException("Signature file is invalid");
        }
    }
}
