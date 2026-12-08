export type ImageAlign = 'left' | 'center' | 'right'

export function normalizeImageWidth(value: unknown): number {
  if (value === null || value === undefined || value === '') return 100
  const width = Number(value)
  if (!Number.isFinite(width)) return 100
  return Math.min(100, Math.max(10, Math.round(width)))
}

export function normalizeImageAlign(value: unknown): ImageAlign {
  return value === 'left' || value === 'right' ? value : 'center'
}

export function imageStyle(width: unknown, align: unknown): string {
  const margins = normalizeImageAlign(align) === 'left' ? '0 auto 0 0'
    : normalizeImageAlign(align) === 'right' ? '0 0 0 auto' : '0 auto'
  return `display:block;width:${normalizeImageWidth(width)}%;max-width:100%;height:auto;margin:${margins}`
}
