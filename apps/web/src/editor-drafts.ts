import type { RichDoc, LocalMedia } from './rich-document'
import type { ReferenceOperation } from './inline-references'

export type EditorKind = 'capture' | 'journal'
export type DraftMedia = LocalMedia & { phase: 'pending' | 'uploaded' }
export type FrozenSave = {
  url: string
  method: 'POST' | 'PATCH' | 'PUT'
  body: Record<string, unknown>
  revision: number
  key: string
}
export type EditorDraft = {
  key: string
  date: string
  kind: EditorKind
  captureId: string | null
  title: string
  sourceLabel: string
  phaseDates?: string[]
  doc: RichDoc
  media: DraftMedia[]
  references?: ReferenceOperation[]
  baselineRevision: number
  operationKey: string
  frozen: FrozenSave | null
  updatedAt: string
}

const DB_NAME = 'djlife-editor-drafts'
const STORE_NAME = 'drafts'
let opened: Promise<IDBDatabase> | null = null

export const editorDraftKey = (kind: EditorKind, date: string, captureId?: string | null) =>
  captureId?`${kind}:id:${captureId}`:`${kind}:${date}:${kind === 'capture' ? captureId || 'new' : 'day'}`

function db(): Promise<IDBDatabase> {
  if (opened) return opened
  const promise = new Promise<IDBDatabase>((resolve, reject) => {
    const request = indexedDB.open(DB_NAME, 1)
    request.onupgradeneeded = () => {
      if (!request.result.objectStoreNames.contains(STORE_NAME)) request.result.createObjectStore(STORE_NAME, { keyPath: 'key' })
    }
    request.onblocked = () => reject(new Error('另一个旧版编辑器标签页阻止草稿升级，请关闭后重试。'))
    request.onerror = () => reject(request.error || new Error('无法打开本机草稿存储。'))
    request.onsuccess = () => {
      const connection = request.result
      connection.onversionchange = () => { connection.close(); opened = null }
      resolve(connection)
    }
  })
  opened = promise
  void promise.catch(() => { if (opened === promise) opened = null })
  return promise
}

async function transaction<T>(mode: IDBTransactionMode, operation: (store: IDBObjectStore) => IDBRequest<T>): Promise<T> {
  const connection = await db()
  return new Promise<T>((resolve, reject) => {
    const tx = connection.transaction(STORE_NAME, mode)
    const request = operation(tx.objectStore(STORE_NAME))
    tx.oncomplete = () => resolve(request.result)
    tx.onabort = () => reject(tx.error || new Error('本机草稿写入已中断。'))
    tx.onerror = () => reject(tx.error || new Error('本机草稿写入失败。'))
  })
}

export async function readEditorDraft(key: string): Promise<EditorDraft | null> {
  return await transaction('readonly', store => store.get(key)) as EditorDraft | undefined || null
}
export async function listCaptureDraftsForId(id:string):Promise<EditorDraft[]> {
  const drafts=await transaction('readonly',store=>store.getAll()) as EditorDraft[]
  return drafts.filter(draft=>draft.kind==='capture'&&draft.captureId===id&&draft.key===`capture:${draft.date}:${id}`)
}
export async function listNewCaptureDrafts(): Promise<EditorDraft[]> {
  const drafts = await transaction('readonly', store => store.getAll()) as EditorDraft[]
  return drafts.filter(draft => draft.kind === 'capture' && !draft.captureId).sort((a,b)=>b.updatedAt.localeCompare(a.updatedAt))
}
export async function writeEditorDraft(draft: EditorDraft): Promise<void> {
  await transaction('readwrite', store => store.put(draft))
}
export async function removeEditorDraft(key: string): Promise<void> {
  await transaction('readwrite', store => store.delete(key))
}
export async function moveEditorDraft(from: string, to: string): Promise<void> {
  if (from === to) return
  const connection = await db()
  await new Promise<void>((resolve, reject) => {
    const tx = connection.transaction(STORE_NAME, 'readwrite')
    const store = tx.objectStore(STORE_NAME)
    const req = store.get(from)
    req.onsuccess = () => { if (req.result) { store.put({ ...req.result, key: to }); store.delete(from) } }
    tx.oncomplete = () => resolve()
    tx.onerror = () => reject(tx.error || new Error('本机草稿迁移失败。'))
    tx.onabort = () => reject(tx.error || new Error('本机草稿迁移已中断。'))
  })
}
