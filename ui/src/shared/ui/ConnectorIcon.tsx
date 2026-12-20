import { storeBrands } from './connectorBrands'
import { Icon, isIconName } from './primitives'
import { cn } from '../../lib/utils'

/** The brand mark of a store: its own, else its connector's; {@code undefined} when it has none. */
export function brandMark(connectorId: string, preset: string | null) {
  return (preset ? storeBrands[`${connectorId}/${preset}`] : undefined) ?? storeBrands[connectorId]
}

/**
 * A store's icon: its brand mark, such as MinIO's; otherwise the lucide icon its connector's descriptor gives it;
 * otherwise the default icon for the connector's kind. It is decorative, as the store's name is next to it, unless
 * {@code labelled} names the brand for assistive technology.
 */
export function StoreIcon({ connectorId, preset = null, icon, kind, size = 16, labelled = false }: {
  connectorId: string; preset?: string | null; icon?: string; kind?: string; size?: number; labelled?: boolean
}) {
  const brand = brandMark(connectorId, preset)
  if (brand) {
    return labelled
      ? <svg role="img" aria-label={brand.title} viewBox="0 0 24 24" width={size} height={size} fill={brand.color}
          className="shrink-0"><title>{brand.title}</title><path d={brand.path} /></svg>
      : <svg aria-hidden="true" viewBox="0 0 24 24" width={size} height={size} fill={brand.color} className="shrink-0">
          <path d={brand.path} /></svg>
  }
  return <Icon name={isIconName(icon) ? icon : kind === 'OBJECT' ? 'cloud' : 'hard-drive'} size={size} />
}

/** A store's icon on a rounded tile, so marks of any color read on both themes. */
export function StoreTile({ className, size = 16, ...props }: Parameters<typeof StoreIcon>[0] & { className?: string }) {
  return <span className={cn('grid shrink-0 place-items-center rounded-lg border bg-background text-muted-foreground shadow-xs',
    className ?? 'size-9')}><StoreIcon size={size} {...props} /></span>
}
