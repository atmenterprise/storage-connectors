package uk.appsthatmatter.storage.connector.api.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import uk.appsthatmatter.storage.connector.api.StorageException;
import uk.appsthatmatter.storage.connector.api.storage.ProviderChecksum;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StagedDataTest {
    @TempDir Path staging;

    @Test
    void keepsSmallSourcesInMemoryAndLargeOnesInAPrivateFile() throws IOException {
        try (var small = StagedData.stage(new ByteArrayInputStream("hello".getBytes()), 5, 16, staging,
                List.of(ProviderChecksum.CRC32C))) {
            assertThat(small.inMemory()).isTrue();
            assertThat(small.checksums()).containsExactly(new ProviderChecksum("CRC32C", "9a71bb4c"));
        }
        Path file;
        try (var large = StagedData.stage(new ByteArrayInputStream(new byte[100]), 100, 16, staging, List.of())) {
            assertThat(large.inMemory()).isFalse();
            file = large.file();
            assertThat(Files.size(file)).isEqualTo(100);
            assertThat(large.open().readAllBytes()).hasSize(100);
        }
        assertThat(file).doesNotExist();
        try (var left = Files.list(staging)) {
            assertThat(left).isEmpty();
        }
    }

    @Test
    void rejectsShortAndLongSourcesWithoutLeavingFiles() throws IOException {
        for (int memoryLimit : new int[]{1024, 2}) {
            assertThatThrownBy(() -> StagedData.stage(new ByteArrayInputStream(new byte[3]), 5, memoryLimit, staging, List.of()))
                    .isInstanceOf(StorageException.class).hasMessageContaining("ended before");
            assertThatThrownBy(() -> StagedData.stage(new ByteArrayInputStream(new byte[6]), 5, memoryLimit, staging, List.of()))
                    .isInstanceOf(StorageException.class).hasMessageContaining("grew");
        }
        try (var left = Files.list(staging)) {
            assertThat(left).isEmpty();
        }
    }
}
