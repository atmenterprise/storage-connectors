package uk.appsthatmatter.storage.connector.bundle.signing;

import uk.appsthatmatter.storage.connector.bundle.BundleException;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Ed25519 keys in PEM ({@code PRIVATE KEY} PKCS#8, {@code PUBLIC KEY} X.509) or bare base64 DER. A key id is the
 * first 8 bytes of the SHA-256 of the X.509 public key, in hex.
 */
public final class Ed25519Keys {
    public static final String ALGORITHM = "Ed25519";

    private Ed25519Keys() {}

    public static KeyPair generate() {
        try {
            return KeyPairGenerator.getInstance(ALGORITHM).generateKeyPair();
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("This JVM does not support Ed25519", failure);
        }
    }

    public static PrivateKey privateKey(String text) throws BundleException {
        try {
            return KeyFactory.getInstance(ALGORITHM).generatePrivate(new PKCS8EncodedKeySpec(der(text, "PRIVATE KEY")));
        } catch (GeneralSecurityException | IllegalArgumentException failure) {
            throw new BundleException("The signing key is not an Ed25519 PKCS#8 private key");
        }
    }

    public static PublicKey publicKey(String text) throws BundleException {
        try {
            return KeyFactory.getInstance(ALGORITHM).generatePublic(new X509EncodedKeySpec(der(text, "PUBLIC KEY")));
        } catch (GeneralSecurityException | IllegalArgumentException failure) {
            throw new BundleException("A trusted key is not an Ed25519 public key");
        }
    }

    /** Derives the public key of an Ed25519 private key by signing nothing: the JDK keeps it in the encoding. */
    public static PublicKey publicKeyOf(PrivateKey key) throws BundleException {
        // PKCS#8 v2 (RFC 8410) may embed the public key, but JDK keys don't; derive it through a key pair instead.
        try {
            var factory = KeyFactory.getInstance(ALGORITHM);
            var spec = factory.getKeySpec(key, java.security.spec.EdECPrivateKeySpec.class);
            var generator = KeyPairGenerator.getInstance(ALGORITHM);
            generator.initialize(new java.security.spec.NamedParameterSpec(ALGORITHM), new FixedRandom(spec.getBytes()));
            return generator.generateKeyPair().getPublic();
        } catch (GeneralSecurityException failure) {
            throw new BundleException("Could not derive the public key of the signing key", failure);
        }
    }

    public static String keyId(PublicKey key) {
        return HexFormat.of().formatHex(Arrays.copyOf(Hashes.digest().digest(key.getEncoded()), 8));
    }

    public static String pem(PublicKey key) {
        return pem("PUBLIC KEY", key.getEncoded());
    }

    public static String pem(PrivateKey key) {
        return pem("PRIVATE KEY", key.getEncoded());
    }

    static byte[] sign(PrivateKey key, byte[] data) throws BundleException {
        try {
            var signature = Signature.getInstance(ALGORITHM);
            signature.initSign(key);
            signature.update(data);
            return signature.sign();
        } catch (GeneralSecurityException failure) {
            throw new BundleException("Could not sign", failure);
        }
    }

    static boolean verify(PublicKey key, byte[] data, byte[] signatureBytes) {
        try {
            var signature = Signature.getInstance(ALGORITHM);
            signature.initVerify(key);
            signature.update(data);
            return signature.verify(signatureBytes);
        } catch (GeneralSecurityException failure) {
            return false;
        }
    }

    private static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(der)
                + "\n-----END " + type + "-----\n";
    }

    private static byte[] der(String text, String type) {
        String body = text.strip()
                .replace("-----BEGIN " + type + "-----", "")
                .replace("-----END " + type + "-----", "")
                .replaceAll("\\s", "");
        return Base64.getDecoder().decode(body);
    }

    /** Feeds a fixed seed to the key pair generator, so it reproduces the key pair of a known private key. */
    private static final class FixedRandom extends java.security.SecureRandom {
        private final byte[] seed;

        private FixedRandom(byte[] seed) {
            this.seed = seed.clone();
        }

        @Override
        public void nextBytes(byte[] bytes) {
            if (bytes.length != seed.length) throw new IllegalStateException("Unexpected Ed25519 seed length");
            System.arraycopy(seed, 0, bytes, 0, seed.length);
        }
    }
}
