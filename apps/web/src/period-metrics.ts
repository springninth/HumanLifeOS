export type LedgerItem = { id: string; kind: string; event_date: string; amount: number | string; title: string; category: string }
export type Ledger = { items: LedgerItem[]; summary: { pending_group_count: number } }
export type Application = { common_id: string | number; name: string; seconds: number }
export type ActivityTrend = { recorded_days: number; total_seconds: number; applications: Application[]; daily: { date: string; total_seconds: number }[] }
export type CategoryMetric = { category: string; gross: number; refund: number; net: number; count: number; items: LedgerItem[] }
export type SpendingMetric = { gross: number; refund: number; net: number; recordCount: number; recordedDays: number; invalidAmountCount: number; categories: CategoryMetric[] }
export type ApplicationMetric = { common_id: string; name: string; seconds: number; share: number }

const DAY_MS = 86_400_000

function dateTime(value: string): number | null {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return null
  const [year, month, day] = value.split('-').map(Number) as [number, number, number]
  if (year < 1 || month < 1 || month > 12 || day < 1 || day > 31) return null
  const date = new Date(0)
  date.setUTCHours(0, 0, 0, 0)
  date.setUTCFullYear(year, month - 1, day)
  if (date.getUTCFullYear() !== year || date.getUTCMonth() !== month - 1 || date.getUTCDate() !== day) return null
  return date.getTime()
}

function isoDate(time: number): string {
  return new Date(time).toISOString().slice(0, 10)
}

export function previousPeriod(from: string, to: string): { from: string; to: string; days: number } | null {
  const start = dateTime(from), end = dateTime(to)
  if (start === null || end === null || end < start) return null
  const days = (end - start) / DAY_MS + 1
  if (days < 1 || days > 730) return null
  const previousStart = start - days * DAY_MS
  if (previousStart < dateTime('0001-01-01')!) return null
  return { from: isoDate(previousStart), to: isoDate(start - DAY_MS), days }
}

function amountCents(value: number | string): number | null {
  if (typeof value === 'string' && !/^\d+(?:\.\d+)?$/.test(value.trim())) return null
  const amount = Number(value)
  const scaled = amount * 100
  const rounded = Math.round(scaled)
  if (!Number.isFinite(amount) || amount < 0 || !Number.isSafeInteger(rounded) || Math.abs(scaled - rounded) > 1e-7) return null
  return rounded
}

export function spending(items: LedgerItem[]): SpendingMetric {
  const categories = new Map<string, CategoryMetric>()
  const dates = new Set<string>()
  let gross = 0, refund = 0, recordCount = 0, invalidAmountCount = 0
  for (const item of items) {
    if (item.kind !== 'expense' && item.kind !== 'refund') continue
    const cents = amountCents(item.amount)
    if (cents === null) { invalidAmountCount++; continue }
    const category = item.category?.trim() || '未分类'
    const row: CategoryMetric = categories.get(category) || { category, gross: 0, refund: 0, net: 0, count: 0, items: [] }
    if (item.kind === 'expense') { gross += cents; row.gross += cents }
    else { refund += cents; row.refund += cents }
    row.net = row.gross - row.refund
    row.count++
    row.items.push(item)
    categories.set(category, row)
    dates.add(item.event_date)
    recordCount++
  }
  return { gross, refund, net: gross - refund, recordCount, recordedDays: dates.size, invalidAmountCount,
    categories: [...categories.values()].sort((a, b) => b.gross - a.gross || a.category.localeCompare(b.category, 'zh-CN')) }
}

export function change(current: number, previous: number, currentAvailable: boolean, previousAvailable: boolean): { delta: number | null; percent: number | null } {
  if (!currentAvailable || !previousAvailable) return { delta: null, percent: null }
  const delta = current - previous
  return { delta, percent: previous > 0 ? delta / previous * 100 : null }
}

export function applicationRanking(trend: ActivityTrend | null): ApplicationMetric[] {
  if (!trend) return []
  return trend.applications.map(app => ({ ...app, common_id: String(app.common_id), share: trend.total_seconds > 0 ? app.seconds / trend.total_seconds : 0 }))
    .sort((a, b) => b.seconds - a.seconds || a.name.localeCompare(b.name, 'zh-CN') || String(a.common_id).localeCompare(String(b.common_id)))
}
