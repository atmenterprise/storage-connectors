import { describe, expect, it } from 'vitest'
import { groupConnectors, type CatalogDTO } from './catalog'
import { catalog, catalogWithFileStores, catalogWithStores } from './catalog.fixture'
import { findStore, groupStores, matchesStore, storesOf, targetOf } from './stores'

const url = 'https://owner.github.io/repo/catalog.json'
const stores = (data: CatalogDTO) => storesOf(groupConnectors(data))

describe('stores', () => {
  it('makes a store of every preset, with the versions that offer it', () => {
    const all = stores(catalogWithStores)
    const minio = findStore(all, 's3', 'minio')!
    expect(minio.versions.map(entry => entry.version)).toEqual(['1.12.0', '1.11.0', '1.10.0', '1.9.0'])
    expect(minio.since).toBe('1.9.0')
    const aws = findStore(all, 's3', 'aws')!
    expect(aws).toMatchObject({ key: 's3/aws', name: 'Amazon S3', since: '1.11.0', isNew: false })
    expect(aws.versions.map(entry => entry.version)).toEqual(['1.12.0', '1.11.0'])
    // A connector without presets is one store.
    expect(findStore(all, 'gcs')).toMatchObject({ key: 'gcs', preset: null, name: 'GCS' })
  })

  it('groups stores, sorted by name with catch-alls last', () => {
    const groups = groupStores(stores(catalogWithStores))
    expect(groups.map(({ group, stores }) => [group.id, stores.map(store => store.name)])).toEqual([
      ['cloud', ['Amazon S3', 'Cloudflare R2', 'GCS', 'IBM Cloud Object Storage', 'Oracle Cloud Object Storage',
        'Tencent Cloud COS', 'Wasabi']],
      ['self-hosted', ['Ceph RGW / Red Hat ODF', 'MinIO', 'Other S3-compatible']],
    ])
  })

  it('places file servers, parallel file systems, SaaS drives and tape', () => {
    const groups = groupStores(stores(catalogWithFileStores))
    expect(groups.map(({ group }) => group.title)).toEqual(['File shares and disks', 'Network protocols',
      'Documents and collaboration', 'Big data and HPC', 'Tape and offline archive'])
    expect(Object.fromEntries(groups.map(({ group, stores }) => [group.id, stores.map(store => store.key).sort()]))).toEqual({
      files: ['local/efs', 'local/fsx-lustre', 'local/fsx-ontap', 'local/local', 'local/nas', 'local/nfs', 'smb/fsx-ontap',
        'smb/fsx-windows', 'smb/smb'],
      network: ['ftp/ftp', 'ftp/ftps', 'ftp/ftps-implicit', 'sftp/sftp', 'smb-client/smb-client', 'webdav/nextcloud',
        'webdav/owncloud', 'webdav/webdav'],
      documents: ['box/box', 'dropbox/business', 'dropbox/personal', 'egnyte/egnyte'],
      data: ['hdfs/ezmeral', 'hdfs/httpfs', 'hdfs/knox', 'hdfs/webhdfs', 'local/beegfs', 'local/cephfs', 'local/glusterfs',
        'local/lustre', 'local/spectrum-scale'],
      tape: ['ltfs/ltfs'],
    })
  })

  it('places presets it does not know by their connector and kind', () => {
    const all = stores({ format: 1, connectors: [
      { id: 'unheard-of', version: '1.0.0', url: 'https://e.example/w.zip', sha256: 'a'.repeat(64),
        descriptor: { presets: [{ id: 'some-preset', displayName: 'Some preset' }], capabilities: { kind: 'REMOTE_FS' } } },
      { id: 's3', version: '1.0.0', url: 'https://e.example/s.zip', sha256: 'a'.repeat(64),
        descriptor: { presets: [{ id: 'new-store', displayName: 'New store' }], capabilities: { kind: 'OBJECT' } } },
    ] })
    expect(findStore(all, 'unheard-of')!.group.id).toBe('other')
    expect(findStore(all, 's3', 'new-store')!.group.id).toBe('self-hosted')
  })

  it('marks stores that only the newest version offers as new', () => {
    const newest = { ...catalog.connectors[1], version: '1.11.0',
      descriptor: { presets: [{ id: 'minio', displayName: 'MinIO' }, { id: 'wasabi', displayName: 'Wasabi' }] } }
    const all = stores({ ...catalog, connectors: [...catalog.connectors, newest] })
    expect(findStore(all, 's3', 'wasabi')!.isNew).toBe(true)
    expect(findStore(all, 's3', 'minio')!.isNew).toBe(false)
  })

  it('marks the stores of a connector that arrived with the latest release as new', () => {
    const all = stores(catalogWithFileStores)
    for (const [connector, preset] of [['sftp', 'sftp'], ['webdav', 'nextcloud'], ['local', 'lustre']]) {
      expect(findStore(all, connector, preset)!.isNew).toBe(true)
    }
    expect(findStore(all, 'local', 'nas')!.isNew).toBe(false)
    // In a catalog's first release nothing is new, nor is a connector that later releases left out.
    const sftp = catalogWithFileStores.connectors.filter(entry => entry.id === 'sftp')
    expect(findStore(stores({ format: 1, connectors: sftp }), 'sftp')!.isNew).toBe(false)
    expect(findStore(stores(catalogWithStores), 'gcs')!.isNew).toBe(false)
  })

  it('finds the default store of a connector, and nothing for unknown ones', () => {
    const all = stores(catalogWithStores)
    expect(findStore(all, 's3')!.preset).toBe('aws')
    expect(findStore(all, 's3', 'unknown')).toBeUndefined()
    expect(findStore(all, 'unknown')).toBeUndefined()
  })

  it('matches every word of a search', () => {
    const ceph = findStore(stores(catalogWithStores), 's3', 'ceph')!
    expect(matchesStore(ceph, 'ceph')).toBe(true)
    expect(matchesStore(ceph, 'self hosted')).toBe(true)
    expect(matchesStore(ceph, 'S3 red hat')).toBe(true)
    expect(matchesStore(ceph, 'azure')).toBe(false)
  })

  it('targets the newest version of a store with an HTTPS download', () => {
    const all = stores(catalog)
    expect(targetOf(findStore(all, 's3', 'minio'), url)).toMatchObject({
      id: 's3', version: '1.10.0', file: 's3-1.10.0.connector.zip', sha256: 'b'.repeat(64), preset: 'minio' })
    expect(targetOf(findStore(all, 'gcs'), url)).toBeNull()
  })
})
