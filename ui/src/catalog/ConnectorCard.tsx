import { useState } from 'react'
import { capabilities, downloadUrl, fileName, presets, type ConnectorGroup } from './catalog'
import { Card } from '../shared/ui/layout'
import { Badge, Icon, buttonVariants } from '../shared/ui/primitives'
import { bytes } from '../shared/format'
import { cn } from '../lib/utils'
import { ConnectorIcon } from '../shared/ui/ConnectorIcon'
import { routes } from '../app/router'

/** Presets listed before the rest are folded away. */
const PRESETS_SHOWN = 6

/**
 * One connector with every published version. Downloads go straight to the bundle's release asset. Long preset lists
 * are folded unless {@code expandPresets} is set, as it is while the list is filtered, so a matching preset is visible.
 */
export function ConnectorCard({ group, catalogUrl, expandPresets = false }: {
  group: ConnectorGroup; catalogUrl: string; expandPresets?: boolean
}) {
  const kind = group.descriptor.capabilities?.kind
  const presetNames = presets(group.descriptor)
  const [showAll, setShowAll] = useState(false)
  const folded = !showAll && !expandPresets && presetNames.length > PRESETS_SHOWN + 1
  const visible = folded ? presetNames.slice(0, PRESETS_SHOWN) : presetNames
  return <Card id={`connector-${group.id}`} flush title={<span className="flex items-center gap-2.5">
      <span className="grid size-8 place-items-center rounded-lg border border-border bg-surface-muted text-muted-foreground">
        <ConnectorIcon connectorId={group.id} kind={kind} /></span>
      <span className="min-w-0">{group.displayName} <code className="text-[12.5px] font-normal text-muted-foreground">{group.id}</code></span>
    </span>}
    description={presetNames.length > 0 && <>Presets: {visible.join(', ')}
      {folded && <>{' '}<button type="button" onClick={() => setShowAll(true)}
        className="font-medium text-foreground underline underline-offset-2"
        aria-label={`Show all ${presetNames.length} presets of ${group.displayName}`}>
        and {presetNames.length - PRESETS_SHOWN} more</button></>}</>}
    actions={<>
      <ul className="flex flex-wrap gap-1.5" aria-label="Capabilities">{capabilities(group.descriptor).map(item =>
        <li key={item}><Badge>{item}</Badge></li>)}</ul>
      <a className={buttonVariants({ size: 'sm', variant: 'quiet' })} href={routes.install(group.id)}
        aria-label={`How to install ${group.displayName}`}><Icon name="book" size={14} />Install</a>
    </>}>
    <div className="overflow-x-auto">
      <table className="w-full text-[13px]">
        <caption className="sr-only">Versions of {group.displayName}</caption>
        <thead className="bg-surface-muted text-left text-xs text-muted-foreground">
          <tr>
            <th scope="col" className="px-5 py-2 font-medium">Version</th>
            <th scope="col" className="px-3 py-2 font-medium">API</th>
            <th scope="col" className="px-3 py-2 font-medium">Size</th>
            <th scope="col" className="px-3 py-2 font-medium">Signer</th>
            <th scope="col" className="px-3 py-2 font-medium">SHA-256</th>
            <th scope="col" className="px-5 py-2"><span className="sr-only">Download</span></th>
          </tr>
        </thead>
        <tbody className="divide-y divide-divider">{group.versions.map((entry, index) => {
          const url = downloadUrl(entry, catalogUrl)
          return <tr key={entry.version}>
            <td className="px-5 py-2.5 whitespace-nowrap">
              <span className="font-medium">{entry.version}</span>
              {index === 0 && <Badge tone="blue" className="ml-2">Latest</Badge>}
            </td>
            <td className="px-3 py-2.5 text-muted-foreground">{entry.apiVersion ?? '—'}</td>
            <td className="px-3 py-2.5 whitespace-nowrap text-muted-foreground">{entry.size ? bytes(entry.size) : '—'}</td>
            <td className="px-3 py-2.5 whitespace-nowrap">{entry.signerKeyId
              ? <span className="inline-flex items-center gap-1 text-muted-foreground"><Icon name="shield" size={13} /><code>{entry.signerKeyId}</code></span>
              : <Badge tone="yellow">Unsigned</Badge>}</td>
            <td className="px-3 py-2.5"><code className="text-muted-foreground" title={entry.sha256}>{entry.sha256.slice(0, 12)}…</code></td>
            <td className="px-5 py-2.5 text-right">{url
              ? <a className={cn(buttonVariants({ size: 'sm', variant: index === 0 ? 'primary' : 'default' }))} href={url}
                  download={fileName(url)} rel="noopener noreferrer" aria-label={`Download ${group.displayName} ${entry.version}`}>
                  <Icon name="download" size={14} />Download</a>
              : <span className="text-xs text-muted-foreground">No HTTPS download</span>}</td>
          </tr>
        })}</tbody>
      </table>
    </div>
  </Card>
}
