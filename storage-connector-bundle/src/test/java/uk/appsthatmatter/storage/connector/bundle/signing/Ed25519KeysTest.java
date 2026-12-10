package uk.appsthatmatter.storage.connector.bundle.signing;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.security.KeyPair;

import static org.assertj.core.api.Assertions.assertThat;

class Ed25519KeysTest {
    private final KeyPair keys = Ed25519Keys.generate();

    @Test
    void signingKeysRoundTripThroughPem() throws IOException {
        var privateKey = Ed25519Keys.privateKey(Ed25519Keys.pem(keys.getPrivate()));
        assertThat(Ed25519Keys.publicKeyOf(privateKey).getEncoded()).isEqualTo(keys.getPublic().getEncoded());
        var parsed = TrustedKeys.parse(Ed25519Keys.pem(keys.getPublic()) + "\n" + Ed25519Keys.pem(Ed25519Keys.generate().getPublic()));
        assertThat(parsed.keyIds()).hasSize(2).contains(Ed25519Keys.keyId(keys.getPublic()));
    }
}
