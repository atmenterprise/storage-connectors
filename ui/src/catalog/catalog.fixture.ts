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

/** One version of a connector whose presets are named by their ids. */
const bundle = (id: string, version: string, kind: string, presets: string[]) => ({
  id, version, displayName: id, url: `https://github.com/o/r/releases/download/v${version}/${id}-${version}.connector.zip`,
  sha256: '1'.repeat(64), descriptor: { presets: presets.map(preset => ({ id: preset, displayName: `${id} ${preset}` })), capabilities: { kind } },
})
const mounted = ['local', 'nas', 'nfs']
const hadoop = ['webhdfs', 'httpfs', 'knox']

/** Connectors as they were before they reached file servers, parallel file systems, SaaS drives and tape. */
export const catalogBeforeFileStores: CatalogDTO = { format: 1, connectors: [
  bundle('local', '1.12.0', 'MOUNTED', mounted), bundle('smb', '1.12.0', 'MOUNTED', ['smb']), bundle('hdfs', '1.12.0', 'REMOTE_FS', hadoop),
] }

/** The same, with the release that added those stores. */
export const catalogWithFileStores: CatalogDTO = { format: 1, connectors: [...catalogBeforeFileStores.connectors,
  bundle('local', '1.13.0', 'MOUNTED', [...mounted, 'efs', 'fsx-lustre', 'fsx-ontap', 'lustre', 'spectrum-scale', 'beegfs', 'cephfs', 'glusterfs']),
  bundle('smb', '1.13.0', 'MOUNTED', ['smb', 'fsx-windows', 'fsx-ontap']),
  bundle('hdfs', '1.13.0', 'REMOTE_FS', [...hadoop, 'ezmeral']),
  bundle('sftp', '1.13.0', 'REMOTE_FS', ['sftp']),
  bundle('webdav', '1.13.0', 'REMOTE_FS', ['webdav', 'nextcloud', 'owncloud']),
  bundle('ftp', '1.13.0', 'REMOTE_FS', ['ftps', 'ftps-implicit', 'ftp']),
  bundle('smb-client', '1.13.0', 'REMOTE_FS', ['smb-client']),
  bundle('dropbox', '1.13.0', 'REMOTE_FS', ['personal', 'business']),
  bundle('box', '1.13.0', 'REMOTE_FS', ['box']),
  bundle('egnyte', '1.13.0', 'REMOTE_FS', ['egnyte']),
  bundle('ltfs', '1.13.0', 'MOUNTED', ['ltfs']),
] }
