import type { CatalogDTO } from './catalog'

/** A catalog with two versions of one connector and a bundle without an HTTPS download. */
const descriptor = { presets: [{ id: 'minio', displayName: 'MinIO' }], capabilities: { kind: 'OBJECT', archiveTarget: true } }
export const catalog: CatalogDTO = { format: 1, generatedAt: '2026-12-11T00:00:00Z', connectors: [
  { id: 's3', version: '1.9.0', displayName: 'S3', url: 's3-1.9.0.connector.zip', sha256: 'a'.repeat(64), size: 10, descriptor },
  { id: 's3', version: '1.10.0', displayName: 'S3', url: 'https://github.com/o/r/releases/download/v1.10.0/s3-1.10.0.connector.zip',
    sha256: 'b'.repeat(64), size: 2048, signerKeyId: 'k1', descriptor },
  { id: 'gcs', version: '1.0.0', displayName: 'GCS', url: 'http://insecure.example/gcs.zip', sha256: 'c'.repeat(64), size: 10, descriptor: {} },
] }
