<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useEditor, EditorContent } from '@tiptap/vue-3'
import StarterKit from '@tiptap/starter-kit'
import { TableKit } from '@tiptap/extension-table'
import MarkdownReader from './MarkdownReader.vue'
import { LifeAttachment, LifeImage, LifeReference, documentReferences, normalizeDocument, type RichDoc } from './rich-document'
import { resolveReferences, referenceKindLabel, targetSummary, type ReferenceReceipt } from './inline-references'
import { referenceTargetHref } from './inline-reference-route'

const props = withDefaults(defineProps<{ doc?: RichDoc | null; source?: string }>(), { source: '' })
const hasDoc = computed(() => !!props.doc && props.doc.type === 'doc')
const preview = ref<{ src: string; alt: string } | null>(null)
const selectedReference = ref<string | null>(null), referenceLoading = ref(false), referenceError = ref('')
const receipts = ref<ReferenceReceipt[]>([])
const selectedReceipt = computed(() => receipts.value.find(item => item.ref_id === selectedReference.value))
const selectedLabel = computed(() => documentReferences(normalizeDocument(props.doc)).find(item => item.ref_id === selectedReference.value)?.label || '正文关联')
let referenceGeneration = 0
const editor = useEditor({
  editable: false,
  extensions: [StarterKit, TableKit, LifeImage, LifeAttachment, LifeReference],
  content: normalizeDocument(props.doc),
  editorProps: { attributes: { class: 'life-rich-reader' } },
})
watch(() => props.doc, value => { editor.value?.commands.setContent(normalizeDocument(value), { emitUpdate: false }); selectedReference.value = null; receipts.value = []; referenceGeneration += 1; referenceLoading.value = false; referenceError.value = '' }, { deep: true })
async function loadReferences() {
  const generation = ++referenceGeneration
  referenceLoading.value = true
  referenceError.value = ''
  try {
    const references = documentReferences(normalizeDocument(props.doc))
    const result = await resolveReferences(references.map(item => ({ ref_id: item.ref_id, targets: item.targets })))
    if (generation !== referenceGeneration) return
    receipts.value = result
    if (!result.some(item => item.ref_id === selectedReference.value)) referenceError.value = '关联详情未返回，请重试。'
  } catch (cause) { if (generation === referenceGeneration) referenceError.value = (cause as Error).message }
  finally { if (generation === referenceGeneration) referenceLoading.value = false }
}
function openReference(element: HTMLElement) {
  selectedReference.value = element.dataset.refId || null
  if (!selectedReceipt.value) void loadReferences()
}
function formatShanghaiTime(value: unknown) { if (typeof value !== 'string' || !value) return ''; const date = new Date(value); return Number.isNaN(date.getTime()) ? String(value) : new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false }).format(date) }
function onClick(event: MouseEvent) {
  const target = event.target
  const reference = target instanceof HTMLElement ? target.closest<HTMLElement>('[data-life-reference]') : null
  if (reference) { event.preventDefault(); event.stopPropagation(); openReference(reference); return }
  if (!(target instanceof HTMLImageElement)) return
  if (!target.src.includes('/api/v1/editor-assets/')) return
  preview.value = { src: target.src, alt: target.alt || '正文图片' }
}
function onKeydown(event: KeyboardEvent) {
  if (event.key !== 'Enter' && event.key !== ' ') return
  const reference = event.target instanceof HTMLElement ? event.target.closest<HTMLElement>('[data-life-reference]') : null
  if (!reference) return
  event.preventDefault()
  event.stopPropagation()
  openReference(reference)
}
onBeforeUnmount(() => { referenceGeneration += 1 })
</script>

<template>
  <div class="rich-reader-shell">
    <div v-if="hasDoc" class="rich-reader" @click.capture="onClick" @keydown.capture="onKeydown"><EditorContent :editor="editor" /></div>
    <MarkdownReader v-else :source="source" :show-source="false" />
    <section v-if="selectedReference" class="reader-reference-card" aria-label="正文关联详情">
      <header><strong>{{ selectedLabel }}</strong><button type="button" aria-label="收起关联详情" @click="selectedReference=null">×</button></header>
      <p v-if="referenceLoading" role="status">正在读取关联详情…</p>
      <p v-if="referenceError" role="alert">{{ referenceError }} <button type="button" @click="loadReferences">重试</button></p>
      <p v-for="target in selectedReceipt?.targets||[]" :key="target.type+target.id"><span>{{ referenceKindLabel(target.type) }}</span><a v-if="referenceTargetHref(target)" :href="referenceTargetHref(target)!">{{ targetSummary(target) }}</a><template v-else>{{ targetSummary(target) }}</template><small v-if="target.available&&target.item&&target.type==='steam'">快照时间（上海）：{{ formatShanghaiTime(target.item.observed_at) || '未记录' }} · App ID：{{ target.item.appid }} · {{ target.item.installed?'已安装':'未安装' }} · Steam累计时长：{{ target.item.cumulative_minutes==null?'未提供':`${(Number(target.item.cumulative_minutes)/60).toFixed(1)} 小时` }}（非当日时长）<template v-if="target.item.last_played_at"> · Steam记录的上次游玩（上海） {{ formatShanghaiTime(target.item.last_played_at) }}</template></small><small v-else-if="target.available&&target.item">{{ target.item.event_date || target.item.occurred_on || '' }}</small></p>
      <small>正文保留写作时的表达；这里显示关联记录当前的信息。</small>
    </section>
    <div v-if="preview" class="rich-reader-lightbox" role="dialog" aria-modal="true" aria-label="查看正文图片" @click.self="preview=null" @keydown.esc="preview=null">
      <button type="button" aria-label="关闭图片预览" @click="preview=null">×</button>
      <figure><img :src="preview.src" :alt="preview.alt" /><figcaption>{{ preview.alt }}</figcaption></figure>
    </div>
  </div>
</template>

<style scoped>
.rich-reader :deep(.life-reference){display:inline;padding:2px 7px;margin:0 4px;border:1px solid var(--line-strong);border-radius:var(--radius-xs);background:var(--surface-3);color:var(--ink-2);font-size:var(--text-xs);line-height:1.8;cursor:pointer;box-decoration-break:clone;white-space:normal}.rich-reader :deep(.life-reference:focus-visible){outline:2px solid var(--line-strong);outline-offset:2px}.reader-reference-card{margin:12px 0;padding:13px 16px;border-left:3px solid var(--line-strong);background:var(--surface-2);color:var(--ink-2);font-size:var(--text-sm);line-height:1.7;overflow-wrap:anywhere}.reader-reference-card header{display:flex;align-items:center;justify-content:space-between;gap:12px}.reader-reference-card p{margin:8px 0}.reader-reference-card p span,.reader-reference-card small{display:block;font-size:var(--text-xs);color:var(--ink-2)}.reader-reference-card button{font:inherit;border:1px solid var(--line);border-radius:var(--radius-xs);background:var(--surface);color:var(--ink-2);padding:2px 7px;cursor:pointer}
.rich-reader-shell{min-width:0}.rich-reader{width:100%;min-width:0}.rich-reader :deep(.life-rich-reader){font-size:var(--text-lg);line-height:1.85;color:var(--ink);overflow-wrap:anywhere}.rich-reader :deep(.life-rich-reader>*:first-child){margin-top:0}.rich-reader :deep(.life-rich-reader p){margin:0 0 1em}.rich-reader :deep(.life-rich-reader h1),.rich-reader :deep(.life-rich-reader h2),.rich-reader :deep(.life-rich-reader h3){line-height:1.4;color:var(--ink);margin:1.45em 0 .55em}.rich-reader :deep(.life-rich-reader h1){font-size:var(--text-reader-large)}.rich-reader :deep(.life-rich-reader h2){font-size:var(--text-editor-medium)}.rich-reader :deep(.life-rich-reader h3){font-size:var(--text-reader-heading)}.rich-reader :deep(.life-rich-reader blockquote){border-left:3px solid var(--line-strong);padding-left:1em;margin:1.3em 0;color:var(--ink-2)}.rich-reader :deep(.life-rich-reader pre){padding:16px;overflow:auto;background:var(--surface-3);border-radius:var(--radius-sm);font-size:var(--text-reader-small)}.rich-reader :deep(.life-rich-reader img){max-width:100%;cursor:zoom-in;border-radius:var(--radius-sm)}.rich-reader :deep(.life-rich-reader table){border-collapse:collapse;max-width:100%;display:block;overflow-x:auto;margin:1.3em 0}.rich-reader :deep(.life-rich-reader th),.rich-reader :deep(.life-rich-reader td){border:1px solid var(--line);padding:7px 10px;min-width:70px;vertical-align:top}.rich-reader :deep(.life-rich-reader th){background:var(--surface-3)}.rich-reader :deep(.life-attachment){margin:1.15em 0;padding:11px 14px;background:var(--surface-3);border:1px solid var(--line);border-radius:var(--radius-sm)}.rich-reader :deep(.life-attachment a){color:var(--ink-2);text-decoration:underline}.rich-reader-lightbox{position:fixed;z-index:2000;inset:0;background:var(--overlay);display:flex;align-items:center;justify-content:center;padding:30px}.rich-reader-lightbox>button{position:absolute;right:22px;top:16px;color:var(--on-dark);background:transparent;border:0;font-size:var(--text-4xl);cursor:pointer}.rich-reader-lightbox figure{margin:0;max-width:95vw;max-height:92vh;display:grid;justify-items:center;gap:8px}.rich-reader-lightbox img{max-width:100%;max-height:82vh;object-fit:contain}.rich-reader-lightbox figcaption{color:var(--ink-4);font-size:var(--text-sm)}
</style>
