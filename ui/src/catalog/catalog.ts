/** The signed catalog index (catalog.json, format 1) that releases publish next to this page. */
export interface CatalogDTO {
  format: number
  generatedAt?: string
  connectors: CatalogEntry[]
}

export interface CatalogEntry {
  id: string
  version: string
  apiVersion?: string
  displayName?: string
  /** Absolute HTTPS URL of the bundle, or a path relative to catalog.json. */
  url: string
  sha256: string
  size?: number
  signerKeyId?: string | null
  descriptor?: ConnectorDescriptor | null
}

export interface ConnectorDescriptor {
  presets?: { id: string; displayName?: string }[]
  capabilities?: {
    kind?: 'OBJECT' | 'MOUNTED' | 'REMOTE_FS' | string
    archiveSource?: boolean
    archiveTarget?: boolean
    coldTiers?: boolean
    resumableWrites?: boolean
  }
}

export interface ConnectorGroup {
  id: string
  displayName: string
  descriptor: ConnectorDescriptor
  versions: CatalogEntry[]
}

/** Semantic-version order: numbers compared numerically, a pre-release before its release, build metadata ignored. */
export function compareVersions(a: string, b: string) {
  const split = (v: string) => {
    const [core, pre] = v.split('+')[0].split(/-(.*)/s)
    return [core.split('.'), pre ? pre.split('.') : []] as const
  }
  const part = (x: string, y: string) => {
    const [nx, ny] = [/^\d+$/.test(x), /^\d+$/.test(y)]
    if (nx && ny) return Math.sign(Number(x) - Number(y))
    if (nx !== ny) return nx ? -1 : 1
    return x < y ? -1 : x > y ? 1 : 0
  }
  const [[ca, pa], [cb, pb]] = [split(a), split(b)]
  for (let i = 0; i < Math.max(ca.length, cb.length); i++) {
    const c = part(ca[i] ?? '0', cb[i] ?? '0')
    if (c) return c
  }
  if (!pa.length || !pb.length) return pa.length ? -1 : pb.length ? 1 : 0
  for (let i = 0; i < Math.max(pa.length, pb.length); i++) {
    if (pa[i] === undefined) return -1
    if (pb[i] === undefined) return 1
    const c = part(pa[i], pb[i])
    if (c) return c
  }
  return 0
}

/** Where to download a bundle: its HTTPS URL resolved against the catalog, or null for anything else. */
export function downloadUrl(entry: Pick<CatalogEntry, 'url'>, catalogUrl: string) {
  try {
    const url = new URL(entry.url, catalogUrl)
    return url.protocol === 'https:' && !url.username && !url.password ? url.href : null
  } catch {
    return null
  }
}

/** The file name a download link points at. */
export function fileName(url: string) {
  return decodeURIComponent(new URL(url).pathname.split('/').pop() ?? '')
}

/** Entries grouped per connector, newest version first; connectors by display name. */
export function groupConnectors(catalog: CatalogDTO | undefined): ConnectorGroup[] {
  const groups = new Map<string, CatalogEntry[]>()
  for (const entry of catalog?.connectors ?? []) {
    if (!entry?.id || !entry?.version) continue
    groups.set(entry.id, [...groups.get(entry.id) ?? [], entry])
  }
  return [...groups.entries()].map(([id, versions]) => {
    const sorted = [...versions].sort((a, b) => compareVersions(b.version, a.version))
    return { id, displayName: sorted[0].displayName || id, descriptor: sorted[0].descriptor ?? {}, versions: sorted }
  }).sort((a, b) => a.displayName.localeCompare(b.displayName))
}

const kinds: Record<string, string> = { OBJECT: 'Object storage', MOUNTED: 'Mounted storage', REMOTE_FS: 'Remote file system' }

export function capabilities(descriptor: ConnectorDescriptor) {
  const c = descriptor.capabilities ?? {}
  return [c.kind && (kinds[c.kind] ?? c.kind), c.archiveSource && 'Archive source', c.archiveTarget && 'Archive target',
    c.coldTiers && 'Cold tiers', c.resumableWrites && 'Resumable writes'].filter((item): item is string => Boolean(item))
}

export function presets(descriptor: ConnectorDescriptor) {
  return (descriptor.presets ?? []).map(preset => preset.displayName || preset.id).filter(Boolean)
}

export function matches(group: ConnectorGroup, term: string) {
  const t = term.trim().toLowerCase()
  return !t || [group.id, group.displayName, ...presets(group.descriptor), ...capabilities(group.descriptor)]
    .some(value => value.toLowerCase().includes(t))
}
