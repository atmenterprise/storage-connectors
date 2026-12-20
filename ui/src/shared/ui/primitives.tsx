import type { ButtonHTMLAttributes, ReactNode } from 'react'
import {
  ArrowRight, ArrowUp, BookOpen, Check, ChevronRight, Cloud, CloudCog, Code2, Copy, Database, Download, ExternalLink, FolderOpen,
  FolderTree, HardDrive, KeyRound, Layers, LayoutGrid, Library, Menu, Moon, Network, Package, PanelLeft, Search, Server,
  Shield, ShieldCheck, Sparkles, Sun, TriangleAlert, Users, X,
  type LucideIcon,
} from 'lucide-react'
import { cva, type VariantProps } from 'class-variance-authority'
import { cn } from '../../lib/utils'

/**
 * The icons this page uses. The keys in kebab case are lucide names that connector descriptors give for themselves and
 * their presets, so a store without a brand mark still shows the icon its connector chose.
 */
const icons = {
  'arrow-right': ArrowRight, up: ArrowUp, book: BookOpen, check: Check, 'chevron-right': ChevronRight, cloud: Cloud,
  'cloud-cog': CloudCog, code: Code2, copy: Copy, database: Database, download: Download, external: ExternalLink,
  'folder-open': FolderOpen, 'folder-tree': FolderTree, 'hard-drive': HardDrive, key: KeyRound, layers: Layers,
  grid: LayoutGrid, library: Library, menu: Menu, moon: Moon, network: Network, package: Package, panel: PanelLeft,
  search: Search, server: Server, shield: Shield, 'shield-check': ShieldCheck, sparkles: Sparkles, sun: Sun,
  users: Users, warning: TriangleAlert, x: X,
} satisfies Record<string, LucideIcon>
export type IconName = keyof typeof icons

export const isIconName = (name: string | null | undefined): name is IconName => !!name && Object.hasOwn(icons, name)

export function Icon({ name, size = 16, className }: { name: IconName; size?: number; className?: string }) {
  const Glyph = icons[name]
  return <Glyph aria-hidden="true" width={size} height={size} strokeWidth={1.75} className={cn('shrink-0', className)} />
}

/** Buttons as in ATM Support (atm-support/src/components/ui/button.jsx). */
export const buttonVariants = cva(
  "inline-flex shrink-0 items-center justify-center gap-2 whitespace-nowrap rounded-md text-sm font-medium transition-[color,background-color,box-shadow] outline-none focus-visible:ring-[3px] focus-visible:ring-ring/50 disabled:pointer-events-none disabled:opacity-50 [&_svg]:pointer-events-none [&_svg]:shrink-0 [&_svg:not([class*='size-'])]:size-4",
  {
    variants: {
      variant: {
        default: 'bg-primary text-primary-foreground shadow-xs hover:bg-primary/90',
        brand: 'bg-brand text-brand-foreground shadow-xs hover:bg-brand/85',
        outline: 'border bg-background shadow-xs hover:bg-accent hover:text-accent-foreground',
        secondary: 'bg-secondary text-secondary-foreground hover:bg-secondary/80',
        ghost: 'text-muted-foreground hover:bg-accent hover:text-accent-foreground',
      },
      size: {
        default: 'h-9 px-4 py-2',
        sm: 'h-8 px-3 text-[13px]',
        lg: 'h-10 px-6',
        icon: 'size-9',
        'icon-sm': 'size-8',
      },
    },
    defaultVariants: { variant: 'default', size: 'default' },
  },
)
type ButtonVariants = VariantProps<typeof buttonVariants>

export function Button({ icon, variant, size, children, className, ...props }: ButtonHTMLAttributes<HTMLButtonElement> & ButtonVariants & {
  icon?: IconName; children?: ReactNode
}) {
  return <button type="button" {...props} className={cn(buttonVariants({ variant, size }), className)}>
    {icon && <Icon name={icon} />}{children}
  </button>
}

/** Badges as in ATM Support (atm-support/src/components/ui/badge.jsx). */
export const badgeVariants = cva(
  'inline-flex w-fit shrink-0 items-center gap-1.5 whitespace-nowrap rounded-full border px-2 py-0.5 text-xs font-medium',
  {
    variants: {
      variant: {
        default: 'bg-muted text-foreground',
        outline: 'bg-transparent text-muted-foreground',
        info: 'border-info/25 bg-info/10 text-info',
        warning: 'border-warning/25 bg-warning/10 text-warning',
        success: 'border-success/25 bg-success/10 text-success',
        brand: 'border-brand/40 bg-brand/25 text-foreground',
      },
    },
    defaultVariants: { variant: 'default' },
  },
)

export function Badge({ children, variant, className }: VariantProps<typeof badgeVariants> & {
  children: ReactNode; className?: string
}) {
  return <span className={cn(badgeVariants({ variant }), className)}>{children}</span>
}
