import { routes } from './router'
import { Icon } from '../shared/ui/primitives'
import { cn } from '../lib/utils'

/** The Apps That Matter footer, as on the product pages of www.appsthatmatter.uk (atm/src/components/SiteChrome.tsx). */
const site = 'https://www.appsthatmatter.uk/'
const repository = 'https://github.com/atmenterprise/storage-connectors'

const heading = 'mb-3 text-xs font-semibold text-foreground'
const link = 'w-fit py-1 text-xs leading-5 text-muted-foreground transition-colors hover:text-foreground hover:underline underline-offset-2'

const social = [
  { href: 'https://github.com/atmenterprise', label: 'GitHub' },
  { href: 'https://www.linkedin.com/in/rishushrivastava/', label: 'LinkedIn' },
  { href: 'https://x.com/appsthatmater', label: 'X' },
  { href: 'https://appsthatmatter.substack.com', label: 'Substack' },
]

export function SiteFooter() {
  return <footer className="mt-8 border-t border-border bg-background text-xs text-muted-foreground">
    <div className="mx-auto max-w-5xl px-5 pt-12 pb-8">
      <div className="grid gap-10 md:grid-cols-[1.4fr_1fr_1fr_1fr]">
        <div>
          <a href={site} aria-label="Apps That Matter home" className="inline-flex rounded-md">
            <img src="./atm-logo-inline.svg" alt="ATM — Apps That Matter" width={280} height={80} className="h-9 w-auto dark:invert" />
          </a>
          <p className="mt-3 mb-4 text-[13px] leading-relaxed">Thoughtful technology.<br />For the things that matter.</p>
          <nav className="flex flex-wrap gap-x-4 gap-y-1" aria-label="Social media">
            {social.map(item => <a key={item.label} className={link} href={item.href} rel="noopener noreferrer">{item.label}</a>)}
          </nav>
        </div>
        <nav className="flex flex-col" aria-labelledby="footer-catalog">
          <h2 className={heading} id="footer-catalog">Catalog</h2>
          <a className={link} href={routes.catalog}>All stores</a>
          <a className={link} href={routes.install}>Install</a>
          <a className={link} href={`${repository}/releases`} rel="noopener noreferrer">Releases</a>
          <a className={link} href={repository} rel="noopener noreferrer">Source code</a>
        </nav>
        <nav className="flex flex-col" aria-labelledby="footer-explore">
          <h2 className={heading} id="footer-explore">Explore</h2>
          <a className={link} href={`${site}products/`}>Products</a>
          <a className={link} href={`${site}koonj/`}>Koonj</a>
          <a className={link} href={`${site}openmarkdown/`}>openMarkdown</a>
          <a className={link} href={`${site}releases/`}>Release notes</a>
        </nav>
        <nav className="flex flex-col" aria-labelledby="footer-help">
          <h2 className={heading} id="footer-help">Help</h2>
          <a className={link} href={`${repository}/issues`} rel="noopener noreferrer">Report an issue</a>
          <a className={link} href="https://appsthatmatter.substack.com">ATM on Substack</a>
        </nav>
      </div>
      <div className="mt-12 flex flex-wrap items-center gap-x-6 gap-y-3 border-t border-border pt-5">
        <small className="mr-auto text-xs">© {new Date().getFullYear()} Apps That Matter. All rights reserved.</small>
        <nav className="flex flex-wrap items-center gap-x-5" aria-label="Website information">
          <a className={link} href={`${site}privacy/`}>Privacy</a>
          <a className={link} href={`${site}disclaimer/`}>Disclaimer</a>
        </nav>
        <a className={cn(link, 'inline-flex items-center gap-1.5')} href="#main" onClick={event => {
          event.preventDefault()
          document.getElementById('main')?.scrollTo({ top: 0 })
        }}>Back to top <Icon name="up" size={13} /></a>
      </div>
    </div>
  </footer>
}
