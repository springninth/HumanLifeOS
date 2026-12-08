import { financeHash, objectHash } from './route.ts'
import type { ReferenceReceipt } from './inline-references'

export function referenceTargetHref(target: ReferenceReceipt['targets'][number]): string | null {
  if (!target.available) return null
  if (target.type === 'steam') return null
  if (target.type === 'project' || target.type === 'task' || target.type === 'collection') return objectHash(target.type, target.id)
  const item = target.item || {}
  if (target.type === 'finance_manual_record') {
    const date = String(item.event_date || item.date || '')
    return date ? financeHash('transactions', date, target.id) : financeHash('transactions')
  }
  return financeHash('organize')
}
