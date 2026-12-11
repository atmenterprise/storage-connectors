// Renders the signed connector catalog (catalog.json) published next to this page. No build step and no
// dependencies: GitHub Pages serves these files as they are.

const KINDS = { OBJECT: 'Object storage', MOUNTED: 'Mounted storage', REMOTE_FS: 'Remote file system' }

export function escape(value) {
  return String(value ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c])
}

/** Semantic-version order: numeric parts compared as numbers, a pre-release before its release, build metadata ignored. */
export function compareVersions(a, b) {
  const split = v => { const [core, pre] = String(v).split('+')[0].split(/-(.*)/s); return [core.split('.'), pre ? pre.split('.') : []] }
  const part = (x, y) => {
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

export function formatBytes(bytes) {
  if (!(bytes > 0)) return '—'
  const units = ['B', 'KB', 'MB', 'GB']
  const i = Math.min(units.length - 1, Math.floor(Math.log(bytes) / Math.log(1024)))
  return `${(bytes / 1024 ** i).toFixed(i ? 1 : 0)} ${units[i]}`
}

/** Absolute HTTPS URL of a bundle, resolved against the catalog URL, or null if it is not HTTPS. */
export function downloadUrl(entry, catalogUrl) {
  try {
    const url = new URL(entry.url, catalogUrl)
    return url.protocol === 'https:' && !url.username && !url.password ? url.href : null
  } catch {
    return null
  }
}

/** Groups catalog entries by connector, newest version first; connectors sorted by display name. */
export function groupConnectors(catalog) {
  const groups = new Map()
  for (const entry of catalog?.connectors ?? []) {
    if (!entry?.id || !entry?.version) continue
    if (!groups.has(entry.id)) groups.set(entry.id, [])
    groups.get(entry.id).push(entry)
  }
  return [...groups.entries()].map(([id, versions]) => {
    versions.sort((a, b) => compareVersions(b.version, a.version))
    const latest = versions[0]
    return { id, displayName: latest.displayName || id, descriptor: latest.descriptor ?? {}, versions }
  }).sort((a, b) => a.displayName.localeCompare(b.displayName))
}

export function capabilities(descriptor) {
  const c = descriptor?.capabilities ?? {}
  return [KINDS[c.kind] ?? c.kind, c.archiveSource && 'Archive source', c.archiveTarget && 'Archive target',
    c.coldTiers && 'Cold tiers', c.resumableWrites && 'Resumable writes'].filter(Boolean)
}

export function matches(group, term) {
  const t = term.trim().toLowerCase()
  if (!t) return true
  const presets = (group.descriptor.presets ?? []).map(p => p.displayName)
  return [group.id, group.displayName, ...presets, ...capabilities(group.descriptor)]
    .some(value => String(value ?? '').toLowerCase().includes(t))
}

export function renderConnector(group, catalogUrl) {
  const presets = (group.descriptor.presets ?? []).map(p => p.displayName).filter(Boolean)
  const rows = group.versions.map((entry, index) => {
    const url = downloadUrl(entry, catalogUrl)
    const file = url ? decodeURIComponent(new URL(url).pathname.split('/').pop()) : ''
    return `<tr>
      <td><strong>${escape(entry.version)}</strong>${index === 0 ? ' <span class="tag latest">Latest</span>' : ''}</td>
      <td>${escape(entry.apiVersion)}</td>
      <td>${escape(formatBytes(entry.size))}</td>
      <td>${entry.signerKeyId ? `<code>${escape(entry.signerKeyId)}</code>` : '<span class="warn">Unsigned</span>'}</td>
      <td class="hash"><code title="${escape(entry.sha256)}">${escape(String(entry.sha256).slice(0, 12))}…</code>
        <button type="button" class="link" data-copy="${escape(entry.sha256)}" aria-label="Copy SHA-256 of ${escape(group.id)} ${escape(entry.version)}">Copy</button></td>
      <td class="actions">${url
        ? `<a class="button" href="${escape(url)}" rel="noopener" download="${escape(file)}">Download</a>`
        : '<span class="warn">No HTTPS download</span>'}</td>
    </tr>`
  }).join('')
  return `<article class="connector" id="${escape(group.id)}">
    <header>
      <div>
        <h2>${escape(group.displayName)}</h2>
        <p class="muted"><code>${escape(group.id)}</code>${presets.length ? ` · ${presets.map(escape).join(', ')}` : ''}</p>
      </div>
      <ul class="chips">${capabilities(group.descriptor).map(c => `<li>${escape(c)}</li>`).join('')}</ul>
    </header>
    <div class="table-wrap"><table>
      <caption class="sr-only">Versions of ${escape(group.displayName)}</caption>
      <thead><tr><th scope="col">Version</th><th scope="col">API</th><th scope="col">Size</th><th scope="col">Signer</th>
        <th scope="col">SHA-256</th><th scope="col"><span class="sr-only">Download</span></th></tr></thead>
      <tbody>${rows}</tbody>
    </table></div>
  </article>`
}

async function main() {
  const list = document.getElementById('connectors')
  const status = document.getElementById('status')
  const search = document.getElementById('search')
  const catalogUrl = new URL('catalog.json', location.href).href
  document.querySelectorAll('[data-catalog-url]').forEach(node => { node.textContent = catalogUrl })
  document.querySelectorAll('[data-keys-url]').forEach(node => { node.href = new URL('release-keys.pub', location.href).href })

  document.addEventListener('click', async event => {
    const button = event.target.closest('[data-copy]')
    if (!button) return
    const text = button.dataset.copy === '@catalog' ? catalogUrl : button.dataset.copy
    try {
      await navigator.clipboard.writeText(text)
      const label = button.textContent
      button.textContent = 'Copied'
      setTimeout(() => { button.textContent = label }, 1500)
    } catch {
      status.textContent = 'Copy is unavailable in this browser. Select the text instead.'
    }
  })

  let groups
  try {
    const response = await fetch(catalogUrl, { cache: 'no-cache' })
    if (!response.ok) throw new Error(`HTTP ${response.status}`)
    const catalog = await response.json()
    if (catalog.format !== 1) throw new Error('unsupported catalog format')
    groups = groupConnectors(catalog)
    const generated = catalog.generatedAt ? new Date(catalog.generatedAt) : null
    document.getElementById('generated').textContent = generated && !isNaN(generated)
      ? `Catalog updated ${generated.toLocaleDateString(undefined, { dateStyle: 'medium' })}` : ''
  } catch (failure) {
    status.textContent = `Could not load the catalog (${failure.message}).`
    status.classList.add('error')
    return
  }

  const render = () => {
    const shown = groups.filter(group => matches(group, search.value))
    list.innerHTML = shown.map(group => renderConnector(group, catalogUrl)).join('')
    const versions = shown.reduce((n, g) => n + g.versions.length, 0)
    status.textContent = groups.length
      ? `${shown.length} of ${groups.length} connectors · ${versions} bundles`
      : 'No connectors have been published yet.'
  }
  search.addEventListener('input', render)
  render()
}

if (typeof document !== 'undefined') main()
