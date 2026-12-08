import { ApiError, captureReceiptGet, captureReceiptPut, mutate, pendingAll, pendingDelete, pendingPut } from './api'
import type { Item, Pending } from './api'

export type CaptureInput = {
  content: string
  occurred_on?: string
  date_basis?: Pending['date_basis']
  source_label?: string
}

export type CaptureSyncResult = {
  pending: Pending[]
  saved: Array<{ queueId: string; item: Item }>
  reachable: boolean
}

export async function enqueueCapture(input: CaptureInput): Promise<Pending> {
  const pending: Pending = {
    id: crypto.randomUUID(),
    content: input.content,
    created_at: new Date().toISOString(),
    ...(input.occurred_on !== undefined && { occurred_on: input.occurred_on }),
    ...(input.date_basis !== undefined && { date_basis: input.date_basis }),
    ...(input.source_label !== undefined && { source_label: input.source_label }),
  }
  await pendingPut(pending)
  return pending
}

export const getCaptureReceipt = (queueId: string): Promise<Item|undefined> => captureReceiptGet(queueId)

let activeSync: Promise<CaptureSyncResult> | null = null

export function syncCaptureQueue(): Promise<CaptureSyncResult> {
  if (activeSync) return activeSync
  const run = async (): Promise<CaptureSyncResult> => {
    const saved: CaptureSyncResult['saved'] = []
    let reachable = true
    const entries = (await pendingAll()).sort((a, b) =>
      a.created_at.localeCompare(b.created_at) || a.id.localeCompare(b.id))

    for (const pending of entries) {
      if (pending.error) continue
      const receipt = await captureReceiptGet(pending.id)
      if (receipt) {
        await pendingDelete(pending.id)
        saved.push({ queueId: pending.id, item: receipt })
        continue
      }
      const payload = {
        content: pending.content,
        ...(pending.occurred_on !== undefined && { occurred_on: pending.occurred_on }),
        ...(pending.date_basis !== undefined && { date_basis: pending.date_basis }),
        ...(pending.source_label !== undefined && { source_label: pending.source_label }),
      }
      try {
        const result = await mutate('/captures', 'POST', payload, undefined, pending.id)
        await captureReceiptPut(pending.id, result.item)
        await pendingDelete(pending.id)
        saved.push({ queueId: pending.id, item: result.item })
      } catch (error) {
        if (error instanceof ApiError) {
          if (error.status >= 400 && error.status < 500 && error.status !== 429) {
            await pendingPut({ ...pending, error: error.message })
            continue
          }
          if (error.status === 0) reachable = false
          break
        }
        throw error
      }
    }
    return { pending: await pendingAll(), saved, reachable }
  }
  const promise = run()
  activeSync = promise
  void promise.finally(() => { if (activeSync === promise) activeSync = null }).catch(() => {})
  return promise
}
