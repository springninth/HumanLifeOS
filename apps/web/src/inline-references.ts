import { request } from './api'
export { operationTargets, draftReferenceTargets } from './inline-reference-targets'

export type ReferenceType = 'finance_manual_record' | 'finance_ledger_event' | 'collection' | 'project' | 'task' | 'steam' | 'manictime_app'
export type ReferenceTarget = { type: ReferenceType; id: string }
export type ReferenceReceipt = { ref_id: string; targets: (ReferenceTarget & { item?: Record<string, unknown> | null; available: boolean })[]; label: string }
export type FinanceInput = { event_date: string; title: string; kind: string; amount: number; category: string | null; note: string | null; account_id?: string | null }
export type CollectionInput = { title: string; kind: string; notes: string; occurred_on: string }
export type ReferenceOperation = {
  ref_id: string
  finance?: { mode: 'create'; input: FinanceInput } | { mode: 'existing'; target_type: 'finance_manual_record' | 'finance_ledger_event'; target_id: string }
  collection?: { mode: 'create'; input: CollectionInput } | { mode: 'existing'; target_id: string }
}
export type ReferenceOption = { id: string; title: string; target_type?: 'finance_manual_record' | 'finance_ledger_event'; date?: string; date_basis?: 'created' | 'completed' | 'planned' | 'occurred' | 'event' | 'observation_day' | null; kind?: string; merchant?: string; amount?: number; category?: string; revision?: number | string; available: boolean; summary?: string; notes?: string; note?: string; image_url?: string; source_label?: string; source?: 'manual' | 'ledger'; origin?: string | null; platform?: string | null; batch_id?: string | null; common_id?: number; seconds?: number; total_day_seconds?: number; source_id?: string; source_version?: string; status?: string; project_title?: string }
export const referenceKindLabel = (type: ReferenceType) => ({ collection: '藏品 / 物品', finance_ledger_event: '已整理账单', finance_manual_record: '手动收支', project: '项目', task: '任务', steam: 'Steam游戏快照', manictime_app: 'ManicTime前台观测' })[type]
export async function resolveReferences(references: { ref_id: string; targets: ReferenceTarget[] }[]) {
  if (!references.length) return []
  return (await request<{ items: ReferenceReceipt[] }>('/editor-references/resolve', { method: 'POST', body: JSON.stringify({ references }) })).items
}
export function targetSummary(target: ReferenceReceipt['targets'][number]): string {
  if (!target.available) return '原记录已删除或暂不可用'
  const item = target.item || {}
  const name = String(item.title || item.name || referenceKindLabel(target.type))
  if (target.type === 'steam') return `${name} · ${String(item.account || 'Steam')}`
  if (target.type === 'manictime_app') return `${name} · ${Number(item.seconds || 0)} 秒前台观测`
  return target.type !== 'collection' && item.amount != null ? `${name} · ¥${Number(item.amount).toFixed(2)}` : name
}
