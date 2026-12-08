export type AnalyticsRoute = { from: string; to: string; batch: string; selectedDay: string }

export function validAnalyticsDate(value: string): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false
  const date = new Date(value + 'T12:00:00Z')
  return !Number.isNaN(date.getTime()) && date.toISOString().slice(0, 10) === value
}

export function validAnalyticsBatch(value: string): boolean {
  return /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(value)
}

export function readAnalyticsRoute(hash: string): AnalyticsRoute | null {
  if (!/^#\/?analytics(?:\?|$)/.test(hash)) return null
  const query = new URLSearchParams(hash.split('?')[1] || '')
  const from = query.get('from') || ''
  const to = query.get('to') || ''
  if (!validAnalyticsDate(from) || !validAnalyticsDate(to) || from > to) return null
  const batch = query.get('batch') || ''
  const selectedDay = query.get('day') || ''
  return {
    from, to,
    batch: validAnalyticsBatch(batch) ? batch.toLowerCase() : '',
    selectedDay: validAnalyticsDate(selectedDay) && selectedDay >= from && selectedDay <= to ? selectedDay : ''
  }
}

export function analyticsHash(route: AnalyticsRoute): string {
  const query = new URLSearchParams({ from: route.from, to: route.to })
  if (validAnalyticsBatch(route.batch)) query.set('batch', route.batch.toLowerCase())
  if (validAnalyticsDate(route.selectedDay) && route.selectedDay >= route.from && route.selectedDay <= route.to) query.set('day', route.selectedDay)
  return '#analytics?' + query
}
