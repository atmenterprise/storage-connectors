import type { CatalogDTO } from './catalog'

/** A catalog with two versions of one connector and a bundle without an HTTPS download. */
const descriptor = { presets: [{ id: 'minio', displayName: 'MinIO' }], capabilities: { kind: 'OBJECT', archiveTarget: true } }
export const catalog: CatalogDTO = { format: 1, generatedAt: '2026-12-11T00:00:00Z', connectors: [
  { id: 's3', version: '1.9.0', displayName: 'S3', url: 's3-1.9.0.connector.zip', sha256: 'a'.repeat(64), size: 10, descriptor },
  { id: 's3', version: '1.10.0', displayName: 'S3', url: 'https://github.com/o/r/releases/download/v1.10.0/s3-1.10.0.connector.zip',
    sha256: 'b'.repeat(64), size: 2048, signerKeyId: 'k1', descriptor },
  { id: 'gcs', version: '1.0.0', displayName: 'GCS', url: 'http://insecure.example/gcs.zip', sha256: 'c'.repeat(64), size: 10, descriptor: {} },
] }

/** The fixture with two later s3 versions that add S3-compatible store presets. */
const storePresets = [{ id: 'aws', displayName: 'Amazon S3' }, { id: 'minio', displayName: 'MinIO' },
  { id: 'cloudflare-r2', displayName: 'Cloudflare R2' }, { id: 'wasabi', displayName: 'Wasabi' },
  { id: 'ceph', displayName: 'Ceph RGW / Red Hat ODF' }, { id: 'oracle', displayName: 'Oracle Cloud Object Storage' },
  { id: 'ibm-cos', displayName: 'IBM Cloud Object Storage' }, { id: 'tencent-cos', displayName: 'Tencent Cloud COS' },
  { id: 'custom', displayName: 'Other S3-compatible' }]
const withStores = { ...descriptor, presets: storePresets }
export const catalogWithStores: CatalogDTO = { format: 1, connectors: [...catalog.connectors,
  { id: 's3', version: '1.12.0', displayName: 'S3', url: 'https://github.com/o/r/releases/download/v1.12.0/s3-1.12.0.connector.zip',
    sha256: 'e'.repeat(64), descriptor: withStores },
  { id: 's3', version: '1.11.0', displayName: 'S3', url: 'https://github.com/o/r/releases/download/v1.11.0/s3-1.11.0.connector.zip',
    sha256: 'f'.repeat(64), descriptor: withStores },
] }
