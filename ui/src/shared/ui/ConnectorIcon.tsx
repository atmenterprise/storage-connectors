import { connectorBrands } from './connectorBrands'
import { Icon } from './primitives'

/** A connector's brand mark, such as Google Cloud for gcs; otherwise the default icon for object or mounted storage. */
export function ConnectorIcon({ connectorId, kind, size = 15 }: {
  connectorId: string | null | undefined; kind: 'OBJECT' | 'MOUNTED' | string | undefined; size?: number
}) {
  const brand = connectorId ? connectorBrands[connectorId] : undefined
  if (!brand) return <Icon name={kind === 'OBJECT' ? 'cloud' : 'drive'} size={size} />
  return <svg role="img" aria-label={brand.title} viewBox="0 0 24 24" width={size} height={size} fill={brand.color}
    className="shrink-0"><title>{brand.title}</title><path d={brand.path} /></svg>
}

/** Whether a connector has a brand mark, so its tile can use a neutral background. */
export const hasBrandMark = (connectorId: string | null | undefined) => !!connectorId && connectorId in connectorBrands
