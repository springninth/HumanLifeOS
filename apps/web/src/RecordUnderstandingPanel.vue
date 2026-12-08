<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ApiError, request } from './api'
import { recoveryForError, recoveryNextAction, needsPersistentStatusCheck, type AiRecovery } from './ai-recovery'
import { objectHash, dayHash, financeHash, validObjectId } from './route'
import { memoryEvolutionResult, memoryObservationRangeLabel } from './memory-evolution'
import { associationOriginLabel } from './association-origin'
import AssociationCorrection from './AssociationCorrection.vue'
import AssociationTargetPreview from './AssociationTargetPreview.vue'
import ProjectAssociationPicker from './ProjectAssociationPicker.vue'
import PlannedTaskDraft from './PlannedTaskDraft.vue'
import EvidenceReaderPanel from './EvidenceReaderPanel.vue'
import RecordHistoryContextSources from './RecordHistoryContextSources.vue'
import type { EvidenceItem } from './knowledge-access'
import { observationContextView } from './record-observation-context'
import { historyContextView } from './record-history-context'
import { automaticProgressText, automaticEffectLabel, memoryNeedsManualDecision } from './automatic-memory-policy'
import { associationTargetLabel, associationTargetDetails } from './record-associations'
import {
  understandingQuery,
  readUnderstanding,
  readUnderstandingPlan,
  readUnderstandingSettings,
  understandingMutation,
  understandingPath,
  type UnderstandingCandidate,
  type UnderstandingFrozen,
  type UnderstandingProposal,
  type UnderstandingSettings,
  type UnderstandingState,
  type UnderstandingPlan,
  type ObservationContext,
  type MemoryUnderstandingCandidate,
  type MemoryUnderstandingSelection,
  type AssociationUnderstandingCandidate,
  type AssociationUnderstandingSelection,
  type AssociationUnderstandingTarget,
  type UnderstandingChunkEvidence,
  type PlannedTaskInput,
  type PlannedTaskSelection,
} from './record-understanding'
import {
  plannedTaskValid,
  candidateCanConfirm,
  candidateDefaultSelected,
  candidateDisplayTitle,
  hasNewProposal,
  understandingTargetSummary,
  financeKindLabel,
  amountLabel,
  confirmationBundleComplete,
  memoryCandidateCanConfirm,
  memoryCandidateCanReplace,
  memoryKindLabel,
  understandingBatchAllows,
  understandingBatchValid,
  understandingEvidenceReady,
  associationCandidateCanConfirm,
} from './record-understanding-rules'

const props = defineProps<{
  sourceType: 'capture' | 'journal' | 'source'
  purpose?: 'record' | 'memory_history'
  jobId?: string
  memoryOnly?: boolean
  inline?: boolean
  autoShowResults?: boolean
  sourceId: string
  sourceRevision: number
  date: string
  sourceText?: string
  unsaved: boolean
  disabled?: boolean
}>()
const emit = defineEmits<{ changed: []; manualAdd: [] }>()

const historyOnly = computed(() => props.memoryOnly || props.purpose === 'memory_history')
const saved = computed(() => !!props.sourceId && props.sourceRevision > 0)
const expanded = ref(!!props.inline || new URLSearchParams(location.hash.split('?')[1] || '').get('understanding') === '1')
const loading = ref(false)
const sending = ref(false)
const confirming = ref(false)
const settingsSaving = ref(false)
const state = ref<UnderstandingState | null>(null)
const settings = ref<UnderstandingSettings | null>(null)

watch(
  () => props.autoShowResults,
  active => {
    if (active) expanded.value = true
  },
  { immediate: true },
)

const observationView = computed(() => observationContextView(state.value?.job?.observation_context, state.value?.chunks || []))
const historyView = computed(() => historyContextView(state.value?.job?.history_context, state.value?.chunks || []))
const openedObservation = ref<{ key: string; evidence: EvidenceItem } | null>(null)

function openObservation(item: ObservationContext['items'][number], key: string) {
  const reference = item.reference
  openedObservation.value = {
    key,
    evidence: {
      ...reference,
      reference,
      title: `${item.date} · ${reference.type === 'health_day' ? '健康日摘要' : '电脑前台观测'}`,
      excerpt: item.excerpt,
      date: item.date,
      date_basis: 'source_date',
      available: true,
      evidence_class: 'structured_fact',
      source_review_state: 'unknown',
    },
  }
}

watch(
  () => state.value?.job?.id,
  () => {
    openedObservation.value = null
  },
)

const plan = ref<UnderstandingPlan | null>(null)
const planLoading = ref(false)
const planError = ref('')
const callBudget = ref<'2' | 'all'>('2')
const longRecord = computed(() => plan.value?.mode !== 'legacy' && (plan.value?.mode === 'chunked' || state.value?.job?.schema_version === 3))
const automatedMemory = computed(() => state.value?.job?.automatic_memory?.enabled === true && state.value.job.automatic_memory.state !== 'disabled')
const progress = computed(() => state.value?.job?.progress)
const continuation = computed(() => longRecord.value && !!state.value?.job?.continuable && !stale.value)
const evidenceReady = (item: UnderstandingCandidate | MemoryUnderstandingCandidate | AssociationUnderstandingCandidate) =>
  understandingEvidenceReady(state.value, item)

const provider = ref<{ connected: boolean; reason: string } | null>(null)
const stateReadReady = ref(false)
const statusCheckRequired = ref(false)
const errorRecovery = ref<AiRecovery | null>(null)
const error = ref('')
const settingsError = ref('')
const notice = ref('')
const selected = ref<string[]>([])
const factAlternatives = ref<Record<string, Partial<UnderstandingProposal>>>({})
const edits = ref<Record<string, UnderstandingProposal>>({})
const expandedEdits = ref<string[]>([])
const frozen = ref<UnderstandingFrozen | null>(null)
const taskSelected = ref<string[]>([])
const taskDrafts = ref<Record<string, PlannedTaskInput>>({})
const compareMemories = ref(false)
const memoryReplaced = ref<string[]>([])
const memorySelected = ref<string[]>([])
const memoryRejected = ref<string[]>([])
const memoryEdits = ref<Record<string, string>>({})
const memoryExpandedEdits = ref<string[]>([])
const associationSelected = ref<string[]>([])
const associationRejected = ref<string[]>([])

type ProjectChoice = { mode: 'existing' | 'new'; title: string; project_id?: string; project_version?: string }
type ManualProjectRequest = {
  key: string
  body: {
    source_revision: number
    job_id: string
    quote_start: number
    quote_end: number
    quote: string
    title: string
    mode?: 'existing' | 'new'
    project_id?: string
    project_version?: string
  }
}

const projectTitles = ref<Record<string, string>>({})
const projectPending = ref<ManualProjectRequest | null>(null)
const projectBusy = ref(false)
const projectMessage = ref('')
const projectMessageId = ref('')
const projectPendingKey = () => `djlife:manual-project:${props.sourceType}:${props.sourceId}:${props.sourceRevision}`
const manualQuote = ref('')
const manualSpan = computed(() => {
  const text = props.sourceText || ''
  const quote = manualQuote.value
  const start = text.indexOf(quote)
  return quote && start >= 0 && text.indexOf(quote, start + 1) < 0
    ? { id: 'manual', quote, quote_start: start, quote_end: start + quote.length }
    : null
})

async function attachProject(item: Pick<UnderstandingCandidate, 'id' | 'quote' | 'quote_start' | 'quote_end'>, choice?: ProjectChoice) {
  if (projectBusy.value || !currentSuccess.value || props.sourceType === 'source' || props.unsaved || props.disabled || stale.value || !!frozen.value) return
  const current = generation
  projectBusy.value = true
  projectMessageId.value = item.id
  projectMessage.value = ''
  try {
    if (!projectPending.value) {
      const title = (choice?.title || projectTitles.value[item.id] || '').trim()
      const job = state.value?.job
      if (!title || !job || item.quote_start == null || item.quote_end == null) return
      if (choice?.mode === 'existing' && (!choice.project_id || !choice.project_version)) return
      const body: ManualProjectRequest['body'] = {
        source_revision: props.sourceRevision,
        job_id: job.id,
        quote_start: item.quote_start,
        quote_end: item.quote_end,
        quote: item.quote,
        title,
        ...(choice ? { mode: choice.mode } : {}),
        ...(choice?.mode === 'existing' ? { project_id: choice.project_id, project_version: choice.project_version } : {}),
      }
      const pending = { key: crypto.randomUUID(), body }
      sessionStorage.setItem(projectPendingKey(), JSON.stringify(pending))
      projectPending.value = pending
    }
    const pending = projectPending.value!
    if (pending.body.quote_start !== item.quote_start || pending.body.quote_end !== item.quote_end) {
      projectMessage.value = '存在另一条待核对的项目关联请求，请先完成或刷新。'
      return
    }
    const result = await understandingMutation<{ created: boolean; project?: { id: string; title: string } }>(
      understandingPath(props.sourceType, props.sourceId) + '/project-association',
      pending.body,
      pending.key,
    )
    if (!alive || generation !== current) return
    if (pending.body.mode === 'existing' && (result.created || result.project?.id !== pending.body.project_id)) {
      throw new Error('项目关联回执与所选项目不一致，请按原请求复核。')
    }
    if (pending.body.mode === 'new' && !result.created) {
      throw new Error('新建项目回执不一致，请按原请求复核。')
    }
    try {
      sessionStorage.removeItem(projectPendingKey())
    } catch {
      /* ignore */
    }
    projectPending.value = null
    projectMessage.value = result.created ? '已新建项目并关联原文。' : '已关联已有项目。'
    await load(true)
    emit('changed')
  } catch (cause) {
    if (!alive || generation !== current) return
    if (cause instanceof ApiError && cause.status >= 400 && cause.status < 500 && cause.status !== 429) {
      try {
        sessionStorage.removeItem(projectPendingKey())
      } catch {
        /* ignore */
      }
      projectPending.value = null
    }
    projectMessage.value = (cause as Error).message
  } finally {
    if (alive && generation === current) projectBusy.value = false
  }
}

const correctionBusy = ref<string[]>([])
function correctionActivity(id: string, busy: boolean) {
  correctionBusy.value = busy ? [...new Set([...correctionBusy.value, id])] : correctionBusy.value.filter(value => value !== id)
}
function clearAssociationChoice(id: string) {
  associationSelected.value = associationSelected.value.filter(value => value !== id)
  associationRejected.value = associationRejected.value.filter(value => value !== id)
}
function associationChanged() {
  void load()
  emit('changed')
}

let generation = 0
let poll: ReturnType<typeof setTimeout> | null = null
let alive = true

const inProgress = computed(() => ['queued', 'running'].includes(state.value?.job?.status || ''))
const stale = computed(
  () =>
    !!state.value?.job &&
    (state.value.job.source_revision !== props.sourceRevision || state.value.job.status === 'stale' || state.value.source.revision !== props.sourceRevision),
)
const currentSuccess = computed(() => state.value?.job?.status === 'succeeded' && !stale.value)
const candidates = computed(() => (historyOnly.value ? [] : state.value?.candidates || []))
const selectedCandidates = computed(() =>
  candidates.value.filter(item => selected.value.includes(item.id) && evidenceReady(item) && recordCanConfirm(item, edits.value[item.id] || item.proposal)),
)
const memoryCandidates = computed(() => state.value?.memory_candidates || [])
const filteredMemoryCandidates = computed(() =>
  reviewPendingOnly.value && !historyOnly.value ? memoryCandidates.value.filter(item => item.status === 'pending') : memoryCandidates.value,
)
const memoryClaim = (item: MemoryUnderstandingCandidate) => memoryEdits.value[item.id] ?? item.claim
const memoryReceipt = (item: MemoryUnderstandingCandidate) => state.value?.memory_receipts?.find(receipt => receipt.candidate_id === item.id)

function memoryFocusHref(item:MemoryUnderstandingCandidate) {
  const receipt = memoryReceipt(item)
  if (item.status !== 'accepted' || receipt?.status!=='accepted' || !receipt.target?.available || !validObjectId(receipt.target.id)) return ''
  return '#memory?focus=' + receipt.target.id
}

const acceptedObservation = (item: MemoryUnderstandingCandidate) =>
  memoryObservationRangeLabel(item.automation || {}) || memoryObservationRangeLabel(memoryReceipt(item)?.replacement?.new_memory || {})

function memoryIntent(item: MemoryUnderstandingCandidate) {
  return memoryClaim(item).trim() === item.claim.trim() ? item.confirmation_effect : undefined
}

function existingMemoryTitle(item: MemoryUnderstandingCandidate) {
  if (item.existing_memory?.status === 'retired') return '同句记忆已归档'
  return memoryIntent(item) === 'add_evidence'
    ? '已有相同认识，可补充本段依据'
    : memoryIntent(item) === 'reuse_evidence'
      ? '该依据已保留'
      : '已有相同认识'
}

function existingMemoryHint(item: MemoryUnderstandingCandidate) {
  if (item.existing_memory?.status === 'retired') return '确认后将新建一条记忆，旧条目保持归档。'
  if (memoryClaim(item).trim() !== item.claim.trim()) return '已修改句子，确认后按新句创建或核对。'
  if (memoryIntent(item) === 'add_evidence') return '确认后把本段补充为依据，保留原句与旧来源。'
  if (memoryIntent(item) === 'reuse_evidence') return '确认后核对已有依据，不重复新增。'
  const primary = item.existing_memory?.primary_source_review_state || item.existing_memory?.source_review_state
  return primary && primary !== 'current' ? '原依据需复核。' : '确认后将复用已有记忆。'
}

function memoryAcceptedText(item: MemoryUnderstandingCandidate) {
  const receipt = memoryReceipt(item)
  const evolution = memoryEvolutionResult(item.automation?.effect)
  if (evolution) return evolution
  if (receipt?.confirmation_effect === 'replace_memory') return '已更新为新认识，旧句已归档保留。'
  if (receipt?.confirmation_effect === 'add_evidence' && receipt.evidence_added === true) return '已将本段补充为依据。'
  if (receipt?.confirmation_effect === 'reuse_evidence' && receipt.evidence_added === false) return '已有依据已核对保留。'
  if (receipt?.confirmation_effect === 'legacy_reused' || receipt?.created === false) return '已复用已有记忆。'
  return item.automation?.effect ? automaticEffectLabel(item.automation) : '已记入长期记忆。'
}

function memoryResultSummary(result: UnderstandingState, selections: MemoryUnderstandingSelection[]) {
  const ids = new Set(selections.filter(item => item.action !== 'reject').map(item => item.candidate_id))
  const receipts = (result.memory_receipts || []).filter(item => ids.has(item.candidate_id))
  const added = receipts.filter(item => item.confirmation_effect === 'add_evidence' && item.evidence_added === true).length
  const reused = receipts.filter(item => item.confirmation_effect === 'reuse_evidence' && item.evidence_added === false).length
  const replaced = receipts.filter(item => item.confirmation_effect === 'replace_memory').length
  const created = receipts.filter(item => item.created && item.confirmation_effect !== 'replace_memory').length
  const legacy = receipts.length - added - reused - created - replaced
  return [
    replaced ? `更新 ${replaced} 句认识` : '',
    created ? `记住 ${created} 句新记忆` : '',
    added ? `补充 ${added} 份依据` : '',
    reused ? `核对 ${reused} 份依据` : '',
    legacy ? `复用 ${legacy} 句已有认识` : '',
  ].filter(Boolean)
}

const memorySelections = computed<MemoryUnderstandingSelection[]>(() =>
  memoryCandidates.value
    .filter(item => memoryNeedsManualDecision(item) && evidenceReady(item))
    .flatMap<MemoryUnderstandingSelection>(item =>
      memoryRejected.value.includes(item.id)
        ? [{ candidate_id: item.id, revision: item.revision, action: 'reject' as const }]
        : memoryReplaced.value.includes(item.id) && memoryCandidateCanReplace(item, memoryClaim(item))
          ? [
              {
                candidate_id: item.id,
                revision: item.revision,
                action: 'replace' as const,
                expected_replaced_memory_revision: Number(item.change_proposal!.replaces.version),
                claim: memoryClaim(item).trim(),
              },
            ]
          : memorySelected.value.includes(item.id) && memoryCandidateCanConfirm(item, memoryClaim(item))
            ? [
                {
                  candidate_id: item.id,
                  revision: item.revision,
                  action: 'accept' as const,
                  ...(memoryEdits.value[item.id] !== undefined ? { claim: memoryClaim(item).trim() } : {}),
                },
              ]
            : [],
    ),
)

const associationCandidates = computed(() => (historyOnly.value ? [] : state.value?.association_candidates || []))
const associationSelections = computed<AssociationUnderstandingSelection[]>(() =>
  associationCandidates.value
    .filter(item => item.status === 'pending' && evidenceReady(item))
    .flatMap<AssociationUnderstandingSelection>(item =>
      associationRejected.value.includes(item.id)
        ? [{ candidate_id: item.id, revision: item.revision, action: 'reject' }]
        : associationSelected.value.includes(item.id) && associationCandidateCanConfirm(item)
          ? [{ candidate_id: item.id, revision: item.revision, action: 'accept' }]
          : [],
    ),
)

const taskSelections = computed<PlannedTaskSelection[]>(() =>
  candidates.value
    .filter(item => taskSelected.value.includes(item.id) && item.status === 'pending' && item.classification === 'planned' && item.task_conversion?.available && evidenceReady(item))
    .map(item => ({ candidate_id: item.id, revision: item.revision, task: taskDrafts.value[item.id] }))
    .filter(item => !!item.task),
)

const taskConflicts = computed(() =>
  taskSelections.value.filter(selection => {
    const candidate = candidates.value.find(item => item.id === selection.candidate_id)!
    return (
      selected.value.includes(candidate.id) ||
      !!candidate.task_conversion?.existing_tasks.length ||
      associationCandidates.value.some(item => item.target.type === 'task' && overlaps(candidate, item) && (item.status === 'accepted' || associationSelected.value.includes(item.id)))
    )
  }),
)

const invalidTasks = computed(() => taskSelections.value.some(item => !plannedTaskValid(item.task)))
const pendingTaskReference = (candidate: UnderstandingCandidate) =>
  associationCandidates.value.some(item => item.target.type === 'task' && item.status === 'pending' && overlaps(candidate, item))
const taskConflict = (candidate: UnderstandingCandidate) =>
  !!candidate.task_conversion?.existing_tasks.length ||
  associationCandidates.value.some(item => item.target.type === 'task' && overlaps(candidate, item) && (item.status === 'accepted' || associationSelected.value.includes(item.id)))

function toggleTask(item: UnderstandingCandidate, checked: boolean) {
  if (!checked) {
    taskSelected.value = taskSelected.value.filter(id => id !== item.id)
    return
  }
  if (
    frozen.value ||
    stale.value ||
    confirming.value ||
    !evidenceReady(item) ||
    !item.task_conversion?.available ||
    taskConflict(item) ||
    !batchAllows('record') ||
    !taskDrafts.value[item.id] ||
    !plannedTaskValid(taskDrafts.value[item.id])
  ) {
    return
  }
  selected.value = selected.value.filter(id => id !== item.id)
  skippedCandidates.value = skippedCandidates.value.filter(id => id !== item.id)
  taskSelected.value = [...taskSelected.value, item.id]
}

const taskHref = (id: string) => objectHash('task', id, location.hash)
const taskDateHref = (item: UnderstandingCandidate) => {
  const date = taskReceipt(item)?.target.item?.planned_date
  return typeof date === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(date) ? dayHash(date, 'detail', 'all') : undefined
}
const taskReceipt = (item: UnderstandingCandidate) => state.value?.task_receipts?.find(receipt => receipt.candidate_id === item.id)

type ReviewFilter = 'all' | 'task' | 'project' | 'finance' | 'collection' | 'event' | 'memory'
type ReviewCategory = Exclude<ReviewFilter, 'all' | 'memory'>
type ReviewBucket = { id: ReviewCategory; label: string; candidates: UnderstandingCandidate[]; associations: AssociationUnderstandingCandidate[] }

const reviewFilter = ref<ReviewFilter>('all')
const reviewPendingOnly = ref(false)

const baseReviewGroups: { id: ReviewFilter; label: string }[] = [
  { id: 'all', label: '全部' },
  { id: 'task', label: '待办' },
  { id: 'project', label: '项目' },
  { id: 'finance', label: '账单' },
  { id: 'collection', label: '物品' },
  { id: 'event', label: '事件' },
]

const visibleReviewGroups = computed(() =>
  memoryCandidates.value.length ? [...baseReviewGroups, { id: 'memory' as ReviewFilter, label: '记忆' }] : baseReviewGroups,
)

function candidateGroup(item: UnderstandingCandidate): ReviewCategory[] {
  const result: ReviewCategory[] = []
  const current = proposal(item)
  const original = item.proposal
  if (item.classification === 'planned' && item.task_conversion) result.push('task')
  if (original.project_suggestion || current.project_suggestion) result.push('project')
  if (original.finance || current.finance) result.push('finance')
  if (original.collection || current.collection) result.push('collection')
  if (original.event || current.event) result.push('event')
  return result.length ? result : ['event']
}

function associationGroup(item: AssociationUnderstandingCandidate): ReviewCategory {
  if (item.target.type.startsWith('finance_')) return 'finance'
  return item.target.type === 'project' || item.target.type === 'task' || item.target.type === 'collection' ? item.target.type : 'event'
}

const reviewCounts = computed<Record<ReviewFilter, number>>(() => {
  const counts: Record<ReviewFilter, number> = { all: 0, task: 0, project: 0, finance: 0, collection: 0, event: 0, memory: 0 }
  for (const item of candidates.value) {
    counts.all++
    for (const type of candidateGroup(item)) counts[type]++
  }
  for (const item of associationCandidates.value) {
    counts.all++
    counts[associationGroup(item)]++
  }
  counts.memory = memoryCandidates.value.length
  counts.all += counts.memory
  return counts
})

const reviewBuckets = computed<ReviewBucket[]>(() => {
  if (reviewFilter.value === 'memory') return []
  return baseReviewGroups
    .filter((group): group is { id: ReviewCategory; label: string } => group.id !== 'all')
    .flatMap(group => {
      const members = candidates.value
        .filter(
          item =>
            (!reviewPendingOnly.value || item.status === 'pending') &&
            (reviewFilter.value === 'all' ? candidateGroup(item)[0] === group.id : reviewFilter.value === group.id && candidateGroup(item).includes(group.id)),
        )
        .sort((a, b) => Number(a.status !== 'pending') - Number(b.status !== 'pending'))
      const links = associationCandidates.value
        .filter(
          item =>
            (!reviewPendingOnly.value || item.status === 'pending') &&
            associationGroup(item) === group.id &&
            (reviewFilter.value === 'all' || reviewFilter.value === group.id),
        )
        .sort((a, b) => Number(a.status !== 'pending') - Number(b.status !== 'pending'))
      return members.length || links.length ? [{ id: group.id, label: group.label, candidates: members, associations: links }] : []
    })
})

const collapsedReviewBuckets = ref<ReviewCategory[]>([])
const skippedCandidates = ref<string[]>([])

function toggleSkipCandidate(item: UnderstandingCandidate) {
  if (frozen.value || confirming.value || item.status !== 'pending') return
  if (skippedCandidates.value.includes(item.id)) {
    skippedCandidates.value = skippedCandidates.value.filter(id => id !== item.id)
    return
  }
  skippedCandidates.value = [...skippedCandidates.value, item.id]
  selected.value = selected.value.filter(id => id !== item.id)
  taskSelected.value = taskSelected.value.filter(id => id !== item.id)
}

function toggleReviewBucket(id: ReviewCategory) {
  collapsedReviewBuckets.value = collapsedReviewBuckets.value.includes(id)
    ? collapsedReviewBuckets.value.filter(value => value !== id)
    : [...collapsedReviewBuckets.value, id]
}

function bucketSelectedCount(bucket: ReviewBucket) {
  return (
    bucket.candidates.filter(item => selected.value.includes(item.id) || taskSelected.value.includes(item.id)).length +
    bucket.associations.filter(item => associationSelected.value.includes(item.id) || associationRejected.value.includes(item.id)).length
  )
}

const expandedProjects = ref<string[]>([])
function toggleProjectEditor(item: UnderstandingCandidate) {
  const id = item.id
  expandedProjects.value = expandedProjects.value.includes(id) ? [] : [id]
}

const selectedTotal = computed(
  () => selectedCandidates.value.length + taskSelections.value.length + memorySelections.value.length + associationSelections.value.length,
)
const batchAllows = (kind: 'record' | 'memory' | 'association') =>
  understandingBatchAllows(kind, selectedCandidates.value.length + taskSelections.value.length, memorySelections.value.length, associationSelections.value.length)

const remainingPending = computed(
  () =>
    candidates.value.filter(
      item => item.status === 'pending' && ((item.classification === 'occurred' && hasNewProposal(item.proposal)) || (item.classification === 'planned' && item.task_conversion?.available)),
    ).length +
    memoryCandidates.value.filter(item => item.status === 'pending').length +
    associationCandidates.value.filter(item => item.status === 'pending').length,
)

const totalCandidateItems = computed(() => candidates.value.length + associationCandidates.value.length + memoryCandidates.value.length)

const headerStatus = computed<{ tone: 'idle' | 'running' | 'pending' | 'done' | 'error'; text: string }>(() => {
  if (!saved.value) return { tone: 'idle', text: '保存正文后可开始识别' }
  if (props.unsaved) return { tone: 'pending', text: '正文有未保存修改' }
  if (inProgress.value) {
    return {
      tone: 'running',
      text: longRecord.value && plan.value ? `识别中（已处理 ${progress.value?.succeeded_chunks || 0} / ${plan.value.chunk_count} 段）…` : '识别中…',
    }
  }
  if (stale.value) return { tone: 'pending', text: '正文已更新，可重新识别' }
  if (state.value?.job?.status === 'succeeded') {
    if (remainingPending.value > 0) return { tone: 'pending', text: `待确认 ${remainingPending.value} 项` }
    if (totalCandidateItems.value > 0) return { tone: 'done', text: '已全部处理' }
    return { tone: 'done', text: '已保存，暂无可登记项' }
  }
  if (state.value?.job?.lease_state === 'expired') return { tone: 'error', text: '识别状态未按时更新' }
  if (state.value?.job?.recovery || state.value?.job?.status === 'failed' || state.value?.job?.status === 'blocked') {
    return { tone: 'error', text: '识别未完成，可重试' }
  }
  if (loading.value && !state.value) return { tone: 'running', text: '读取识别状态…' }
  return { tone: 'idle', text: '已保存，可开始识别' }
})

const hasMetadataDrawer = computed(
  () =>
    !!state.value?.job ||
    (longRecord.value && !!plan.value) ||
    (!historyOnly.value && !automatedMemory.value && !currentSuccess.value) ||
    (!props.inline && !historyOnly.value),
)

watch(
  edits,
  () => {
    selected.value = selected.value.filter(id => {
      const item = candidates.value.find(item => item.id === id)
      return !!item && evidenceReady(item) && recordCanConfirm(item, edits.value[id] || item.proposal)
    })
  },
  { deep: true },
)

watch(
  memoryEdits,
  () => {
    memoryReplaced.value = memoryReplaced.value.filter(id => {
      const item = memoryCandidates.value.find(item => item.id === id)
      return !!item && memoryCandidateCanReplace(item, memoryClaim(item))
    })
    memorySelected.value = memorySelected.value.filter(id => {
      const item = memoryCandidates.value.find(item => item.id === id)
      return !!item && memoryCandidateCanConfirm(item, memoryClaim(item))
    })
  },
  { deep: true },
)

const legacyMemoryResult = computed(() => state.value?.job?.status === 'succeeded' && (state.value.job.schema_version === 1 || state.value.job.memory_supported === false))
const canRequest = computed(
  () =>
    !historyOnly.value &&
    saved.value &&
    !props.unsaved &&
    !props.disabled &&
    !sending.value &&
    !confirming.value &&
    !inProgress.value &&
    !loading.value &&
    stateReadReady.value &&
    (!state.value || state.value.source.revision === props.sourceRevision) &&
    !statusCheckRequired.value &&
    !!plan.value &&
    !planLoading.value,
)
const recoveryBlocked = computed(
  () =>
    errorRecovery.value?.category === 'source_changed' ||
    (!stale.value && !!state.value?.job?.recovery && (!state.value.job.recovery.retryable || !state.value.job.recovery.same_source_revision_allowed || state.value.job.can_retry === false)),
)
const shownRecovery = computed(() => errorRecovery.value || state.value?.job?.recovery)

const frozenKey = () =>
  `djlife:understanding-confirm:${props.sourceType}:${props.sourceId}:${props.sourceRevision}${historyOnly.value ? ':' + (props.purpose || 'record') + ':' + (props.jobId || 'current') : ''}`

function clearPoll() {
  if (poll) clearTimeout(poll)
  poll = null
}

function removeFrozen() {
  frozen.value = null
  try {
    localStorage.removeItem(frozenKey())
  } catch {
    notice.value = '已确认；浏览器旧请求未清理，重新打开时请核对结果。'
  }
}

function initializeCandidates() {
  if (frozen.value) {
    taskSelected.value = (frozen.value.body.task_selections || []).map(item => item.candidate_id)
    taskDrafts.value = Object.fromEntries((frozen.value.body.task_selections || []).map(item => [item.candidate_id, item.task]))
  }
  selected.value = frozen.value
    ? frozen.value.body.selections.map(item => item.candidate_id)
    : longRecord.value
      ? []
      : candidates.value
          .filter(
            item =>
              candidateDefaultSelected(item) &&
              !skippedCandidates.value.includes(item.id) &&
              !associationCandidates.value.some(reference => reference.fact_slot && overlaps(item, reference) && !!item.proposal[reference.fact_slot]),
          )
          .slice(0, Math.max(0, 12 - taskSelected.value.length))
          .map(item => item.id)
  edits.value = Object.fromEntries((frozen.value?.body.selections || []).filter(item => item.proposal).map(item => [item.candidate_id, item.proposal!]))
  associationSelected.value = (frozen.value?.body.association_selections || []).filter(item => item.action === 'accept').map(item => item.candidate_id)
  associationRejected.value = (frozen.value?.body.association_selections || []).filter(item => item.action === 'reject').map(item => item.candidate_id)
  memorySelected.value = (frozen.value?.body.memory_selections || []).filter(item => item.action === 'accept').map(item => item.candidate_id)
  memoryReplaced.value = (frozen.value?.body.memory_selections || []).filter(item => item.action === 'replace').map(item => item.candidate_id)
  memoryRejected.value = (frozen.value?.body.memory_selections || []).filter(item => item.action === 'reject').map(item => item.candidate_id)
  memoryEdits.value = Object.fromEntries(
    (frozen.value?.body.memory_selections || []).filter(item => item.claim !== undefined).map(item => [item.candidate_id, item.claim!]),
  )
}

async function loadPlan() {
  if (!saved.value || historyOnly.value) return
  const current = generation
  planLoading.value = true
  planError.value = ''
  try {
    const result = await readUnderstandingPlan(props.sourceType, props.sourceId, props.sourceRevision)
    if (!alive || current !== generation) return
    if (result.source_revision !== props.sourceRevision) throw new Error('分段计划对应旧版本，请重新读取。')
    plan.value = result
    if (result.mode === 'chunked' && !frozen.value) selected.value = []
  } catch (cause) {
    if (alive && current === generation) planError.value = (cause as Error).message
  } finally {
    if (alive && current === generation) planLoading.value = false
  }
}

type Comparison = NonNullable<UnderstandingState['job']>['memory_comparison']
function comparisonLabel(value: Comparison, perChunk = false) {
  if (value?.omitted_for_budget === true) return '上下文预算不足，未向模型发送记忆对照'
  if (!value || value.state === 'not_compared') return '未比较已有认识'
  if (value.state === 'not_requested') return '未授权比较已有认识'
  const progressText = value.performed
    ? `模型已对照 ${value.items_count} ${perChunk ? '份白名单认识' : '次白名单引用'}`
    : value.state === 'pending'
      ? '已授权，等待比较'
      : '已准备比较材料'
  const retrieval = value.retrieval
  if (!retrieval) return progressText + (value.selection === 'bounded_lexical_active_current' ? '（有限词面召回）' : '')
  const method =
    retrieval.effective_match === 'hybrid'
      ? '本机综合召回' + (retrieval.lexical_supplement ? '（含词面补召回）' : '')
      : retrieval.effective_match === 'bounded_lexical'
        ? '词面召回'
        : retrieval.effective_match === 'mixed'
          ? '混合召回'
          : '未完成记忆召回'
  const issue =
    retrieval.state === 'disabled'
      ? '本机索引未开启'
      : retrieval.state === 'unavailable'
        ? '本机索引或模型暂不可用'
        : retrieval.state === 'failed'
          ? '本机召回异常'
          : retrieval.reason === 'index_not_ready'
            ? '本机索引未就绪'
            : ''
  return [progressText, method, issue].filter(Boolean).join(' · ')
}

function comparisonNotes(value: Comparison) {
  if (!value) return ''
  const notes: string[] = []
  const retrieval = value.retrieval
  if (value.omitted_at_least > 0) notes.push(`至少 ${value.omitted_at_least} 份候选未进入白名单`)
  if (value.partial || retrieval?.state === 'partial') notes.push('召回覆盖有限')
  if (!retrieval) return notes.join('；')
  const coverage = retrieval.coverage
  if (coverage.indexed_records != null && coverage.eligible_records != null) {
    notes.push(`索引覆盖 ${coverage.indexed_records} / ${coverage.eligible_records} 份资料`)
  }
  if (value.model_context_chars != null) notes.push(`记忆上下文 ${value.model_context_chars} 字符`)
  return notes.join('；')
}

const chunkLabel = (status: string) =>
  ({ pending: '等待中', running: '理解中', succeeded: '已理解', failed: '未完成', stale: '已过期' } as Record<string, string>)[status] || status
const chunkEvidenceLabel = (index: number | null | undefined) => (index == null ? '' : `第 ${index + 1} 段`)

async function load(reset = false) {
  if (!saved.value) {
    state.value = null
    return
  }
  const current = generation
  loading.value = true
  error.value = ''
  try {
    const result = await readUnderstanding(props.sourceType, props.sourceId, props.purpose, props.jobId)
    if (!alive || current !== generation) return
    const changed = result.job?.id !== state.value?.job?.id || (result.job?.status === 'succeeded' && state.value?.job?.status !== 'succeeded')
    state.value = result
    stateReadReady.value = true
    statusCheckRequired.value = false
    errorRecovery.value = null
    if (
      frozen.value &&
      result.source.id === props.sourceId &&
      result.source.type === props.sourceType &&
      result.source.revision === frozen.value.body.source_revision &&
      confirmationBundleComplete(result, frozen.value.body)
    ) {
      removeFrozen()
      notice.value = '已核对上次确认回执。'
      emit('changed')
    }
    if (reset || changed) initializeCandidates()
    clearPoll()
    if (!document.hidden && ['queued', 'running'].includes(result.job?.status || '')) {
      poll = setTimeout(() => {
        if (alive && current === generation) void load()
      }, 1500)
    }
  } catch (cause) {
    if (alive && current === generation) {
      error.value = (cause as Error).message
      clearPoll()
    }
  } finally {
    if (alive && current === generation) loading.value = false
  }
}

async function loadSettings() {
  const results = await Promise.allSettled([readUnderstandingSettings(), request<{ connected: boolean; reason: string }>('/day-analyses/provider')])
  if (!alive) return
  if (results[0].status === 'fulfilled') {
    settings.value = results[0].value
    settingsError.value = ''
  } else {
    settingsError.value = (results[0].reason as Error).message
  }
  provider.value = results[1].status === 'fulfilled' ? results[1].value : { connected: false, reason: (results[1].reason as Error).message }
}

async function setAutomatic(event: Event) {
  const control = event.target as HTMLInputElement
  const enabled = control.checked
  if (!settings.value || settingsSaving.value) return
  control.checked = settings.value.auto_enabled
  settingsSaving.value = true
  settingsError.value = ''
  try {
    const result = await understandingMutation<UnderstandingSettings>('/record-understanding/settings', { auto_enabled: enabled }, crypto.randomUUID(), 'PUT')
    if (!alive) return
    settings.value = result
    notice.value = enabled ? '已开启保存后自动整理。' : '已关闭保存后自动整理。'
    void load()
  } catch (cause) {
    if (alive) settingsError.value = (cause as Error).message
  } finally {
    if (alive) settingsSaving.value = false
  }
}

async function generate() {
  if (!canRequest.value || recoveryBlocked.value || frozen.value) return
  if (state.value?.job?.status === 'succeeded' && !stale.value && !continuation.value) {
    expanded.value = true
    return
  }
  const current = generation
  sending.value = true
  error.value = ''
  errorRecovery.value = null
  notice.value = ''
  expanded.value = true
  try {
    const result = await understandingMutation<UnderstandingState>(
      understandingPath(props.sourceType, props.sourceId) + '/generate',
      {
        source_revision: props.sourceRevision,
        compare_memories: compareMemories.value,
        ...(longRecord.value ? { call_budget: callBudget.value === 'all' ? 'all' : 2 } : {}),
      },
      crypto.randomUUID(),
    )
    if (!alive || current !== generation) return
    state.value = result
    initializeCandidates()
    clearPoll()
    if (!document.hidden && ['queued', 'running'].includes(result.job?.status || '')) {
      poll = setTimeout(() => {
        if (alive && current === generation) void load()
      }, 1000)
    }
    notice.value = result.job?.status === 'succeeded' ? '识别完成。' : '已提交后台识别，可继续写作。'
  } catch (cause) {
    if (alive && current === generation) {
      error.value = (cause as Error).message
      errorRecovery.value = recoveryForError(cause)
      if (needsPersistentStatusCheck(cause)) statusCheckRequired.value = true
    }
  } finally {
    if (alive && current === generation) sending.value = false
  }
}

function toggleSelection(item: UnderstandingCandidate) {
  if (
    frozen.value ||
    !evidenceReady(item) ||
    !recordCanConfirm(item, edits.value[item.id] || item.proposal) ||
    (!selected.value.includes(item.id) && !batchAllows('record'))
  ) {
    return
  }
  const wasSelected = selected.value.includes(item.id)
  selected.value = wasSelected ? selected.value.filter(id => id !== item.id) : [...selected.value, item.id]
  if (!wasSelected) skippedCandidates.value = skippedCandidates.value.filter(id => id !== item.id)
}

function editCandidate(item: UnderstandingCandidate) {
  if (frozen.value) return
  if (!edits.value[item.id]) edits.value = { ...edits.value, [item.id]: JSON.parse(JSON.stringify(item.proposal)) }
  expandedEdits.value = expandedEdits.value.includes(item.id) ? expandedEdits.value.filter(id => id !== item.id) : [...expandedEdits.value, item.id]
}

function resetCandidateEdit(item: UnderstandingCandidate) {
  const next = { ...edits.value }
  delete next[item.id]
  edits.value = next
  expandedEdits.value = expandedEdits.value.filter(id => id !== item.id)
}

const proposal = (item: UnderstandingCandidate) => edits.value[item.id] || item.proposal

const candidateTitle = (item: UnderstandingCandidate) => {
  if (item.status === 'accepted') {
    const targets = state.value?.receipts.find(receipt => receipt.candidate_id === item.id)?.targets || []
    const named = targets.find(target => typeof target.item?.title === 'string' && target.item.title.trim())?.item?.title
    if (typeof named === 'string') return named
  }
  return candidateDisplayTitle(item, proposal(item))
}

function candidateBadge(item: UnderstandingCandidate) {
  const p = proposal(item)
  if (item.classification === 'planned' && item.task_conversion) return { label: '待办', tone: 'task' }
  if (p.finance) return { label: '账单', tone: 'finance' }
  if (p.collection) return { label: '物品', tone: 'collection' }
  if (p.project_suggestion) return { label: '项目', tone: 'project' }
  return { label: '事件', tone: 'event' }
}

const classificationLabel = (item: UnderstandingCandidate) =>
  ({ occurred: '已发生', planned: '计划', negated: '未发生', uncertain: '待判断' } as Record<string, string>)[item.classification] || item.classification

function candidateStatusText(item: UnderstandingCandidate) {
  if (taskReceipt(item)) return '已记为待办'
  if (skippedCandidates.value.includes(item.id)) return '已忽略'
  if (!hasNewProposal(proposal(item)) && item.existing_targets.length) return '已登记'
  if (item.status === 'accepted') return '已确认'
  if (item.status === 'pending' && item.classification === 'occurred') return '待处理'
  return classificationLabel(item)
}

function toggleReplacement(item: MemoryUnderstandingCandidate) {
  if (
    frozen.value ||
    stale.value ||
    !evidenceReady(item) ||
    !memoryCandidateCanReplace(item, memoryClaim(item)) ||
    (!memoryReplaced.value.includes(item.id) && !memorySelected.value.includes(item.id) && !memoryRejected.value.includes(item.id) && !batchAllows('memory'))
  ) {
    return
  }
  memoryReplaced.value = memoryReplaced.value.includes(item.id) ? memoryReplaced.value.filter(id => id !== item.id) : [...memoryReplaced.value, item.id]
  memorySelected.value = memorySelected.value.filter(id => id !== item.id)
  memoryRejected.value = memoryRejected.value.filter(id => id !== item.id)
}

function toggleMemory(item: MemoryUnderstandingCandidate) {
  if (
    frozen.value ||
    !evidenceReady(item) ||
    !memoryCandidateCanConfirm(item, memoryClaim(item)) ||
    (!memorySelected.value.includes(item.id) && !memoryRejected.value.includes(item.id) && !memoryReplaced.value.includes(item.id) && !batchAllows('memory'))
  ) {
    return
  }
  memorySelected.value = memorySelected.value.includes(item.id) ? memorySelected.value.filter(id => id !== item.id) : [...memorySelected.value, item.id]
  memoryRejected.value = memoryRejected.value.filter(id => id !== item.id)
  memoryReplaced.value = memoryReplaced.value.filter(id => id !== item.id)
}

function rejectMemory(item: MemoryUnderstandingCandidate) {
  if (
    frozen.value ||
    !evidenceReady(item) ||
    item.status !== 'pending' ||
    (!memorySelected.value.includes(item.id) && !memoryRejected.value.includes(item.id) && !memoryReplaced.value.includes(item.id) && !batchAllows('memory'))
  ) {
    return
  }
  memoryRejected.value = memoryRejected.value.includes(item.id) ? memoryRejected.value.filter(id => id !== item.id) : [...memoryRejected.value, item.id]
  memorySelected.value = memorySelected.value.filter(id => id !== item.id)
  memoryReplaced.value = memoryReplaced.value.filter(id => id !== item.id)
}

function editMemory(item: MemoryUnderstandingCandidate) {
  if (frozen.value) return
  if (memoryEdits.value[item.id] === undefined) memoryEdits.value = { ...memoryEdits.value, [item.id]: item.claim }
  memoryExpandedEdits.value = memoryExpandedEdits.value.includes(item.id)
    ? memoryExpandedEdits.value.filter(id => id !== item.id)
    : [...memoryExpandedEdits.value, item.id]
}

function recordCanConfirm(item: UnderstandingCandidate, current: UnderstandingProposal) {
  const paired = associationCandidates.value.some(
    reference =>
      reference.fact_slot &&
      reference.business_candidate_id === item.id &&
      reference.quote === item.quote &&
      reference.quote_start === item.quote_start &&
      reference.quote_end === item.quote_end &&
      !!current[reference.fact_slot],
  )
  return candidateCanConfirm(paired ? { ...item, confirmable: true } : item, current)
}

function pairedBusiness(reference: AssociationUnderstandingCandidate) {
  return candidates.value.find(
    item => item.id === reference.business_candidate_id && item.quote === reference.quote && item.quote_start === reference.quote_start && item.quote_end === reference.quote_end,
  )
}

function chooseNewFact(reference: AssociationUnderstandingCandidate) {
  if (frozen.value || confirming.value || stale.value || !evidenceReady(reference) || !reference.fact_slot) return
  if (reference.status === 'accepted') {
    error.value = '这段已有确认引用，请先取消引用，再选择另建。'
    return
  }
  const candidate = pairedBusiness(reference)
  if (!candidate || candidate.status !== 'pending' || candidate.classification !== 'occurred' || !evidenceReady(candidate)) {
    error.value = '没有可编辑的已发生业务建议。'
    return
  }
  const slot = reference.fact_slot
  const target = reference.target
  const current = JSON.parse(JSON.stringify(edits.value[candidate.id] || candidate.proposal)) as UnderstandingProposal
  const date = state.value?.source.date || null
  const cached = factAlternatives.value[candidate.id]?.[slot]
  if (cached) {
    Object.assign(current, { [slot]: JSON.parse(JSON.stringify(cached)) })
  } else if (slot === 'finance') {
    current.finance = current.finance
      ? { ...current.finance, event_date: date }
      : {
          event_date: date,
          title: target.title || reference.quote.slice(0, 80),
          kind: target.kind === 'own_transfer' ? 'transfer' : ['expense', 'income', 'refund', 'transfer'].includes(target.kind || '') ? target.kind! : 'expense',
          amount: target.amount ?? null,
          category: target.category || '',
          note: '',
        }
  } else {
    current.collection = current.collection
      ? { ...current.collection, occurred_on: date }
      : { title: target.title || reference.quote.slice(0, 80), kind: target.kind || 'other', notes: '', occurred_on: date }
  }
  edits.value = { ...edits.value, [candidate.id]: current }
  expandedEdits.value = [...new Set([...expandedEdits.value, candidate.id])]
  associationSelected.value = associationSelected.value.filter(id => {
    const other = associationCandidates.value.find(item => item.id === id)
    return !other || other.fact_slot !== slot || !overlaps(other, reference)
  })
  void nextTick(() => {
    const element = document.getElementById('understanding-business-' + candidate.id)
    element?.scrollIntoView({ block: 'center', behavior: 'smooth' })
    element?.querySelector<HTMLInputElement>('input:not([type=checkbox])')?.focus({ preventScroll: true })
  })
  notice.value = '已切换到新建草稿，请核对金额与日期后勾选。'
}

function overlaps(a: UnderstandingChunkEvidence, b: UnderstandingChunkEvidence) {
  return (
    Number.isInteger(a.quote_start) &&
    Number.isInteger(a.quote_end) &&
    Number.isInteger(b.quote_start) &&
    Number.isInteger(b.quote_end) &&
    a.quote_start! < b.quote_end! &&
    b.quote_start! < a.quote_end!
  )
}

function clearNewFact(reference: AssociationUnderstandingCandidate) {
  const slot = reference.fact_slot
  if (!slot) return
  for (const candidate of candidates.value.filter(item => item.status === 'pending' && overlaps(item, reference))) {
    const current = edits.value[candidate.id] || candidate.proposal
    if (current[slot]) {
      factAlternatives.value = {
        ...factAlternatives.value,
        [candidate.id]: { ...factAlternatives.value[candidate.id], [slot]: JSON.parse(JSON.stringify(current[slot])) },
      }
      edits.value = { ...edits.value, [candidate.id]: { ...JSON.parse(JSON.stringify(current)), [slot]: null } }
    }
  }
}

const factConflicts = computed(() =>
  selectedCandidates.value.filter(candidate =>
    associationCandidates.value.some(
      reference =>
        reference.fact_slot &&
        overlaps(candidate, reference) &&
        !!proposal(candidate)[reference.fact_slot] &&
        (reference.status === 'accepted' || associationSelected.value.includes(reference.id)),
    ),
  ),
)

function useExisting(reference: AssociationUnderstandingCandidate) {
  if (frozen.value || confirming.value || stale.value) return
  if (reference.status === 'accepted') {
    clearNewFact(reference)
    notice.value = '已保留已有引用，取消同段同类新建。'
    return
  }
  if (!associationSelected.value.includes(reference.id)) {
    toggleAssociation(reference, 'accept')
    return
  }
  clearNewFact(reference)
}

function toggleAssociation(item: AssociationUnderstandingCandidate, action: 'accept' | 'reject') {
  if (frozen.value || stale.value || item.status !== 'pending' || !evidenceReady(item)) return
  const values = action === 'accept' ? associationSelected : associationRejected
  const other = action === 'accept' ? associationRejected : associationSelected
  if (values.value.includes(item.id)) {
    values.value = values.value.filter(id => id !== item.id)
    return
  }
  if (action === 'accept' && !associationCandidateCanConfirm(item)) return
  if (!other.value.includes(item.id) && !batchAllows('association')) return
  if (action === 'accept' && item.target.type === 'task') {
    taskSelected.value = taskSelected.value.filter(id => {
      const candidate = candidates.value.find(value => value.id === id)
      return !candidate || !overlaps(candidate, item)
    })
    notice.value = '已选已有任务关联，跳过同段新建待办。'
  }
  if (action === 'accept' && item.fact_slot) {
    clearNewFact(item)
    notice.value = '已选已有记录关联，跳过同段新建字段。'
    associationSelected.value = associationSelected.value.filter(id => {
      const otherItem = associationCandidates.value.find(value => value.id === id)
      return !otherItem || otherItem.fact_slot !== item.fact_slot || !overlaps(item, otherItem)
    })
  }
  values.value = [...values.value, item.id]
  other.value = other.value.filter(id => id !== item.id)
}

function confirmedTargetHref(target: NonNullable<UnderstandingState['receipts']>[number]['targets'][number]) {
  if (!target.available || !validObjectId(target.id)) return ''
  if (target.type === 'finance_manual_record' || target.type === 'finance_ledger_event') {
    const date = typeof target.item?.event_date === 'string' ? target.item.event_date : props.date
    return financeHash('transactions', date, target.id, location.hash)
  }
  if (target.type === 'event' || target.type === 'collection' || target.type === 'task') return objectHash(target.type, target.id, location.hash)
  return ''
}

function associationTargetHref(target: AssociationUnderstandingTarget) {
  try {
    return ['project', 'task', 'collection'].includes(target.type)
      ? objectHash(target.type as 'project' | 'task' | 'collection', target.id, location.hash)
      : undefined
  } catch {
    return undefined
  }
}

const associationStatusLabel = (value: string) =>
  ({ active: '进行中', paused: '已暂停', completed: '已结束', archived: '已归档', todo: '待开始', doing: '进行中', done: '已完成' } as Record<string, string>)[
    value
  ] || '状态未知'

const associationReceipt = (item: AssociationUnderstandingCandidate) => state.value?.association_receipts?.find(receipt => receipt.candidate_id === item.id)

async function confirm() {
  if (
    props.unsaved ||
    props.disabled ||
    stale.value ||
    confirming.value ||
    correctionBusy.value.length ||
    (!frozen.value && !understandingBatchValid(selectedCandidates.value.length + taskSelections.value.length, memorySelections.value.length, associationSelections.value.length))
  ) {
    return
  }
  if (!frozen.value && (taskConflicts.value.length || invalidTasks.value)) {
    error.value = '待办草稿需补齐名称，或与已有任务引用冲突。'
    return
  }
  if (!frozen.value && factConflicts.value.length) {
    error.value = '同一段原文不能同时引用已有记录并新建同类记录，请保留其一。'
    return
  }
  const current = generation
  confirming.value = true
  error.value = ''
  notice.value = ''
  try {
    if (historyOnly.value && (selected.value.length || taskSelections.value.length || associationSelections.value.length)) {
      error.value = '历史认识仅处理记忆例外，请重新读取。'
      return
    }
    if (!frozen.value) {
      const value: UnderstandingFrozen = {
        key: crypto.randomUUID(),
        body: {
          source_revision: props.sourceRevision,
          selections: selectedCandidates.value.map(item => ({
            candidate_id: item.id,
            revision: item.revision,
            ...(edits.value[item.id] ? { proposal: JSON.parse(JSON.stringify(edits.value[item.id])) } : {}),
          })),
          ...(taskSelections.value.length ? { task_selections: JSON.parse(JSON.stringify(taskSelections.value)) } : {}),
          ...(memorySelections.value.length ? { memory_selections: JSON.parse(JSON.stringify(memorySelections.value)) } : {}),
          ...(associationSelections.value.length ? { association_selections: JSON.parse(JSON.stringify(associationSelections.value)) } : {}),
        },
      }
      localStorage.setItem(frozenKey(), JSON.stringify(value))
      frozen.value = value
    }
    const pending = frozen.value!
    const result = await understandingMutation<UnderstandingState>(
      understandingPath(props.sourceType, props.sourceId) + '/confirm' + understandingQuery(props.purpose, props.jobId),
      pending.body,
      pending.key,
    )
    if (!alive || current !== generation) return
    if (
      result.source.id !== props.sourceId ||
      result.source.type !== props.sourceType ||
      result.source.revision !== pending.body.source_revision ||
      !confirmationBundleComplete(result, pending.body)
    ) {
      throw new Error('确认回执未核对完整，原请求已保留，请重试。')
    }
    const rejected = (pending.body.memory_selections || []).filter(item => item.action === 'reject').length
    state.value = result
    removeFrozen()
    initializeCandidates()
    expandedEdits.value = []
    memoryExpandedEdits.value = []
    notice.value =
      [
        pending.body.selections.length ? `已登记 ${pending.body.selections.length} 项记录` : '',
        (pending.body.task_selections || []).length ? `已新建 ${pending.body.task_selections!.length} 项待办` : '',
        ...memoryResultSummary(result, pending.body.memory_selections || []),
        rejected ? `已跳过 ${rejected} 句记忆` : '',
        (pending.body.association_selections || []).length ? `已保存 ${pending.body.association_selections!.length} 项关联` : '',
      ]
        .filter(Boolean)
        .join(' · ') || '已应用。'
    emit('changed')
  } catch (cause) {
    if (!alive || current !== generation) return
    if (cause instanceof ApiError && cause.status >= 400 && cause.status < 500 && cause.status !== 429) removeFrozen()
    error.value = (cause as Error).message
  } finally {
    if (alive && current === generation) confirming.value = false
  }
}

watch(
  () => [props.sourceType, props.sourceId, props.sourceRevision, props.purpose, props.jobId] as const,
  () => {
    generation += 1
    stateReadReady.value = false
    statusCheckRequired.value = false
    errorRecovery.value = null
    clearPoll()
    state.value = null
    plan.value = null
    planError.value = ''
    callBudget.value = '2'
    taskSelected.value = []
    taskDrafts.value = {}
    factAlternatives.value = {}
    compareMemories.value = false
    memoryReplaced.value = []
    selected.value = []
    edits.value = {}
    memorySelected.value = []
    memoryRejected.value = []
    associationSelected.value = []
    associationRejected.value = []
    memoryEdits.value = {}
    memoryExpandedEdits.value = []
    error.value = ''
    notice.value = ''
    sending.value = false
    confirming.value = false
    expandedEdits.value = []
    expandedProjects.value = []
    reviewFilter.value = 'all'
    reviewPendingOnly.value = false
    collapsedReviewBuckets.value = []
    skippedCandidates.value = []
    try {
      const raw = localStorage.getItem(frozenKey())
      frozen.value = raw ? (JSON.parse(raw) as UnderstandingFrozen) : null
    } catch {
      frozen.value = null
    }
    projectBusy.value = false
    projectMessage.value = ''
    projectMessageId.value = ''
    projectTitles.value = {}
    try {
      const raw = sessionStorage.getItem(projectPendingKey())
      projectPending.value = raw ? (JSON.parse(raw) as ManualProjectRequest) : null
    } catch {
      projectPending.value = null
    }
    void load(true)
    void loadPlan()
  },
  { immediate: true },
)

function visibilityChanged() {
  if (document.hidden) clearPoll()
  else if (inProgress.value) void load()
}

onMounted(() => {
  document.addEventListener('visibilitychange', visibilityChanged)
  if (!historyOnly.value && !props.inline) void loadSettings()
})

onBeforeUnmount(() => {
  alive = false
  generation += 1
  clearPoll()
  document.removeEventListener('visibilitychange', visibilityChanged)
})
</script>

<template>
  <section class="understanding-panel" :class="{ 'understanding-inline': inline }" aria-label="这段记录的识别与关联">
    <header class="understanding-header-strip">
      <div class="understanding-header-status">
        <span class="status-dot" :class="'dot-' + headerStatus.tone" aria-hidden="true"></span>
        <strong class="header-status-text">{{ headerStatus.text }}</strong>
        <span v-if="!inline && saved && !historyOnly" class="header-rev-chip">v{{ sourceRevision }}</span>
      </div>
      <div class="understanding-header-actions">
        <button
          v-if="!historyOnly && !automatedMemory && !currentSuccess"
          type="button"
          class="btn-primary-sm"
          :disabled="!canRequest || recoveryBlocked || !!frozen"
          @click="generate"
        >
          {{
            sending
              ? '提交中…'
              : statusCheckRequired
                ? '重读状态'
                : continuation
                  ? '继续识别'
                  : state?.job?.status === 'failed' || state?.job?.status === 'blocked'
                    ? '重试识别'
                    : stale
                      ? '重新识别'
                      : '开始识别'
          }}
        </button>
        <button
          v-if="!inline && (state?.job || frozen)"
          type="button"
          class="btn-ghost-sm"
          @click="expanded = !expanded"
        >{{ expanded ? '收起' : '展开结果' }}</button>
      </div>
    </header>

    <p v-if="planError" class="u-banner u-banner-danger" role="alert">
      {{ planError }}
      <button type="button" class="link-btn" :disabled="planLoading" @click="loadPlan">重读分段</button>
    </p>
    <p v-if="statusCheckRequired" class="u-banner u-banner-warn" role="status">
      请求未收到确定回执，请先核对后台状态。
      <button type="button" class="link-btn" :disabled="loading" @click="load()">重新读取</button>
    </p>
    <p v-else-if="shownRecovery && state?.job?.lease_state !== 'expired'" class="u-banner u-banner-warn" role="alert">
      {{ recoveryNextAction(shownRecovery) }}
      <button
        v-if="shownRecovery.category === 'authentication' || shownRecovery.category === 'configuration'"
        type="button"
        class="link-btn"
        :disabled="settingsSaving"
        @click="loadSettings"
      >刷新连接</button>
    </p>
    <p v-if="error" class="u-banner u-banner-danger" role="alert">
      {{ error }}
      <button type="button" class="link-btn" :disabled="loading" @click="load()">重新读取</button>
    </p>
    <p v-else-if="notice" class="u-banner u-banner-info" role="status">{{ notice }}</p>

    <section v-if="expanded" class="understanding-results" aria-label="整理结果与集中确认">
      <div
        v-if="!historyOnly && (candidates.length || associationCandidates.length || memoryCandidates.length)"
        class="understanding-filter-bar"
      >
        <div class="understanding-review-filters" role="group" aria-label="筛选识别建议">
          <button
            v-for="group in visibleReviewGroups"
            :key="group.id"
            type="button"
            class="filter-pill"
            :class="{ active: reviewFilter === group.id }"
            :aria-pressed="reviewFilter === group.id"
            @click="reviewFilter = group.id"
          >
            <span>{{ group.label }}</span>
            <span class="filter-count">{{ reviewCounts[group.id] }}</span>
          </button>
        </div>
        <label class="pending-chip" :class="{ active: reviewPendingOnly }">
          <input v-model="reviewPendingOnly" type="checkbox" />
          <span>只看待处理</span>
        </label>
      </div>

      <p v-if="loading && !state" class="u-empty" role="status">正在读取识别结果…</p>
      <p v-else-if="inProgress" class="u-empty" role="status">正在后台理解这段记录，稍后自动刷新结果…</p>
      <p v-else-if="state?.job?.status === 'succeeded' && !candidates.length && !memoryCandidates.length && !associationCandidates.length" class="u-empty">
        没有需要登记的建议，原文已完整保留。
      </p>

      <div
        v-if="!historyOnly && (candidates.length || associationCandidates.length || memoryCandidates.length) && !reviewBuckets.length && !(reviewFilter === 'memory' || (reviewFilter === 'all' && filteredMemoryCandidates.length))"
        class="understanding-review-empty"
        role="status"
      >
        当前筛选下暂无条目，可切换分类或手动补充。
      </div>

      <section
        v-for="bucket in reviewBuckets"
        :key="bucket.id"
        class="understanding-category-group"
        :aria-label="bucket.label + '识别结果'"
      >
        <h3 class="understanding-category-heading">
          <button
            type="button"
            class="understanding-category-toggle"
            :aria-controls="'understanding-category-' + bucket.id"
            :aria-expanded="!collapsedReviewBuckets.includes(bucket.id)"
            @click="toggleReviewBucket(bucket.id)"
          >
            <span class="understanding-category-name">{{ bucket.label }}（{{ bucket.candidates.length + bucket.associations.length }}）</span>
            <span class="understanding-category-status">
              <template v-if="bucketSelectedCount(bucket)">已选 {{ bucketSelectedCount(bucket) }} 项 · </template>
              {{ collapsedReviewBuckets.includes(bucket.id) ? '展开' : '收起' }}
            </span>
          </button>
        </h3>

        <div v-show="!collapsedReviewBuckets.includes(bucket.id)" :id="'understanding-category-' + bucket.id" class="understanding-category-content">
          <article
            v-for="item in bucket.candidates"
            :id="'understanding-business-' + item.id"
            :key="item.id"
            class="understanding-candidate"
            :class="{ 'is-selected': selected.includes(item.id) || taskSelected.includes(item.id), 'is-skipped': skippedCandidates.includes(item.id) }"
          >
            <header class="candidate-header">
              <label class="candidate-title-wrap">
                <input
                  v-if="hasNewProposal(proposal(item)) && item.status === 'pending' && item.classification === 'occurred'"
                  type="checkbox"
                  :checked="selected.includes(item.id)"
                  :disabled="!!frozen || stale || !evidenceReady(item) || !recordCanConfirm(item, proposal(item)) || confirming || (!selected.includes(item.id) && !batchAllows('record'))"
                  :aria-label="'选择整理：' + candidateTitle(item)"
                  @change="toggleSelection(item)"
                />
                <span class="cat-pill" :class="'cat-' + candidateBadge(item).tone">{{ candidateBadge(item).label }}</span>
                <strong class="candidate-title">{{ candidateTitle(item) }}</strong>
              </label>
              <span
                class="candidate-status-chip"
                :class="{ completed: item.status === 'accepted', skipped: skippedCandidates.includes(item.id) }"
              >{{ candidateStatusText(item) }}</span>
            </header>

            <div v-if="item.status === 'pending' && hasNewProposal(proposal(item))" class="understanding-summary-metrics" aria-label="本条识别关键字段">
              <template v-if="proposal(item).finance">
                <span class="metric-chip metric-money">{{ financeKindLabel(proposal(item).finance!.kind) }} {{ amountLabel(proposal(item).finance?.amount) }}</span>
                <span class="metric-chip">{{ proposal(item).finance?.category || '未分类' }}</span>
                <span class="metric-chip">{{ proposal(item).finance?.event_date || '日期待补充' }}</span>
              </template>
              <template v-if="proposal(item).event">
                <span class="metric-chip">{{ proposal(item).event?.category || '未分类' }}</span>
                <span class="metric-chip">{{ proposal(item).event?.event_date || '日期待补充' }}</span>
              </template>
              <template v-if="proposal(item).collection">
                <span class="metric-chip">{{ proposal(item).collection?.kind || '未分类' }}</span>
                <span class="metric-chip">{{ proposal(item).collection?.occurred_on || '日期待补充' }}</span>
              </template>
            </div>

            <blockquote class="understanding-quote">
              <span v-if="item.chunk_index != null" class="quote-chunk-tag">{{ chunkEvidenceLabel(item.chunk_index) }}</span>
              {{ item.quote }}
            </blockquote>

            <p v-if="item.reason" class="candidate-reason">{{ item.reason }}</p>

            <div
              v-if="hasNewProposal(proposal(item)) && item.status === 'pending' && item.classification === 'occurred'"
              class="understanding-row-actions"
            >
              <button
                type="button"
                class="row-btn"
                :disabled="!!frozen || stale || confirming || unsaved || disabled"
                :aria-expanded="expandedEdits.includes(item.id)"
                :aria-label="expandedEdits.includes(item.id) ? '收起编辑' : '编辑识别结果'"
                @click="editCandidate(item)"
              >{{ expandedEdits.includes(item.id) ? '收起编辑' : '编辑' }}</button>
              <button type="button" class="row-btn" :disabled="!!frozen || confirming" @click="toggleSkipCandidate(item)">
                {{ skippedCandidates.includes(item.id) ? '恢复待处理' : '本次忽略' }}
              </button>
              <button
                v-if="currentSuccess && sourceType !== 'source' && item.quote_start != null && item.quote_end != null && (!projectPending || (projectPending.body.quote_start === item.quote_start && projectPending.body.quote_end === item.quote_end))"
                type="button"
                class="row-btn row-btn-subtle"
                :aria-expanded="expandedProjects.includes(item.id)"
                :disabled="!!frozen || confirming || unsaved || disabled || stale"
                @click="toggleProjectEditor(item)"
              >{{ expandedProjects.includes(item.id) ? '收起项目选择' : '关联已有项目 / 新建项目' }}</button>
            </div>

            <div
              v-else-if="currentSuccess && sourceType !== 'source' && item.quote_start != null && item.quote_end != null && item.classification !== 'planned' && (!projectPending || (projectPending.body.quote_start === item.quote_start && projectPending.body.quote_end === item.quote_end))"
              class="understanding-row-actions"
            >
              <button
                type="button"
                class="row-btn row-btn-subtle"
                :aria-expanded="expandedProjects.includes(item.id)"
                :disabled="!!frozen || confirming || unsaved || disabled || stale"
                @click="toggleProjectEditor(item)"
              >{{ expandedProjects.includes(item.id) ? '收起项目选择' : '关联已有项目 / 新建项目' }}</button>
            </div>

            <ProjectAssociationPicker
              v-if="expandedProjects.includes(item.id) && currentSuccess && sourceType !== 'source' && item.quote_start != null && item.quote_end != null"
              :suggested-title="proposal(item).project_suggestion?.title || ''"
              :disabled="!!frozen || confirming || unsaved || disabled || stale"
              :busy="projectBusy"
              :pending="projectPending && projectPending.body.quote_start === item.quote_start && projectPending.body.quote_end === item.quote_end ? projectPending.body : null"
              :notice="projectMessageId === item.id ? projectMessage : ''"
              @attach="attachProject(item, $event)"
            />

            <div v-if="expandedEdits.includes(item.id) && edits[item.id]" class="understanding-edit">
              <div class="understanding-edit-grid">
                <label v-if="edits[item.id].finance">
                  <span>账单日期</span>
                  <input
                    type="date"
                    :value="edits[item.id].finance!.event_date || ''"
                    :disabled="!!frozen || confirming || stale"
                    @change="edits[item.id].finance!.event_date = ($event.target as HTMLInputElement).value || null"
                  />
                </label>
                <label v-if="edits[item.id].event">
                  <span>事件日期</span>
                  <input
                    type="date"
                    :value="edits[item.id].event!.event_date || ''"
                    :disabled="!!frozen || confirming || stale"
                    @change="edits[item.id].event!.event_date = ($event.target as HTMLInputElement).value || null"
                  />
                </label>
                <label v-if="edits[item.id].collection">
                  <span>物品日期</span>
                  <input
                    type="date"
                    :value="edits[item.id].collection!.occurred_on || ''"
                    :disabled="!!frozen || confirming || stale"
                    @change="edits[item.id].collection!.occurred_on = ($event.target as HTMLInputElement).value || null"
                  />
                </label>
                <template v-if="edits[item.id].finance">
                  <label>
                    <span>账单标题</span>
                    <input v-model="edits[item.id].finance!.title" maxlength="200" :disabled="!!frozen || confirming || stale" />
                  </label>
                  <label>
                    <span>收支类型</span>
                    <select v-model="edits[item.id].finance!.kind" :disabled="!!frozen || confirming || stale">
                      <option value="expense">支出</option>
                      <option value="income">收入</option>
                      <option value="refund">退款</option>
                      <option value="transfer">转账</option>
                    </select>
                  </label>
                  <label>
                    <span>金额（元）</span>
                    <input v-model="edits[item.id].finance!.amount" inputmode="decimal" :disabled="!!frozen || confirming || stale" />
                  </label>
                  <label>
                    <span>账单分类</span>
                    <input v-model="edits[item.id].finance!.category" maxlength="80" :disabled="!!frozen || confirming || stale" placeholder="按现有分类填写" />
                  </label>
                  <label class="understanding-edit-wide">
                    <span>账单备注</span>
                    <textarea v-model="edits[item.id].finance!.note" maxlength="1000" rows="2" :disabled="!!frozen || confirming || stale" placeholder="选填" />
                  </label>
                </template>
                <template v-if="edits[item.id].event">
                  <label>
                    <span>事件名称</span>
                    <input v-model="edits[item.id].event!.title" maxlength="200" :disabled="!!frozen || confirming || stale" />
                  </label>
                  <label>
                    <span>事件类别</span>
                    <input v-model="edits[item.id].event!.category" maxlength="80" :disabled="!!frozen || confirming || stale" />
                  </label>
                  <label class="understanding-edit-wide">
                    <span>事件详情</span>
                    <textarea v-model="edits[item.id].event!.body" rows="3" maxlength="4000" :disabled="!!frozen || confirming || stale" />
                  </label>
                </template>
                <template v-if="edits[item.id].collection">
                  <label>
                    <span>物品名称</span>
                    <input v-model="edits[item.id].collection!.title" maxlength="200" :disabled="!!frozen || confirming || stale" />
                  </label>
                  <label>
                    <span>物品类别</span>
                    <input v-model="edits[item.id].collection!.kind" maxlength="64" :disabled="!!frozen || confirming || stale" />
                  </label>
                  <label class="understanding-edit-wide">
                    <span>物品备注</span>
                    <textarea v-model="edits[item.id].collection!.notes" rows="2" maxlength="4000" :disabled="!!frozen || confirming || stale" />
                  </label>
                </template>
              </div>
              <small v-if="!recordCanConfirm(item, proposal(item))" class="edit-alert">请补充有效的名称、日期与金额。</small>
              <div class="understanding-row-actions">
                <button type="button" class="row-btn" @click="editCandidate(item)">完成编辑</button>
                <button type="button" class="row-btn row-btn-subtle" :disabled="!!frozen || confirming" @click="resetCandidateEdit(item)">恢复原建议</button>
              </div>
            </div>

            <template v-if="item.classification === 'planned' && item.task_conversion && !taskReceipt(item)">
              <PlannedTaskDraft
                :candidate="item"
                v-model="taskDrafts[item.id]"
                :selected="taskSelected.includes(item.id)"
                :disabled="!!frozen || stale || confirming || !evidenceReady(item)"
                :can-add="batchAllows('record')"
                :conflict="taskConflict(item)"
                :pending-reference="pendingTaskReference(item)"
                @select="toggleTask(item, $event)"
              />
              <div v-if="item.status === 'pending'" class="understanding-row-actions">
                <button type="button" class="row-btn row-btn-subtle" :disabled="!!frozen || confirming" @click="toggleSkipCandidate(item)">
                  {{ skippedCandidates.includes(item.id) ? '恢复待处理' : '本次忽略任务' }}
                </button>
              </div>
            </template>

            <div v-if="taskReceipt(item)" class="understanding-receipt">
              <span>已记为待办：</span>
              <a :href="taskHref(taskReceipt(item)!.target.id)">{{ taskReceipt(item)!.target.item?.title || '打开任务' }}</a>
              <span> · {{ taskReceipt(item)!.target.item?.planned_date || '日期未定' }}</span>
              <a v-if="taskDateHref(item)" :href="taskDateHref(item)">查看计划日</a>
            </div>

            <div
              v-for="target in item.existing_targets.filter(target => target.type !== 'task' || !taskReceipt(item))"
              :key="target.type + target.id"
              class="understanding-existing"
            >
              <b>已有关联记录</b>
              <span>{{ understandingTargetSummary(target) }}</span>
            </div>

            <div v-for="receipt in state?.receipts.filter(receipt => receipt.candidate_id === item.id) || []" :key="receipt.candidate_id" class="understanding-receipt">
              <strong>已应用</strong>
              <div v-for="target in receipt.targets" :key="target.type + target.id" class="understanding-receipt-target">
                <a v-if="confirmedTargetHref(target)" :href="confirmedTargetHref(target)">{{ understandingTargetSummary(target) }} · 打开对应记录</a>
                <span v-else>{{ understandingTargetSummary(target) }}</span>
              </div>
            </div>
          </article>

          <article
            v-for="item in bucket.associations"
            :key="item.id"
            class="understanding-candidate understanding-association-card"
            :class="{ 'is-selected': associationSelected.includes(item.id), 'is-skipped': associationRejected.includes(item.id) }"
          >
            <header class="candidate-header">
              <label class="candidate-title-wrap">
                <input
                  v-if="item.status === 'pending'"
                  type="checkbox"
                  :checked="associationSelected.includes(item.id)"
                  :disabled="!!frozen || stale || confirming || !evidenceReady(item) || !associationCandidateCanConfirm(item) || (!associationSelected.includes(item.id) && !associationRejected.includes(item.id) && !batchAllows('association'))"
                  :aria-label="'使用已有' + associationTargetLabel(item.target) + '：' + item.target.title"
                  @change="toggleAssociation(item, 'accept')"
                />
                <span class="cat-pill cat-link">关联{{ associationTargetLabel(item.target) }}</span>
                <strong class="candidate-title">{{ item.target.title || '已有记录' }}</strong>
              </label>
              <span class="candidate-status-chip" :class="{ completed: item.status === 'accepted', skipped: associationRejected.includes(item.id) || item.status === 'rejected' }">
                {{
                  item.status === 'accepted'
                    ? '已关联'
                    : item.status === 'rejected'
                      ? '不关联'
                      : item.status === 'revoked'
                        ? '已取消'
                        : associationRejected.includes(item.id)
                          ? '待确认不关联'
                          : item.target.type === 'project' || item.target.type === 'task'
                            ? associationStatusLabel(item.target.status)
                            : '待处理'
                }}
              </span>
            </header>

            <div class="association-meta-line">
              <span>{{ associationTargetDetails(item.target) }}</span>
              <span v-if="item.target.project_title"> · 项目：{{ item.target.project_title }}</span>
            </div>

            <blockquote class="understanding-quote">
              <span v-if="item.chunk_index != null" class="quote-chunk-tag">{{ chunkEvidenceLabel(item.chunk_index) }}</span>
              {{ item.quote }}
            </blockquote>

            <p v-if="item.reason" class="candidate-reason">{{ item.reason }}</p>
            <p v-if="item.stale" class="u-inline-warn">原文依据已变化，不能直接确认。</p>
            <p v-if="!item.target.available" class="u-inline-warn">目标已归档、删除或暂不可用。</p>
            <p v-else-if="item.target.version_current === false" class="u-inline-warn">目标内容已有更新，请打开复核。</p>

            <div class="understanding-row-actions">
              <template v-if="item.fact_slot && (item.status === 'pending' || item.status === 'accepted')">
                <button type="button" class="row-btn" :disabled="!!frozen || stale || confirming" @click="useExisting(item)">
                  {{ item.fact_slot === 'finance' ? '使用已有账目' : '使用已有物品' }}
                </button>
                <button
                  v-if="item.status === 'pending' && pairedBusiness(item)?.classification === 'occurred'"
                  type="button"
                  class="row-btn row-btn-subtle"
                  :disabled="!!frozen || stale || confirming || !evidenceReady(item)"
                  @click="chooseNewFact(item)"
                >{{ item.fact_slot === 'finance' ? '改为新建账目' : '改为新建物品' }}</button>
              </template>
              <a
                v-if="item.target.available && associationTargetHref(item.target)"
                class="row-link"
                :href="associationTargetHref(item.target)"
              >打开{{ associationTargetLabel(item.target) }}</a>
              <button
                v-if="item.status === 'pending'"
                type="button"
                class="row-btn row-btn-subtle"
                :disabled="!!frozen || stale || confirming || !evidenceReady(item) || (!associationSelected.includes(item.id) && !associationRejected.includes(item.id) && !batchAllows('association'))"
                @click="toggleAssociation(item, 'reject')"
              >{{ associationRejected.includes(item.id) ? '取消不关联' : '不关联' }}</button>
            </div>

            <AssociationTargetPreview :target="item.target" />

            <p v-if="item.status === 'accepted'" class="understanding-receipt">
              {{ associationOriginLabel(item) }} · 已保留关联
            </p>
            <AssociationCorrection
              :id="item.id"
              :status="item.status"
              :source-revision="state?.job?.source_revision || sourceRevision"
              :disabled="!!frozen || confirming || disabled"
              @editing="clearAssociationChoice(item.id)"
              @busy="correctionActivity(item.id, $event)"
              @changed="associationChanged"
            />
          </article>
        </div>
      </section>

      <section
        v-if="memoryCandidates.length && (historyOnly || reviewFilter === 'all' || reviewFilter === 'memory')"
        class="understanding-memory-group"
        aria-label="长期记忆建议"
      >
        <h3 class="memory-group-title">记忆建议（{{ filteredMemoryCandidates.length }}）</h3>
        <article
          v-for="item in filteredMemoryCandidates"
          :key="item.id"
          class="understanding-candidate understanding-memory-candidate"
          :class="{ 'is-selected': memorySelected.includes(item.id) || memoryReplaced.includes(item.id), 'is-skipped': memoryRejected.includes(item.id) }"
        >
          <header class="candidate-header">
            <label class="candidate-title-wrap">
              <input
                v-if="item.status === 'pending'"
                type="checkbox"
                :checked="memorySelected.includes(item.id)"
                :disabled="!!frozen || stale || confirming || !evidenceReady(item) || !memoryCandidateCanConfirm(item, memoryClaim(item)) || (!memorySelected.includes(item.id) && !memoryRejected.includes(item.id) && !batchAllows('memory'))"
                :aria-label="'记住这句话：' + memoryClaim(item)"
                @change="toggleMemory(item)"
              />
              <span class="cat-pill cat-memory">{{ memoryKindLabel(item.kind) }}</span>
              <strong class="candidate-title">{{ memoryClaim(item) }}</strong>
            </label>
            <span class="candidate-status-chip" :class="{ completed: item.status === 'accepted', skipped: memoryRejected.includes(item.id) || item.status === 'rejected' }">
              {{ item.basis === 'explicit' ? '明确表达' : '推断' }}
              <template v-if="item.automation?.effect"> · {{ automaticEffectLabel(item.automation) }}</template>
            </span>
          </header>

          <blockquote class="understanding-quote">
            <span v-if="item.chunk_index != null" class="quote-chunk-tag">{{ chunkEvidenceLabel(item.chunk_index) }}</span>
            {{ item.quote }}
          </blockquote>

          <p v-if="item.reason" class="candidate-reason">{{ item.reason }}</p>
          <p v-if="item.status === 'pending' && item.automation?.exception_reason" class="u-inline-warn">需决定：{{ item.automation.exception_reason }}</p>

          <div v-if="item.status === 'pending' && item.existing_memory" class="understanding-existing">
            <b>{{ existingMemoryTitle(item) }}</b>
            <small>{{ existingMemoryHint(item) }}</small>
          </div>

          <div v-if="item.change_proposal" class="understanding-existing">
            <b>{{ item.status === 'accepted' && memoryReceipt(item)?.confirmation_effect === 'replace_memory' ? '已更新认识' : '建议更新已有认识' }}</b>
            <span>原认识：{{ item.change_proposal.replaces.claim }}</span>
            <label v-if="item.status === 'pending'" class="replace-toggle">
              <input
                type="checkbox"
                :checked="memoryReplaced.includes(item.id)"
                :disabled="!!frozen || stale || confirming || !evidenceReady(item) || !memoryCandidateCanReplace(item, memoryClaim(item)) || (!memoryReplaced.includes(item.id) && !memorySelected.includes(item.id) && !memoryRejected.includes(item.id) && !batchAllows('memory'))"
                @change="toggleReplacement(item)"
              />
              <span>更新为新句并归档旧认识</span>
            </label>
          </div>

          <p v-if="item.stale" class="u-inline-warn">原文版本已变，不能确认。</p>

          <div v-if="item.status === 'pending'" class="understanding-row-actions">
            <button type="button" class="row-btn" :disabled="!!frozen || stale || confirming" @click="editMemory(item)">
              {{ memoryExpandedEdits.includes(item.id) ? '收起修改' : '改一句' }}
            </button>
            <button
              type="button"
              class="row-btn row-btn-subtle"
              :disabled="!!frozen || stale || confirming || (!memorySelected.includes(item.id) && !memoryRejected.includes(item.id) && !batchAllows('memory'))"
              @click="rejectMemory(item)"
            >{{ memoryRejected.includes(item.id) ? '取消不记住' : '不记住' }}</button>
          </div>

          <label v-if="memoryExpandedEdits.includes(item.id) && item.status === 'pending'" class="understanding-memory-edit">
            <span>修改记忆句子</span>
            <textarea v-model="memoryEdits[item.id]" rows="2" maxlength="2000" :disabled="!!frozen || stale || confirming" />
          </label>

          <div v-if="item.status === 'accepted'" class="understanding-receipt">
            <span>{{ memoryAcceptedText(item) }}</span>
            <a v-if="memoryFocusHref(item)" :href="memoryFocusHref(item)">在「我的认识」打开这句话并核对依据</a>
            <small v-if="acceptedObservation(item)"> · {{ acceptedObservation(item) }}</small>
          </div>
          <p v-else-if="item.status === 'rejected'" class="candidate-reason">已忽略，不记入长期记忆。</p>
        </article>
      </section>

      <details v-if="inline && currentSuccess && sourceType !== 'source' && sourceText" class="understanding-manual-project">
        <summary>手动关联这条记录到项目</summary>
        <div class="manual-project-grid">
          <label>
            <span>原文片段</span>
            <textarea v-model="manualQuote" maxlength="4000" rows="2" placeholder="复制这条记录中的一段原文" />
          </label>
          <label>
            <span>手动关联的项目名称</span>
            <input v-model="projectTitles.manual" maxlength="200" placeholder="已有项目名或新项目名" :disabled="projectBusy || !!projectPending" />
          </label>
          <button
            type="button"
            class="btn-secondary-sm"
            :disabled="projectBusy || !manualSpan || (!projectPending && !projectTitles.manual?.trim())"
            @click="manualSpan && attachProject(manualSpan)"
          >确认手动关联</button>
          <p v-if="projectMessage && projectMessageId === 'manual'" class="manual-project-msg" role="status">{{ projectMessage }}</p>
        </div>
      </details>

      <p v-if="taskConflicts.length || invalidTasks" class="u-banner u-banner-warn" role="alert">请补齐待办名称，并在同段新建与已有任务引用之间保留其一。</p>
      <p v-if="factConflicts.length" class="u-banner u-banner-warn" role="alert">有 {{ factConflicts.length }} 段同时勾选了已有引用与同类新建，请保留其一。</p>

      <div v-if="candidates.length || memoryCandidates.length || associationCandidates.length || frozen" class="understanding-confirm">
        <div class="understanding-confirm-summary">
          <strong>已选 {{ selectedTotal }} 项</strong>
          <small>待处理 {{ remainingPending }} 项</small>
        </div>
        <div class="understanding-confirm-actions">
          <button v-if="!historyOnly" type="button" class="btn-secondary-sm" :disabled="!!frozen || confirming" @click="emit('manualAdd')">
            {{ inline ? '手动补充' : '手动添加遗漏内容' }}
          </button>
          <button
            type="button"
            class="understanding-primary"
            :disabled="confirming || (!frozen && (factConflicts.length > 0 || taskConflicts.length > 0 || invalidTasks)) || correctionBusy.length > 0 || unsaved || disabled || stale || (!frozen && !selectedTotal)"
            @click="confirm"
          >{{ confirming ? '应用中…' : frozen ? '按原请求重试应用' : `应用到记录（${selectedTotal}）` }}</button>
        </div>
      </div>
    </section>

    <details v-if="hasMetadataDrawer" class="understanding-meta-drawer">
      <summary>识别详情与高级选项</summary>
      <div class="meta-drawer-body">
        <p v-if="state?.job?.automatic_memory" class="meta-line" role="status">{{ automaticProgressText(state.job.automatic_memory) }}</p>
        <p v-if="state?.job && !state.job.memory_comparison" class="meta-line">本版未比较已有认识</p>
        <p v-else-if="state?.job?.memory_comparison" class="meta-line">
          {{ comparisonLabel(state.job.memory_comparison) }}
          <span v-if="comparisonNotes(state.job.memory_comparison)"> · {{ comparisonNotes(state.job.memory_comparison) }}</span>
        </p>

        <label v-if="!historyOnly && !automatedMemory && !currentSuccess" class="meta-checkbox">
          <input v-model="compareMemories" type="checkbox" :disabled="sending || inProgress || confirming || !!frozen" />
          <span>本轮对照相关已确认记忆</span>
        </label>

        <section v-if="longRecord && plan" class="meta-section" aria-label="长文理解进度">
          <p class="meta-line">
            <strong>分段 {{ stale ? 0 : progress?.succeeded_chunks || 0 }} / {{ plan.chunk_count }}</strong> · {{ plan.total_chars.toLocaleString() }} 字符
            <template v-if="state?.job?.budget && !stale"> · 已调用 {{ state.job.budget.used }} 次（余 {{ state.job.budget.remaining }}）</template>
          </p>
          <label v-if="!historyOnly && !automatedMemory && !currentSuccess && !inProgress" class="meta-field">
            <span>本轮调用预算</span>
            <select v-model="callBudget" :disabled="sending || confirming || !!frozen">
              <option value="2">最多 2 段（默认）</option>
              <option value="all">全部未完成段（{{ Math.max(0, plan.chunk_count - (stale ? 0 : progress?.succeeded_chunks || 0)) }} 段）</option>
            </select>
          </label>
          <ol v-if="state?.chunks?.length && !stale" class="understanding-chunks">
            <li v-for="chunk in state.chunks" :key="chunk.id">
              <strong>第 {{ chunk.index + 1 }} 段 · {{ chunkLabel(chunk.status) }}</strong>
              <span>字符 {{ chunk.core_start + 1 }}–{{ chunk.core_end }}</span>
              <small v-if="chunk.status === 'failed'">{{ chunk.message || '本段未完成' }}</small>
              <small v-if="chunk.memory_comparison">{{ comparisonLabel(chunk.memory_comparison, true) }}</small>
            </li>
          </ol>
        </section>

        <div v-if="observationView.scopes.length || historyView.scopes.length" class="meta-section">
          <RecordHistoryContextSources v-if="historyView.scopes.length" :key="state?.job?.id" :view="historyView" />
          <div v-if="observationView.scopes.length" class="understanding-observations">
            <p class="meta-line">
              <template v-if="observationView.used.scopes">已参考：健康 {{ observationView.used.health }} 天、电脑 {{ observationView.used.computer }} 天</template>
              <template v-else-if="observationView.prepared.scopes">准备参考：健康 {{ observationView.prepared.health }} 天、电脑 {{ observationView.prepared.computer }} 天</template>
              <span v-if="observationView.commonWindow"> · {{ observationView.commonWindow.from }} 至 {{ observationView.commonWindow.to }}</span>
            </p>
            <div v-for="scope in observationView.scopes" :key="scope.label" class="understanding-observation-scope">
              <strong>{{ scope.label }}</strong>
              <article
                v-for="item in scope.context.items"
                :key="item.reference.type + ':' + item.reference.id + ':' + item.reference.version"
                class="understanding-observation-item"
              >
                <div>
                  <strong>{{ item.date }} · {{ item.reference.type === 'health_day' ? '健康' : '电脑前台' }}</strong>
                  <p>{{ item.excerpt }}</p>
                </div>
                <button
                  type="button"
                  class="row-btn"
                  @click="openObservation(item, scope.label + ':' + item.reference.type + ':' + item.reference.id + ':' + item.reference.version)"
                >打开来源</button>
                <EvidenceReaderPanel
                  v-if="openedObservation?.key === scope.label + ':' + item.reference.type + ':' + item.reference.id + ':' + item.reference.version"
                  :evidence="openedObservation.evidence"
                  hide-original-location
                  @close="openedObservation = null"
                />
              </article>
            </div>
          </div>
        </div>

        <p v-if="state?.job?.fact_reference_coverage" class="meta-line">
          已有账目与物品检索返回 {{ state.job.fact_reference_coverage.returned }} 个可参考目标
        </p>
        <p v-if="legacyMemoryResult" class="meta-line">旧版结果（schema v1），未包含长期记忆整理。</p>

        <div v-if="!inline && !historyOnly" class="meta-section">
          <label class="meta-checkbox">
            <input type="checkbox" :checked="settings?.auto_enabled || false" :disabled="!settings || settingsSaving" @change="setAutomatic" />
            <span>保存后自动生成业务候选（旧设置）</span>
          </label>
          <small class="meta-line">{{ provider ? provider.reason : '正在检查连接' }}{{ settings?.model ? ' · ' + settings.model : '' }}</small>
          <p v-if="settingsError" class="u-inline-warn" role="alert">
            {{ settingsError }} <button type="button" class="link-btn" @click="loadSettings">重试</button>
          </p>
        </div>
      </div>
    </details>
  </section>
</template>

<style scoped>
.understanding-panel {
  display: grid;
  gap: var(--space-3);
  min-width: 0;
  color: var(--ink-2);
  overflow-wrap: anywhere;
}
.understanding-inline {
  padding: var(--space-4);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface-2);
}

.understanding-header-strip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface);
}
.understanding-header-status {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  min-width: 0;
}
.status-dot {
  width: 8px;
  height: 8px;
  border-radius: var(--radius-pill);
  flex: none;
  background: var(--ink-4);
}
.dot-running { background: var(--accent); }
.dot-pending { background: var(--warning); }
.dot-done { background: var(--success); }
.dot-error { background: var(--danger); }

.header-status-text {
  font-size: var(--text-sm);
  font-weight: 600;
  color: var(--ink);
}
.header-rev-chip {
  padding: 1px var(--space-2);
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-3);
  font-size: var(--text-xs);
}
.understanding-header-actions {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}

.btn-primary-sm,
.btn-secondary-sm,
.btn-ghost-sm {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 32px;
  padding: 0 var(--space-3);
  border-radius: var(--radius-sm);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  transition: background var(--motion-control) var(--motion-ease), border-color var(--motion-control) var(--motion-ease);
}
.btn-primary-sm {
  border: 1px solid var(--accent);
  background: var(--accent);
  color: var(--on-accent);
}
.btn-primary-sm:hover:not(:disabled) {
  background: var(--accent-hover);
  border-color: var(--accent-hover);
}
.btn-secondary-sm {
  border: 1px solid var(--line);
  background: var(--surface);
  color: var(--ink);
}
.btn-secondary-sm:hover:not(:disabled) {
  background: var(--surface-2);
  border-color: var(--line-strong);
}
.btn-ghost-sm {
  border: 1px solid var(--line-soft);
  background: var(--surface-2);
  color: var(--ink-2);
}
.btn-ghost-sm:hover:not(:disabled) {
  background: var(--surface-3);
  color: var(--ink);
}
.understanding-panel button:disabled {
  opacity: 0.5;
  cursor: default;
}

.u-banner {
  margin: 0;
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  font-size: var(--text-xs);
  line-height: var(--leading-ui);
}
.u-banner-danger { background: var(--danger-bg); color: var(--danger); border: 1px solid var(--danger-line); }
.u-banner-warn { background: var(--warning-bg); color: var(--warning); border: 1px solid var(--warning-line); }
.u-banner-info { background: var(--accent-soft); color: var(--accent-ink); border: 1px solid var(--accent-line); }
.u-inline-warn { margin: 0; font-size: var(--text-xs); color: var(--warning); }

.link-btn {
  margin-left: var(--space-2);
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--accent-ink);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
  text-decoration: underline;
}

.understanding-results {
  display: grid;
  gap: var(--space-3);
}

.understanding-filter-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  flex-wrap: wrap;
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface);
}
.understanding-review-filters {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-1);
}
.filter-pill {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
  padding: var(--space-1) var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-pill);
  background: var(--surface-2);
  color: var(--ink-2);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 500;
  cursor: pointer;
  transition: background var(--motion-control) var(--motion-ease), border-color var(--motion-control) var(--motion-ease), color var(--motion-control) var(--motion-ease);
}
.filter-pill:hover:not(.active) {
  border-color: var(--line);
  background: var(--surface-3);
}
.filter-pill.active {
  background: var(--accent);
  border-color: var(--accent);
  color: var(--on-accent);
  font-weight: 600;
}
.filter-count {
  font-size: var(--text-xs);
  opacity: 0.8;
}

.pending-chip {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
  padding: var(--space-1) var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-pill);
  background: var(--surface);
  color: var(--ink-2);
  font-size: var(--text-xs);
  cursor: pointer;
}
.pending-chip.active {
  border-color: var(--accent-line);
  background: var(--accent-soft);
  color: var(--accent-ink);
  font-weight: 600;
}
.pending-chip input {
  margin: 0;
  accent-color: var(--accent);
}

.u-empty,
.understanding-review-empty {
  margin: 0;
  padding: var(--space-4);
  border: 1px dashed var(--line);
  border-radius: var(--radius-md);
  text-align: center;
  font-size: var(--text-xs);
  color: var(--ink-3);
}

.understanding-category-group {
  display: grid;
  min-width: 0;
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface);
  overflow: hidden;
}
.understanding-category-heading {
  margin: 0;
}
.understanding-category-toggle {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  width: 100%;
  padding: var(--space-2) var(--space-3);
  border: 0;
  border-radius: 0;
  background: var(--surface-2);
  text-align: left;
  font: inherit;
  cursor: pointer;
}
.understanding-category-name {
  font-size: var(--text-sm);
  font-weight: 700;
  color: var(--ink);
}
.understanding-category-status {
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.understanding-category-content {
  display: grid;
  gap: var(--space-3);
  padding: var(--space-3);
  min-width: 0;
}

.understanding-candidate {
  display: grid;
  gap: var(--space-2);
  padding: var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface);
  transition: border-color var(--motion-control) var(--motion-ease), background var(--motion-control) var(--motion-ease), opacity var(--motion-control) var(--motion-ease);
}
.understanding-candidate.is-selected {
  border-color: var(--accent-line);
  background: var(--accent-soft);
}
.understanding-candidate.is-skipped {
  opacity: 0.65;
}

.candidate-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  flex-wrap: wrap;
}
.candidate-title-wrap {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  min-width: 0;
  cursor: pointer;
}
.candidate-title-wrap input {
  width: 16px;
  height: 16px;
  margin: 0;
  flex: none;
  accent-color: var(--accent);
}
.candidate-title {
  font-size: var(--text-sm);
  font-weight: 650;
  color: var(--ink);
  overflow-wrap: anywhere;
}

.cat-pill {
  flex: none;
  padding: 2px var(--space-2);
  border-radius: var(--radius-pill);
  font-size: var(--text-xs);
  font-weight: 600;
  background: var(--surface-3);
  color: var(--ink-2);
}
.cat-finance { background: var(--tone-amber-soft); color: var(--tone-amber); }
.cat-task { background: var(--accent-soft); color: var(--accent-ink); }
.cat-project { background: var(--signal-soft); color: var(--signal-ink); }
.cat-collection { background: var(--tone-slate-soft); color: var(--tone-slate); }
.cat-event { background: var(--surface-3); color: var(--ink-2); }
.cat-link { background: var(--accent-soft); color: var(--accent-ink); }
.cat-memory { background: var(--signal-soft); color: var(--signal-ink); }

.candidate-status-chip {
  flex: none;
  padding: 2px var(--space-2);
  border-radius: var(--radius-pill);
  border: 1px solid var(--line-soft);
  background: var(--surface-2);
  color: var(--ink-3);
  font-size: var(--text-xs);
  white-space: nowrap;
}
.candidate-status-chip.completed {
  border-color: var(--success-line);
  background: var(--success-bg);
  color: var(--success);
}
.candidate-status-chip.skipped {
  opacity: 0.75;
}

.understanding-summary-metrics {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.metric-chip {
  padding: 2px var(--space-2);
  border-radius: var(--radius-xs);
  background: var(--surface-3);
  color: var(--ink-2);
  font-size: var(--text-xs);
}
.metric-money {
  color: var(--ink);
  font-weight: 700;
}

.association-meta-line {
  font-size: var(--text-xs);
  color: var(--ink-3);
}

.understanding-quote {
  margin: 0;
  padding: var(--space-2) var(--space-3);
  border-left: 2px solid var(--line-strong);
  border-radius: 0 var(--radius-xs) var(--radius-xs) 0;
  background: var(--surface-2);
  color: var(--ink-2);
  font-size: var(--text-sm);
  line-height: var(--leading-read);
  white-space: pre-wrap;
  max-height: 160px;
  overflow: auto;
}
.quote-chunk-tag {
  display: inline-block;
  margin-right: var(--space-2);
  padding: 0 var(--space-1);
  border-radius: var(--radius-xs);
  background: var(--surface-3);
  color: var(--ink-3);
  font-size: var(--text-xs);
}

.candidate-reason {
  margin: 0;
  font-size: var(--text-xs);
  color: var(--ink-3);
}

.understanding-row-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.row-btn {
  padding: var(--space-1) var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 500;
  cursor: pointer;
}
.row-btn:hover:not(:disabled) {
  background: var(--surface-2);
  border-color: var(--line-strong);
}
.row-btn-subtle {
  color: var(--ink-3);
  border-color: var(--line-soft);
}
.row-link {
  font-size: var(--text-xs);
  color: var(--accent-ink);
  text-decoration: none;
  font-weight: 600;
}
.row-link:hover {
  text-decoration: underline;
}

.understanding-edit,
.understanding-memory-edit {
  display: grid;
  gap: var(--space-2);
  padding: var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-sm);
  background: var(--surface-2);
}
.understanding-edit-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-2);
}
.understanding-edit-wide {
  grid-column: 1 / -1;
}
.understanding-edit label,
.understanding-memory-edit,
.meta-field {
  display: grid;
  gap: var(--space-1);
  min-width: 0;
  font-size: var(--text-xs);
  color: var(--ink-2);
}
.understanding-edit input,
.understanding-edit select,
.understanding-edit textarea,
.understanding-memory-edit textarea,
.meta-field select,
.manual-project-grid input,
.manual-project-grid textarea {
  box-sizing: border-box;
  width: 100%;
  min-width: 0;
  padding: var(--space-2);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: var(--text-sm);
}
.edit-alert {
  font-size: var(--text-xs);
  color: var(--warning);
}

.understanding-existing {
  display: grid;
  gap: var(--space-1);
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  background: var(--surface-2);
  font-size: var(--text-xs);
}
.understanding-existing b {
  color: var(--ink);
  font-weight: 600;
}
.replace-toggle {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin-top: var(--space-1);
  cursor: pointer;
}

.understanding-receipt {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  background: var(--success-bg);
  color: var(--success);
  font-size: var(--text-xs);
}
.understanding-receipt a {
  color: var(--accent-ink);
  font-weight: 600;
  text-decoration: none;
}
.understanding-receipt a:hover {
  text-decoration: underline;
}
.understanding-receipt-target {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}

.understanding-memory-group {
  display: grid;
  gap: var(--space-3);
}
.memory-group-title {
  margin: 0;
  font-size: var(--text-sm);
  font-weight: 700;
  color: var(--ink);
}

.understanding-manual-project {
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface);
  font-size: var(--text-xs);
}
.understanding-manual-project > summary {
  cursor: pointer;
  color: var(--ink-2);
  font-weight: 600;
}
.manual-project-grid {
  display: grid;
  gap: var(--space-2);
  margin-top: var(--space-3);
}
.manual-project-grid label {
  display: grid;
  gap: var(--space-1);
  color: var(--ink-2);
}
.manual-project-grid button {
  justify-self: start;
}
.manual-project-msg {
  margin: 0;
  color: var(--ink-2);
}

.understanding-confirm {
  position: sticky;
  bottom: 0;
  z-index: 2;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
  padding: var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface);
  box-shadow: var(--shadow-sm);
}
.understanding-confirm-summary {
  display: flex;
  align-items: baseline;
  gap: var(--space-2);
}
.understanding-confirm-summary strong {
  font-size: var(--text-sm);
  color: var(--ink);
}
.understanding-confirm-summary small {
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.understanding-confirm-actions {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  flex-wrap: wrap;
}
.understanding-primary {
  min-height: 36px;
  padding: 0 var(--space-4);
  border: 1px solid var(--accent);
  border-radius: var(--radius-sm);
  background: var(--accent);
  color: var(--on-accent);
  font: inherit;
  font-size: var(--text-sm);
  font-weight: 650;
  cursor: pointer;
}
.understanding-primary:hover:not(:disabled) {
  background: var(--accent-hover);
  border-color: var(--accent-hover);
}

.understanding-meta-drawer {
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface);
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.understanding-meta-drawer > summary {
  cursor: pointer;
  color: var(--ink-3);
  font-weight: 500;
}
.meta-drawer-body {
  display: grid;
  gap: var(--space-2);
  margin-top: var(--space-3);
  padding-top: var(--space-2);
  border-top: 1px solid var(--line-soft);
}
.meta-line {
  margin: 0;
  font-size: var(--text-xs);
  line-height: var(--leading-ui);
  color: var(--ink-2);
}
.meta-checkbox {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  font-size: var(--text-xs);
  color: var(--ink-2);
  cursor: pointer;
}
.meta-section {
  display: grid;
  gap: var(--space-2);
  padding-top: var(--space-2);
  border-top: 1px solid var(--line-soft);
}
.understanding-chunks {
  display: grid;
  gap: var(--space-1);
  margin: 0;
  padding: 0;
  list-style: none;
}
.understanding-chunks li {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
  padding: var(--space-1) 0;
  font-size: var(--text-xs);
}
.understanding-observations {
  display: grid;
  gap: var(--space-2);
}
.understanding-observation-scope {
  display: grid;
  gap: var(--space-2);
}
.understanding-observation-item {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: var(--space-2);
  padding-block: var(--space-1);
  border-top: 1px solid var(--line-soft);
}
.understanding-observation-item p {
  margin: 0;
  color: var(--ink-2);
}
.understanding-observation-item :deep(.evidence-reader-panel) {
  grid-column: 1 / -1;
}

.understanding-panel :focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}

@media (max-width: 680px) {
  .understanding-edit-grid,
  .understanding-observation-item {
    grid-template-columns: 1fr;
  }
  .understanding-confirm {
    flex-direction: column;
    align-items: stretch;
  }
  .understanding-confirm-actions {
    justify-content: stretch;
  }
  .understanding-confirm-actions > button {
    flex: 1;
  }
}
</style>
