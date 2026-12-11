import type { ButtonHTMLAttributes, ReactNode } from 'react'
import {
  ArrowUp, BookOpen, Check, Cloud, Code2, Copy, Download, ExternalLink, HardDrive, KeyRound, Layers, Moon, Search, ShieldCheck, Sun, TriangleAlert,
  type LucideIcon,
} from 'lucide-react'
import { cva, type VariantProps } from 'class-variance-authority'
import { cn } from '../../lib/utils'

/** The same primitives as the Koonj console (koonj-ui/src/shared/ui/primitives.tsx), trimmed to what this page uses. */
const icons = {
  up: ArrowUp, book: BookOpen, check: Check, cloud: Cloud, code: Code2, copy: Copy, download: Download, drive: HardDrive, external: ExternalLink, key: KeyRound,
  layers: Layers, moon: Moon, search: Search, shield: ShieldCheck, sun: Sun, warning: TriangleAlert,
} satisfies Record<string, LucideIcon>
export type IconName = keyof typeof icons

export function Icon({ name, size = 18, className }: { name: IconName; size?: number; className?: string }) {
  const Glyph = icons[name]
  return <Glyph aria-hidden="true" width={size} height={size} strokeWidth={1.75} className={className} />
}

export const buttonVariants = cva(
  'button inline-flex shrink-0 cursor-pointer items-center justify-center gap-1.5 whitespace-nowrap rounded-md border text-[13px] font-medium leading-none transition-[color,background-color,border-color,box-shadow] outline-none select-none focus-visible:ring-2 focus-visible:ring-ring/60 focus-visible:ring-offset-1 focus-visible:ring-offset-background disabled:pointer-events-none disabled:opacity-50 [&_svg]:pointer-events-none [&_svg]:shrink-0',
  {
    variants: {
      variant: {
        default: 'border-border bg-surface text-foreground shadow-xs hover:bg-subtle',
        primary: 'border-primary bg-primary text-primary-foreground shadow-xs hover:bg-primary-hover hover:border-primary-hover',
        quiet: 'border-transparent bg-transparent text-muted-foreground hover:bg-subtle hover:text-foreground',
      },
      size: {
        default: 'h-8 px-3 [&_svg]:size-[15px]',
        sm: 'h-7 px-2 text-xs [&_svg]:size-3.5',
        icon: 'size-8 p-0 [&_svg]:size-4',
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
    {icon && <Icon name={icon} size={15} />}{children}
  </button>
}

export const badgeVariants = cva(
  'inline-flex w-fit shrink-0 items-center gap-1.5 whitespace-nowrap rounded-md border px-1.5 py-0.5 text-[11px] font-medium leading-4',
  {
    variants: {
      tone: {
        neutral: 'border-tone-neutral-border bg-tone-neutral-bg text-tone-neutral-fg',
        yellow: 'border-tone-yellow-border bg-tone-yellow-bg text-tone-yellow-fg',
        blue: 'border-tone-blue-border bg-tone-blue-bg text-tone-blue-fg',
        green: 'border-tone-green-border bg-tone-green-bg text-tone-green-fg',
        red: 'border-tone-red-border bg-tone-red-bg text-tone-red-fg',
      },
    },
    defaultVariants: { tone: 'neutral' },
  },
)

export function Badge({ children, tone, dot = false, className }: VariantProps<typeof badgeVariants> & {
  children: ReactNode; dot?: boolean; className?: string
}) {
  return <span className={cn(badgeVariants({ tone }), className)}>
    {dot && <i className="size-1.5 shrink-0 rounded-full bg-current" />}{children}
  </span>
}
