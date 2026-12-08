export type DayExperienceLink = {
  id: string
  revision: number
  eventId: string
  eventTitle: string
  eventDate: string
  eventStatus: string | null
  eventAvailable: boolean
  financeId: string
  financeTitle: string
  financeDate: string
  financeKind: string | null
  financeAmount: number | null
  financeAvailable: boolean
}

export type DayExperienceGroup = {
  eventId: string
  eventTitle: string
  eventDate: string
  eventStatus: string | null
  eventAvailable: boolean
  links: DayExperienceLink[]
}

const datePattern = /^\d{4}-\d{2}-\d{2}$/

function object(value: unknown): Record<string, unknown> | null {
  return value !== null && typeof value === 'object' && !Array.isArray(value)
    ? value as Record<string, unknown> : null
}

function label(value: unknown): string | null {
  return typeof value === 'string' && value.trim() ? value.trim() : null
}

function date(value: unknown): string | null {
  const text = label(value)
  return text && datePattern.test(text) ? text : null
}

function amount(value: unknown): number | null {
  if (typeof value !== 'number' && typeof value !== 'string') return null
  if (typeof value === 'string' && !/^\d+(?:\.\d{1,2})?$/.test(value)) return null
  const parsed = Number(value)
  return Number.isFinite(parsed) && parsed >= 0 ? parsed : null
}

/** The day context is evidence, so links add context without changing financial totals. */
export function groupDayExperienceLinks(items: readonly unknown[], day: string): DayExperienceGroup[] {
  if (!date(day)) return []
  const seen = new Set<string>()
  const groups = new Map<string, DayExperienceGroup>()
  for (const value of items) {
    const item = object(value)
    if (!item || item.source_type !== 'record_link') continue
    const id = label(item.id), eventId = label(item.left_id), financeId = label(item.right_id)
    const eventTitle = label(item.event_title), financeTitle = label(item.finance_title)
    const eventDate = date(item.event_date), financeDate = date(item.finance_date)
    const revision = item.revision
    if (!id || seen.has(id) || !eventId || !financeId || !eventTitle || !financeTitle ||
        !eventDate || !financeDate || (eventDate !== day && financeDate !== day) ||
        !Number.isInteger(revision) || (revision as number) < 1 ||
        typeof item.event_available !== 'boolean' || typeof item.finance_available !== 'boolean') continue
    seen.add(id)
    const financeAvailable = item.finance_available
    const link: DayExperienceLink = {
      id, revision: revision as number, eventId, eventTitle, eventDate,
      eventStatus: label(item.event_status), eventAvailable: item.event_available,
      financeId, financeTitle, financeDate,
      financeKind: financeAvailable ? label(item.finance_kind) : null,
      financeAmount: financeAvailable ? amount(item.finance_amount) : null,
      financeAvailable,
    }
    let group = groups.get(eventId)
    if (!group) {
      group = {eventId, eventTitle, eventDate, eventStatus: link.eventStatus,
        eventAvailable: link.eventAvailable, links: []}
      groups.set(eventId, group)
    }
    group.links.push(link)
  }
  return [...groups.values()]
}
