<script setup lang="ts">
import { computed, defineAsyncComponent, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import Icon from './Icon.vue'
import MarkdownReader from './MarkdownReader.vue'
import ProjectAssociationPicker from './ProjectAssociationPicker.vue'
import { ApiError, download, request } from './api'
import { withoutRepeatedHeading } from './evidence-display'
import { understandingMutation, understandingPath } from './record-understanding'
import type { RichDoc } from './rich-document'

const RichDocumentReader = defineAsyncComponent(() => import('./RichDocumentReader.vue'))
const RecordUnderstandingPanel = defineAsyncComponent(() => import('./RecordUnderstandingPanel.vue'))

export type WritingEntry = {
  source_type: 'capture' | 'journal' | 'source'
  id: string
  revision: number
  title: string | null
  body: string
  content_doc: RichDoc | null
  recorded_at: string | null
  occurred_on: string
  time_basis: 'recorded_same_day' | 'backfilled' | 'undated'
}
export type DayWriting = { date: string; entries: WritingEntry[]; body: string; phase_references?: {id:string;title:string|null;occurred_on:string|null;revision:number}[] }

const props = defineProps<{ date: string; value: DayWriting | null; loading: boolean; error: string; deleting: string }>()
const emit = defineEmits<{ edit: [entry: WritingEntry]; remove: [entry: WritingEntry]; retry: []; understandingChanged: []; source: [id: string]; phaseSource: [id:string] }>()

type PolishJob = { id: string; status: 'queued' | 'running' | 'succeeded' | 'failed'; body: string | null; error_code: string | null }
type PolishState = { item: PolishJob | null; result: PolishJob | null; stale: boolean }

const polish = ref<PolishState | null>(null)
const polishError = ref('')
const submitting = ref(false)
const view = ref<'original' | 'polished'>('original')
const formFilter = ref<'all' | 'longform' | 'moment'>('all')
const openedUnderstanding = ref('')
const entryKey = (entry: WritingEntry) => entry.source_type + ':' + entry.id
function isLongform(entry: WritingEntry): boolean {
  return entry.source_type === 'journal' || entry.source_type === 'source' || !!entry.title?.trim() || (entry.body || '').replace(/\s+/g, '').length >= 200
}
function entryHeading(entry: WritingEntry): string {
  if (entry.title?.trim()) return entry.title.trim()
  if (!isLongform(entry)) return ''
  if (entry.content_doc?.type === 'doc') {
    const h1 = (entry.content_doc.content || []).find(node => node.type === 'heading' && Number(node.attrs?.level) === 1)
    const text = h1 ? (h1.content || []).map(child => child.text || '').join('').trim() : ''
    if (text) return text
  }
  const match = (entry.body || '').match(/^\s*#\s+([^\r\n]+)/)
  return match ? match[1]!.trim() : ''
}
function entryDisplayBody(entry: WritingEntry) {
  const title = entryHeading(entry)
  if (!title) return { doc: entry.content_doc, markdown: entry.body }
  return withoutRepeatedHeading(entry.content_doc, entry.body, title)
}
const allEntries = computed(() => props.value?.entries || [])
const longformCount = computed(() => allEntries.value.filter(isLongform).length)
const momentCount = computed(() => allEntries.value.length - longformCount.value)
const hasMixedForms = computed(() => longformCount.value > 0 && momentCount.value > 0)
const visibleEntries = computed(() => {
  if (view.value !== 'original') return []
  if (!hasMixedForms.value || formFilter.value === 'all') return allEntries.value
  return allEntries.value.filter(entry => formFilter.value === 'longform' ? isLongform(entry) : !isLongform(entry))
})
function toggleUnderstanding(entry: WritingEntry) {
  const key = entryKey(entry)
  openedUnderstanding.value = openedUnderstanding.value === key ? '' : key
}

type ActionCandidate = {
  id: string; status: string; classification?: string
  proposal?: { finance?: { kind?: string; amount?: number | string | null; title?: string | null } }
  target?: { type?: string; title?: string; available?: boolean; version_current?: boolean }
}
type ProjectSuggestion = { candidate_id: string; title: string; quote: string; quote_start: number; quote_end: number }
type EntryActions = {
  source_type: string; source_id: string; source_revision: number
  job: { id: string; status: string } | null
  project_suggestions?: ProjectSuggestion[]
  money_candidates: ActionCandidate[]
  finance_references: ActionCandidate[]
  project_associations: ActionCandidate[]
}

const actions = ref<EntryActions[]>([])
const actionsError = ref(false)
const actionMap = computed(() => new Map(actions.value.map(item => [item.source_type + ':' + item.source_id, item])))
let actionGeneration = 0, actionTimer: ReturnType<typeof setTimeout> | null = null
function stopActions() { if (actionTimer !== null) clearTimeout(actionTimer); actionTimer = null }

async function readActions(n: number, date: string) {
  try {
    const result = await request<{ items: EntryActions[] }>('/day-writing/' + encodeURIComponent(date) + '/actions')
    if (n !== actionGeneration) return
    actions.value = result.items || []
    actionsError.value = false
  } catch {
    if (n === actionGeneration) actionsError.value = true
  } finally {
    if (n === actionGeneration && !document.hidden) actionTimer = setTimeout(() => { actionTimer = null; void readActions(n, date) }, 15000)
  }
}
function refreshActions() { stopActions(); const n = ++actionGeneration; if (!document.hidden) void readActions(n, props.date) }
function actionsVisibility() { if (document.hidden) { actionGeneration++; stopActions() } else refreshActions() }
function entryActions(entry: WritingEntry) {
  const item = actionMap.value.get(entryKey(entry))
  return item?.source_revision === entry.revision ? item : null
}
function actionsChanged() { refreshActions(); emit('understandingChanged') }

type ProjectChoice = { mode: 'existing' | 'new'; title: string; project_id?: string; project_version?: string }
type ProjectOperation = { key: string; body: { source_revision: number; job_id: string; quote: string; quote_start: number; quote_end: number; title: string; mode?: 'existing' | 'new'; project_id?: string; project_version?: string } }
const projectBusy = ref('')
const projectNotice = ref<Record<string, string>>({})
const projectOpen = ref('')
const projectPending = ref<Record<string, ProjectOperation>>({})

function openProject(entry: WritingEntry, suggestion: ProjectSuggestion) {
  const key = entryKey(entry) + ':' + suggestion.candidate_id
  projectOpen.value = projectOpen.value === key ? '' : key
  try {
    const saved = sessionStorage.getItem(`djlife:project-suggestion:${entry.source_type}:${entry.id}:${entry.revision}:${suggestion.candidate_id}`)
    if (saved) projectPending.value = { ...projectPending.value, [key]: JSON.parse(saved) as ProjectOperation }
  } catch { /* No recoverable request. */ }
}

async function confirmProject(entry: WritingEntry, suggestion: ProjectSuggestion, choice?: ProjectChoice) {
  const action = entryActions(entry), job = action?.job, key = entryKey(entry) + ':' + suggestion.candidate_id
  if (entry.source_type === 'source' || projectBusy.value || job?.status !== 'succeeded') return
  const storageKey = `djlife:project-suggestion:${entry.source_type}:${entry.id}:${entry.revision}:${suggestion.candidate_id}`
  let operation = projectPending.value[key]
  if (!operation) {
    if (!choice) return
    const body = { source_revision: entry.revision, job_id: job.id, quote: suggestion.quote, quote_start: suggestion.quote_start, quote_end: suggestion.quote_end, ...choice }
    operation = { key: crypto.randomUUID(), body }
    try { sessionStorage.setItem(storageKey, JSON.stringify(operation)) }
    catch { projectNotice.value = { ...projectNotice.value, [key]: '无法保存待核对请求，请检查浏览器存储后重试。' }; return }
    projectPending.value = { ...projectPending.value, [key]: operation }
  }
  projectBusy.value = key; projectNotice.value = { ...projectNotice.value, [key]: '' }
  try {
    const result = await understandingMutation<{ created: boolean; project?: { id: string } }>(understandingPath(entry.source_type, entry.id) + '/project-association', operation.body, operation.key)
    if (operation.body.mode === 'existing' && (result.created || result.project?.id !== operation.body.project_id) || operation.body.mode === 'new' && !result.created) throw new Error('项目关联回执不一致，请按原请求复核。')
    try { sessionStorage.removeItem(storageKey) } catch { /* ignore */ }
    delete projectPending.value[key]
    projectNotice.value = { ...projectNotice.value, [key]: result.created ? '已新建项目并关联原文。' : '已关联已有项目。' }
    projectOpen.value = ''
    actionsChanged()
  } catch (cause) {
    if (cause instanceof ApiError && cause.status >= 400 && cause.status < 500 && cause.status !== 429) {
      try { sessionStorage.removeItem(storageKey) } catch { /* ignore */ }
      delete projectPending.value[key]
    }
    projectNotice.value = { ...projectNotice.value, [key]: (cause as Error).message }
  } finally {
    projectBusy.value = ''
  }
}

function moneyLabel(item: ActionCandidate) {
  const finance = item.proposal?.finance
  const kind = ({ expense: '支出', income: '收入', refund: '退款', transfer: '转账' } as Record<string, string>)[finance?.kind || ''] || '收支'
  return `发现${kind}${finance?.amount == null ? '金额待核对' : `${finance.amount}元`}${finance?.title ? ' · ' + finance.title : ''} · 待确认`
}

let generation = 0, timer: ReturnType<typeof setTimeout> | null = null
function stopPolling() { if (timer !== null) clearTimeout(timer); timer = null }
async function readPolish(n: number, date: string) {
  try {
    const state = await request<PolishState>('/day-writing/' + encodeURIComponent(date) + '/polish')
    if (n !== generation) return
    polish.value = state; polishError.value = ''
    if (state.item?.status === 'queued' || state.item?.status === 'running') timer = setTimeout(() => { timer = null; void readPolish(n, date) }, 2500)
  } catch (e) {
    if (n === generation) polishError.value = '整理状态读取失败：' + (e as Error).message
  }
}
function refreshPolish() { stopPolling(); const n = ++generation; void readPolish(n, props.date) }

watch(() => props.date, () => {
  view.value = 'original'; formFilter.value = 'all'; openedUnderstanding.value = ''; polish.value = null; polishError.value = ''; submitting.value = false; actions.value = []; actionsError.value = false
  refreshPolish(); refreshActions()
}, { immediate: true })

watch(() => props.value, (value, old) => {
  if (value?.date === props.date && old?.date === props.date && JSON.stringify(value.entries.filter(x => x.source_type !== 'source').map(x => [x.source_type, x.id, x.revision])) !== JSON.stringify(old.entries.filter(x => x.source_type !== 'source').map(x => [x.source_type, x.id, x.revision]))) {
    if (!submitting.value) refreshPolish()
    refreshActions()
  }
})

async function generate() {
  if (submitting.value) return
  const date = props.date, n = ++generation
  stopPolling(); submitting.value = true; polishError.value = ''
  try {
    const state = await request<PolishState>('/day-writing/' + encodeURIComponent(date) + '/polish', { method: 'POST', body: JSON.stringify({ force: !!polish.value?.result }) })
    if (n !== generation) return
    polish.value = state
    if (state.item?.status === 'queued' || state.item?.status === 'running') timer = setTimeout(() => { timer = null; void readPolish(n, date) }, 2500)
  } catch (e) {
    if (n === generation) polishError.value = '整理未完成：' + (e as Error).message
  } finally {
    if (n === generation) submitting.value = false
  }
}

onMounted(() => document.addEventListener('visibilitychange', actionsVisibility))
onBeforeUnmount(() => { generation++; stopPolling(); actionGeneration++; stopActions(); document.removeEventListener('visibilitychange', actionsVisibility) })

function label(entry: WritingEntry) {
  if (entry.source_type === 'source') return '只读归档'
  if (entry.time_basis === 'backfilled') return '补记 · 时间未指定'
  if (entry.time_basis === 'undated') return '日记 · 时间未指定'
  if (!entry.recorded_at) return '时间未指定'
  return '记录于 ' + new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', hour: '2-digit', minute: '2-digit', hour12: false }).format(new Date(entry.recorded_at))
}
function momentTimeBadge(entry: WritingEntry) {
  if (entry.time_basis === 'backfilled') return '补记'
  if (entry.time_basis === 'undated' || !entry.recorded_at) return '轻记录'
  return new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', hour: '2-digit', minute: '2-digit', hour12: false }).format(new Date(entry.recorded_at))
}
</script>

<template>
  <section class="day-writing" aria-label="当天日记">
    <header class="writing-header">
      <div class="writing-title-wrap">
        <h3>当天日记</h3>
        <div class="polish-switch" role="group" aria-label="日记阅读方式">
          <button type="button" :aria-pressed="view === 'original'" @click="view = 'original'">原文</button>
          <button v-if="polish?.result?.body" type="button" :aria-pressed="view === 'polished'" @click="view = 'polished'">整理稿</button>
        </div>
        <div v-if="view === 'original' && hasMixedForms" class="polish-switch form-filter" role="group" aria-label="记录体裁筛选">
          <button type="button" :aria-pressed="formFilter === 'all'" @click="formFilter = 'all'">全部 ({{ allEntries.length }})</button>
          <button type="button" :aria-pressed="formFilter === 'longform'" @click="formFilter = 'longform'">长文 ({{ longformCount }})</button>
          <button type="button" :aria-pressed="formFilter === 'moment'" @click="formFilter = 'moment'">轻记录 ({{ momentCount }})</button>
        </div>
      </div>

      <div class="writing-tools">
        <button
          v-if="value?.entries.some(entry => entry.source_type !== 'source')"
          type="button"
          class="polish-btn"
          :disabled="submitting || polish?.item?.status === 'queued' || polish?.item?.status === 'running'"
          @click="generate"
        >
          <Icon name="sparkles" :size="14" />
          <span>{{ submitting ? '正在提交…' : polish?.result ? '重新整理' : '整理成文' }}</span>
        </button>
        <button
          v-if="value?.entries.length"
          type="button"
          class="export-btn"
          @click="download(`${value.date}-日记.md`, value.body, 'text/markdown')"
        >
          <Icon name="download" :size="14" />
          <span>下载当天 Markdown</span>
        </button>
      </div>
    </header>

    <div v-if="polish?.item?.status === 'queued' || polish?.item?.status === 'running'" class="status-strip" role="status">
      {{ polish.item.status === 'queued' ? '整理任务等待中…' : '正在整理成文…' }} 原文仍可阅读。
    </div>
    <p v-if="polish?.item?.status === 'failed'" class="alert-strip" role="alert">整理未完成，可重新尝试。</p>
    <p v-if="polish?.result && polish.stale" class="status-strip" role="status">原文已更新</p>
    <p v-if="polishError" class="alert-strip" role="alert">{{ polishError }} <button type="button" class="inline-action" @click="refreshPolish">重试读取</button></p>
    <p v-if="actionsError" class="status-strip" role="status">识别结果暂不可读取。<button type="button" class="inline-action" @click="refreshActions">重试</button></p>

    <p v-if="loading" class="quiet-state" role="status">正在读取当天正文…</p>
    <p v-else-if="error" class="alert-strip" role="alert">当天正文读取失败：{{ error }} <button type="button" class="inline-action" @click="emit('retry')">重试</button></p>
    <p v-else-if="!value?.entries.length && !value?.phase_references?.length" class="quiet-state">这一天还没有写下的记录。</p>

    <section v-if="value?.phase_references?.length" class="phase-writing" aria-label="关联的阶段记录">
      <h4>关联的阶段记录</h4>
      <ul>
        <li v-for="reference in value.phase_references" :key="reference.id">
          <button type="button" class="inline-action" @click="emit('phaseSource',reference.id)">{{reference.title || '打开阶段原文'}}</button>
          <time v-if="reference.occurred_on" :datetime="reference.occurred_on">{{reference.occurred_on}} 原文</time>
        </li>
      </ul>
    </section>

    <p v-if="view === 'polished' && polish?.result?.body" class="polish-note">整理稿仅包含自写记录；日记原文请切回原文查看。原始记录未改变。</p>
    <p v-else-if="value?.entries.some(entry => entry.source_type === 'source')" class="polish-note">日记原文只读；整理成文仅处理自写记录。</p>

    <div v-if="view === 'polished' && polish?.result?.body" class="writing-prose">
      <MarkdownReader :source="polish.result.body" :show-source="false" />
    </div>

    <article
      v-for="entry in visibleEntries"
      :key="entry.source_type + ':' + entry.id"
      :class="['writing-entry', isLongform(entry) ? 'entry-longform' : 'entry-moment']"
      :data-record-id="entry.id"
    >
      <div class="writing-meta">
        <div class="meta-lead">
          <span v-if="!isLongform(entry)" class="moment-time-badge">{{ momentTimeBadge(entry) }}</span>
          <span :class="['entry-form-pill', isLongform(entry) ? (entry.source_type === 'source' ? 'is-source' : 'is-longform') : 'is-moment']">
            {{ entry.source_type === 'source' ? '日记原文' : isLongform(entry) ? '长文' : '轻记录' }}
          </span>
          <span v-if="isLongform(entry)" class="meta-stamp">{{ label(entry) }}</span>
          <span v-else-if="entry.time_basis === 'backfilled'" class="meta-stamp">时间未指定</span>
        </div>
        <div class="meta-actions">
          <button v-if="entry.source_type === 'source'" type="button" class="meta-btn" @click="emit('source', entry.id)">打开原文</button>
          <template v-else>
            <button type="button" class="meta-btn" @click="emit('edit', entry)">编辑</button>
            <button type="button" class="meta-btn" :disabled="!!deleting" @click="emit('remove', entry)">删除</button>
            <button type="button" class="meta-btn highlight" :aria-expanded="openedUnderstanding === entryKey(entry)" @click="toggleUnderstanding(entry)">
              {{ openedUnderstanding === entryKey(entry) ? '收起识别' : '识别与关联' }}
            </button>
          </template>
        </div>
      </div>

      <h4 v-if="isLongform(entry) && entryHeading(entry)" class="entry-title">{{ entryHeading(entry) }}</h4>

      <div class="writing-prose">
        <RichDocumentReader v-if="entryDisplayBody(entry).doc" :doc="entryDisplayBody(entry).doc!" :source="entryDisplayBody(entry).markdown" />
        <MarkdownReader v-else :source="entryDisplayBody(entry).markdown" :show-source="false" />
      </div>

      <div
        v-if="entry.source_type !== 'source' && entryActions(entry) && (['queued', 'running'].includes(entryActions(entry)?.job?.status || '') || (entryActions(entry)?.money_candidates || []).some(item => item.status === 'pending' && item.classification === 'occurred') || (entryActions(entry)?.finance_references || []).some(item => item.status === 'pending' || item.status === 'accepted') || (entryActions(entry)?.project_suggestions || []).length || (entryActions(entry)?.project_associations || []).some(item => item.status === 'pending' || item.status === 'accepted'))"
        class="writing-actions-summary"
        aria-label="这段记录的识别结果"
      >
        <div class="action-chips-row">
          <span v-if="['queued', 'running'].includes(entryActions(entry)?.job?.status || '')" class="action-chip action-chip-running" role="status">
            <span class="chip-dot" aria-hidden="true"></span>
            正在后台识别这段记录
          </span>
          <span
            v-for="candidate in (entryActions(entry)?.money_candidates || []).filter(item => item.status === 'pending' && item.classification === 'occurred')"
            :key="candidate.id"
            class="action-chip action-chip-pending"
          >{{ moneyLabel(candidate) }}</span>
          <span
            v-for="candidate in (entryActions(entry)?.finance_references || []).filter(item => item.status === 'pending' || item.status === 'accepted')"
            :key="candidate.id"
            class="action-chip"
            :class="candidate.status === 'accepted' ? 'action-chip-done' : 'action-chip-pending'"
          >{{ candidate.status === 'accepted' ? '已关联账目' : '发现已有账目 · 关联待确认' }}：{{ candidate.target?.title || '待核对' }}</span>
          <span
            v-for="candidate in (entryActions(entry)?.project_associations || []).filter(item => item.status === 'pending' || item.status === 'accepted')"
            :key="candidate.id"
            class="action-chip"
            :class="candidate.status === 'accepted' ? 'action-chip-done' : 'action-chip-pending'"
          >
            {{ candidate.status === 'accepted' ? '已关联' : '发现关联 · 待确认' }}{{ candidate.target?.type === 'task' ? '任务' : '项目' }}：{{ candidate.target?.title || '待核对' }}
            <span v-if="candidate.target?.available === false || candidate.target?.version_current === false"> · 需核对</span>
          </span>
          <button
            v-if="openedUnderstanding !== entryKey(entry) && ((entryActions(entry)?.money_candidates || []).some(item => item.status === 'pending') || (entryActions(entry)?.finance_references || []).some(item => item.status === 'pending') || (entryActions(entry)?.project_associations || []).some(item => item.status === 'pending'))"
            type="button"
            class="action-confirm-btn"
            @click="toggleUnderstanding(entry)"
          >查看并确认</button>
        </div>

        <div v-for="suggestion in (entryActions(entry)?.project_suggestions || [])" :key="suggestion.candidate_id" class="project-suggestion-row">
          <div class="project-suggestion-bar">
            <span class="action-chip action-chip-project">项目建议：{{ suggestion.title }} · 尚未创建或关联</span>
            <button
              type="button"
              class="inline-action"
              :disabled="!!projectBusy || entryActions(entry)?.job?.status !== 'succeeded'"
              :aria-expanded="projectOpen === entryKey(entry) + ':' + suggestion.candidate_id"
              @click="openProject(entry, suggestion)"
            >{{ projectOpen === entryKey(entry) + ':' + suggestion.candidate_id ? '收起项目选择' : '选择已有项目或新建' }}</button>
          </div>
          <ProjectAssociationPicker
            v-if="projectOpen === entryKey(entry) + ':' + suggestion.candidate_id"
            :suggested-title="suggestion.title"
            :disabled="entryActions(entry)?.job?.status !== 'succeeded'"
            :busy="!!projectBusy"
            :pending="projectPending[entryKey(entry) + ':' + suggestion.candidate_id]?.body"
            :notice="projectNotice[entryKey(entry) + ':' + suggestion.candidate_id]"
            @attach="confirmProject(entry, suggestion, $event)"
          />
        </div>
      </div>

      <RecordUnderstandingPanel
        v-if="entry.source_type !== 'source' && openedUnderstanding === entryKey(entry)"
        :key="entryKey(entry)"
        class="writing-understanding"
        :source-type="entry.source_type"
        :source-id="entry.id"
        :source-revision="entry.revision"
        :date="date"
        :source-text="entry.body"
        :unsaved="false"
        inline
        @changed="actionsChanged"
        @manual-add="emit('edit', entry)"
      />
    </article>
  </section>
</template>

<style scoped>
.phase-writing { margin-block: var(--space-4); }
.phase-writing h4 { margin: 0 0 var(--space-2); }
.phase-writing ul { margin: 0; padding: 0; list-style: none; }
.phase-writing li { display: flex; flex-wrap: wrap; align-items: baseline; gap: var(--space-2); }
.phase-writing time { color: var(--ink-3); font-size: var(--text-sm); }
.day-writing {
  padding: var(--space-6) var(--space-8);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-xl);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
}

.writing-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-4);
  flex-wrap: wrap;
  padding-bottom: var(--space-4);
  border-bottom: 1px solid var(--line-soft);
}
.writing-title-wrap {
  display: flex;
  align-items: center;
  gap: var(--space-4);
  flex-wrap: wrap;
}
.day-writing h3 {
  margin: 0;
  color: var(--ink);
  font-size: var(--text-xl);
  font-weight: 700;
  letter-spacing: -.025em;
}

.polish-switch {
  display: inline-flex;
  gap: 2px;
  padding: 3px;
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-pill);
  background: var(--surface-3);
}
.polish-switch button {
  height: 28px;
  padding: 0 var(--space-3);
  border: 0;
  border-radius: var(--radius-pill);
  background: transparent;
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 600;
}
.polish-switch button[aria-pressed='true'] {
  background: var(--surface);
  color: var(--ink);
  box-shadow: var(--shadow-xs);
}

.writing-tools {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  flex-wrap: wrap;
}
.polish-btn,
.export-btn {
  height: 34px;
  padding: 0 var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-pill);
  background: var(--bg);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 600;
}
.polish-btn:hover:not(:disabled),
.export-btn:hover:not(:disabled) {
  border-color: var(--accent-line);
  background: var(--accent-soft);
  color: var(--accent-ink);
}

.status-strip,
.alert-strip {
  margin: var(--space-3) 0 0;
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  font-size: var(--text-xs);
}
.status-strip { background: var(--bg); color: var(--ink-2); border: 1px solid var(--line-soft); }
.alert-strip { background: var(--danger-bg); color: var(--danger); border: 1px solid var(--danger-line); }
.polish-note { margin: var(--space-3) 0 0; color: var(--ink-4); font-size: var(--text-xs); }
.quiet-state { margin: var(--space-5) 0 var(--space-2); color: var(--ink-3); font-size: var(--text-sm); }

.writing-entry {
  min-width: 0;
}
.entry-longform {
  margin-top: var(--space-4);
  padding: var(--space-5) var(--space-6);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-lg);
  background: var(--brand-paper);
}
.entry-moment {
  margin-top: var(--space-3);
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--line-soft);
  border-left: 2px solid var(--line-strong);
  border-radius: var(--radius-md);
  background: var(--surface-2);
}

.writing-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
  margin-bottom: var(--space-3);
}
.entry-moment .writing-meta {
  margin-bottom: var(--space-2);
}
.meta-lead {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  flex-wrap: wrap;
}
.entry-form-pill {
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
}
.entry-form-pill.is-longform {
  border-color: var(--signal-line);
  background: var(--signal-soft);
  color: var(--signal-ink);
}
.entry-form-pill.is-source {
  border-color: var(--tone-slate-line);
  background: var(--tone-slate-soft);
  color: var(--tone-slate);
}
.moment-time-badge {
  display: inline-flex;
  align-items: center;
  padding: 2px var(--space-2);
  border-radius: var(--radius-xs);
  background: var(--accent-soft);
  color: var(--accent-ink);
  font-size: var(--text-xs);
  font-weight: 650;
  font-variant-numeric: tabular-nums;
  line-height: var(--leading-tight);
}
.entry-title {
  margin: 0 0 var(--space-3);
  color: var(--ink);
  font-size: var(--text-xl);
  font-weight: 700;
  letter-spacing: -.025em;
  line-height: var(--leading-tight);
}
.entry-moment .writing-prose {
  font-size: var(--text-md);
  line-height: var(--leading-ui);
}
.meta-stamp {
  color: var(--ink-4);
  font-size: var(--text-xs);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.meta-actions {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.meta-btn {
  height: 28px;
  padding: 0 var(--space-3);
  border: 1px solid transparent;
  border-radius: var(--radius-pill);
  background: transparent;
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 600;
}
.meta-btn:hover:not(:disabled) {
  border-color: var(--line-soft);
  background: var(--bg);
  color: var(--ink);
}
.meta-btn.highlight { color: var(--accent-ink); }
.meta-btn.highlight[aria-expanded='true'] {
  border-color: var(--accent-line);
  background: var(--accent-soft);
  color: var(--accent-ink);
}

.writing-prose {
  max-width: 72ch;
}

.writing-actions-summary {
  display: grid;
  gap: var(--space-2);
  margin-top: var(--space-4);
  padding: var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface-2);
  color: var(--ink-2);
  font-size: var(--text-xs);
}
.action-chips-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.action-chip {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
  padding: var(--space-1) var(--space-2);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-pill);
  background: var(--surface);
  color: var(--ink-2);
  font-size: var(--text-xs);
  line-height: var(--leading-tight);
}
.action-chip-running {
  border-color: var(--accent-line);
  background: var(--accent-soft);
  color: var(--accent-ink);
}
.action-chip-pending {
  border-color: var(--warning-line);
  background: var(--warning-bg);
  color: var(--warning);
}
.action-chip-done {
  border-color: var(--success-line);
  background: var(--success-bg);
  color: var(--success);
}
.action-chip-project {
  border-color: var(--signal-line);
  background: var(--signal-soft);
  color: var(--signal-ink);
}
.chip-dot {
  width: 6px;
  height: 6px;
  border-radius: var(--radius-pill);
  background: var(--accent);
}
.action-confirm-btn {
  margin-left: auto;
  min-height: 28px;
  padding: 0 var(--space-3);
  border: 1px solid var(--accent-line);
  border-radius: var(--radius-pill);
  background: var(--accent-soft);
  color: var(--accent-ink);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
}
.action-confirm-btn:hover {
  background: var(--accent);
  border-color: var(--accent);
  color: var(--on-accent);
}
.project-suggestion-row {
  display: grid;
  gap: var(--space-2);
}
.project-suggestion-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
}

.inline-action {
  padding: 4px var(--space-2);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-pill);
  background: var(--surface);
  color: var(--accent-ink);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
}
.inline-action:hover:not(:disabled) {
  border-color: var(--accent-line);
  background: var(--accent-soft);
}

.writing-understanding { margin-top: var(--space-4); }

@media (max-width: 680px) {
  .day-writing { padding: var(--space-4); border-radius: var(--radius-lg); }
  .entry-longform { padding: var(--space-4); }
}
</style>
