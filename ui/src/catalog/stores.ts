import { capabilities, compareVersions, downloadUrl, fileName, type CatalogEntry, type ConnectorGroup } from './catalog'
import type { IconName } from '../shared/ui/primitives'

/**
 * A store people can connect to: one preset of a connector, such as MinIO on the S3 connector. Connectors without
 * presets are one store each, with a null preset.
 */
export interface Store {
  /** {@code connector/preset}, or the connector id alone when it has no presets. */
  key: string
  connector: ConnectorGroup
  preset: string | null
  name: string
  /** The lucide icon the descriptor gives the preset or connector. */
  icon?: string
  group: StoreGroup
  /** The versions of the connector that offer this store, newest first. */
  versions: CatalogEntry[]
  /** The first version that offered it. */
  since: string
  /**
   * Whether only the connector's newest version offers it, so it is new in that release. A connector with a single
   * version is new when that is the catalog's newest release and not its first.
   */
  isNew: boolean
}

export interface StoreGroup {
  id: string
  title: string
  /** The short title in the sidebar. */
  label: string
  description: string
  icon: IconName
}

/** The groups of the catalog's navigation, in order. */
export const storeGroups: StoreGroup[] = [
  { id: 'cloud', title: 'Cloud object storage', label: 'Cloud', icon: 'cloud',
    description: 'Buckets and containers at public cloud providers.' },
  { id: 'self-hosted', title: 'Self-hosted object storage', label: 'Self-hosted', icon: 'server',
    description: 'S3-compatible object stores you run in your own data centre.' },
  { id: 'files', title: 'File shares and disks', label: 'Files and disks', icon: 'hard-drive',
    description: 'Local directories and network shares mounted on the host.' },
  { id: 'network', title: 'Network protocols', label: 'Network protocols', icon: 'network',
    description: 'File servers reached directly over SFTP, FTP, WebDAV or SMB, without mounting them.' },
  { id: 'documents', title: 'Documents and collaboration', label: 'Documents', icon: 'users',
    description: 'Document libraries and drives that people share and edit.' },
  { id: 'data', title: 'Big data and HPC', label: 'Big data and HPC', icon: 'database',
    description: 'Lakehouse volumes, Hadoop, and parallel and clustered file systems.' },
  { id: 'tape', title: 'Tape and offline archive', label: 'Tape and archive', icon: 'package',
    description: 'Tape volumes for long-term copies.' },
  { id: 'other', title: 'Other storage', label: 'Other', icon: 'layers',
    description: 'Stores that fit no other group.' },
]

/**
 * Where each store belongs, by {@code connector/preset} or by connector. Stores not listed here go to a group by their
 * connector's kind, so a preset added in a later release still appears.
 */
const placement: Record<string, string> = {
  's3/aws': 'cloud', 's3/gcs': 'cloud', 's3/cloudflare-r2': 'cloud', 's3/backblaze-b2': 'cloud', 's3/wasabi': 'cloud',
  's3/digitalocean-spaces': 'cloud', 's3/oracle': 'cloud', 's3/ibm-cos': 'cloud', 's3/huawei-obs': 'cloud',
  's3/alibaba-oss': 'cloud', 's3/tencent-cos': 'cloud', 'gcs': 'cloud', 'azure-blob': 'cloud',
  's3': 'self-hosted',
  'local': 'files', 'smb': 'files',
  // Its own key: unlike smb, it connects to the server instead of using a mounted share.
  'smb-client': 'network', 'sftp': 'network', 'webdav': 'network', 'ftp': 'network',
  'sharepoint': 'documents', 'google-drive': 'documents', 'dropbox': 'documents', 'box': 'documents', 'egnyte': 'documents',
  'databricks': 'data', 'hdfs': 'data',
  'local/lustre': 'data', 'local/spectrum-scale': 'data', 'local/beegfs': 'data', 'local/cephfs': 'data',
  'local/glusterfs': 'data',
  'ltfs': 'tape',
}
const byKind: Record<string, string> = { OBJECT: 'cloud', MOUNTED: 'files' }

/** Presets listed last in their group: catch-alls such as "Other S3-compatible". */
const lastPresets = new Set(['custom'])

const keyOf = (connector: string, preset: string | null) => preset ? `${connector}/${preset}` : connector

function groupOf(connector: ConnectorGroup, preset: string | null): StoreGroup {
  const id = (preset && placement[keyOf(connector.id, preset)]) ?? placement[connector.id]
    ?? byKind[connector.descriptor.capabilities?.kind ?? ''] ?? 'other'
  return storeGroups.find(group => group.id === id) ?? storeGroups[storeGroups.length - 1]
}

/** Whether a version of a connector offers a preset. Versions that declare no presets offer the connector alone. */
function offers(entry: CatalogEntry, preset: string | null) {
  const presets = entry.descriptor?.presets ?? []
  return preset === null ? presets.length === 0 : presets.some(item => item.id === preset)
}

/** Every store of every connector, including presets that only older versions offer. */
export function storesOf(connectors: ConnectorGroup[]): Store[] {
  const releases = connectors.flatMap(connector => connector.versions.map(entry => entry.version)).sort(compareVersions)
  const isLatestRelease = (version: string) =>
    compareVersions(version, releases[releases.length - 1]) === 0 && compareVersions(version, releases[0]) > 0
  return connectors.flatMap(connector => {
    // Presets in the order of the newest version that has them; the newest version's name and icon win.
    const presets = new Map<string | null, { name: string; icon?: string }>()
    for (const entry of connector.versions) {
      const declared = entry.descriptor?.presets ?? []
      if (!declared.length && !presets.has(null)) {
        presets.set(null, { name: entry.displayName || connector.displayName, icon: entry.descriptor?.icon })
      }
      for (const preset of declared) {
        if (!presets.has(preset.id)) presets.set(preset.id, { name: preset.displayName || preset.id, icon: preset.icon })
      }
    }
    return [...presets.entries()].map(([preset, { name, icon }]) => {
      const versions = connector.versions.filter(entry => offers(entry, preset))
      const since = versions.map(entry => entry.version).sort(compareVersions)[0]
      return {
        key: keyOf(connector.id, preset), connector, preset, name, icon, group: groupOf(connector, preset), versions, since,
        isNew: versions.length === 1 && versions[0] === connector.versions[0]
          && (connector.versions.length > 1 || isLatestRelease(versions[0].version)),
      }
    })
  })
}

/** Stores per group, in the order of {@link storeGroups}, each group sorted by name with catch-alls last. */
export function groupStores(stores: Store[]) {
  return storeGroups.map(group => ({
    group,
    stores: stores.filter(store => store.group.id === group.id).sort((a, b) =>
      Number(lastPresets.has(a.preset ?? '')) - Number(lastPresets.has(b.preset ?? '')) || a.name.localeCompare(b.name)),
  })).filter(item => item.stores.length > 0)
}

/** The store a route names. Without a preset, the connector's default (first) preset. */
export function findStore(stores: Store[], connector?: string, preset?: string) {
  const ofConnector = stores.filter(store => store.connector.id === connector)
  if (preset) return ofConnector.find(store => store.preset === preset)
  const first = ofConnector[0]?.connector.descriptor.presets?.[0]?.id
  return ofConnector.find(store => store.preset === (first ?? null)) ?? ofConnector[0]
}

export function matchesStore(store: Store, term: string) {
  const words = term.trim().toLowerCase().split(/\s+/).filter(Boolean)
  const text = [store.name, store.preset ?? '', store.connector.id, store.connector.displayName, store.group.title,
    ...capabilities(store.connector.descriptor)].join(' ').toLowerCase()
  return words.every(word => text.includes(word))
}

/** The newest version of a store with an HTTPS download, as the values install instructions need. */
export interface Target {
  id: string
  version: string
  file: string
  url: string
  sha256: string
  preset: string | null
}

export function targetOf(store: Store | undefined, catalogUrl: string): Target | null {
  for (const entry of store?.versions ?? []) {
    const url = downloadUrl(entry, catalogUrl)
    if (url) return { id: entry.id, version: entry.version, url, file: fileName(url), sha256: entry.sha256, preset: store!.preset }
  }
  return null
}
