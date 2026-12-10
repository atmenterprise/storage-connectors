package uk.appsthatmatter.storage.connector.api.util;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StoragePathsTest {
    @Test
    void pathsRejectTraversal() {
        StoragePaths.requireSafe("");
        StoragePaths.requireSafe("a/b.txt");
        for (String bad : List.of("../a", "a//b", "a/./b", "a\\b", "/a", "a/")) {
            assertThatThrownBy(() -> StoragePaths.requireSafe(bad)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(StoragePaths.isStagingKey(".koonj-transfer/0f8fad5b-d9cb-469f-a165-70867728950e")).isTrue();
        assertThat(StoragePaths.isStagingKey(".koonj-transfer/other")).isFalse();
    }
}
