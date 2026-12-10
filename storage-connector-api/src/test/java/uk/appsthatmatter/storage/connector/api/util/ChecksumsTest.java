package uk.appsthatmatter.storage.connector.api.util;

import org.junit.jupiter.api.Test;
import uk.appsthatmatter.storage.connector.api.storage.ProviderChecksum;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChecksumsTest {
    @Test
    void computesKnownDigestsWhileStreaming() throws IOException {
        var tracking = Checksums.track(new ByteArrayInputStream("hello".getBytes(StandardCharsets.UTF_8)),
                List.of(ProviderChecksum.MD5, ProviderChecksum.CRC32C, ProviderChecksum.SHA256));
        tracking.transferTo(OutputStream.nullOutputStream());
        assertThat(tracking.count()).isEqualTo(5);
        assertThat(tracking.checksums()).containsExactly(
                new ProviderChecksum("MD5", "5d41402abc4b2a76b9719d911017c592"),
                new ProviderChecksum("CRC32C", "9a71bb4c"),
                new ProviderChecksum("SHA-256", "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"));
    }

    @Test
    void comparesOnlySharedAlgorithms() {
        var mine = List.of(new ProviderChecksum("MD5", "AA"), new ProviderChecksum("SHA-256", "bb"));
        assertThat(Checksums.mismatches(mine, List.of(new ProviderChecksum("MD5", "aa")))).isEmpty();
        assertThat(Checksums.mismatches(mine, List.of(new ProviderChecksum("CRC32C", "01")))).isEmpty();
        assertThat(Checksums.mismatches(mine, List.of(new ProviderChecksum("MD5", "ab")))).containsExactly("MD5");
        assertThatThrownBy(() -> new ProviderChecksum("SHA1", "aa")).isInstanceOf(IllegalArgumentException.class);
    }
}
