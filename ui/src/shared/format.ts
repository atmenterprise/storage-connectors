const units = ['B', 'KB', 'MB', 'GB', 'TB']

export function bytes(value: number) {
  if (!(value > 0)) return '0 B'
  const i = Math.min(units.length - 1, Math.floor(Math.log(value) / Math.log(1024)))
  return `${(value / 1024 ** i).toFixed(i ? 1 : 0)} ${units[i]}`
}

const dateFormat = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium' })
export const date = (value: string | number) => dateFormat.format(new Date(value))
