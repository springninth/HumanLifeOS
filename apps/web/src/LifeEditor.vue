<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, toRaw, watch } from 'vue'
import { useEditor, EditorContent } from '@tiptap/vue-3'
import { closeHistory } from '@tiptap/pm/history'
import StarterKit from '@tiptap/starter-kit'
import { TableKit } from '@tiptap/extension-table'
import InlineReferenceComposer from './InlineReferenceComposer.vue'
import EditorMaterialLibrary, { type MaterialChoice } from './EditorMaterialLibrary.vue'
import RecordUnderstandingPanel from './RecordUnderstandingPanel.vue'
import { operationTargets, draftReferenceTargets, resolveReferences, targetSummary, referenceKindLabel, type ReferenceOperation, type ReferenceReceipt, type ReferenceType } from './inline-references'
import FileHandler from '@tiptap/extension-file-handler'
import { ApiError, request } from './api'
import {validRouteDate} from './route'
import { editorDraftKey, listNewCaptureDrafts, listCaptureDraftsForId, readEditorDraft, removeEditorDraft, writeEditorDraft, type DraftMedia, type EditorDraft, type EditorKind, type FrozenSave } from './editor-drafts'
import HealthDayPicker from './HealthDayPicker.vue'
import { IMAGE_MIME_TYPES, MAX_FILE_BYTES, MAX_IMAGE_BYTES, LifeAttachment, LifeImage, LifeReference, canonicalDocument, documentReferences, documentLocalIds, emptyDoc, imageUrl, legacyMarkdownHtml, normalizeDocument, referenceTargets, replaceMedia, stripLocalUrls, toMarkdown, withLocalUrls, type RichDoc } from './rich-document'
import { normalizeImageAlign, normalizeImageWidth, type ImageAlign } from './image-format'
import { imageResizeAnchor, resizedImageWidth } from './image-resize-geometry'
import { DEFAULT_EDITOR_SPLIT, EDITOR_SPLIT_STORAGE_KEY, editorLayoutFor, editorSplitFromKey, editorSplitFromPointer, mapEditorSelection, normalizeEditorSplit } from './editor-layout'

type Saved = { kind: EditorKind; id: string; date: string; revision: number }
type ServerItem = { id: string; revision: number; journal_date?:string; occurred_on?:string|null; deleted_at?:string|null; content?: string; body?: string; content_doc?: RichDoc | null; source_label?: string | null; phase_dates?: string[] }
type AssetItem = { id: string; name: string; mime_type: string; size: number; kind: 'image' | 'file'; url: string }
const props = withDefaults(defineProps<{ date?: string; captureId?: string; kind?: EditorKind }>(), { kind: 'capture' })
const emit = defineEmits<{ saved: [value: Saved]; close: []; changed: []; advanced: []; day: [date: string] }>()

const today = () => new Date().toLocaleDateString('sv-SE')
const chosenDate = ref(props.date || today())
const savedRecordDate=ref(props.date||today())
const captureId = ref(props.captureId || '')
const title = ref('')
const sourceLabel = ref('')
const phaseDates = ref<string[]|undefined>()
const phaseDateOpen = ref(false)
function addPhaseDate(date:string){
  if(!canEdit.value || date===chosenDate.value || phaseDates.value?.includes(date))return
  phaseDates.value=[...(phaseDates.value??[]),date].sort()
  phaseDateOpen.value=false
}
function removePhaseDate(date:string){
  if(canEdit.value)phaseDates.value=phaseDates.value?.filter(value=>value!==date)
}
const baselineRevision = ref(0)
const understandingSourceId = ref(props.captureId || '')
const hasUnsavedContent = ref(false)
const operationKey = ref<string>(crypto.randomUUID())
const frozen = ref<FrozenSave | null>(null)
const media = ref<DraftMedia[]>([])
const references = ref<ReferenceOperation[]>([])
const referenceDialog = ref<{ initial: 'finance' | 'collection'; initialKind?: string; operation?: ReferenceOperation; label?: string; editing: boolean } | null>(null)
const referenceReturnTab = ref<'materials'|'references'>('references'), editingTargetType = ref<ReferenceType|null>(null)
const selectedReference = ref<{ ref_id: string; targets: ReturnType<typeof operationTargets>; label: string } | null>(null)
const referenceReceipt = ref<ReferenceReceipt | null>(null)
const referenceLoading = ref(false), referenceError = ref('')
let referenceGeneration = 0
let referenceSelection: { from: number; to: number } | null = null
// File picks and local draft persistence are asynchronous; keep their original text positions.
const mediaInsertionAnchors = new Set<{ pos: number }>()
const localUrls = new Map<string, string>()
const remoteConflict = ref<ServerItem | null>(null)
const deletedRecord=ref(false),identityUnavailable=ref(false)
const busy = ref(false)
const ready = ref(false)
const hasLocalDraft = ref(false)
const dirty = ref(false)
const status = ref('正在打开编辑器…')
const recentSave = ref<{date:string;revision:number;id:string;kind:EditorKind}|null>(null)
const saveRecognition = ref('')
let recognitionGeneration=0, recognitionTimer:ReturnType<typeof setTimeout>|null=null
function stopRecognition(){if(recognitionTimer)clearTimeout(recognitionTimer);recognitionTimer=null}
async function readSaveRecognition(n:number){
  const saved=recentSave.value
  if(!saved||document.hidden)return
  try{
    const result=await request<{items:{source_type:string;source_id:string;source_revision:number;job:{status:string}|null;money_candidates:{status:string;classification?:string}[];finance_references:{status:string}[];project_associations:{status:string}[];project_suggestions?:{candidate_id:string}[]}[]}>(`/day-writing/${encodeURIComponent(saved.date)}/actions`)
    if(n!==recognitionGeneration)return
    const item=result.items.find(x=>x.source_type===saved.kind&&x.source_id===saved.id&&x.source_revision===saved.revision)
    const pending=(item?.money_candidates||[]).some(x=>x.status==='pending'&&x.classification==='occurred')||(item?.finance_references||[]).some(x=>x.status==='pending')||(item?.project_associations||[]).some(x=>x.status==='pending')||!!item?.project_suggestions?.length
    saveRecognition.value=pending?'发现待确认的消费或关联，可在当天记录旁查看。':(['queued','running'].includes(item?.job?.status||'')?'正在后台识别，结果会显示在当天记录旁。':'')
  }catch{if(n===recognitionGeneration)saveRecognition.value=''}
  finally{if(n===recognitionGeneration&&!document.hidden)recognitionTimer=setTimeout(()=>void readSaveRecognition(n),15000)}
}
function refreshSaveRecognition(){stopRecognition();const n=++recognitionGeneration;if(!document.hidden)void readSaveRecognition(n)}
function recognitionVisibility(){if(document.hidden){recognitionGeneration++;stopRecognition()}else refreshSaveRecognition()}
const insertionFeedback = ref('')
const bodyCharacterCount = ref(0)
const error = ref('')
const selectedImagePos = ref<number | null>(null)
const imageWidth = ref(100), imageAlign = ref<ImageAlign>('center')
const imageHandle = ref<HTMLButtonElement | null>(null)
const imageElement = ref<HTMLImageElement | null>(null)
const imageHandlePosition = ref<{ left: number; top: number } | null>(null)
type ResizeDraft = { pointerId: number; startX: number; startWidth: number; previewWidth: number; containerWidth: number; align: ImageAlign; pos: number; image: HTMLImageElement; originalStyle: string | null }
let resizeDraft: ResizeDraft | null = null
const showLinkInput = ref(false)
const linkAddress = ref('')
const formatMenu = ref<HTMLDetailsElement|null>(null)
const formatRevision = ref(0)
function formatActive(name: string, attrs?: Record<string,unknown>) {
  void formatRevision.value
  return editor.value?.isActive(name, attrs) ?? false
}
function closeFormatMenu() { if (formatMenu.value) formatMenu.value.open = false }
const fileInput = ref<HTMLInputElement | null>(null)
type InspectorTab = 'materials' | 'references' | 'understanding' | 'info'
const inspectorTabs: { id: InspectorTab; label: string }[] = [{ id: 'understanding', label: 'AI识别与整理' }, { id: 'materials', label: '素材库' }, { id: 'references', label: '关联' }, { id: 'info', label: '记录信息' }]
const understandingEntry = new URLSearchParams(location.hash.split('?')[1] || '').get('understanding') === '1'
const inspectorOpen = ref(understandingEntry), inspectorTab = ref<InspectorTab>(understandingEntry ? 'understanding' : 'references'), narrowInspector = ref(false)
const lifeEditorRoot = ref<HTMLElement|null>(null)
const lifeEditorTop = ref<HTMLElement|null>(null)
const inspectorTrigger = ref<HTMLButtonElement | null>(null), inspectorElement = ref<HTMLElement | null>(null)
const editorLayoutElement = ref<HTMLElement|null>(null)
const editorMainElement = ref<HTMLElement|null>(null)
let writingScrollTop = 0
function restoreWritingPosition() {
  const surface = editorMainElement.value
  if (surface) surface.scrollTop = writingScrollTop
}
const editorSplitRatio = ref((() => { try { const saved=localStorage.getItem(EDITOR_SPLIT_STORAGE_KEY); const value=saved===null?NaN:Number(saved); return Number.isFinite(value)?normalizeEditorSplit(value):DEFAULT_EDITOR_SPLIT } catch { return DEFAULT_EDITOR_SPLIT } })())
const editorLayoutWidth = ref(920)
const editorContentWidth = computed(() => Math.max(1, editorLayoutWidth.value - 16))
const effectiveEditorSplitRatio = computed(() => normalizeEditorSplit(editorSplitRatio.value, editorContentWidth.value))
const editorSplitStyle = computed(() => inspectorOpen.value && !narrowInspector.value ? { gridTemplateColumns: `minmax(320px, ${effectiveEditorSplitRatio.value}fr) 16px minmax(340px, ${100-effectiveEditorSplitRatio.value}fr)` } : undefined)
let splitPointerId: number|null = null
let splitStartRatio = DEFAULT_EDITOR_SPLIT
let inspectorResizeObserver: ResizeObserver | null = null
const syncInspectorViewport = () => {
  const root = lifeEditorRoot.value
  const width = root?.getBoundingClientRect().width ?? window.innerWidth
  const left = root?.getBoundingClientRect().left ?? 0
  const headerBottom = lifeEditorTop.value?.getBoundingClientRect().bottom ?? 0
  const layout = editorLayoutFor(width, left, headerBottom)
  narrowInspector.value = layout.narrowInspector
  const workspace = editorLayoutElement.value
  if (workspace) {
    const style = getComputedStyle(workspace)
    editorLayoutWidth.value = Math.max(1, workspace.clientWidth - parseFloat(style.paddingLeft || '0') - parseFloat(style.paddingRight || '0'))
  }
  root?.style.setProperty('--life-inspector-left', `${layout.inspectorLeft}px`)
  root?.style.setProperty('--life-inspector-top', `${layout.inspectorTop}px`)
}
function focusInspectorTab() { inspectorElement.value?.querySelector<HTMLButtonElement>('[role="tab"][aria-selected="true"]')?.focus() }
function openInspector(tab = inspectorTab.value) {
  if (narrowInspector.value && !inspectorOpen.value) writingScrollTop = editorMainElement.value?.scrollTop ?? 0
  inspectorTab.value = tab
  inspectorOpen.value = true
  void nextTick(focusInspectorTab)
}
function closeInspector() {
  const returnToEditor = narrowInspector.value
  inspectorOpen.value = false
  void nextTick(() => {
    if (returnToEditor) {
      restoreWritingPosition()
      editor.value?.commands.focus(undefined, { scrollIntoView: false })
    } else inspectorTrigger.value?.focus()
  })
}
function returnToWriting() {
  const instance = editor.value
  if (!instance) return
  if (narrowInspector.value) inspectorOpen.value = false
  void nextTick(() => {
    if (narrowInspector.value) restoreWritingPosition()
    const selection = referenceSelection
    const max = instance.state.doc.content.size
    if (selection && selection.from >= 0 && selection.to <= max && selection.from <= selection.to) {
      instance.chain().focus().setTextSelection(selection).run()
    } else {
      instance.commands.focus(undefined, { scrollIntoView: false })
    }
  })
}
function editorEscape(event: KeyboardEvent) {
  if (event.key !== 'Escape' || !inspectorOpen.value || referenceDialog.value) return
  event.preventDefault()
  event.stopPropagation()
  closeInspector()
}
function changeInspectorTab(tab: InspectorTab) { inspectorTab.value = tab }
function rememberEditorSelection(instance: { state: { selection: { from: number; to: number } } } | null | undefined = editor.value) {
  const selection = instance?.state.selection
  if (selection) referenceSelection = { from: selection.from, to: selection.to }
}
function openMaterialLibrary() {
  if (!canChangeReferences.value) return
  if (editor.value?.isFocused || !referenceSelection) rememberEditorSelection()
  editingTargetType.value = null
  openInspector('materials')
  // On a narrow screen, do not open the keyboard before the user chooses to search.
  if (!narrowInspector.value) {
    void nextTick(() => inspectorElement.value?.querySelector<HTMLInputElement>('#inspector-panel-materials input[type="search"]')?.focus())
  }
}
function inspectorTabKeydown(event: KeyboardEvent) {
  const index = inspectorTabs.findIndex(tab => tab.id === inspectorTab.value)
  const next = event.key === 'ArrowRight' ? (index + 1) % inspectorTabs.length : event.key === 'ArrowLeft' ? (index + inspectorTabs.length - 1) % inspectorTabs.length : event.key === 'Home' ? 0 : event.key === 'End' ? inspectorTabs.length - 1 : -1
  if (next < 0) return
  event.preventDefault()
  inspectorTab.value = inspectorTabs[next]!.id
  void nextTick(focusInspectorTab)
}
function setEditorSplitFromPointer(event: PointerEvent) {
  const workspace = editorLayoutElement.value
  if (!workspace) return
  const rect = workspace.getBoundingClientRect()
  const style = getComputedStyle(workspace)
  const left = rect.left + parseFloat(style.paddingLeft || '0')
  editorSplitRatio.value = editorSplitFromPointer(event.clientX, left, editorLayoutWidth.value)
}
function startEditorSplit(event: PointerEvent) {
  if (event.button !== 0) return
  event.preventDefault()
  splitPointerId = event.pointerId
  splitStartRatio = editorSplitRatio.value
  ;(event.currentTarget as HTMLButtonElement).setPointerCapture(event.pointerId)
  setEditorSplitFromPointer(event)
}
function moveEditorSplit(event: PointerEvent) { if (splitPointerId === event.pointerId) setEditorSplitFromPointer(event) }
function finishEditorSplit(event: PointerEvent) {
  if (splitPointerId !== event.pointerId) return
  setEditorSplitFromPointer(event)
  splitPointerId = null
  try { localStorage.setItem(EDITOR_SPLIT_STORAGE_KEY, String(editorSplitRatio.value)) } catch { /* The current-session width remains usable. */ }
}
function cancelEditorSplit(event?: PointerEvent) { if (event && splitPointerId !== event.pointerId) return; editorSplitRatio.value = splitStartRatio; splitPointerId = null }
function editorSplitKeydown(event: KeyboardEvent) {
  if (!['ArrowLeft','ArrowRight','Home','End'].includes(event.key)) return
  event.preventDefault()
  editorSplitRatio.value = editorSplitFromKey(effectiveEditorSplitRatio.value, event.key, event.shiftKey, editorContentWidth.value)
  try { localStorage.setItem(EDITOR_SPLIT_STORAGE_KEY, String(editorSplitRatio.value)) } catch { /* The current-session width remains usable. */ }
}
function formatShanghaiTime(value: unknown) { if (typeof value !== 'string' || !value) return ''; const date = new Date(value); return Number.isNaN(date.getTime()) ? String(value) : new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false }).format(date) }
const originalMarkdown = ref('')
let draftKey = props.kind==='capture'&&!captureId.value ? `capture:${chosenDate.value}:new:${crypto.randomUUID()}` : props.kind==='journal'&&!captureId.value?`journal:new:${chosenDate.value}`:editorDraftKey(props.kind, chosenDate.value, captureId.value)
const availableDrafts=ref<{key:string;date:string;updatedAt:string}[]>([])
const showDatePicker=ref(false)
async function findNewDrafts(){
  if(props.kind==='journal'){const found:{key:string;date:string;updatedAt:string}[]=[];for(const date of new Set([savedRecordDate.value,props.date||savedRecordDate.value])){for(const legacy of [editorDraftKey('journal',date,null),`journal:new:${date}`]){if(legacy===draftKey)continue;let old=await readEditorDraft(legacy).catch(()=>null);if(!old){try{const raw=localStorage.getItem(shadowKey(legacy));if(raw)old=JSON.parse(raw) as EditorDraft}catch{/* Optional old backup. */}}if(old?.updatedAt)found.push({key:legacy,date,updatedAt:old.updatedAt})}}availableDrafts.value=found;return}
  if(props.kind==='capture'&&captureId.value){
    const found=new Map<string,{key:string;date:string;updatedAt:string}>(),id=captureId.value
    try{for(const old of await listCaptureDraftsForId(id))found.set(old.key,{key:old.key,date:old.date,updatedAt:old.updatedAt})}catch{/* Optional old drafts. */}
    try{for(let i=0;i<localStorage.length;i++){const key=localStorage.key(i),prefix='djlife:editor-shadow:capture:';if(!key?.startsWith(prefix)||!key.endsWith(':'+id))continue;const date=key.slice(prefix.length,-id.length-1);if(!validRouteDate(date))continue;const old=JSON.parse(localStorage.getItem(key)||'null');const legacy=key.slice('djlife:editor-shadow:'.length);if(old?.updatedAt&&!found.has(legacy))found.set(legacy,{key:legacy,date,updatedAt:old.updatedAt})}}catch{/* Optional old backups. */}
    availableDrafts.value=[...found.values()].sort((a,b)=>b.updatedAt.localeCompare(a.updatedAt));return
  }
  if(props.kind!=='capture')return
  const found=new Map<string,{key:string;date:string;updatedAt:string}>()
  try{for(const draft of await listNewCaptureDrafts())if(draft.key!==draftKey)found.set(draft.key,{key:draft.key,date:draft.date,updatedAt:draft.updatedAt})}catch{/* The editor remains usable if IndexedDB is unavailable. */}
  try{for(let i=0;i<localStorage.length;i++){const key=localStorage.key(i);if(!key?.startsWith('djlife:editor-shadow:capture:')||!/:new(?::|$)/.test(key))continue;const id=key.slice('djlife:editor-shadow:'.length);if(id===draftKey||found.has(id))continue;const value=JSON.parse(localStorage.getItem(key)||'null');if(value?.date&&value?.updatedAt)found.set(id,{key:id,date:value.date,updatedAt:value.updatedAt})}}catch{/* Optional shadow backups may be unavailable. */}
  availableDrafts.value=[...found.values()].sort((a,b)=>b.updatedAt.localeCompare(a.updatedAt))
}
async function restoreSelectedDraft(key:string){
  if(dirty.value||hasUnsavedContent.value){status.value='请先保存当前正文，再恢复其他草稿。';return}
  const journalIdentity=props.kind==='journal'||!!captureId.value,stableKey=draftKey
  draftKey=key;availableDrafts.value=[];await load(true)
  if(journalIdentity){draftKey=stableKey;frozen.value=null;operationKey.value=crypto.randomUUID();dirty.value=true;hasUnsavedContent.value=true;writeShadow();await persistNow();editor.value?.setEditable(canEdit.value,false);status.value='已复制旧日期草稿，请核对内容与归属后保存；原草稿仍保留。'}
}
function selectRecordDate(value:string){if(!canEdit.value)return;chosenDate.value=value;showDatePicker.value=false;void changeDate()}
let persistTimer: ReturnType<typeof setTimeout> | null = null
let persistChain: Promise<void> = Promise.resolve()
let disposed = false
let editVersion = 0
const shadowKey = (key: string) => `djlife:editor-shadow:${key}`
type ShadowDraft = Pick<EditorDraft, 'updatedAt' | 'date' | 'title' | 'sourceLabel' | 'phaseDates' | 'doc' | 'baselineRevision' | 'operationKey' | 'references' | 'frozen'>
function writeShadow() {
  if (!ready.value || disposed) return
  const shadow: ShadowDraft = {
    updatedAt: new Date().toISOString(), date: chosenDate.value,
    title: title.value, sourceLabel: sourceLabel.value,
    phaseDates: phaseDates.value ? [...phaseDates.value] : undefined,
    doc: stripLocalUrls(currentDoc()), baselineRevision: baselineRevision.value,
    operationKey: operationKey.value,
    references: JSON.parse(JSON.stringify(references.value)),
    frozen: frozen.value ? JSON.parse(JSON.stringify(frozen.value)) : null,
  }
  try { localStorage.setItem(shadowKey(draftKey), JSON.stringify(shadow)) }
  catch { status.value = '本机即时备份不可用 · 正在写入完整草稿' }
}
function readShadow(): ShadowDraft | null {
  try {
    const raw = localStorage.getItem(shadowKey(draftKey))
    return raw ? JSON.parse(raw) as ShadowDraft : null
  } catch { return null }
}
function guardUnload(event: BeforeUnloadEvent) {
  if (!ready.value || (!dirty.value && !persistTimer)) return
  writeShadow()
  event.preventDefault()
  event.returnValue = ''
}
function updateCharacterCount() {
  bodyCharacterCount.value = editor.value?.getText().replace(/\s/g,'').length ?? 0
}
function markEdited() {
  updateCharacterCount()
  recentSave.value = null
  insertionFeedback.value = ''
  editVersion += 1
  hasUnsavedContent.value = true
  dirty.value = true
  status.value = '本机草稿待写入'
  writeShadow()
  schedulePersist()
}
const isJournal = computed(() => props.kind === 'journal')
const displayKind = computed(() => captureId.value ? '编辑记录' : '写下生活')
const writingForm = computed(() => (isJournal.value || !!title.value.trim() || bodyCharacterCount.value >= 200) ? 'article' : 'moment')
const canChangeReferences = computed(() => ready.value && !busy.value && !frozen.value && !remoteConflict.value && !deletedRecord.value)
const canEdit = computed(() => canChangeReferences.value)
const selectedOperation = computed(() => references.value.find(operation => operation.ref_id === selectedReference.value?.ref_id))
const currentDoc = (): RichDoc => {
  const doc = normalizeDocument(editor.value?.getJSON() || emptyDoc())
  const visit = (node: RichDoc): RichDoc => {
    const operation = node.type === 'lifeReference' ? references.value.find(item => item.ref_id === node.attrs?.refId) : undefined
    const directTargets = referenceTargets(node.attrs?.targets).filter(target => target.type === 'project' || target.type === 'task' || target.type === 'steam' || target.type === 'manictime_app')
    const targets = operation ? [...draftReferenceTargets(operation), ...directTargets] : undefined
    return { ...node, ...(operation ? { attrs: { ...node.attrs, targets } } : {}), ...(node.content ? { content: node.content.map(visit) } : {}) }
  }
  return visit(doc)
}
const pendingCount = computed(() => documentLocalIds(currentDoc()).length)

function syncImageSelection() {
  const selection = editor.value?.state.selection as { from: number; node?: { type?: { name: string }; attrs?: Record<string, unknown> } } | undefined
  if (selection?.node?.type?.name === 'image') {
    selectedImagePos.value = selection.from
    imageWidth.value = normalizeImageWidth(selection.node.attrs?.width)
    imageAlign.value = normalizeImageAlign(selection.node.attrs?.align)
    void nextTick(updateImageHandlePosition)
  } else { selectedImagePos.value = null; imageElement.value = null; imageHandlePosition.value = null }
}
function updateImageHandlePosition() {
  if (!canEdit.value || selectedImagePos.value === null || !editor.value?.isFocused) { imageHandlePosition.value = null; return }
  const node = editor.value.view.nodeDOM(selectedImagePos.value)
  if (!(node instanceof HTMLImageElement)) { imageElement.value = null; imageHandlePosition.value = null; return }
  imageElement.value = node
  const rect = node.getBoundingClientRect()
  const editorRect = node.closest('.editor-canvas')?.getBoundingClientRect()
  if (!editorRect) { imageHandlePosition.value = null; return }
  imageHandlePosition.value = imageResizeAnchor(rect, editorRect, window.innerWidth, window.innerHeight, imageAlign.value)
}
function startImageResize(event: PointerEvent) {
  const image = imageElement.value, pos = selectedImagePos.value
  if (!canEdit.value || !image || pos === null || event.button !== 0) return
  const containerWidth = image.parentElement?.getBoundingClientRect().width || image.closest('.life-editor-content')?.getBoundingClientRect().width || 0
  if (!containerWidth) return
  event.preventDefault()
  event.stopPropagation()
  const handle = event.currentTarget as HTMLButtonElement
  try { handle.setPointerCapture(event.pointerId) } catch { /* Pointer capture may be unavailable in older browsers. */ }
  resizeDraft = { pointerId: event.pointerId, startX: event.clientX, startWidth: imageWidth.value, previewWidth: imageWidth.value, containerWidth, align: imageAlign.value, pos, image, originalStyle: image.getAttribute('style') }
  window.addEventListener('keydown', cancelResizeOnEscape, true)
}
function moveImageResize(event: PointerEvent) {
  const draft = resizeDraft
  if (!draft || event.pointerId !== draft.pointerId) return
  const width = resizedImageWidth(draft.startWidth, event.clientX - draft.startX, draft.containerWidth, draft.align)
  draft.previewWidth = width
  imageWidth.value = width
  draft.image.style.width = `${width}%`
  void nextTick(updateImageHandlePosition)
}
function clearResizePreview(draft: ResizeDraft) {
  if (draft.originalStyle === null) draft.image.removeAttribute('style')
  else draft.image.setAttribute('style', draft.originalStyle)
  imageWidth.value = draft.startWidth
  void nextTick(updateImageHandlePosition)
}
function finishImageResize(event: PointerEvent) {
  const draft = resizeDraft
  if (!draft || event.pointerId !== draft.pointerId) return
  resizeDraft = null
  window.removeEventListener('keydown', cancelResizeOnEscape, true)
  if (draft.previewWidth === draft.startWidth) { clearResizePreview(draft); return }
  imageWidth.value = draft.previewWidth
  const instance = editor.value
  const node = instance?.state.doc.nodeAt(draft.pos)
  if (instance && node?.type.name === 'image') {
    instance.view.dispatch(closeHistory(instance.state.tr.setNodeMarkup(draft.pos, undefined, { ...node.attrs, width: draft.previewWidth })))
    instance.view.dispatch(closeHistory(instance.state.tr))
  }
  syncImageSelection()
}
function cancelImageResize() {
  const draft = resizeDraft
  if (!draft) return
  resizeDraft = null
  window.removeEventListener('keydown', cancelResizeOnEscape, true)
  clearResizePreview(draft)
}
function cancelResizeOnEscape(event: KeyboardEvent) {
  if (event.key !== 'Escape' || !resizeDraft) return
  event.preventDefault()
  event.stopImmediatePropagation()
  cancelImageResize()
}
const editor = useEditor({
  extensions: [
    StarterKit,
    TableKit.configure({ table: { resizable: true } }),
    LifeImage,
    LifeAttachment,
    LifeReference,
    FileHandler.configure({
      onPaste: (instance, files) => { void insertFiles(files, instance.state.selection.to) },
      onDrop: (_instance, files, pos) => { void insertFiles(files, pos) },
      consumePasteEvent: true,
    }),
  ],
  content: emptyDoc(),
  editorProps: {
    attributes: { class: 'life-editor-content', 'aria-label': '生活正文' },
    handleClickOn: (_view, _pos, node, nodePos) => {
      if (node.type.name !== 'image') return false
      editor.value?.chain().focus().setNodeSelection(nodePos).run()
      nextTick(syncImageSelection)
      return true
    },
    handleDrop: (view, event) => {
      const data = event.dataTransfer?.getData('application/x-djlife-editor-material')
      if (!data) return false
      const choice = parseMaterialChoice(data)
      const position = view.posAtCoords({ left: event.clientX, top: event.clientY })?.pos
      if (!choice || position == null || !canEdit.value) return false
      event.preventDefault()
      insertMaterialChoices([choice], position)
      return true
    },
  },
  onUpdate: () => { if (ready.value) { markEdited(); if (selectedReference.value && !documentReferences(currentDoc()).some(item => item.ref_id === selectedReference.value!.ref_id)) selectedReference.value = null } },
  onTransaction: ({ editor: instance, transaction }) => {
    if (transaction.docChanged && referenceSelection) referenceSelection = mapEditorSelection(referenceSelection, (position, association) => transaction.mapping.map(position, association))
    if (transaction.docChanged) for (const anchor of mediaInsertionAnchors) anchor.pos = transaction.mapping.map(anchor.pos, 1)
    if (transaction.docChanged || transaction.selectionSet || transaction.storedMarksSet) formatRevision.value++
    if (instance.isFocused) rememberEditorSelection(instance)
  },
  onSelectionUpdate: ({ editor: instance }) => { syncImageSelection(); if (instance.isFocused) rememberEditorSelection(instance) },
  onFocus: syncImageSelection,
  onBlur: () => { if (!resizeDraft) void nextTick(updateImageHandlePosition) },
})
watch(canEdit, editable => { editor.value?.setEditable(editable, false); if (!editable) cancelImageResize(); void nextTick(updateImageHandlePosition) })
watch([inspectorOpen, narrowInspector], () => { void nextTick(updateImageHandlePosition) })
// Hydration assigns metadata while ready=false; observe synchronously so that
// its queued callback cannot run after ready becomes true and invent an edit.
watch([title, sourceLabel, phaseDates], () => { if (ready.value) markEdited() }, { flush: 'sync' })

function snapshot(): EditorDraft {
  return {
    key: draftKey,
    date: chosenDate.value,
    kind: props.kind,
    captureId: captureId.value || null,
    title: title.value,
    sourceLabel: sourceLabel.value,
    phaseDates: phaseDates.value ? [...phaseDates.value] : undefined,
    doc: stripLocalUrls(currentDoc()),
    media: media.value.map(item => ({ ...toRaw(item), file: toRaw(item.file) })),
    references: JSON.parse(JSON.stringify(references.value)),
    baselineRevision: baselineRevision.value,
    operationKey: operationKey.value,
    frozen: frozen.value ? JSON.parse(JSON.stringify(frozen.value)) as FrozenSave : null,
    updatedAt: new Date().toISOString(),
  }
}
function schedulePersist() {
  if (persistTimer) clearTimeout(persistTimer)
  persistTimer = setTimeout(() => { void persistNow().catch(() => {}) }, 0)
}
async function persistNow() {
  if (!ready.value || disposed || (!dirty.value && !hasLocalDraft.value && !frozen.value)) return
  if (persistTimer) { clearTimeout(persistTimer); persistTimer = null }
  const value = snapshot()
  const version = editVersion
  persistChain = persistChain.catch(() => {}).then(async () => {
    await writeEditorDraft(value)
    if (!disposed && version === editVersion) { dirty.value = false; status.value = frozen.value ? '已保存在本机 · 待按原请求重试' : '已保存在本机 · 尚未提交' }
  })
  try { await persistChain } catch (cause) { error.value = `本机草稿无法保存：${(cause as Error).message}。请复制正文后检查浏览器存储。`; throw cause }
}
async function flushDraft() {
  if (persistTimer) { clearTimeout(persistTimer); persistTimer = null }
  await persistNow()
  await persistChain
}
function revokeUrls() { for (const url of localUrls.values()) URL.revokeObjectURL(url); localUrls.clear() }
function restoreMediaUrls(items: DraftMedia[]) {
  revokeUrls()
  for (const item of items) if (!item.assetId && item.file instanceof Blob) localUrls.set(item.localId, URL.createObjectURL(item.file))
}
async function load(preserveDraftKey=false) {
  ready.value = false
  error.value = ''
  let remote: ServerItem | null = null
  let readFailed = false
  try {
    if (isJournal.value) remote = (await request<{ item: ServerItem | null }>(captureId.value?`/journals/by-id/${encodeURIComponent(captureId.value)}`:`/journals/${chosenDate.value}`)).item
    else if (captureId.value) remote = (await request<{ item: ServerItem }>(`/captures/${encodeURIComponent(captureId.value)}`)).item
  } catch (cause) { readFailed = true; error.value = `数据库暂不可读：${(cause as Error).message}` }
  identityUnavailable.value=!!captureId.value&&(!remote||readFailed)
  deletedRecord.value=!!remote?.deleted_at
  const actualDate=isJournal.value?remote?.journal_date:remote?.occurred_on
  if(actualDate&&validRouteDate(actualDate)){savedRecordDate.value=actualDate;chosenDate.value=actualDate}
  if(isJournal.value&&remote?.id){captureId.value=remote.id;if(!preserveDraftKey)draftKey=editorDraftKey('journal',chosenDate.value,remote.id)}
  originalMarkdown.value = remote?.body || remote?.content || ''
  understandingSourceId.value = remote?.id || captureId.value
  const local = await readEditorDraft(draftKey).catch(cause => { error.value = `本机草稿无法读取：${(cause as Error).message}`; return null })
  const shadow = readShadow()
  phaseDates.value=(shadow&&(!local||shadow.updatedAt>=local.updatedAt)?shadow.phaseDates:local?.phaseDates)??remote?.phase_dates
  if (local) {
    hasUnsavedContent.value = true
    hasLocalDraft.value = true
    dirty.value = true
    if (typeof local.date === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(local.date)) chosenDate.value = local.date
    title.value = local.title || ''
    sourceLabel.value = local.sourceLabel || ''
    baselineRevision.value = local.baselineRevision || 0
    operationKey.value = local.operationKey || crypto.randomUUID()
    frozen.value = local.frozen || null
    media.value = Array.isArray(local.media) ? local.media : []
    references.value = Array.isArray(local.references) ? local.references : []
    restoreMediaUrls(media.value)
    const doc = shadow && shadow.updatedAt >= local.updatedAt ? shadow.doc : local.doc
    if (shadow && shadow.updatedAt >= local.updatedAt) {
      if (typeof shadow.date === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(shadow.date)) chosenDate.value = shadow.date
      title.value = shadow.title || ''
      sourceLabel.value = shadow.sourceLabel || ''
      references.value = Array.isArray(shadow.references) ? shadow.references : []
      frozen.value = shadow.frozen || local.frozen || null
    }
    editor.value?.commands.setContent(withLocalUrls(normalizeDocument(doc), localUrls), { emitUpdate: false })
    if (remote && remote.revision !== baselineRevision.value) remoteConflict.value = remote
    if (readFailed && captureId.value) status.value = '已恢复本机草稿 · 数据库待核对'
    else status.value = frozen.value ? '已恢复待重试请求' : '已恢复本机草稿'
  } else if (shadow) {
    hasUnsavedContent.value = true
    hasLocalDraft.value = true
    dirty.value = true
    if (typeof shadow.date === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(shadow.date)) chosenDate.value = shadow.date
    title.value = shadow.title || ''
    sourceLabel.value = shadow.sourceLabel || ''
    baselineRevision.value = shadow.baselineRevision || 0
    operationKey.value = shadow.operationKey || crypto.randomUUID()
    references.value = Array.isArray(shadow.references) ? shadow.references : []
    frozen.value = shadow.frozen || null
    editor.value?.commands.setContent(normalizeDocument(shadow.doc), { emitUpdate: false })
    if (remote && remote.revision !== baselineRevision.value) remoteConflict.value = remote
    status.value = '已恢复即时正文备份'
  } else {
    hasUnsavedContent.value = false
    if (remote?.content_doc) editor.value?.commands.setContent(normalizeDocument(remote.content_doc), { emitUpdate: false })
    else if (originalMarkdown.value) editor.value?.commands.setContent(legacyMarkdownHtml(originalMarkdown.value), { emitUpdate: false })
    else editor.value?.commands.setContent(emptyDoc(), { emitUpdate: false })
    sourceLabel.value = remote?.source_label || ''
    baselineRevision.value = remote?.revision || 0
    status.value = readFailed ? '仅可写本机草稿 · 数据库暂不可读' : remote ? '已载入数据库正文' : '开始写下生活'
  }
  updateCharacterCount()
  ready.value = true
  editor.value?.setEditable(canEdit.value, false)
  await nextTick()
  if (inspectorOpen.value) focusInspectorTab()
  else if (!remoteConflict.value && !frozen.value) editor.value?.commands.focus('end')
}

function openReference(initial: 'finance' | 'collection', editing = false) {
  if (!canChangeReferences.value || !editor.value) return
  rememberEditorSelection()
  if (editing) {
    const direct = selectedReference.value?.targets.find(target => target.type === 'project' || target.type === 'task' || target.type === 'steam' || target.type === 'manictime_app')
    if (direct) {
      editingTargetType.value = direct.type
      openInspector('materials')
      return
    }
  }
  editingTargetType.value = null
  referenceReturnTab.value = inspectorTab.value === 'materials' ? 'materials' : 'references'
  let operation = editing ? selectedOperation.value : undefined
  if (editing && !operation && selectedReference.value) {
    operation = { ref_id: selectedReference.value.ref_id }
    for (const target of selectedReference.value.targets) {
      if (target.type === 'collection') operation.collection = { mode: 'existing', target_id: target.id }
      else if (target.type === 'finance_ledger_event' || target.type === 'finance_manual_record') operation.finance = { mode: 'existing', target_type: target.type, target_id: target.id }
    }
  }
  referenceDialog.value = { initial, operation: operation ? JSON.parse(JSON.stringify(operation)) : undefined, label: editing ? selectedReference.value?.label : undefined, editing }
  openInspector(referenceReturnTab.value)
}
function closeReferenceDialog() {
  referenceDialog.value = null
  void nextTick(() => { if (narrowInspector.value) closeInspector(); else if (referenceSelection && editor.value) editor.value.chain().focus().setTextSelection(referenceSelection).run() })
}
function parseMaterialChoice(value: string): MaterialChoice | null {
  try {
    const choice = JSON.parse(value) as MaterialChoice
    const idPattern = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
    if (choice.kind === 'image' && idPattern.test(choice.id) && typeof choice.url === 'string' && typeof choice.name === 'string') return choice
    if (choice.kind === 'reference') {
      const validTargetId = choice.target.type === 'steam' ? /^([1-9][0-9]{0,18}):([1-9][0-9]{0,9})$/.test(choice.target.id) && BigInt(choice.target.id.split(':')[0]) <= 9223372036854775807n && BigInt(choice.target.id.split(':')[1]) <= 2147483647n : choice.target.type === 'manictime_app' ? /^\d{4}-\d{2}-\d{2}:[1-9]\d*$/.test(choice.target.id) && Number.isInteger(Number(choice.target.id.split(':')[1])) && Number(choice.target.id.split(':')[1]) <= 2147483647 : idPattern.test(choice.target.id)
      if (validTargetId && ['collection','project','task','finance_manual_record','finance_ledger_event','steam','manictime_app'].includes(choice.target.type) && typeof choice.title === 'string') return choice
    }
  } catch { /* Ignore malformed internal drag data. */ }
  return null
}
function insertMaterialChoices(items: MaterialChoice[], at?: number) {
  const instance = editor.value
  if (!instance || !canEdit.value || !items.length) return
  if (editingTargetType.value && selectedReference.value) {
    const replacements = items.filter((item): item is Extract<MaterialChoice,{kind:'reference'}> => item.kind === 'reference' && item.target.type === editingTargetType.value)
    if (!replacements.length) return
    const current = selectedReference.value
    const targets = [...current.targets.filter(target => target.type !== editingTargetType.value), ...replacements.map(item => item.target)]
    const transaction = instance.state.tr
    instance.state.doc.descendants((node, pos) => {
      if (node.type.name === 'lifeReference' && node.attrs.refId === current.ref_id) transaction.setNodeMarkup(pos, undefined, { ...node.attrs, targets })
    })
    instance.view.dispatch(transaction)
    selectedReference.value = { ...current, targets }
    editingTargetType.value = null
    markEdited()
    insertionFeedback.value = '已更新关联对象，保存正文后生效'
    void nextTick(() => { if (narrowInspector.value) closeInspector(); else instance.chain().focus().run() })
    return
  }
  const selection = instance.state.selection
  const position = at ?? (instance.isFocused ? selection.to : referenceSelection?.to ?? selection.to)
  const nodes: RichDoc[] = []
  for (const item of items) {
    if (item.kind === 'image') {
      nodes.push({ type: 'image', attrs: { src: imageUrl(item.id), assetId: item.id, localId: null, width: 100, alt: item.name } }, { type: 'paragraph' })
    } else {
      nodes.push({ type: 'lifeReference', attrs: { refId: crypto.randomUUID(), label: item.title.slice(0, 160) || '关联记录', targets: [item.target] } }, { type: 'text', text: ' ' })
    }
  }
  if (!nodes.length) return
  instance.chain().focus().insertContentAt(position, nodes).run()
  insertionFeedback.value = `已插入 ${items.length} 项生活资料，保存正文后正式关联`
  const nextSelection = instance.state.selection
  referenceSelection = { from: nextSelection.from, to: nextSelection.to }
  if (narrowInspector.value) closeInspector()
}
function createMaterial(initial: 'finance' | 'collection', kind?: string) {
  rememberEditorSelection()
  editingTargetType.value = null
  referenceReturnTab.value = 'materials'
  referenceDialog.value = { initial, initialKind: kind, editing: false }
}
function applyReference(value: { operation: ReferenceOperation; label: string; sentence: string }) {
  if (!editor.value || !referenceDialog.value) return
  const editing = referenceDialog.value.editing
  const { operation, label } = value
  references.value = [...references.value.filter(item => item.ref_id !== operation.ref_id), operation]
  const preservedDirect = editing ? selectedReference.value?.targets.filter(target => target.type === 'project' || target.type === 'task' || target.type === 'steam' || target.type === 'manictime_app') || [] : []
  const attrs = { refId: operation.ref_id, label, targets: [...draftReferenceTargets(operation), ...preservedDirect] }
  if (editing) {
    const transaction = editor.value.state.tr
    editor.value.state.doc.descendants((node, pos) => { if (node.type.name === 'lifeReference' && node.attrs.refId === operation.ref_id) transaction.setNodeMarkup(pos, undefined, attrs) })
    editor.value.view.dispatch(transaction)
  } else {
    const position = referenceSelection?.to ?? editor.value.state.selection.to
    // Keep selected words intact; insert after the selection, or add an editable sentence at the cursor.
    const hasSelection = referenceSelection && referenceSelection.from !== referenceSelection.to
    editor.value.commands.insertContentAt(position, [...(!hasSelection ? [{ type: 'text', text: value.sentence }] : []), { type: 'lifeReference', attrs }, { type: 'text', text: ' ' }])
  }
  referenceDialog.value = null
  markEdited()
  void nextTick(() => { if (narrowInspector.value) closeInspector(); else { editor.value?.commands.focus(); void inspectReference(operation.ref_id, referenceReturnTab.value !== 'materials') } })
}
async function inspectReference(refId: string, showInspector = true) {
  const reference = documentReferences(currentDoc()).find(item => item.ref_id === refId)
  if (!reference) { selectedReference.value = null; return }
  selectedReference.value = reference
  if (showInspector) openInspector('references')
  referenceReceipt.value = null
  referenceError.value = ''
  const generation = ++referenceGeneration
  const targets = documentReferences(currentDoc()).map(item => {
    const operation = references.value.find(value => value.ref_id === item.ref_id)
    const directTargets = item.targets.filter(target => target.type === 'project' || target.type === 'task' || target.type === 'steam' || target.type === 'manictime_app')
    return { ref_id: item.ref_id, targets: operation ? [...operationTargets(operation), ...directTargets] : item.targets }
  }).filter(item => item.targets.length)
  if (!targets.some(item => item.ref_id === refId)) { referenceLoading.value = false; return }
  referenceLoading.value = true
  try {
    const receipts = await resolveReferences(targets)
    if (generation !== referenceGeneration || disposed) return
    referenceReceipt.value = receipts.find(item => item.ref_id === refId) || null
    if (!referenceReceipt.value) referenceError.value = '关联详情未返回，请重试。'
  } catch (cause) { if (generation === referenceGeneration && !disposed) referenceError.value = (cause as Error).message }
  finally { if (generation === referenceGeneration && !disposed) referenceLoading.value = false }
}
function removeReference() {
  if (!canChangeReferences.value || !selectedReference.value || !editor.value) return
  const id = selectedReference.value.ref_id
  let position: { from: number; to: number } | null = null
  const selection = editor.value.state.selection
  const selectedNode = editor.value.state.doc.nodeAt(selection.from)
  if (selectedNode?.type.name === 'lifeReference' && selectedNode.attrs.refId === id) position = { from: selection.from, to: selection.from + selectedNode.nodeSize }
  else editor.value.state.doc.descendants((node, pos) => { if (!position && node.type.name === 'lifeReference' && node.attrs.refId === id) position = { from: pos, to: pos + node.nodeSize } })
  if (position) editor.value.commands.deleteRange(position)
  selectedReference.value = null
  // Retain local operations for undo. Only references still present in the document are submitted.
  markEdited()
}
function selectReferenceElement(element: HTMLElement) {
  if (!editor.value) return
  const id = element.dataset.refId
  let approximate = editor.value.state.selection.from
  try { approximate = editor.value.view.posAtDOM(element, 0) } catch { /* Find the matching atom below if DOM selection moved. */ }
  let chosen: number | null = null
  editor.value.state.doc.descendants((node, pos) => {
    if (node.type.name === 'lifeReference' && node.attrs.refId === id && (chosen === null || Math.abs(pos - approximate) < Math.abs(chosen - approximate))) chosen = pos
  })
  if (chosen !== null) editor.value.commands.setNodeSelection(chosen)
}
function referenceClick(event: MouseEvent) {
  const element = event.target instanceof HTMLElement ? event.target.closest<HTMLElement>('[data-life-reference]') : null
  if (!element) return
  event.preventDefault()
  event.stopPropagation()
  selectReferenceElement(element)
  void inspectReference(element.dataset.refId || '')
}
function referenceKeydown(event: KeyboardEvent) {
  if (event.key !== 'Enter' && event.key !== ' ') return
  const target = event.target instanceof HTMLElement ? event.target.closest<HTMLElement>('[data-life-reference]') : null
  const selected = editor.value?.state.selection
  const node = selected ? editor.value?.state.doc.nodeAt(selected.from) : null
  const refId = target?.dataset.refId || (selected && node?.type.name === 'lifeReference' && selected.to === selected.from + node.nodeSize ? String(node.attrs.refId) : '')
  if (!refId) return
  event.preventDefault()
  event.stopPropagation()
  if (target) selectReferenceElement(target)
  void inspectReference(refId)
}
function inspectFile(file: File): string | null {
  if (file.size < 1) return '空文件无法添加。'
  if (file.name.length > 255) return '文件名须在 255 字符以内。'
  if (IMAGE_MIME_TYPES.has(file.type)) return file.size <= MAX_IMAGE_BYTES ? null : '图片须小于 12 MiB。'
  if (file.type.startsWith('image/')) return '只支持 JPEG、PNG、WebP、GIF 图片。'
  if (file.size > MAX_FILE_BYTES) return '附件须小于 20 MiB。'
  return null
}
async function insertFiles(files: File[], at = referenceSelection?.to ?? editor.value?.state.selection.to ?? 1) {
  if (!canEdit.value || !files.length) return
  const anchor = { pos: at }
  mediaInsertionAnchors.add(anchor)
  let inserted = 0
  try {
    for (const file of files) {
      const reason = inspectFile(file)
      if (reason) { error.value = `${file.name}：${reason}`; continue }
      const localId = crypto.randomUUID()
      const item: DraftMedia = { localId, file, name: file.name, mimeType: file.type || 'application/octet-stream', kind: IMAGE_MIME_TYPES.has(file.type) ? 'image' : 'file', uploadKey: crypto.randomUUID(), phase: 'pending' }
      media.value.push(item)
      editVersion += 1
      dirty.value = true
      try { await persistNow() }
      catch {
        media.value = media.value.filter(value => value.localId !== localId)
        error.value = `“${file.name}”未能写入本机存储，文件尚未插入正文。请检查浏览器空间后重试。`
        continue
      }
      if (item.kind === 'image') {
        const url = URL.createObjectURL(file)
        localUrls.set(localId, url)
        editor.value?.commands.insertContentAt(anchor.pos, [{ type: 'image', attrs: { src: url, localId, assetId: null, width: 100, alt: file.name } }, { type: 'paragraph' }])
      } else {
        editor.value?.commands.insertContentAt(anchor.pos, [{ type: 'attachment', attrs: { localId, assetId: null, name: file.name } }, { type: 'paragraph' }])
      }
      inserted++
    }
    await persistNow()
  } finally {
    mediaInsertionAnchors.delete(anchor)
  }
  if (inserted) {
    insertionFeedback.value = `已在原位置插入 ${inserted} 份文件`
    editor.value?.commands.focus(undefined, { scrollIntoView: false })
  }
}
async function changeDate() {
  if (!ready.value || frozen.value || busy.value || remoteConflict.value) return
  if (!/^\d{4}-\d{2}-\d{2}$/.test(chosenDate.value)) { error.value = '请选择有效日期。'; return }
  editVersion += 1
  recentSave.value=null;hasUnsavedContent.value=true;dirty.value = true
  writeShadow()
  await flushDraft()
  status.value = '归属日期已调整，本机草稿已保存'
}
function openFilePicker() {
  rememberEditorSelection()
  fileInput.value?.click()
}
function chooseFiles(event: Event) {
  const target = event.target as HTMLInputElement
  void insertFiles(Array.from(target.files || []), referenceSelection?.to)
  target.value = ''
}
function setWidth(width: number) {
  if (selectedImagePos.value === null || !canEdit.value) return
  const normalized = normalizeImageWidth(width)
  editor.value?.chain().focus(undefined, { scrollIntoView: false }).setNodeSelection(selectedImagePos.value).updateAttributes('image', { width: normalized }).run()
  imageWidth.value = normalized
  void nextTick(updateImageHandlePosition)
}
// During a range drag, only paint the image. Commit one document change on release.
function previewImageWidth(width: number) {
  if (selectedImagePos.value === null || !canEdit.value) return
  imageWidth.value = normalizeImageWidth(width)
  if (imageElement.value) imageElement.value.style.width = `${imageWidth.value}%`
  void nextTick(updateImageHandlePosition)
}
function commitImageWidth() {
  const instance = editor.value, pos = selectedImagePos.value
  if (!instance || pos === null || !canEdit.value) return
  const node = instance.state.doc.nodeAt(pos)
  if (node?.type.name !== 'image' || normalizeImageWidth(node.attrs.width) === imageWidth.value) return
  instance.view.dispatch(closeHistory(instance.state.tr.setNodeMarkup(pos, undefined, { ...node.attrs, width: imageWidth.value })))
  instance.view.dispatch(closeHistory(instance.state.tr))
  void nextTick(updateImageHandlePosition)
}
function setImageAlign(align: ImageAlign) {
  if (selectedImagePos.value === null || !canEdit.value) return
  const normalized = normalizeImageAlign(align)
  editor.value?.chain().focus(undefined, { scrollIntoView: false }).setNodeSelection(selectedImagePos.value).updateAttributes('image', { align: normalized }).run()
  imageAlign.value = normalized
  void nextTick(updateImageHandlePosition)
}
function imageRangeKeydown(event: KeyboardEvent) {
  if (event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') return
  event.preventDefault()
  const step = event.shiftKey ? 10 : 1
  previewImageWidth(imageWidth.value + (event.key === 'ArrowRight' ? step : -step))
  commitImageWidth()
}
function addLink() {
  if (!canEdit.value) return
  const href = linkAddress.value.trim()
  if (!href) return
  if (!/^(https?:\/\/|mailto:)[^\s<>]+$/i.test(href)) { error.value = '链接须以 https://、http:// 或 mailto: 开头。'; return }
  editor.value?.chain().focus().setLink({ href }).run()
  showLinkInput.value = false
  linkAddress.value = ''
}
function moveImage(direction: -1 | 1) {
  const instance = editor.value, pos = selectedImagePos.value
  if (!instance || pos === null || !canEdit.value) return
  const doc = instance.state.doc
  const node = doc.nodeAt(pos)
  if (!node || node.type.name !== 'image') return
  const before = doc.resolve(pos).nodeBefore
  const after = doc.resolve(pos + node.nodeSize).nodeAfter
  if (direction === -1 && before) {
    const destination = pos - before.nodeSize
    instance.view.dispatch(instance.state.tr.delete(pos, pos + node.nodeSize).insert(destination, node))
    instance.chain().focus().setNodeSelection(destination).run()
  } else if (direction === 1 && after) {
    const destination = pos + after.nodeSize
    instance.view.dispatch(instance.state.tr.delete(pos, pos + node.nodeSize).insert(destination, node))
    instance.chain().focus().setNodeSelection(destination).run()
  }
  syncImageSelection()
}
async function uploadReferencedMedia() {
  const localIds = documentLocalIds(currentDoc())
  for (const localId of localIds) {
    const item = media.value.find(value => value.localId === localId)
    if (!item) throw new Error('正文中的一份本机附件已丢失。请重新选择文件后再保存。')
    if (item.assetId) {
      editor.value?.commands.setContent(replaceMedia(currentDoc(), localId, item.assetId), { emitUpdate: false })
      continue
    }
    const form = new FormData()
    form.append('file', item.file, item.name)
    form.append('kind', item.kind)
    let response: Response
    try {
      response = await fetch('/api/v1/editor-assets', { method: 'POST', body: form, headers: { 'Idempotency-Key': item.uploadKey }, signal: AbortSignal.timeout(60000) })
    } catch { throw new Error(`“${item.name}”上传中断，文件仍保存在本机草稿。请重试。`) }
    let data: { item?: AssetItem; message?: string }
    try { data = await response.json() } catch { throw new Error(`“${item.name}”上传结果无法读取，请按原请求重试。`) }
    if (!response.ok || !data.item?.id) throw new Error(`“${item.name}”上传失败：${data.message || response.status}`)
    item.assetId = data.item.id
    item.phase = 'uploaded'
    editor.value?.commands.setContent(replaceMedia(currentDoc(), localId, item.assetId), { emitUpdate: false })
    dirty.value = true
    await persistNow()
  }
}
function preparedDocument(): RichDoc {
  const base = currentDoc()
  if (!title.value.trim()) return base
  return { type: 'doc', content: [{ type: 'heading', attrs: { level: 1 }, content: [{ type: 'text', text: title.value.trim() }] }, ...(base.content || [])] }
}
async function save() {
  if (!ready.value || busy.value || remoteConflict.value || referenceDialog.value || deletedRecord.value || identityUnavailable.value) return
  if (!frozen.value && !editor.value?.getText().trim() && !currentDoc().content?.some(node => node.type === 'image' || node.type === 'attachment') && !title.value.trim()) {
    error.value = '请写一点正文或添加附件后保存。'
    editor.value?.commands.focus()
    return
  }
  busy.value = true
  error.value = ''
  try {
    await flushDraft()
    if (!frozen.value) {
      await uploadReferencedMedia()
      const doc = canonicalDocument(preparedDocument())
      const projection = toMarkdown(doc)
      if (!projection || projection.length > 200000) throw new Error('正文为空或超过 200,000 字符，请调整后再保存。')
      const moveJournal=isJournal.value&&baselineRevision.value>0&&!!understandingSourceId.value
      const url = moveJournal ? `/journals/by-id/${encodeURIComponent(understandingSourceId.value)}` : isJournal.value ? `/journals/${chosenDate.value}` : captureId.value ? `/captures/${encodeURIComponent(captureId.value)}` : '/captures'
      const method = moveJournal?'PATCH':isJournal.value ? 'PUT' : captureId.value ? 'PATCH' : 'POST'
      const activeRefs = new Set(documentReferences(doc).map(reference => reference.ref_id))
      const operations = references.value.filter(operation => activeRefs.has(operation.ref_id))
      const body = isJournal.value ? { ...(moveJournal?{journal_date:chosenDate.value}:{}), body: projection, content_doc: doc, reference_operations: operations } : { content: projection, content_doc: doc, reference_operations: operations, occurred_on: chosenDate.value, date_basis: 'user_supplied', source_label: sourceLabel.value.trim() || null, ...(phaseDates.value ? {phase_dates:phaseDates.value.filter(date=>date!==chosenDate.value)} : {}) }
      frozen.value = { url, method, body, revision: baselineRevision.value, key: operationKey.value }
      await persistNow()
    }
    const pending = frozen.value!
    const response = await request<{ item: ServerItem; reference_receipts?: ReferenceReceipt[]; committed_change_cursor?: number }>(pending.url, {
      method: pending.method,
      body: JSON.stringify(pending.body),
      headers: { 'Idempotency-Key': pending.key, 'If-Match': `"${pending.revision}"` },
      timeoutMs: 30000,
    })
    const item = response.item
    if (!item?.id || typeof item.revision !== 'number') throw new Error('服务未返回记录身份；原请求保留，请重试核对。')
    const submittedRefs = documentReferences(pending.body.content_doc as RichDoc)
    if (submittedRefs.length) {
      if (!item.content_doc || !Array.isArray(response.reference_receipts)) throw new Error('正文保存回执缺少关联身份；原请求已保留，请按原请求重试核对。')
      const savedRefs = documentReferences(item.content_doc)
      for (const reference of submittedRefs) {
        const receipt = response.reference_receipts.find(value => value.ref_id === reference.ref_id)
        const savedRef = savedRefs.find(value => value.ref_id === reference.ref_id)
        const submittedOperation = (pending.body.reference_operations as ReferenceOperation[] | undefined)?.find(value => value.ref_id === reference.ref_id)
        const expectedCount = submittedOperation ? Number(!!submittedOperation.finance) + Number(!!submittedOperation.collection) + reference.targets.filter(target => target.type === 'project' || target.type === 'task' || target.type === 'steam' || target.type === 'manictime_app').length : reference.targets.length
        if (!receipt?.targets?.length || !savedRef?.targets.length || receipt.targets.length !== expectedCount || receipt.targets.some(target => !savedRef.targets.some(value => value.type === target.type && value.id === target.id)) || savedRef.targets.length !== receipt.targets.length) throw new Error('正文关联回执未核对完整；原请求已保留，请按原请求重试。')
        const expectedExisting = submittedOperation ? [...operationTargets(submittedOperation), ...reference.targets.filter(target => target.type === 'project' || target.type === 'task' || target.type === 'steam' || target.type === 'manictime_app')] : reference.targets
        if (expectedExisting.some(target => !receipt.targets.some(value => value.type === target.type && value.id === target.id))) throw new Error('正文关联身份与提交不符；原请求已保留，请按原请求重试核对。')
      }
    }
    // Stop older local writes and suppress the title watcher while applying the receipt.
    ready.value = false
    editVersion += 1
    if (persistTimer) { clearTimeout(persistTimer); persistTimer = null }
    await persistChain.catch(() => {})
    const oldKey = draftKey
    captureId.value = item.id
    draftKey = editorDraftKey(props.kind, chosenDate.value, captureId.value)
    baselineRevision.value = item.revision
    savedRecordDate.value=chosenDate.value
    understandingSourceId.value = item.id
    originalMarkdown.value = isJournal.value ? item.body || toMarkdown(currentDoc()) : item.content || toMarkdown(currentDoc())
    frozen.value = null
    operationKey.value = crypto.randomUUID()
    media.value = []
    references.value = []
    selectedReference.value = null
    referenceReceipt.value = null
    revokeUrls()
    editor.value?.commands.setContent(normalizeDocument(item.content_doc || (pending.body.content_doc || emptyDoc()) as RichDoc), { emitUpdate: false })
    title.value = ''
    await nextTick()
    let cleanupFailed = false
    try {
      await removeEditorDraft(oldKey)
      if (draftKey !== oldKey) await removeEditorDraft(draftKey)
      localStorage.removeItem(shadowKey(oldKey))
      if (draftKey !== oldKey) localStorage.removeItem(shadowKey(draftKey))
    } catch { cleanupFailed = true }
    hasLocalDraft.value = false
    dirty.value = false
    hasUnsavedContent.value = false
    ready.value = true
    status.value = cleanupFailed ? `已保存到数据库 · 第 ${item.revision} 版；本机旧草稿未能清理` : `已保存到数据库 · 第 ${item.revision} 版`
    recentSave.value = {date:chosenDate.value,revision:item.revision,id:item.id,kind:props.kind}
    refreshSaveRecognition()
    if (cleanupFailed) error.value = '数据库已保存成功，但本机旧草稿清理失败。重新打开时请核对版本，避免重复提交。'
    emit('changed')
    emit('saved', { kind: props.kind, id: item.id, date: chosenDate.value, revision: item.revision })
  } catch (cause) {
    if (cause instanceof ApiError && cause.status === 412) {
      try {
        remoteConflict.value = (await request<{ item: ServerItem | null }>(isJournal.value ? `/journals/by-id/${encodeURIComponent(understandingSourceId.value)}` : `/captures/${encodeURIComponent(captureId.value)}`)).item
      } catch { remoteConflict.value = cause.details.current as ServerItem || null }
      frozen.value = null
      operationKey.value = crypto.randomUUID()
      error.value = '数据库中的正文已更新。你的草稿仍在本机，请比较两个版本后决定如何保存。'
      dirty.value = true
      await persistNow()
    } else {
      if (cause instanceof ApiError && cause.status >= 400 && cause.status < 500 && cause.status !== 429) {
        frozen.value = null
        operationKey.value = crypto.randomUUID()
        dirty.value = true
        await persistNow()
      }
      error.value = (cause as Error).message
    }
    status.value = frozen.value ? '本机草稿与原请求均已保留 · 可重试' : '本机草稿已保留 · 保存未完成'
  } finally { ready.value = true; busy.value = false; editor.value?.setEditable(canEdit.value, false) }
}
function acceptRemoteRevision() {
  if (!remoteConflict.value) return
  baselineRevision.value = remoteConflict.value.revision
  remoteConflict.value = null
  status.value = '已使用当前数据库版本作为基线；请核对草稿后保存'
  dirty.value = true
  writeShadow()
  schedulePersist()
}
function downloadMarkdown() {
  const markdown = toMarkdown(preparedDocument())
  const url = URL.createObjectURL(new Blob([markdown + '\n'], { type: 'text/markdown;charset=utf-8' }))
  const link = document.createElement('a')
  link.href = url
  link.download = `生活记录-${chosenDate.value}.md`
  link.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}
async function close() {
  try { await flushDraft(); emit('close') }
  catch { error.value = '草稿未能写入本机，当前页面仍保留正文和附件。请复制内容或重试后再返回。' }
}
onMounted(() => {
  document.addEventListener('visibilitychange', recognitionVisibility)
  window.addEventListener('beforeunload', guardUnload)
  window.addEventListener('scroll', updateImageHandlePosition, true)
  window.addEventListener('resize', updateImageHandlePosition)
  inspectorResizeObserver = new ResizeObserver(syncInspectorViewport)
  if (lifeEditorRoot.value) inspectorResizeObserver.observe(lifeEditorRoot.value)
  if (editorLayoutElement.value) inspectorResizeObserver.observe(editorLayoutElement.value)
  if (lifeEditorTop.value) inspectorResizeObserver.observe(lifeEditorTop.value)
  window.addEventListener('resize', syncInspectorViewport)
  syncInspectorViewport()
  void load().then(findNewDrafts)
})
onBeforeUnmount(() => {
  recognitionGeneration++;stopRecognition();document.removeEventListener('visibilitychange', recognitionVisibility)
  cancelImageResize()
  window.removeEventListener('beforeunload', guardUnload)
  window.removeEventListener('scroll', updateImageHandlePosition, true)
  window.removeEventListener('resize', updateImageHandlePosition)
  inspectorResizeObserver?.disconnect()
  window.removeEventListener('resize', syncInspectorViewport)
  if (persistTimer) { clearTimeout(persistTimer); persistTimer = null }
  if (ready.value) void persistNow().catch(() => {})
  disposed = true
  revokeUrls()
})
</script>

<template>
  <main ref="lifeEditorRoot" class="life-editor-shell" :class="{'inspector-open':inspectorOpen,'mobile-inspector-open':inspectorOpen&&narrowInspector}" @keydown.esc="editorEscape">
    <header ref="lifeEditorTop" class="life-editor-top">
      <button type="button" class="editor-back" @click="inspectorOpen&&narrowInspector?returnToWriting():close()">{{inspectorOpen&&narrowInspector?'← 返回正文':'← 返回'}}</button>
      <div class="editor-top-title"><strong>{{ displayKind }}</strong><button type="button" :disabled="!canEdit" :aria-expanded="showDatePicker" @click="showDatePicker=!showDatePicker">这条记录属于 {{chosenDate}} · 修改日期</button></div>
      <p v-if="recentSave&&!dirty&&saveRecognition" role="status">{{saveRecognition}}</p><div class="editor-top-actions"><button ref="inspectorTrigger" type="button" class="inspector-toggle" :aria-expanded="inspectorOpen" aria-controls="editor-inspector" @click="inspectorOpen&&inspectorTab==='materials'?closeInspector():openMaterialLibrary()">{{inspectorOpen&&inspectorTab==='materials'?'收起素材':'素材库'}}</button><Transition name="archive-save" mode="out-in"><span v-if="recentSave&&!dirty&&!remoteConflict" :key="'saved-'+recentSave.revision" role="status" class="editor-status editor-status-confirmed"><Icon name="check" :size="14"/>{{ status }}</span><span v-else key="working" role="status" class="editor-status">{{ status }}</span></Transition><button v-if="recentSave&&!dirty&&!remoteConflict" type="button" class="editor-view-day" @click="emit('day',recentSave.date)">查看这一天 →</button><button type="button" class="editor-save" :aria-label="busy?'保存中…':frozen?'按原请求重试':'保存到数据库'" :disabled="busy||!ready||!!remoteConflict||!!referenceDialog||deletedRecord||identityUnavailable" @click="save"><span class="save-long">{{ busy ? '保存中…' : frozen ? '按原请求重试' : '保存到数据库' }}</span><span class="save-short">{{ busy ? '保存中…' : frozen ? '重试保存' : '保存' }}</span></button></div>
    </header>
    <p v-if="deletedRecord" role="alert">这条记录已移至回收站，请先到 <a href="#captures">记录回收站</a> 恢复后再编辑。</p><p v-else-if="identityUnavailable" role="alert">暂时无法核对这条记录的身份，草稿保留，请刷新后重试。</p>
    <div v-if="showDatePicker" class="editor-date-picker">
      <HealthDayPicker :date="chosenDate" label="选择记录日期" :show-legend="false" @select="selectRecordDate"/>
      <section v-if="!isJournal" class="editor-phase-dates" aria-label="关联其他日期">
        <strong>关联其他日期</strong>
        <ul v-if="phaseDates?.length">
          <li v-for="date in phaseDates" :key="date">{{date}} <button type="button" :disabled="!canEdit" :aria-label="'移除 '+date" @click="removePhaseDate(date)">移除</button></li>
        </ul>
        <button type="button" :disabled="!canEdit||(phaseDates?.length??0)>=31" :aria-expanded="phaseDateOpen" @click="phaseDateOpen=!phaseDateOpen">添加关联日期</button>
        <HealthDayPicker v-if="phaseDateOpen" :date="phaseDates?.at(-1)??chosenDate" label="选择关联日期" :show-legend="false" @select="addPhaseDate"/>
      </section>
    </div>
    <input ref="fileInput" class="editor-file-input" type="file" multiple aria-label="从设备添加图片和附件" tabindex="-1" :disabled="!canEdit" @change="chooseFiles" />
    <div ref="editorLayoutElement" class="life-editor-layout" :style="editorSplitStyle">
      <button v-if="inspectorOpen&&!narrowInspector" type="button" class="editor-splitter" role="separator" aria-label="调整正文与素材宽度" aria-orientation="vertical" :aria-valuemin="normalizeEditorSplit(35,editorContentWidth)" :aria-valuemax="normalizeEditorSplit(80,editorContentWidth)" :aria-valuenow="effectiveEditorSplitRatio" :aria-valuetext="`正文 ${effectiveEditorSplitRatio}%，素材 ${100-effectiveEditorSplitRatio}%`" @pointerdown="startEditorSplit" @pointermove="moveEditorSplit" @pointerup="finishEditorSplit" @pointercancel="cancelEditorSplit" @lostpointercapture="cancelEditorSplit" @keydown="editorSplitKeydown"><span></span></button>
      <section ref="editorMainElement" class="editor-main" aria-label="生活正文编辑">
        <Transition name="archive-material-feedback"><div v-if="insertionFeedback" class="material-feedback" role="status"><Icon name="check" :size="15"/><span>{{ insertionFeedback }}</span><button type="button" aria-label="关闭关联提示" @click="insertionFeedback=''">×</button></div></Transition>
        <div v-if="availableDrafts.length" class="editor-restored"><strong>此浏览器有未完成的记录</strong><p>{{isJournal||captureId?'发现这一天的旧草稿，可恢复副本继续写。':'新记录保持空白；选择草稿可继续编辑。'}}</p><button v-for="draft in availableDrafts" :key="draft.key" type="button" :disabled="dirty||hasUnsavedContent" @click="restoreSelectedDraft(draft.key)">恢复 {{draft.date}} · {{formatShanghaiTime(draft.updatedAt)}}</button></div>
        <div v-if="hasLocalDraft" class="editor-restored" role="status">已找回此浏览器中的正文和附件草稿。</div>
        <div v-if="error" class="editor-error" role="alert">{{ error }}</div>
        <div v-if="remoteConflict" class="editor-conflict" role="region" aria-label="正文版本冲突"><h2>数据库中已有新版本</h2><p>下方为服务器正文。当前编辑区仍是你的本机草稿。请比较后决定是否以服务器版本为基线再次保存。</p><pre>{{ remoteConflict.body || remoteConflict.content || '（服务器正文为空）' }}</pre><button type="button" @click="acceptRemoteRevision">已比较，保留我的草稿并用当前版本继续</button></div>
        <label v-if="!isJournal" class="editor-title-field">标题（可选）<input v-model="title" :disabled="!canEdit" maxlength="200" placeholder="给长文起个标题，或留空直接随手记…" /></label>
        <div class="editor-toolbar" role="toolbar" aria-label="正文格式">
          <div class="editor-toolbar-quick">
            <button type="button" title="正文段落" :class="{active:formatActive('paragraph')&&!formatActive('bulletList')}" :aria-pressed="formatActive('paragraph')&&!formatActive('bulletList')" :disabled="!canEdit" @click="editor?.chain().focus().setParagraph().run()">正文</button>
            <button type="button" title="加粗" :class="{active:formatActive('bold')}" :aria-pressed="formatActive('bold')" :disabled="!canEdit" @click="editor?.chain().focus().toggleBold().run()"><b>粗体</b></button>
            <button type="button" title="无序列表" :class="{active:formatActive('bulletList')}" :aria-pressed="formatActive('bulletList')" :disabled="!canEdit" @click="editor?.chain().focus().toggleBulletList().run()">列表</button>
            <button type="button" title="插入图片或附件" :disabled="!canEdit" @click="openFilePicker">图片 / 附件</button>
            <button type="button" title="撤销" :disabled="!canEdit||!editor?.can().undo()" @click="editor?.chain().focus().undo().run()">撤销</button>
          </div>
          <details ref="formatMenu" class="editor-toolbar-more" @keydown.esc.stop.prevent="closeFormatMenu">
            <summary>更多格式</summary>
            <div class="editor-more-actions" @click="closeFormatMenu">
              <button type="button" title="一级标题" :class="{active:formatActive('heading',{level:1})}" :aria-pressed="formatActive('heading',{level:1})" :disabled="!canEdit" @click="editor?.chain().focus().toggleHeading({level:1}).run()">大标题</button>
              <button type="button" title="二级标题" :class="{active:formatActive('heading',{level:2})}" :aria-pressed="formatActive('heading',{level:2})" :disabled="!canEdit" @click="editor?.chain().focus().toggleHeading({level:2}).run()">小标题</button>
              <button type="button" title="斜体" :class="{active:formatActive('italic')}" :aria-pressed="formatActive('italic')" :disabled="!canEdit" @click="editor?.chain().focus().toggleItalic().run()"><i>斜体</i></button>
              <button type="button" title="引用" :class="{active:formatActive('blockquote')}" :aria-pressed="formatActive('blockquote')" :disabled="!canEdit" @click="editor?.chain().focus().toggleBlockquote().run()">引用</button>
              <button type="button" title="代码块" :class="{active:formatActive('codeBlock')}" :aria-pressed="formatActive('codeBlock')" :disabled="!canEdit" @click="editor?.chain().focus().toggleCodeBlock().run()">代码</button>
              <button type="button" title="链接" :class="{active:formatActive('link')}" :aria-pressed="formatActive('link')" :disabled="!canEdit" @click="showLinkInput=!showLinkInput">链接</button>
              <button type="button" title="分隔线" :disabled="!canEdit" @click="editor?.chain().focus().setHorizontalRule().run()">分隔线</button>
              <button type="button" title="表格" :disabled="!canEdit" @click="editor?.chain().focus().insertTable({rows:3,cols:3,withHeaderRow:true}).run()">表格</button>
              <button type="button" title="重做" :disabled="!canEdit||!editor?.can().redo()" @click="editor?.chain().focus().redo().run()">重做</button>
            </div>
          </details>
        </div>
        <form v-if="showLinkInput" class="editor-link-form" @submit.prevent="addLink"><label>链接地址<input v-model="linkAddress" type="url" placeholder="https://example.com" required /></label><button type="submit">插入链接</button><button type="button" @click="showLinkInput=false">取消</button></form>
        <div v-if="selectedImagePos!==null" class="image-controls" role="group" aria-label="所选图片">
          <label class="image-size-control"><span>图片宽度</span><input type="range" min="10" max="100" step="1" :value="imageWidth" aria-label="图片宽度" :disabled="!canEdit" @input="previewImageWidth(Number(($event.target as HTMLInputElement).value))" @change="commitImageWidth" @keydown="imageRangeKeydown" /><output>{{imageWidth}}%</output></label>
          <details class="image-layout-details"><summary>位置与尺寸</summary><div class="image-layout-panel">
            <div role="group" aria-label="图片宽度预设"><span>尺寸</span><button v-for="width in [25,50,75,100] as const" :key="width" type="button" :class="{active:imageWidth===width}" :aria-pressed="imageWidth===width" :disabled="!canEdit" @click="setWidth(width)">{{width}}%</button></div>
            <div role="group" aria-label="图片对齐"><span>对齐</span><button v-for="align in [{value:'left',label:'左'},{value:'center',label:'中'},{value:'right',label:'右'}] as const" :key="align.value" type="button" :class="{active:imageAlign===align.value}" :aria-pressed="imageAlign===align.value" :disabled="!canEdit" @click="setImageAlign(align.value)">{{align.label}}</button></div>
            <div role="group" aria-label="图片位置"><span>位置</span><button type="button" :disabled="!canEdit" @click="moveImage(-1)">上移</button><button type="button" :disabled="!canEdit" @click="moveImage(1)">下移</button></div>
          </div></details>
        </div>
        <div class="editor-canvas" @click.capture="closeFormatMenu();referenceClick($event)" @keydown.capture="referenceKeydown"><EditorContent :editor="editor" /></div>
        <button v-if="canEdit&&selectedImagePos!==null" ref="imageHandle" type="button" class="image-resize-handle" :class="{'image-resize-handle-left':imageAlign==='right'}" role="slider" aria-label="拖动调整图片宽度" aria-valuemin="10" aria-valuemax="100" :aria-valuenow="imageWidth" :aria-valuetext="`${imageWidth}%`" :aria-hidden="!imageHandlePosition" :tabindex="imageHandlePosition?0:-1" :style="{left:(imageHandlePosition?.left??-100)+'px',top:(imageHandlePosition?.top??-100)+'px',visibility:imageHandlePosition?'visible':'hidden'}" @pointerdown="startImageResize" @pointermove="moveImageResize" @pointerup="finishImageResize" @pointercancel="cancelImageResize" @lostpointercapture="cancelImageResize" @keydown="imageRangeKeydown">{{ imageAlign==='right'?'↙':'↘' }}</button>
        <div class="editor-bottom-actions"><div class="editor-bottom-meta"><span class="editor-word-count">{{ bodyCharacterCount }} 字正文</span><span class="writing-form-pill" :class="writingForm" aria-live="polite">{{ writingForm === 'article' ? '长文 / 日记' : '轻记录' }}</span></div><button type="button" title="导出的 Markdown 保留图片和附件链接" @click="downloadMarkdown">下载 Markdown</button></div>
      </section>
      <Transition name="archive-inspector"><aside v-show="inspectorOpen" id="editor-inspector" ref="inspectorElement" class="editor-inspector" aria-label="写作工具"><header class="inspector-heading" :class="{compact:inspectorTab==='materials'}"><strong>{{inspectorTab==='materials'?'生活素材':'写作工具'}}</strong><div class="inspector-heading-actions"><button type="button" class="resume-writing" :disabled="!editor" @click="returnToWriting">继续写作</button><button type="button" aria-label="关闭写作工具" @click="closeInspector">收起</button></div></header><nav class="view-switch inspector-tabs" :class="{compact:inspectorTab==='materials'}" role="tablist" aria-label="写作工具分区" @keydown="inspectorTabKeydown"><button v-for="tab in inspectorTabs" :id="'inspector-tab-'+tab.id" :key="tab.id" type="button" role="tab" :aria-selected="inspectorTab===tab.id" :aria-controls="'inspector-panel-'+tab.id" :tabindex="inspectorTab===tab.id?0:-1" :class="{active:inspectorTab===tab.id}" @click="changeInspectorTab(tab.id)">{{tab.label}}</button></nav><section v-show="inspectorTab==='materials'" id="inspector-panel-materials" role="tabpanel" aria-labelledby="inspector-tab-materials"><InlineReferenceComposer v-if="referenceDialog&&referenceReturnTab==='materials'" :date="chosenDate" :initial="referenceDialog.initial" :initial-kind="referenceDialog.initialKind" :operation="referenceDialog.operation" :label="referenceDialog.label" :editing="referenceDialog.editing" embedded @close="closeReferenceDialog" @confirm="applyReference" /><EditorMaterialLibrary v-show="!referenceDialog" :active="!referenceDialog&&inspectorOpen&&inspectorTab==='materials'" :date="chosenDate" :disabled="!canEdit" :editing-type="editingTargetType" @insert="insertMaterialChoices" @create="createMaterial" /></section><section v-show="inspectorTab==='understanding'" id="inspector-panel-understanding" role="tabpanel" aria-labelledby="inspector-tab-understanding">
        <RecordUnderstandingPanel :auto-show-results="inspectorOpen&&inspectorTab==='understanding'" :source-type="props.kind" :source-id="understandingSourceId" :source-revision="baselineRevision" :date="chosenDate" :unsaved="hasUnsavedContent||!!frozen||!!remoteConflict" :disabled="busy||!ready||!!referenceDialog" @changed="emit('changed')" @manual-add="openInspector('materials')" />
        </section><section v-show="inspectorTab==='references'" id="inspector-panel-references" role="tabpanel" aria-labelledby="inspector-tab-references"><InlineReferenceComposer v-if="referenceDialog&&referenceReturnTab==='references'" :date="chosenDate" :initial="referenceDialog.initial" :initial-kind="referenceDialog.initialKind" :operation="referenceDialog.operation" :label="referenceDialog.label" :editing="referenceDialog.editing" embedded @close="closeReferenceDialog" @confirm="applyReference" /><template v-else><div v-if="!selectedReference" class="reference-empty"><h2>正文里的关联</h2><p>点正文标签查看已有记录。插入新素材请用顶部“素材库”。</p></div><section v-if="selectedReference" class="reference-inspector" aria-label="正文关联信息">
          <h2>正文关联</h2><strong>{{ selectedReference.label }}</strong>
          <template v-if="selectedOperation">
            <p v-if="selectedOperation.finance?.mode==='create'">待登记：{{ selectedOperation.finance.input.title }} · ¥{{ selectedOperation.finance.input.amount.toFixed(2) }}</p>
            <p v-if="selectedOperation.collection?.mode==='create'">待登记物品：{{ selectedOperation.collection.input.title }}</p>
            <small>新记录与整篇正文一起保存。</small>
          </template>
          <p v-if="referenceLoading" role="status">正在读取关联详情…</p>
          <p v-if="referenceError" role="alert">{{ referenceError }} <button type="button" @click="inspectReference(selectedReference.ref_id)">重试</button></p>
          <template v-for="target in referenceReceipt?.targets||[]" :key="target.type+target.id"><p>{{ referenceKindLabel(target.type) }}：{{ targetSummary(target) }}</p><small v-if="target.type==='steam'&&target.available&&target.item">快照时间（上海）：{{ formatShanghaiTime(target.item.observed_at)||'未记录' }} · App ID：{{ target.item.appid }} · {{ target.item.installed?'已安装':'未安装' }} · Steam累计时长：{{ target.item.cumulative_minutes==null?'未提供':`${(Number(target.item.cumulative_minutes)/60).toFixed(1)} 小时` }}（非当日时长）<template v-if="target.item.last_played_at"> · Steam记录的上次游玩（上海） {{ formatShanghaiTime(target.item.last_played_at) }}</template></small></template>
          <small>正文句子可直接编辑。更换关联不会修改已有账单或物品；移除标签会保留正式记录。</small>
          <div><button type="button" :disabled="!canChangeReferences" @click="openReference('finance',true)">{{ selectedOperation ? '编辑 / 更换关联' : '更换关联' }}</button><button type="button" :disabled="!canChangeReferences" @click="removeReference">移除正文标签</button><button type="button" @click="selectedReference=null">收起</button></div>
        </section></template>
        </section><section v-show="inspectorTab==='info'" id="inspector-panel-info" class="inspector-info" role="tabpanel" aria-labelledby="inspector-tab-info"><h2>这份记录</h2><label>归属日期<input v-model="chosenDate" type="date" :disabled="!canEdit" @change="changeDate" /></label><small>这是正文的归属日期；更改后保存才生效。</small><div class="inspector-files"><strong>图片和附件</strong><p>{{ pendingCount ? `${pendingCount} 份文件保存在本机，保存时将先上传。` : '把文件粘贴或拖入正文，图片会留在插入的位置。' }}</p><button type="button" :disabled="!canEdit" @click="openFilePicker">从设备选择文件</button><p v-if="media.length" class="inspector-file-list"><span v-for="item in media" :key="item.localId">{{ item.name }} · {{ item.assetId ? '已上传，待提交正文' : '本机草稿' }}</span></p></div><div class="inspector-links"><button type="button" @click="emit('day',chosenDate)">查看这一天</button><button type="button" @click="emit('advanced')">专门登记事项、收支或物品</button></div><p class="editor-no-ai">正文由你编辑并保存。AI 整理建议与长期认识更新依照当前运行环境和个人授权执行，不会改写正文。</p></section></aside></Transition>
    </div>
  </main>
</template>

<style scoped>
.editor-top-title button{border:0;padding:0;background:transparent;color:var(--accent-ink);font:inherit;font-size:var(--text-xs);text-align:left;cursor:pointer}
.editor-top-title button:focus-visible{outline:2px solid var(--accent);outline-offset:2px}
.editor-date-picker{padding:var(--space-2) var(--space-4)}
.editor-phase-dates{margin-top:var(--space-3);padding-top:var(--space-3);border-top:1px solid var(--line-soft);font-size:var(--text-sm)}
.editor-phase-dates > button{margin-left:var(--space-2)}
.editor-phase-dates ul{display:flex;flex-wrap:wrap;gap:var(--space-2);padding:0;list-style:none}
.editor-restored button{margin:var(--space-1) var(--space-2) 0 0;padding:var(--space-2) var(--space-3);border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface);color:var(--accent-ink);font:inherit;cursor:pointer}
.editor-file-input{position:absolute;width:1px;height:1px;opacity:0;pointer-events:none;clip-path:inset(50%);overflow:hidden}
.life-editor-shell{display:flex;flex-direction:column;width:100%;max-width:none;height:calc(100dvh - var(--topbar-h));min-height:0;box-sizing:border-box;margin:0;padding:0;overflow:hidden;background:var(--surface);color:var(--ink)}
.life-editor-top{z-index:var(--z-sticky);display:flex;flex:none;align-items:center;gap:var(--space-5);min-height:56px;padding:var(--space-2) var(--gutter);box-sizing:border-box;background:var(--surface);border-bottom:1px solid var(--line)}
.editor-back,.editor-top-actions button,.editor-bottom-actions button,.inspector-links button{font:inherit;border:0;background:transparent;color:var(--accent);cursor:pointer}
.editor-back{white-space:nowrap;font-size:var(--text-sm)}
.editor-top-title{display:flex;align-items:baseline;gap:var(--space-2);min-width:0}
.editor-top-title strong{font-size:var(--text-md);white-space:nowrap}
.editor-top-title span{font-size:var(--text-xs);color:var(--ink-3);white-space:nowrap}
.editor-top-actions{display:flex;align-items:center;gap:var(--space-3);margin-left:auto;min-width:0}
.editor-status{max-width:32ch;font-size:var(--text-xs);line-height:var(--leading-ui);color:var(--ink-3);text-align:right;overflow-wrap:anywhere}
.editor-top-actions .editor-save{padding:var(--space-2) var(--space-4);min-height:38px;border-radius:var(--radius-sm);background:var(--accent);color:var(--on-accent);font-weight:600;white-space:nowrap}
.editor-top-actions .editor-save:hover:not(:disabled){background:var(--accent-hover)}
.editor-top-actions .inspector-toggle{padding:var(--space-2);border:1px solid var(--line);border-radius:var(--radius-sm);font-size:var(--text-sm);white-space:nowrap}
.editor-top-actions .editor-view-day{padding:var(--space-2);border:1px solid var(--accent-line);border-radius:var(--radius-sm);background:var(--accent-soft);color:var(--accent-ink);font-size:var(--text-sm);font-weight:650;white-space:nowrap}
.editor-top-actions .editor-view-day:hover{background:var(--surface-3)}
.editor-save:disabled{opacity:.55;cursor:default}
.save-short{display:none}
.life-editor-layout{display:grid;flex:1;grid-template-columns:minmax(0,1fr);grid-template-rows:minmax(0,1fr);align-items:stretch;width:100%;min-height:0;box-sizing:border-box;margin:0;padding:var(--space-4) var(--gutter) 0;overflow:hidden}
.editor-main{grid-column:1;grid-row:1;box-sizing:border-box;width:100%;max-width:1000px;min-width:0;min-height:0;margin:0 auto;padding:var(--space-4) var(--space-8) var(--space-12);border:0;background:transparent;box-shadow:none;overflow:auto;overscroll-behavior:contain}
.inspector-open .editor-main{max-width:none;margin:0}
.editor-splitter{grid-column:2;grid-row:1;align-self:stretch;min-height:0;width:16px;padding:0;border:0;background:transparent;cursor:col-resize;touch-action:none}
.editor-splitter span{display:block;width:2px;height:100%;margin:auto;background:var(--line)}
.editor-splitter:hover span,.editor-splitter:focus-visible span{width:4px;background:var(--accent)}
.editor-splitter:focus-visible{outline:2px solid var(--accent);outline-offset:-2px}
.editor-title-field{display:grid;gap:var(--space-2);margin:var(--space-5) 0;color:var(--ink-3);font-size:var(--text-xs)}
.editor-title-field input{width:100%;min-width:0;box-sizing:border-box;border:0;padding:var(--space-2) 0;background:transparent;color:var(--ink);font:inherit;font-size:var(--text-3xl);line-height:var(--leading-tight);outline:none}
.editor-title-field input::placeholder{color:var(--ink-4)}
.editor-title-field input:focus{box-shadow:none}
.editor-toolbar{display:flex;flex-wrap:nowrap;align-items:center;gap:var(--space-2);padding:var(--space-2) 0;border-block:1px solid var(--line-soft)}
.editor-toolbar-quick{display:flex;align-items:center;gap:var(--space-1);flex:1;min-width:0;flex-wrap:wrap}
.editor-toolbar-more{flex:none}
.editor-toolbar button.active,.editor-toolbar button[aria-pressed="true"]{background:var(--signal-soft);color:var(--signal-ink)}
.editor-toolbar button,.editor-toolbar summary,.image-controls button{border:0;border-radius:var(--radius-sm);padding:var(--space-2);background:transparent;color:var(--ink-2);font:inherit;font-size:var(--text-xs);cursor:pointer}
.editor-toolbar button:hover,.editor-toolbar summary:hover,.image-controls button:hover,.image-controls button.active{background:var(--surface-3)}
.editor-toolbar button:disabled,.image-controls button:disabled{opacity:.5;cursor:default}
.editor-toolbar-more{position:relative;z-index:2}
.editor-toolbar-more summary{list-style:none;color:var(--accent);white-space:nowrap}
.editor-toolbar-more summary::-webkit-details-marker{display:none}
.editor-more-actions{position:absolute;top:calc(100% + var(--space-2));right:0;z-index:var(--z-sticky);display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:var(--space-1);width:270px;max-width:calc(100vw - var(--space-8));box-sizing:border-box;padding:var(--space-2);border:1px solid var(--line);border-radius:var(--radius-md);background:var(--surface);box-shadow:var(--shadow-md)}
.image-controls{position:sticky;top:54px;z-index:3;display:flex;align-items:center;flex-wrap:wrap;gap:var(--space-3);padding:var(--space-3) 0;border-bottom:1px solid var(--line-soft);background:color-mix(in srgb,var(--brand-paper) 94%,transparent);font-size:var(--text-xs);color:var(--ink-3);-webkit-backdrop-filter:blur(14px);backdrop-filter:blur(14px)}
.image-size-control{display:flex;align-items:center;gap:var(--space-3);flex:1;min-width:0}
.image-size-control>span{flex:none;color:var(--ink-2);font-weight:600}
.image-size-control input[type=range]{flex:1;min-width:90px;max-width:320px;accent-color:var(--accent);touch-action:pan-y}
.image-size-control output{min-width:4ch;flex:none;color:var(--ink);font-variant-numeric:tabular-nums;text-align:right}
.image-layout-details{flex:none}
.image-layout-details summary{list-style:none;cursor:pointer;min-height:36px;display:inline-flex;align-items:center;padding:var(--space-2) var(--space-3);border:1px solid var(--line-soft);border-radius:var(--radius-sm);color:var(--accent-ink);background:var(--surface)}
.image-layout-details summary::-webkit-details-marker{display:none}
.image-layout-details[open]{flex-basis:100%}
.image-layout-details[open] summary{background:var(--accent-soft);border-color:var(--accent-line)}
.image-layout-panel{display:grid;gap:var(--space-3);padding:var(--space-3) 0}
.image-layout-panel>div{display:flex;align-items:center;flex-wrap:wrap;gap:var(--space-2)}
.image-layout-panel>div>span{min-width:3em;color:var(--ink-3)}
.image-layout-panel button{min-height:34px;border:1px solid var(--line-soft);border-radius:var(--radius-sm)}
.image-layout-panel button.active{background:var(--signal-soft);border-color:var(--signal-line);color:var(--signal-ink)}
.image-resize-handle{position:fixed;z-index:calc(var(--z-sticky) + 1);display:grid;place-items:center;width:24px;height:24px;transform:translate(-50%,-50%);border:2px solid var(--surface);border-radius:var(--radius-pill);background:var(--accent);box-shadow:var(--shadow-md);color:var(--on-accent);font:inherit;font-size:var(--text-sm);line-height:1;cursor:nwse-resize;touch-action:none}.image-resize-handle-left{cursor:sw-resize}.image-resize-handle:focus-visible{outline:3px solid var(--accent-line);outline-offset:2px}
@media (pointer:coarse) {.image-resize-handle{width:40px;height:40px;font-size:var(--text-lg)}}
.editor-link-form{display:flex;align-items:end;flex-wrap:wrap;gap:var(--space-2);padding:var(--space-3) 0;font-size:var(--text-xs)}
.editor-link-form label{display:grid;gap:var(--space-1);flex:1;min-width:160px}
.editor-link-form input{width:100%;box-sizing:border-box;border:1px solid var(--line);border-radius:var(--radius-sm);padding:var(--space-2);background:var(--surface);color:var(--ink)}
.editor-link-form button,.reference-inspector button,.reference-empty button,.inspector-heading button{font:inherit;font-size:var(--text-xs);border:1px solid var(--line);border-radius:var(--radius-sm);padding:var(--space-2);background:var(--surface);color:var(--accent);cursor:pointer}
.editor-canvas{min-height:60vh;padding:var(--space-6) 0}
.editor-canvas :deep(.life-editor-content){min-height:55vh;outline:none;max-width:none;font-size:var(--text-lg);line-height:var(--leading-read);overflow-wrap:anywhere;color:var(--ink)}
.editor-canvas :deep(.life-editor-content p){margin:0 0 1em}
.editor-canvas :deep(.life-editor-content h1){font-size:var(--text-3xl);line-height:var(--leading-tight)}
.editor-canvas :deep(.life-editor-content h2){font-size:var(--text-2xl);line-height:var(--leading-tight)}
.editor-canvas :deep(.life-editor-content h3){font-size:var(--text-xl);line-height:var(--leading-tight)}
.editor-canvas :deep(.life-editor-content img){max-width:100%;cursor:pointer;border-radius:var(--radius-sm)}
.editor-canvas :deep(.life-editor-content img.ProseMirror-selectednode){outline:3px solid var(--accent);outline-offset:var(--space-1)}
.editor-canvas :deep(.life-editor-content table){border-collapse:collapse;max-width:100%;display:block;overflow-x:auto;margin:1.3em 0}
.editor-canvas :deep(.life-editor-content th),.editor-canvas :deep(.life-editor-content td){border:1px solid var(--line);min-width:70px;padding:var(--space-2);vertical-align:top}
.editor-canvas :deep(.life-editor-content th){background:var(--surface-3)}
.editor-canvas :deep(.life-editor-content blockquote){border-left:3px solid var(--line-strong);margin:1.3em 0;padding-left:1em;color:var(--ink-3)}
.editor-canvas :deep(.life-editor-content pre){background:var(--surface-2);padding:var(--space-4);border-radius:var(--radius-sm);overflow:auto}
.editor-canvas :deep(.life-attachment){padding:var(--space-3);border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface-2);margin:1em 0}
.editor-canvas :deep(.life-reference){display:inline;padding:2px var(--space-2);margin:0 var(--space-1);border:1px solid var(--accent-line);border-radius:var(--radius-xs);background:var(--accent-soft);color:var(--accent);font-size:var(--text-xs);line-height:1.8;cursor:pointer;box-decoration-break:clone;white-space:normal}
.editor-canvas :deep(.life-reference.ProseMirror-selectednode){outline:2px solid var(--accent);outline-offset:2px}
.editor-bottom-actions{display:flex;align-items:center;flex-wrap:wrap;gap:var(--space-3);padding-top:var(--space-4);border-top:1px solid var(--line-soft);font-size:var(--text-xs);color:var(--ink-3);line-height:var(--leading-ui)}
.editor-bottom-actions button{font-weight:600;white-space:nowrap}
.editor-inspector{grid-column:3;grid-row:1;display:grid;grid-template-columns:minmax(0,1fr);align-content:start;gap:var(--space-4);box-sizing:border-box;min-width:0;min-height:0;padding:var(--space-4) 0 var(--space-5) var(--space-5);border-left:1px solid var(--line);background:var(--surface);overflow:auto;overscroll-behavior:contain;scrollbar-width:thin}
.editor-inspector>*{min-width:0}
.inspector-heading{display:flex;align-items:center;justify-content:space-between;gap:var(--space-2);font-size:var(--text-md)}
.inspector-heading.compact{min-height:30px}
.inspector-heading strong{font-size:var(--text-sm);color:var(--ink-2)}
.inspector-heading-actions{display:flex;align-items:center;gap:var(--space-2)}
.inspector-heading .resume-writing{border-color:var(--accent-line);background:var(--accent-soft);color:var(--accent-ink);font-weight:650}
.inspector-heading .resume-writing:hover{background:var(--surface-3)}
.inspector-heading .resume-writing:disabled{opacity:.5;cursor:default}
.inspector-heading button{border:0}
.inspector-tabs{display:flex;gap:var(--space-1);padding:var(--space-1);border-radius:var(--radius-sm);background:var(--surface-3)}
.inspector-tabs.compact button{min-height:30px;font-size:var(--text-xs)}
.inspector-tabs button{flex:1;min-width:0;min-height:36px;padding:var(--space-1);border:0;border-radius:var(--radius-xs);background:transparent;color:var(--ink-3);font:inherit;font-size:var(--text-xs);cursor:pointer;white-space:nowrap}
.inspector-tabs button.active{background:var(--surface);color:var(--accent);box-shadow:var(--shadow-xs)}
.editor-inspector h2{margin:0;font-size:var(--text-lg)}
.reference-inspector,.reference-empty,.inspector-info{display:grid;gap:var(--space-3);overflow-wrap:anywhere}
.reference-inspector p,.reference-empty p,.inspector-info p{margin:0;font-size:var(--text-sm);line-height:var(--leading-ui);color:var(--ink-2)}
.reference-inspector strong{font-size:var(--text-md)}
.reference-inspector div,.reference-empty>div{display:flex;flex-wrap:wrap;gap:var(--space-2)}
.reference-inspector button:disabled,.reference-empty button:disabled{opacity:.5;cursor:default}
.editor-inspector label{display:grid;gap:var(--space-2);font-size:var(--text-xs);color:var(--ink-3)}
.editor-inspector input{min-width:0;width:100%;box-sizing:border-box;font:inherit}
.editor-inspector input[type=date],.editor-inspector input:not([type]){padding:var(--space-2);border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface);color:var(--ink)}
.editor-inspector small{font-size:var(--text-xs);line-height:var(--leading-ui);color:var(--ink-3)}
.inspector-files{padding-top:var(--space-4);border-top:1px solid var(--line-soft);font-size:var(--text-sm)}
.inspector-files p{margin:var(--space-2) 0;color:var(--ink-3)}
.inspector-files button{min-height:36px;padding:var(--space-2) var(--space-3);border:1px solid var(--accent-line);border-radius:var(--radius-sm);background:var(--accent-soft);color:var(--accent-ink);font:inherit;font-size:var(--text-sm);cursor:pointer}
.inspector-file-list{display:grid;gap:var(--space-2);overflow-wrap:anywhere}
.inspector-links{display:grid;gap:var(--space-2);padding-top:var(--space-3);border-top:1px solid var(--line-soft)}
.inspector-links button{text-align:left;padding:var(--space-1) 0;font-size:var(--text-sm)}
.editor-no-ai{margin:0;font-size:var(--text-xs);color:var(--ink-3);line-height:var(--leading-ui)}
.editor-error,.editor-conflict,.editor-restored{padding:var(--space-3) var(--space-4);border-radius:var(--radius-sm);margin:var(--space-3) 0;font-size:var(--text-sm);line-height:var(--leading-ui)}
.editor-error{background:var(--danger-bg);color:var(--danger)}
.editor-restored{background:var(--surface-2);color:var(--ink-3)}
.editor-conflict{background:var(--warning-bg);border:1px solid var(--warning-line)}
.editor-conflict h2{font-size:var(--text-xl);margin:0}
.editor-conflict pre{max-height:180px;overflow:auto;white-space:pre-wrap}
.editor-conflict button{border:1px solid var(--warning-line);padding:var(--space-2);border-radius:var(--radius-sm);background:var(--surface);color:var(--ink);font:inherit;cursor:pointer}
button:focus-visible,input:focus-visible,summary:focus-visible{outline:2px solid var(--accent);outline-offset:2px}
.mobile-inspector-open .life-editor-layout{grid-template-columns:minmax(0,1fr)!important;grid-template-rows:minmax(0,3fr) minmax(0,2fr);row-gap:var(--space-2)}
.mobile-inspector-open .editor-main{grid-column:1;grid-row:1;max-width:none;padding-inline:0}
.mobile-inspector-open .editor-inspector{grid-column:1;grid-row:2;width:100%;padding:var(--space-3) 0 var(--space-5);border:0;border-top:1px solid var(--line);box-shadow:none}
@media(max-width:680px){
  .life-editor-top{display:grid;grid-template-columns:auto minmax(0,1fr) auto auto;gap:var(--space-1) var(--space-2);padding:var(--space-2) var(--space-4)}
  .editor-back{grid-column:1;grid-row:1}
  .editor-top-title{grid-column:2;grid-row:1;flex-direction:column;align-items:start;gap:0}
  .editor-top-actions{display:contents}
  .editor-top-actions .inspector-toggle{grid-column:3;grid-row:1}
  .editor-top-actions .editor-save{grid-column:4;grid-row:1;padding-inline:var(--space-3);font-size:var(--text-sm)}
  .editor-top-actions .editor-save .save-long{display:none}
  .editor-top-actions .editor-save .save-short{display:inline}
  .editor-status{grid-column:1/3;grid-row:2;max-width:none;text-align:left}
  .editor-top-actions .editor-view-day{grid-column:3/5;grid-row:2;justify-self:end;padding-inline:var(--space-3)}
  .life-editor-layout{padding:var(--space-3) var(--space-4) calc(var(--tabbar-h) + var(--space-3))}
  .editor-main{padding:0 0 var(--space-8)}
  .editor-title-field input{font-size:var(--text-2xl)}
  .editor-more-actions{position:absolute;inset:auto 0 auto auto;top:calc(100% + var(--space-2));width:260px;max-width:calc(100vw - var(--space-8))}
  .editor-bottom-actions{align-items:start;flex-direction:column}
}

/* Linen editor: material tools move naturally into view without replacing the writing surface. */
.archive-inspector-enter-active {
  transition: opacity var(--motion-panel) var(--motion-ease),
              transform var(--motion-panel) var(--motion-ease);
}
.archive-inspector-leave-active {
  transition: opacity var(--motion-fast) ease,
              transform var(--motion-fast) ease;
}
.archive-inspector-enter-from { opacity: 0; transform: translateX(12px) scale(.99); }
.archive-inspector-leave-to { opacity: 0; transform: translateX(7px); }
.editor-inspector { background: var(--brand-paper); border-color: var(--line-soft); }
.editor-top-actions .editor-save {
  transition: background-color var(--motion-control) var(--motion-ease),
              transform var(--motion-control) var(--motion-ease),
              box-shadow var(--motion-control) var(--motion-ease);
}
.editor-top-actions .editor-save:hover:not(:disabled) { box-shadow: var(--shadow-md); transform: translateY(-1px); }
.editor-top-actions .editor-save:active:not(:disabled) { transform: scale(.985); }
.editor-toolbar button,.inspector-heading button,.inspector-tabs button {
  transition: background-color var(--motion-control) var(--motion-ease),
              color var(--motion-control) var(--motion-ease),
              border-color var(--motion-control) var(--motion-ease);
}
.inspector-tabs button.active { background: var(--signal-soft); color: var(--signal-ink); }
@media(max-width:680px) {
  .archive-inspector-enter-from { transform: translateY(10px); }
  .archive-inspector-leave-to { transform: translateY(7px); }
}
@media(prefers-reduced-motion:reduce) {
  .archive-inspector-enter-active,.archive-inspector-leave-active,
  .editor-top-actions .editor-save,.editor-toolbar button,
  .inspector-heading button,.inspector-tabs button { transition: none; }
  .editor-top-actions .editor-save:hover:not(:disabled),
  .editor-top-actions .editor-save:active:not(:disabled) { transform: none; }
}


/* Confirmation follows verified persistence, not the click or a pending request. */
.editor-status-confirmed {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
  color: var(--signal-ink);
  font-weight: 650;
}
.editor-status-confirmed svg { flex: none; color: var(--signal-ink); }
.archive-save-enter-active,.archive-save-leave-active {
  transition: opacity var(--motion-control) var(--motion-ease),
              transform var(--motion-control) var(--motion-ease);
}
.archive-save-enter-from { opacity: 0; transform: translateY(5px); }
.archive-save-leave-to { opacity: 0; transform: translateY(-4px); }
.material-feedback {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin-bottom: var(--space-3);
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--signal-line);
  border-radius: var(--radius-sm);
  background: var(--signal-soft);
  color: var(--signal-ink);
  font-size: var(--text-sm);
}
.material-feedback > span { flex: 1; min-width: 0; }
.material-feedback button {
  flex: none;
  border: 0;
  border-radius: var(--radius-xs);
  background: transparent;
  color: var(--signal-ink);
  font-size: var(--text-lg);
  line-height: 1;
  padding: 3px 7px;
}
.material-feedback button:hover { background: color-mix(in srgb,var(--signal) 25%,transparent); }
.archive-material-feedback-enter-active,.archive-material-feedback-leave-active {
  transition: opacity var(--motion-control) var(--motion-ease),
              transform var(--motion-control) var(--motion-ease);
}
.archive-material-feedback-enter-from { opacity: 0; transform: translateY(-6px); }
.archive-material-feedback-leave-to { opacity: 0; transform: translateY(-4px); }
@media (prefers-reduced-motion:reduce) {
  .archive-save-enter-active,.archive-save-leave-active,
  .archive-material-feedback-enter-active,.archive-material-feedback-leave-active { transition: none; }
}


/* Linen writing desk: emphasize the story, keep its editing tools within easy reach. */
.life-editor-shell { background: var(--brand-paper); }
.life-editor-top {
  border-bottom-color: var(--line-soft);
  background: color-mix(in srgb, var(--brand-paper) 92%, transparent);
  -webkit-backdrop-filter: saturate(1.08) blur(14px);
  backdrop-filter: saturate(1.08) blur(14px);
}
.editor-top-title strong { font-weight: 700; letter-spacing: -.035em; }
.editor-top-title span { font-variant-numeric: tabular-nums; }
.editor-main {
  --editor-reading-width: 790px;
  scroll-padding-top: 70px;
}
.editor-main > :is(.editor-title-field, .material-feedback, .editor-restored, .editor-error,
                   .editor-conflict, .editor-toolbar, .editor-link-form, .image-controls, .editor-canvas,
                   .editor-bottom-actions) {
  width: 100%;
  max-width: var(--editor-reading-width);
  margin-left: auto;
  margin-right: auto;
  box-sizing: border-box;
}
.editor-title-field {
  margin-top: var(--space-6);
  color: var(--ink-3);
  font-weight: 600;
}
.editor-title-field input {
  font-family: var(--font-display);
  font-size: clamp(var(--text-2xl), 2.8vw, var(--text-3xl));
  font-weight: 700;
  line-height: 1.3;
  letter-spacing: -.04em;
}
.editor-title-field input::placeholder { color: var(--ink-4); font-weight: 500; }
.editor-toolbar {
  position: sticky;
  top: 0;
  z-index: 4;
  gap: var(--space-1);
  padding-block: var(--space-3);
  border-block: 1px solid var(--line-soft);
  background: color-mix(in srgb, var(--brand-paper) 94%, transparent);
  -webkit-backdrop-filter: saturate(1.04) blur(14px);
  backdrop-filter: saturate(1.04) blur(14px);
}
.editor-toolbar button,.editor-toolbar summary {
  min-height: 33px;
  transition: background-color var(--motion-control) var(--motion-ease),
              color var(--motion-control) var(--motion-ease),
              transform var(--motion-fast) ease;
}
.editor-toolbar button:hover:not(:disabled),.editor-toolbar summary:hover { background: var(--signal-soft); color: var(--signal-ink); }
.editor-toolbar button:active:not(:disabled) { transform: scale(.97); }
.editor-canvas {
  min-height: 58vh;
  padding-top: var(--space-8);
  padding-bottom: var(--space-10);
}
.editor-canvas :deep(.life-editor-content) {
  min-height: 48vh;
  color: var(--ink);
  font-size: var(--text-lg);
  line-height: 1.95;
  letter-spacing: .01em;
}
.editor-canvas :deep(.life-editor-content p) { margin-bottom: 1.1em; }
.editor-canvas :deep(.life-editor-content h1),
.editor-canvas :deep(.life-editor-content h2),
.editor-canvas :deep(.life-editor-content h3) { letter-spacing: -.035em; font-weight: 700; }
.editor-canvas :deep(.life-editor-content blockquote) {
  border-left-color: var(--signal-line);
  padding: var(--space-2) var(--space-4);
  border-radius: 0 var(--radius-sm) var(--radius-sm) 0;
  background: var(--signal-soft);
  color: var(--ink-2);
}
.editor-bottom-actions { justify-content: space-between; gap: var(--space-3); padding-bottom: var(--space-6); }
.editor-bottom-meta { display: inline-flex; align-items: center; gap: var(--space-2); flex-wrap: wrap; }
.writing-form-pill {
  display: inline-flex;
  align-items: center;
  padding: 2px var(--space-2);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 600;
  line-height: var(--leading-tight);
  transition: background-color var(--motion-control) var(--motion-ease),
              color var(--motion-control) var(--motion-ease),
              border-color var(--motion-control) var(--motion-ease);
}
.writing-form-pill.article {
  border-color: var(--signal-line);
  background: var(--signal-soft);
  color: var(--signal-ink);
}
.editor-word-count {
  flex: none;
  color: var(--ink-2);
  font-weight: 650;
  font-variant-numeric: tabular-nums;
}
.editor-word-count::before {
  content: '';
  display: inline-block;
  width: 6px;
  height: 6px;
  margin-right: 8px;
  border-radius: 50%;
  background: var(--signal);
  vertical-align: middle;
}
.editor-inspector {
  background: var(--surface);
  border-left-color: var(--line-soft);
}
.inspector-heading { padding-bottom: var(--space-2); border-bottom: 1px solid var(--line-soft); }
.inspector-heading strong { color: var(--ink); font-weight: 700; }
.inspector-tabs { border-radius: var(--radius-md); background: var(--brand-warm); }
.inspector-tabs button { min-height: 38px; }
.inspector-tabs button.active { box-shadow: var(--shadow-xs); }
@media (max-width: 680px) {
  .editor-main { --editor-reading-width: 100%; scroll-padding-top: 104px; }
  .editor-title-field input { font-size: var(--text-2xl); }
  .editor-toolbar { top: 0; gap: var(--space-1); padding-block: var(--space-2); }
  .editor-toolbar-quick { flex-wrap: nowrap; overflow-x: auto; scrollbar-width: none; overscroll-behavior-x: contain; }
  .editor-toolbar-quick::-webkit-scrollbar { display: none; }
  .editor-toolbar-quick button { flex:none; }
  .editor-toolbar button,.editor-toolbar summary { min-height: 40px; padding: var(--space-2); white-space: nowrap; }
  .image-controls { gap: var(--space-2); }
  .image-size-control>span { font-size: var(--text-xs); }
  .image-size-control input[type=range]{min-width:100px;max-width:none}
  .image-layout-details { margin-left:auto; }
  .image-layout-details[open] { margin-left:0; }
  .image-layout-panel button { min-height:40px; }
  .image-size-control input[type=range] { min-height:40px; }
  .editor-canvas { padding-top: var(--space-5); }
  .editor-canvas :deep(.life-editor-content) { font-size: var(--text-lg); line-height: 1.85; }
  .editor-bottom-actions { padding-bottom: var(--space-12); }
}
@media (prefers-reduced-motion: reduce) {
  .editor-toolbar button,.editor-toolbar summary,.writing-form-pill { transition: none; }
  .editor-toolbar button:active:not(:disabled) { transform: none; }
}


/* Narrow writing is a single focused surface: the manuscript or the materials shelf.
   Keep both Vue components mounted so their state and document selection survive switching. */
.mobile-inspector-open .life-editor-layout {
  grid-template-columns: minmax(0,1fr) !important;
  grid-template-rows: minmax(0,1fr);
  row-gap: 0;
}
.mobile-inspector-open .editor-main { display: none; }
.mobile-inspector-open .editor-inspector {
  grid-column: 1;
  grid-row: 1;
  min-width: 0;
  min-height: 0;
  height: 100%;
  padding: var(--space-3) var(--space-2) var(--space-5);
  border: 0;
  border-radius: var(--radius-md) var(--radius-md) 0 0;
  overflow-y: auto;
  overscroll-behavior-y: contain;
  background: var(--surface);
}
.mobile-inspector-open .inspector-heading {
  position: sticky;
  top: 0;
  z-index: 7;
  margin: calc(-1 * var(--space-3)) calc(-1 * var(--space-2)) 0;
  padding: var(--space-3);
  background: var(--surface);
  -webkit-backdrop-filter: blur(12px);
  backdrop-filter: blur(12px);
}
@media (max-width:680px) {
  .mobile-inspector-open .editor-inspector {
    padding-bottom: max(var(--space-6),env(safe-area-inset-bottom));
  }
  .life-editor-top .editor-back { min-height: 42px; }
}

</style>
