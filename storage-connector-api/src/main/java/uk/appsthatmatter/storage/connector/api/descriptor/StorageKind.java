package uk.appsthatmatter.storage.connector.api.descriptor;

/** How a storage system presents files. */
public enum StorageKind {
    /** A filesystem mounted on the host, such as a local disk, NAS, NFS or SMB mount. */
    MOUNTED,
    /** An object store with flat keys, such as S3, Azure Blob or GCS. */
    OBJECT,
    /** A filesystem reached over the network without a mount, such as SFTP, HDFS or SharePoint. */
    REMOTE_FS
}
