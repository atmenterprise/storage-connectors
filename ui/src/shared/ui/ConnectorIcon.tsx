import { connectorBrands } from './connectorBrands'
import { Icon } from './primitives'

/** The brand mark of a connector, or of one of its presets; {@code undefined} when it has none. */
export function brandMark(connectorId: string | null | undefined, preset?: string | null) {
  const brand = connectorId ? connectorBrands[connectorId] : undefined
  if (!brand || (preset && brand.presets && !brand.presets.includes(preset))) return undefined
  return brand
}

/**
 * A connector's brand mark, such as Google Cloud for gcs; otherwise the default icon for object or mounted storage.
 * With {@code preset}, presets of another brand, such as MinIO on the S3 connector, use the default icon.
 */
export function ConnectorIcon({ connectorId, preset, kind, size = 15 }: {
  connectorId: string | null | undefined; preset?: string | null; kind: string | null | undefined; size?: number
}) {
  const brand = brandMark(connectorId, preset)
  if (!brand) return <Icon name={kind === 'OBJECT' ? 'cloud' : 'drive'} size={size} />
  return <svg role="img" aria-label={brand.title} viewBox="0 0 24 24" width={size} height={size} fill={brand.color}
    className="shrink-0"><title>{brand.title}</title><path d={brand.path} /></svg>
}

/** Whether a connector (or preset) has a brand mark, so its tile can use a neutral background. */
export const hasBrandMark = (connectorId: string | null | undefined, preset?: string | null) =>
  !!brandMark(connectorId, preset)
