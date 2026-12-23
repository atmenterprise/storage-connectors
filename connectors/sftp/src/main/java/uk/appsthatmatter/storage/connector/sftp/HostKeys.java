package uk.appsthatmatter.storage.connector.sftp;

import org.apache.sshd.common.NamedFactory;
import org.apache.sshd.common.signature.BuiltinSignatures;
import org.apache.sshd.common.signature.Signature;
import org.apache.sshd.common.util.buffer.ByteArrayBuffer;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * The host keys a connection accepts. Each line is a public key as in a {@code .pub} file, or with host names in
 * front as {@code ssh-keyscan} and {@code known_hosts} write it; the names are ignored, since the keys are pinned to
 * the connection's own server. Blank lines and {@code #} comments are skipped.
 */
final class HostKeys {
    /**
     * Key types and the signature algorithms they are used with. SHA-1 signatures ({@code ssh-rsa}) are not accepted.
     * These are names, because loading the library's own constants sets it up, which only {@link SshRuntime} may do.
     */
    private static final Map<String, List<String>> TYPES = Map.of(
            "ssh-ed25519", List.of("ssh-ed25519"),
            "ecdsa-sha2-nistp256", List.of("ecdsa-sha2-nistp256"),
            "ecdsa-sha2-nistp384", List.of("ecdsa-sha2-nistp384"),
            "ecdsa-sha2-nistp521", List.of("ecdsa-sha2-nistp521"),
            "ssh-rsa", List.of("rsa-sha2-512", "rsa-sha2-256"));

    private record Key(String type, byte[] encoded) { }

    private final List<Key> keys;

    private HostKeys(List<Key> keys) { this.keys = keys; }

    /** Returns a problem with {@code text} as the pinned keys, or {@code null}. */
    static String problem(String text) {
        if (text == null || text.isBlank()) {
            return "Enter the server's host key, such as 'ssh-ed25519 AAAA...'; unknown servers are never trusted";
        }
        try {
            parse(text);
            return null;
        } catch (IllegalArgumentException invalid) {
            return invalid.getMessage();
        }
    }

    static HostKeys parse(String text) {
        var keys = new ArrayList<Key>();
        for (String line : text.lines().map(String::strip).toList()) {
            if (!line.isEmpty() && !line.startsWith("#")) keys.add(key(line));
        }
        if (keys.isEmpty()) throw invalid();
        return new HostKeys(List.copyOf(keys));
    }

    private static Key key(String line) {
        // Markers such as @revoked and @cert-authority change what a line means, so they are not skipped over.
        if (line.startsWith("@")) throw invalid();
        String[] words = line.split("\\s+");
        int type = TYPES.containsKey(words[0]) ? 0 : 1;
        if (words.length < type + 2 || !TYPES.containsKey(words[type])) throw invalid();
        byte[] encoded;
        try {
            encoded = Base64.getDecoder().decode(words[type + 1]);
        } catch (IllegalArgumentException notBase64) {
            throw invalid();
        }
        if (!isComplete(encoded, words[type])) throw invalid();
        return new Key(words[type], encoded);
    }

    /** Whether {@code encoded} is made of whole length-prefixed fields, starting with the key type (RFC 4253, 6.6). */
    private static boolean isComplete(byte[] encoded, String type) {
        var buffer = ByteBuffer.wrap(encoded);
        int fields = 0;
        while (buffer.remaining() >= Integer.BYTES) {
            int length = buffer.getInt();
            if (length < 0 || length > buffer.remaining()) return false;
            byte[] field = new byte[length];
            buffer.get(field);
            if (fields++ == 0 && !Arrays.equals(field, type.getBytes(StandardCharsets.US_ASCII))) return false;
        }
        return fields >= 2 && !buffer.hasRemaining();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Enter each host key on its own line, as 'ssh-ed25519 AAAA...'. Use a complete "
                + "ssh-ed25519, ecdsa-sha2-nistp* or ssh-rsa public key, not a fingerprint");
    }

    /** The key types that are pinned, for messages. */
    String types() {
        return String.join(", ", new LinkedHashSet<>(keys.stream().map(Key::type).toList()));
    }

    /**
     * The host key algorithms to offer. Only those of the pinned keys, because a server with several keys would
     * otherwise choose one that is not pinned. Call this within {@link SshRuntime#call}.
     */
    List<NamedFactory<Signature>> algorithms() {
        var algorithms = new LinkedHashSet<NamedFactory<Signature>>();
        for (Key key : keys) {
            for (String name : TYPES.get(key.type())) algorithms.add(BuiltinSignatures.fromFactoryName(name));
        }
        return List.copyOf(algorithms);
    }

    boolean accepts(PublicKey presented) {
        byte[] encoded = encode(presented);
        return keys.stream().anyMatch(key -> MessageDigest.isEqual(key.encoded(), encoded));
    }

    /** The fingerprint as {@code ssh-keygen -l} shows it. */
    static String fingerprint(PublicKey key) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(encode(key));
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static byte[] encode(PublicKey key) {
        var buffer = new ByteArrayBuffer();
        buffer.putRawPublicKey(key);
        return buffer.getCompactData();
    }
}
