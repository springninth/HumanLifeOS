import {invalidateDayContexts} from './day-context-cache'
import type {AiRecovery} from './ai-recovery'
export type Item = { id: string; revision: number; created_at: string; updated_at: string; content?: string; deleted_at?: string | null; occurred_on?: string | null; date_basis?: 'user_supplied'|'source_date'|null; source_label?: string | null; title?: string; description?: string; notes?: string; status?: string; project_id?: string | null; planned_date?: string | null; start_date?: string | null; end_date?: string | null; body?: string; journal_date?: string; preview?: string; completed_at?: string | null }
export type State = { captures: Item[]; projects: Item[]; tasks: Item[]; journals: Item[]; capture_count: number; cursor: number; blocked_jobs: number }
export class ApiError extends Error {
  constructor(public status: number, message: string, public details: { current?: Item;recovery?:AiRecovery } = {}, public code?: string) { super(message) }
}
export async function request<T>(url: string, options: RequestInit & { timeoutMs?: number } = {}): Promise<T> {
  if(options.method&&options.method.toUpperCase()!=='GET')invalidateDayContexts()
  let response: Response
  const {timeoutMs = 15000, ...requestOptions} = options
  try { response = await fetch('/api/v1' + url, { ...requestOptions, signal: AbortSignal.timeout(timeoutMs), headers: { 'Content-Type': 'application/json', ...requestOptions.headers } }) }
  catch { throw new ApiError(0, '请求超时或网络波动，输入已保留，请刷新核对或重试。') }
  if(response.status===401)invalidateDayContexts()
  const body = await response.json()
  if (!response.ok) throw new ApiError(response.status, body.message || '操作未完成', body.details, body.code)
  return body as T
}
export async function mutate(url: string, method: string, body: unknown = {}, revision?: number, suppliedKey?: string) {
  const signature = JSON.stringify([url, method, body, revision])
  const keyName = 'djlife-operation:' + signature
  const key = suppliedKey || sessionStorage.getItem(keyName) || crypto.randomUUID()
  if (!suppliedKey) sessionStorage.setItem(keyName, key)
  const headers: Record<string,string> = { 'Idempotency-Key': key }
  if (revision !== undefined) headers['If-Match'] = `"${revision}"`
  try {
    const result = await request<{item: Item; committed_change_cursor: number}>(url, { method, body: JSON.stringify(body), headers, timeoutMs: 30000 })
    if (!suppliedKey) sessionStorage.removeItem(keyName)
    return result
  } catch(e) {
    if (e instanceof ApiError && e.status >= 400 && e.status < 500 && e.status !== 429 && !suppliedKey) sessionStorage.removeItem(keyName)
    throw e
  }
}
export type Pending = { id: string; content: string; created_at: string; occurred_on?: string; date_basis?: 'user_supplied'|'source_date'; source_label?: string; error?: string }
let database: Promise<IDBDatabase> | null = null
function db() {
  if (database) return database
  let settled = false
  const opening = new Promise<IDBDatabase>((resolve, reject) => {
    const open = indexedDB.open('djlife-capture-queue', 2)
    const fail = (message: string) => {
      if (database === opening) database = null
      if (!settled) { settled = true; reject(new Error(message)) }
    }
    open.onupgradeneeded = () => {
      if (!open.result.objectStoreNames.contains('pending')) open.result.createObjectStore('pending', { keyPath: 'id' })
      if (!open.result.objectStoreNames.contains('receipts')) open.result.createObjectStore('receipts', { keyPath: 'id' })
    }
    open.onblocked = () => fail('本机队列升级被旧版 LifeOS 标签页阻塞，请刷新或关闭其他 LifeOS 标签页后重试。')
    open.onsuccess = () => {
      const connection = open.result
      if (settled) { connection.close(); return }
      settled = true
      connection.onversionchange = () => {
        connection.close()
        if (database === opening) database = null
      }
      resolve(connection)
    }
    open.onerror = () => fail('无法写入本机队列，请保留原文并检查浏览器存储。')
  })
  database = opening
  void opening.catch(() => { if (database === opening) database = null })
  return opening
}
async function queueTransaction<T>(store: 'pending'|'receipts', mode: IDBTransactionMode, run: (s: IDBObjectStore) => IDBRequest<T>): Promise<T> {
  const database = await db()
  return new Promise((resolve,reject) => {
    const tx = database.transaction(store,mode), req = run(tx.objectStore(store))
    tx.oncomplete = () => resolve(req.result)
    tx.onerror = () => reject(tx.error || new Error('本机队列保存失败'))
    tx.onabort = () => reject(tx.error || new Error('本机队列写入已中断'))
  })
}
export const pendingAll = () => queueTransaction('pending', 'readonly', s => s.getAll()) as Promise<Pending[]>
export const pendingPut = (item: Pending) => queueTransaction('pending', 'readwrite', s => s.put(item))
export const pendingDelete = (id: string) => queueTransaction('pending', 'readwrite', s => s.delete(id))
type CaptureReceipt = { id: string; item: Item }
export async function captureReceiptGet(id: string): Promise<Item|undefined> {
  const receipt = await queueTransaction('receipts', 'readonly', s => s.get(id)) as CaptureReceipt|undefined
  return receipt?.item
}
export const captureReceiptPut = (id: string, item: Item) => queueTransaction('receipts', 'readwrite', s => s.put({
  id,
  item: { id: item.id, revision: item.revision, created_at: item.created_at, updated_at: item.updated_at },
} satisfies CaptureReceipt))
export function download(name: string, data: string, type = 'application/json') {
  const url = URL.createObjectURL(new Blob([data], {type: type+';charset=utf-8'}))
  const a=document.createElement('a'); a.href=url; a.download=name; a.click(); setTimeout(()=>URL.revokeObjectURL(url),1000)
}
