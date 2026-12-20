package uk.appsthatmatter.storage.connector.s3;

import software.amazon.awssdk.services.s3.model.Tier;
import uk.appsthatmatter.storage.connector.api.storage.StorageTier;

import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;

/**
 * How one family of S3-compatible stores differs from Amazon S3: which storage classes it accepts for each tier,
 * which classes must be restored before they are read, and how to restore them.
 *
 * @param tierClasses     the class written for each tier. A tier without one uses the nearest warmer tier's class,
 *                        and when there is none the request carries no class, so the bucket's default applies.
 * @param archived        classes whose objects must be restored before they can be read
 * @param restoreTier     the retrieval tier of a {@code RestoreObject} request, or {@code null} when the store does
 *                        not restore archived objects through the S3 API
 * @param restoreTime     the usual time a restore takes; {@code DEEP_ARCHIVE} restores are estimated at 12 hours
 * @param defaultEndpoint the endpoint used when the connection names none, or {@code null} when it must name one
 */
record S3Dialect(Map<StorageTier, String> tierClasses, Set<String> archived, Tier restoreTier, Duration restoreTime,
                 String defaultEndpoint) {
    private static final Set<String> GLACIER = Set.of("GLACIER", "DEEP_ARCHIVE");

    /** Amazon S3 and stores that follow its classes, such as MinIO. */
    static final S3Dialect AWS = new S3Dialect(Map.of(
            StorageTier.HOT, "STANDARD",
            StorageTier.COOL, "STANDARD_IA",
            StorageTier.COLD, "GLACIER_IR",
            StorageTier.ARCHIVE, "GLACIER"), GLACIER, Tier.STANDARD, Duration.ofHours(5), null);

    /** Stores with one storage class, or whose classes are set per bucket rather than per object. */
    static final S3Dialect SINGLE_CLASS = new S3Dialect(Map.of(), GLACIER, null, null, null);

    /** Google Cloud Storage through its XML API. Every class, including {@code ARCHIVE}, is readable at once. */
    static final S3Dialect GCS = new S3Dialect(Map.of(
            StorageTier.HOT, "STANDARD",
            StorageTier.COOL, "NEARLINE",
            StorageTier.COLD, "COLDLINE",
            StorageTier.ARCHIVE, "ARCHIVE"), Set.of(), null, null, "https://storage.googleapis.com");

    /** Cloudflare R2: Standard and Infrequent Access. */
    static final S3Dialect R2 = new S3Dialect(Map.of(
            StorageTier.HOT, "STANDARD",
            StorageTier.COOL, "STANDARD_IA"), Set.of(), null, null, null);

    /** IBM Cloud Object Storage: archive is a bucket lifecycle rule, and archived objects report {@code GLACIER}. */
    static final S3Dialect IBM = new S3Dialect(Map.of(), GLACIER, Tier.BULK, Duration.ofHours(12), null);

    /** NetApp StorageGRID: objects moved to a Cloud Storage Pool report {@code GLACIER} and are restored. */
    static final S3Dialect STORAGEGRID = new S3Dialect(Map.of(
            StorageTier.HOT, "STANDARD"), GLACIER, Tier.STANDARD, Duration.ofHours(5), null);

    /** Huawei Cloud OBS: Standard, Infrequent Access and Archive through the S3-compatible headers. */
    static final S3Dialect HUAWEI = new S3Dialect(Map.of(
            StorageTier.HOT, "STANDARD",
            StorageTier.COOL, "STANDARD_IA",
            StorageTier.ARCHIVE, "GLACIER"), GLACIER, Tier.STANDARD, Duration.ofHours(5), null);

    /** Alibaba Cloud OSS: classes are set per bucket; archived objects are restored in the OSS console or API. */
    static final S3Dialect ALIBABA = new S3Dialect(Map.of(),
            Set.of("GLACIER", "DEEP_ARCHIVE", "Archive", "ColdArchive", "DeepColdArchive"), null, null, null);

    /** Tencent Cloud COS: classes are set per bucket; archived objects are restored in the COS console or API. */
    static final S3Dialect TENCENT = new S3Dialect(Map.of(),
            Set.of("GLACIER", "DEEP_ARCHIVE", "ARCHIVE"), null, null, null);

    private static final Map<String, S3Dialect> BY_PRESET = Map.ofEntries(
            Map.entry(S3ConnectorProvider.AWS_PRESET, AWS),
            Map.entry("minio", AWS),
            Map.entry("rustfs", AWS),
            Map.entry("scality", AWS),
            Map.entry("custom", AWS),
            Map.entry("gcs", GCS),
            Map.entry("cloudflare-r2", R2),
            Map.entry("backblaze-b2", SINGLE_CLASS),
            Map.entry("wasabi", SINGLE_CLASS),
            Map.entry("digitalocean-spaces", SINGLE_CLASS),
            Map.entry("oracle", SINGLE_CLASS),
            Map.entry("ibm-cos", IBM),
            Map.entry("ceph", SINGLE_CLASS),
            Map.entry("storagegrid", STORAGEGRID),
            Map.entry("dell-ecs", SINGLE_CLASS),
            Map.entry("hitachi-hcp", SINGLE_CLASS),
            Map.entry("cloudian", SINGLE_CLASS),
            Map.entry("huawei-obs", HUAWEI),
            Map.entry("alibaba-oss", ALIBABA),
            Map.entry("tencent-cos", TENCENT));

    S3Dialect {
        tierClasses = tierClasses.isEmpty() ? Map.of() : Map.copyOf(new EnumMap<>(tierClasses));
        archived = Set.copyOf(archived);
        if (restoreTier != null && restoreTime == null) throw new IllegalArgumentException("restoreTime");
    }

    /** The dialect of a preset; connections without a preset, or with an unknown one, use {@link #AWS}. */
    static S3Dialect of(String preset) {
        return preset == null ? AWS : BY_PRESET.getOrDefault(preset, AWS);
    }

    static boolean knows(String preset) { return BY_PRESET.containsKey(preset); }

    /** The class to write for a tier, or {@code null} to leave it to the bucket. */
    String storageClass(StorageTier tier) {
        for (int ordinal = tier.ordinal(); ordinal >= 0; ordinal--) {
            String storageClass = tierClasses.get(StorageTier.values()[ordinal]);
            if (storageClass != null) return storageClass;
        }
        return null;
    }

    boolean requiresRestore(String storageClass) {
        return storageClass != null && archived.contains(storageClass);
    }

    /** The estimated time a restore of an object in this class takes. */
    Duration restoreTime(String storageClass) {
        return "DEEP_ARCHIVE".equals(storageClass) ? Duration.ofHours(12) : restoreTime;
    }
}
