package uk.appsthatmatter.storage.connector.api.storage;

public record StorageCapacity(long totalBytes, long usedBytes, long availableBytes) {
    public StorageCapacity {
        if (totalBytes < 0 || usedBytes < 0 || availableBytes < 0) {
            throw new IllegalArgumentException("Storage capacity values cannot be negative");
        }
    }
}
