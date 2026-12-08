<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ApiError, request } from './api'
import {draftRecoveryText,recoveryForError,type AiRecovery} from './ai-recovery'
import DailyLifeComparison from './DailyLifeComparison.vue'
import AnalysisHistoryPanel from './AnalysisHistoryPanel.vue'
import {replacesAnalysisOnPaste,type AnalysisGenerationContext,type AnalysisGenerationRead,type AnalysisGenerationCurrent} from './analysis-history'
import PeriodInsights from './PeriodInsights.vue'
import SavedAnalyticsViews from './SavedAnalyticsViews.vue'
import { analyticsHash, readAnalyticsRoute, validAnalyticsDate } from './analytics-route'

const props = defineProps<{ cursor: number }>()
const emit = defineEmits<{ day: [date: string, batch: string] }>()
const today = new Date().toLocaleDateString('sv-SE')
const from = ref(today.slice(0, 4) + '-01-01')
const to = ref(today)
const rangeMode = ref<'year' | '30days' | '90days' | '12months' | 'custom'>('year')
const startMonth = ref(today.slice(0, 7))
const endMonth = ref(today.slice(0, 7))
const years = Array.from({ length: Number(today.slice(0, 4)) - 1999 + 1 }, (_, index) => String(Number(today.slice(0, 4)) + 1 - index))
const months = Array.from({ length: 12 }, (_, index) => String(index + 1).padStart(2, '0'))
const displayRange = computed(() => `${from.value} 至 ${to.value}`)
const appliedFrom = ref(''), appliedTo = ref(''), appliedBatch = ref('')
const batchSelectionExplicit = ref(false)
const rangePending = computed(() => !!appliedFrom.value && (from.value !== appliedFrom.value || to.value !== appliedTo.value))
const localDate = (date: Date) => `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`
function choosePreset(mode: 'year' | '30days' | '90days' | '12months') {
  rangeMode.value = mode
  const date = new Date(today + 'T12:00:00')
  if (mode === 'year') from.value = today.slice(0, 4) + '-01-01'
  else if (mode === '30days') { date.setDate(date.getDate() - 29); from.value = localDate(date) }
  else if (mode === '90days') { date.setDate(date.getDate() - 89); from.value = localDate(date) }
  else { date.setMonth(date.getMonth() - 11, 1); from.value = localDate(date) }
  to.value = today
  startMonth.value = from.value.slice(0, 7)
  endMonth.value = to.value.slice(0, 7)
  void load()
}
function chooseMonthBoundary(which: 'start' | 'end', part: 'year' | 'month', value: string) {
  rangeMode.value = 'custom'
  const current = which === 'start' ? startMonth : endMonth
  const [year, month] = current.value.split('-')
  current.value = part === 'year' ? `${value}-${month}` : `${year}-${value}`
  from.value = startMonth.value + '-01'
  const [endYear, endNumber] = endMonth.value.split('-').map(Number)
  to.value = localDate(new Date(endYear, endNumber, 0))
}
function editExactDate() {
  rangeMode.value = 'custom'
  if (from.value) startMonth.value = from.value.slice(0, 7)
  if (to.value) endMonth.value = to.value.slice(0, 7)
}
const busy = ref(false), error = ref(''), financeError = ref('')
const selectedBatch = ref(''), selectedMonth = ref('')
const selectedDay = ref('')
function persistRoute() {
  if (!appliedFrom.value || !appliedTo.value) return
  const hash = analyticsHash({ from: appliedFrom.value, to: appliedTo.value, batch: appliedBatch.value, selectedDay: selectedDay.value })
  if (location.hash !== hash) window.history.replaceState(null, '', hash)
}
function selectDay(date: string) { selectedDay.value = date; persistRoute() }
type RangeEvidence = { context_text: string; context_hash: string; memory_context?: {context_hash:string;selected_count:number;excluded_needs_review:number;omitted_budget_or_limit:number;candidate_window_truncated:boolean}; days: { date: string; evidence: { source_type: string; label: string; title: string; text: string; reference: string }[] }[]; omissions: { date: string; source_type: string; reason: string; count: number }[] }
type SavedRangeAnalysis = { id: string; body: string; context_text: string; context_hash: string; source_label: 'ChatGPT 手动整理' | 'Codex · ChatGPT' | 'API · 兼容通道' | 'Antigravity · Google'; revision: number;generation_context?:AnalysisGenerationContext|null }
type RangeAnalysisRead = { item: SavedRangeAnalysis | null; possibly_stale: boolean; current_context_hash?: string }&AnalysisGenerationRead
const rangeAnalysisFrom = ref(''), rangeAnalysisTo = ref('')
const rangeEvidence = ref<RangeEvidence | null>(null), savedRangeAnalysis = ref<SavedRangeAnalysis | null>(null)
const rangeRecovery=ref<AiRecovery|null>(null),rangeConnectionLoading=ref(false),rangeConnectionStatus=ref('')
const rangeGeneratedContext=ref(''),rangeQuestion=ref(''),rangeIncludeHistory=ref(true),rangeMetadata=ref<AnalysisGenerationContext|null>(null),rangeHistoryStale=ref<boolean|null>(null),rangeGenerationCurrent=ref<AnalysisGenerationCurrent|null>(null)
const rangeAnalysisBody = ref(''), rangeAnalysisSource = ref<'ChatGPT 手动整理' | 'Codex · ChatGPT' | 'API · 兼容通道' | 'Antigravity · Google'>('ChatGPT 手动整理')
const rangeAnalysisError = ref(''), rangeAnalysisBusy = ref(false), rangeAnalysisGenerated = ref(false), rangeAnalysisStale = ref(false), rangeAnalysisCopied = ref(false)
let rangeRequestGeneration=0,rangeInputRevision=0,rangeAlive=true
const loadedRangeQuery=ref('')
const rangeRequestSignature=()=>JSON.stringify([rangeAnalysisQuery().toString(),from.value,to.value,rangeQuestion.value,rangeIncludeHistory.value])
const rangeAnalysisLoaded = computed(() => !!rangeEvidence.value&&loadedRangeQuery.value===rangeAnalysisQuery().toString())
watch([rangeAnalysisBody,rangeAnalysisSource,rangeQuestion,rangeIncludeHistory],()=>{rangeInputRevision++},{flush:'sync'})
const rangeAnalysisDays = computed(() => rangeAnalysisFrom.value && rangeAnalysisTo.value ? Math.round((new Date(rangeAnalysisTo.value + 'T12:00:00').getTime() - new Date(rangeAnalysisFrom.value + 'T12:00:00').getTime()) / 86400000) + 1 : 0)
const rangeAnalysisValid = computed(() => rangeAnalysisFrom.value >= from.value && rangeAnalysisTo.value <= to.value && rangeAnalysisDays.value >= 1 && rangeAnalysisDays.value <= 31)
function rangeAnalysisQuery() {
  const query = new URLSearchParams({ from: rangeAnalysisFrom.value, to: rangeAnalysisTo.value })
  if (selectedBatch.value) query.set('finance_batch', selectedBatch.value)
  return query
}
function resetRangeAnalysisSelection() {
  rangeRequestGeneration++;rangeRecovery.value=null;rangeConnectionStatus.value='';rangeAnalysisBusy.value=false;loadedRangeQuery.value='';rangeMetadata.value=null;rangeHistoryStale.value=null;rangeGenerationCurrent.value=null;rangeIncludeHistory.value=true;rangeQuestion.value=''
  rangeAnalysisFrom.value = from.value
  const end = new Date(from.value + 'T12:00:00'); end.setDate(end.getDate() + 6)
  rangeAnalysisTo.value = localDate(end > new Date(to.value + 'T12:00:00') ? new Date(to.value + 'T12:00:00') : end)
  rangeEvidence.value = null; savedRangeAnalysis.value = null; rangeAnalysisBody.value = '';rangeGeneratedContext.value=''
  rangeAnalysisError.value = ''; rangeAnalysisGenerated.value = false; rangeAnalysisStale.value = false; rangeAnalysisCopied.value = false
}
async function loadRangeAnalysis():Promise<boolean> {
  if(rangeAnalysisBusy.value)return false
  if (!rangeAnalysisValid.value) { rangeAnalysisError.value = '请选择图表当前范围内连续 1 至 31 天的日期。'; return false }
  const current=++rangeRequestGeneration,signature=rangeRequestSignature(),inputRevision=rangeInputRevision,query=rangeAnalysisQuery().toString()
  rangeRecovery.value=null
  rangeAnalysisBusy.value = true; rangeAnalysisError.value = ''
  try {
    const [evidence, saved] = await Promise.all([
      request<RangeEvidence>('/range-analyses/context?' + query), request<RangeAnalysisRead>('/range-analyses?' + query)
    ])
    if(!rangeAlive||current!==rangeRequestGeneration||signature!==rangeRequestSignature())return false
    if(inputRevision!==rangeInputRevision){rangeAnalysisError.value='读取期间正文或来源标记已修改，已保留你的输入；请决定后重新载入。';return false}
    rangeEvidence.value = evidence;loadedRangeQuery.value=query;savedRangeAnalysis.value = saved.item; rangeAnalysisStale.value = saved.possibly_stale;rangeGeneratedContext.value=saved.item?.context_text||'';rangeMetadata.value=saved.item?.generation_context||null;rangeQuestion.value=saved.item?.generation_context?.question||'';rangeHistoryStale.value=saved.history_stale??null;rangeGenerationCurrent.value=saved.generation_current||null
    rangeAnalysisBody.value = saved.item?.body || ''; rangeAnalysisSource.value = saved.item?.source_label || 'ChatGPT 手动整理'; rangeAnalysisGenerated.value = !!saved.item&&saved.item.source_label !== 'ChatGPT 手动整理'
    return true
  } catch (cause) { if(rangeAlive&&current===rangeRequestGeneration&&signature===rangeRequestSignature())rangeAnalysisError.value = (cause as Error).message;return false }
  finally { if(rangeAlive&&current===rangeRequestGeneration)rangeAnalysisBusy.value = false }
}
async function generateRangeAnalysis() {
  if(rangeAnalysisBusy.value||!rangeAnalysisValid.value)return
  if (!rangeAnalysisLoaded.value && !await loadRangeAnalysis())return
  const current=++rangeRequestGeneration,signature=rangeRequestSignature(),query=rangeAnalysisQuery().toString(),inputRevision=rangeInputRevision,question=rangeQuestion.value.trim(),include_history=rangeIncludeHistory.value,requestedFrom=rangeAnalysisFrom.value,requestedTo=rangeAnalysisTo.value
  rangeAnalysisBusy.value = true;rangeRecovery.value=null; rangeAnalysisError.value = ''
  try {
    const generated = await request<{ body: string; context_text: string; context_hash: string; source_label: 'Codex · ChatGPT'|'API · 兼容通道'|'Antigravity · Google';generation_context?:AnalysisGenerationContext|null }>('/range-analyses/draft?' + query,{method:'POST',body:JSON.stringify({question,include_history}),timeoutMs:200000})
    if(!rangeAlive||current!==rangeRequestGeneration||signature!==rangeRequestSignature())return
    if(inputRevision!==rangeInputRevision){rangeAnalysisError.value='生成期间正文或来源标记已修改，已保留你的输入，没有用迟到的草稿覆盖。';return}
    if(generated.generation_context&&(generated.generation_context.from!==requestedFrom||generated.generation_context.to!==requestedTo||generated.generation_context.question!==question||generated.generation_context.include_history!==include_history))throw new Error('生成证据的范围、问题或历史选项未核对一致，未替换当前正文。')
    rangeMetadata.value=generated.generation_context||null;rangeHistoryStale.value=null;rangeGenerationCurrent.value=null
    rangeAnalysisBody.value = generated.body; rangeAnalysisSource.value = generated.source_label; rangeAnalysisGenerated.value = true; rangeAnalysisStale.value = false;rangeGeneratedContext.value=generated.context_text
  } catch (cause) { if(rangeAlive&&current===rangeRequestGeneration&&signature===rangeRequestSignature()&&inputRevision===rangeInputRevision){rangeRecovery.value=recoveryForError(cause);rangeAnalysisError.value = draftRecoveryText(cause); } }
  finally { if(rangeAlive&&current===rangeRequestGeneration)rangeAnalysisBusy.value = false }
}
async function saveRangeAnalysis() {
  if(rangeAnalysisBusy.value||!rangeAnalysisLoaded.value)return
  if (!rangeEvidence.value || !rangeAnalysisBody.value.trim()) { rangeAnalysisError.value = '请先载入证据，并填写要保存的分析。'; return }
  const current=++rangeRequestGeneration,signature=rangeRequestSignature(),query=rangeAnalysisQuery().toString(),inputRevision=rangeInputRevision
  const payload={body:rangeAnalysisBody.value.trim(),context_text:rangeGeneratedContext.value||rangeEvidence.value.context_text,source_label:rangeAnalysisSource.value,generation_context:rangeMetadata.value}
  rangeAnalysisBusy.value = true; rangeAnalysisError.value = ''
  try {
    const headers = { 'Idempotency-Key': crypto.randomUUID(), 'If-Match': `"${savedRangeAnalysis.value?.revision || 0}"` }
    const result = await request<{ item: SavedRangeAnalysis }>('/range-analyses?' + query, { method: 'PUT', headers, body: JSON.stringify(payload) })
    if(!rangeAlive||current!==rangeRequestGeneration||signature!==rangeRequestSignature())return
    savedRangeAnalysis.value = result.item
    if(inputRevision!==rangeInputRevision){rangeAnalysisError.value='发起保存时的正文已保存；期间的新输入仍保留，尚未保存。';return}
    rangeAnalysisBody.value = result.item.body;rangeMetadata.value=result.item.generation_context||null; rangeAnalysisStale.value = false
  } catch (cause) {
    if(!rangeAlive||current!==rangeRequestGeneration||signature!==rangeRequestSignature())return
    if (cause instanceof ApiError && cause.status === 412) rangeAnalysisError.value = '这段范围的已保存分析已在别处更新。请重新载入证据与已保存版本后比较再保存。'
    else rangeAnalysisError.value = (cause as Error).message
  } finally { if(rangeAlive&&current===rangeRequestGeneration)rangeAnalysisBusy.value = false }
}
async function refreshRangeConnection(){
  if(rangeConnectionLoading.value)return
  const signature=rangeRequestSignature();rangeConnectionLoading.value=true
  try{const result=await request<{connected:boolean;reason:string}>('/day-analyses/provider');if(rangeAlive&&signature===rangeRequestSignature())rangeConnectionStatus.value=result.reason}
  catch(cause){if(rangeAlive&&signature===rangeRequestSignature())rangeConnectionStatus.value=(cause as Error).message}
  finally{if(rangeAlive)rangeConnectionLoading.value=false}
}
function rangeAnalysisPaste(event:ClipboardEvent){if(replacesAnalysisOnPaste(event,rangeAnalysisBody.value))markRangeManual()}
function markRangeManual(){rangeAnalysisGenerated.value=false;rangeMetadata.value=null;rangeHistoryStale.value=null;rangeGenerationCurrent.value=null;rangeGeneratedContext.value=rangeEvidence.value?.context_text||'';rangeAnalysisSource.value='ChatGPT 手动整理'}
async function copyRangeAnalysis() {
  if (!rangeAnalysisBody.value.trim()) return
  try {
    await navigator.clipboard.writeText(rangeAnalysisBody.value)
    rangeAnalysisCopied.value = true
    window.setTimeout(() => { rangeAnalysisCopied.value = false }, 1800)
  } catch { rangeAnalysisError.value = '浏览器未允许复制。请在正文框中手动选择并复制。' }
}
type Month = { month: string; diaries: number; captures: number; daily_events: number; tasks: number; items: number }
type Report = { monthly: Month[]; totals: { diary_days: number; future_sources: number; undated_sources: number; empty_sources: number; undated_items: number }; categories: { kind: string; count: number; recorded_amount: number; known_amount_count: number }[]; projects: { id: string; title: string; completed_tasks: number; recorded_amount: number; known_amount_count: number; items: number }[] }
type Batch = { id: string; source_batch: string; observation_count: number }
type Bucket = { key: string; amount: number; group_count: number }
type Analysis = { summary: { candidate_expense: number; candidate_expense_group_count: number }; monthly: Bucket[]; daily: Bucket[] }
type ManicTimeTrend = { from: string; to: string; recorded_days: number; total_seconds: number; monthly: { month: string; recorded_days: number; total_seconds: number }[]; daily: { date: string; total_seconds: number }[]; applications: { common_id: number; name: string; seconds: number }[] }
const data = ref<Report | null>(null), batches = ref<Batch[]>([]), finance = ref<Analysis | null>(null)
const manicTime = ref<ManicTimeTrend | null>(null), manicTimeError = ref('')
const categoryNames = ref<Record<string, string>>({})
const fallbackNames: Record<string, string> = { device: '电子设备', box: '包装盒', game: '游戏', photo: '照片条目', ticket: '票据', trip: '行程', other: '其他收藏' }
const series = [
  { key: 'diaries' as const, label: '日记', color: 'var(--viz-1)' },
  { key: 'captures' as const, label: '随手记', color: 'var(--viz-2)' },
  { key: 'daily_events' as const, label: '每日事项', color: 'var(--viz-3)' },
  { key: 'tasks' as const, label: '已完成任务', color: 'var(--viz-4)' },
  { key: 'items' as const, label: '物品与足迹', color: 'var(--viz-5)' }
]
const money = (value: number) => '¥' + Number(value || 0).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
const count = (value: number) => Number(value || 0).toLocaleString('zh-CN')
const recordTotal = (month: Month) => series.reduce((sum, s) => sum + Number(month[s.key] || 0), 0)
const combined = computed(() => {
  const rows = new Map<string, { month: string; records: Month; expense: number; groups: number }>()
  for (const m of data.value?.monthly || []) rows.set(m.month, { month: m.month, records: m, expense: 0, groups: 0 })
  for (const bucket of finance.value?.monthly || []) {
    let row = rows.get(bucket.key)
    if (!row) {
      row = { month: bucket.key, records: { month: bucket.key, diaries: 0, captures: 0, daily_events: 0, tasks: 0, items: 0 }, expense: 0, groups: 0 }
      rows.set(bucket.key, row)
    }
    row.expense = Number(bucket.amount || 0)
    row.groups = Number(bucket.group_count || 0)
  }
  return [...rows.values()].sort((a, b) => a.month.localeCompare(b.month))
})
const recordMax = computed(() => Math.max(1, ...combined.value.map(row => recordTotal(row.records))))
const expenseMax = computed(() => Math.max(1, ...combined.value.map(row => row.expense)))
const chosenMonth = computed(() => combined.value.find(row => row.month === selectedMonth.value))
const chosenDays = computed(() => (finance.value?.daily || []).filter(day => day.key.startsWith(selectedMonth.value + '-')).sort((a, b) => a.key.localeCompare(b.key)))
const knownAmounts = computed(() => (data.value?.categories || []).reduce((sum, c) => sum + Number(c.known_amount_count || 0), 0))
const registeredAmount = computed(() => (data.value?.categories || []).reduce((sum, c) => sum + Number(c.recorded_amount || 0), 0))
const manicTimeSelectedMonth = ref('')
const manicTimeSelected = computed(() => manicTime.value?.monthly.find(month => month.month === manicTimeSelectedMonth.value) || null)
const manicTimeSelectedDays = computed(() => (manicTime.value?.daily || []).filter(day => day.date.startsWith(manicTimeSelectedMonth.value + '-')).sort((a, b) => a.date.localeCompare(b.date)))
const manicTimeMonthMax = computed(() => Math.max(1, ...(manicTime.value?.monthly || []).map(month => month.total_seconds)))
const duration = (seconds: number) => {
  const totalMinutes = Math.round(Number(seconds || 0) / 60)
  const hours = Math.floor(totalMinutes / 60)
  const minutes = totalMinutes % 60
  return hours ? `${hours} 小时${minutes ? ` ${minutes} 分` : ''}` : `${minutes} 分`
}
let generation = 0
async function loadFinance(current: number, fromDate: string, toDate: string, batch: string) {
  if (!batch) { finance.value = null; return }
  try {
    const query = new URLSearchParams({ batch, from: fromDate, to: toDate })
    const result = await request<Analysis>('/finance/analysis?' + query)
    if (current === generation) { finance.value = result; financeError.value = '' }
  } catch (cause) {
    if (current === generation) { finance.value = null; financeError.value = (cause as Error).message }
  }
}
async function loadManicTime(current: number, fromDate: string, toDate: string) {
  try {
    const query = new URLSearchParams({ from: fromDate, to: toDate })
    const result = await request<ManicTimeTrend>('/manictime/trend?' + query)
    if (current === generation) {
      manicTime.value = result
      manicTimeError.value = ''
      if (!result.monthly.some(month => month.month === manicTimeSelectedMonth.value)) manicTimeSelectedMonth.value = result.monthly.at(-1)?.month || ''
    }
  } catch (cause) {
    if (current === generation) {
      manicTime.value = null
      manicTimeError.value = (cause as Error).message
    }
  }
}
async function load() {
  const current = ++generation
  const fromDate = from.value, toDate = to.value
  data.value = null; finance.value = null; manicTime.value = null
  appliedFrom.value = ''; appliedTo.value = ''; appliedBatch.value = ''
  busy.value = true; error.value = ''; financeError.value = ''
  if (!validAnalyticsDate(fromDate) || !validAnalyticsDate(toDate) || fromDate > toDate) { error.value = '请选择有效日期，且开始日期不能晚于结束日期。'; busy.value = false; return }
  if ((new Date(toDate + 'T12:00:00').getTime() - new Date(fromDate + 'T12:00:00').getTime()) / 86400000 >= 730) { error.value = '统计范围最多为连续 730 天，请缩短起止日期。'; busy.value = false; return }
  try {
    const [report, categories, listed] = await Promise.all([
      request<Report>('/insights?from=' + fromDate + '&to=' + toDate),
      request<{ items: { code: string; label: string }[] }>('/collection-categories').catch(() => null),
      request<{ items: Batch[] }>('/finance/batches').catch(() => null)
    ])
    if (current !== generation) return
    data.value = report
    categoryNames.value = Object.fromEntries((categories?.items || []).map(c => [c.code, c.label]))
    batches.value = listed?.items || []
    if (!batchSelectionExplicit.value && !batches.value.some(b => b.id === selectedBatch.value)) selectedBatch.value = batches.value[0]?.id || ''
    const batch = selectedBatch.value
    await Promise.all([loadFinance(current, fromDate, toDate, batch), loadManicTime(current, fromDate, toDate)])
    if (current === generation) {
      appliedFrom.value = fromDate; appliedTo.value = toDate; appliedBatch.value = batch
      if (selectedDay.value < fromDate || selectedDay.value > toDate) selectedDay.value = ''
      persistRoute()
    }
    if (current === generation && !combined.value.some(row => row.month === selectedMonth.value)) selectedMonth.value = combined.value.at(-1)?.month || ''
  } catch (cause) {
    if (current === generation) error.value = (cause as Error).message
  } finally { if (current === generation) busy.value = false }
}
function changeBatch() {
  batchSelectionExplicit.value = true
  void load()
}
function applySavedView(view: { from_date: string; to_date: string; finance_batch_id: string | null; selected_day: string | null }) {
  batchSelectionExplicit.value = true
  from.value = view.from_date; to.value = view.to_date; selectedBatch.value = view.finance_batch_id || ''; selectedDay.value = view.selected_day || ''
  rangeMode.value = 'custom'; startMonth.value = view.from_date.slice(0, 7); endMonth.value = view.to_date.slice(0, 7)
  void load()
}
watch([from, to, selectedBatch], resetRangeAnalysisSelection)
watch([rangeAnalysisFrom,rangeAnalysisTo],()=>{rangeRequestGeneration++;rangeAnalysisBusy.value=false;loadedRangeQuery.value='';rangeEvidence.value=null;savedRangeAnalysis.value=null;rangeGeneratedContext.value='';rangeAnalysisError.value='';rangeRecovery.value=null;rangeConnectionStatus.value='';rangeMetadata.value=null;rangeHistoryStale.value=null;rangeGenerationCurrent.value=null},{flush:'sync'})
watch(() => props.cursor, load)
function onHashChange() {
  const seed = readAnalyticsRoute(location.hash)
  if (!seed) return
  if (seed.from === appliedFrom.value && seed.to === appliedTo.value && seed.batch === appliedBatch.value) {
    if (seed.selectedDay !== selectedDay.value) selectedDay.value = seed.selectedDay
    return
  }
  from.value = seed.from; to.value = seed.to; selectedBatch.value = seed.batch; batchSelectionExplicit.value = true; selectedDay.value = seed.selectedDay
  rangeMode.value = 'custom'; startMonth.value = seed.from.slice(0, 7); endMonth.value = seed.to.slice(0, 7)
  void load()
}
onMounted(() => {
  const seed = readAnalyticsRoute(location.hash)
  if (seed) { from.value = seed.from; to.value = seed.to; selectedBatch.value = seed.batch; batchSelectionExplicit.value = true; selectedDay.value = seed.selectedDay; rangeMode.value = 'custom'; startMonth.value = seed.from.slice(0, 7); endMonth.value = seed.to.slice(0, 7) }
  window.addEventListener('hashchange', onHashChange)
  resetRangeAnalysisSelection(); void load()
})
onUnmounted(() => {rangeAlive=false;rangeRequestGeneration++;window.removeEventListener('hashchange', onHashChange)})
</script>

<template>
  <section class="analysis-hero"><p class="analysis-kicker">生活 · 统计分析</p><h2>日子里留下了什么，钱花在哪里</h2><p>把记录和账单放在同一条时间轴上，按月看变化；点开月份，再回到具体的一天。</p></section>
  <div class="analysis-range" aria-label="生活分析时间范围">
    <div class="range-presets"><span>查看时段</span><button type="button" :aria-pressed="rangeMode === '30days'" @click="choosePreset('30days')">最近 30 天</button><button type="button" :aria-pressed="rangeMode === '90days'" @click="choosePreset('90days')">最近 90 天</button><button type="button" :aria-pressed="rangeMode === '12months'" @click="choosePreset('12months')">最近 12 个月</button><button type="button" :aria-pressed="rangeMode === 'year'" @click="choosePreset('year')">今年</button><strong>{{ rangePending ? '待查看：' : '当前：' }}{{ displayRange }}</strong></div>
    <form class="analysis-filter" @submit.prevent="load">
      <div class="month-pair"><span>自选起始月</span><label>年<select :value="startMonth.slice(0, 4)" aria-label="自选起始年" @change="chooseMonthBoundary('start', 'year', ($event.target as HTMLSelectElement).value)"><option v-for="year in years" :key="year" :value="year">{{ year }} 年</option></select></label><label>月<select :value="startMonth.slice(5)" aria-label="自选起始月" @change="chooseMonthBoundary('start', 'month', ($event.target as HTMLSelectElement).value)"><option v-for="month in months" :key="month" :value="month">{{ Number(month) }} 月</option></select></label></div>
      <div class="month-pair"><span>自选结束月</span><label>年<select :value="endMonth.slice(0, 4)" aria-label="自选结束年" @change="chooseMonthBoundary('end', 'year', ($event.target as HTMLSelectElement).value)"><option v-for="year in years" :key="year" :value="year">{{ year }} 年</option></select></label><label>月<select :value="endMonth.slice(5)" aria-label="自选结束月" @change="chooseMonthBoundary('end', 'month', ($event.target as HTMLSelectElement).value)"><option v-for="month in months" :key="month" :value="month">{{ Number(month) }} 月</option></select></label></div>
      <label v-if="batches.length" class="batch-choice">账单批次 <select v-model="selectedBatch" aria-label="统计账单批次" @change="changeBatch"><option value="">仅生活资料（不纳入账单）</option><option v-for="b in batches" :key="b.id" :value="b.id">{{ b.source_batch }} · {{ count(b.observation_count) }} 行</option></select></label>
      <button class="secondary" :disabled="busy">{{ busy ? '汇总中…' : '查看自选范围' }}</button>
      <details class="exact-range"><summary>按具体日期微调</summary><div><label>开始日期 <input v-model="from" type="date" aria-label="统计开始日期" required @change="editExactDate" /></label><label>结束日期 <input v-model="to" type="date" aria-label="统计结束日期" required @change="editExactDate" /></label></div></details>
    </form>
    <p class="range-note">{{ rangePending ? `图表当前仍显示 ${appliedFrom} 至 ${appliedTo}；点“查看自选范围”后更新。` : '生活记录和账单使用同一日期范围；账单一次只看一个导入批次。' }} 自选年月包含起始月第一天至结束月最后一天，最多连续 730 天。</p>
  </div>
  <SavedAnalyticsViews :from-date="appliedFrom" :to-date="appliedTo" :batch-id="appliedBatch" :selected-day="selectedDay" :batches="batches" @apply="applySavedView" />
  <p v-if="error" class="error-banner" role="alert">{{ error }}</p>
  <PeriodInsights v-if="appliedFrom && appliedTo" :applied-from="appliedFrom" :applied-to="appliedTo" :batch="appliedBatch" :current-trend="manicTime" :current-trend-error="manicTimeError" @day="emit('day', $event, appliedBatch)" />
  <DailyLifeComparison v-if="appliedFrom && appliedTo" :applied-from="appliedFrom" :applied-to="appliedTo" :batch="appliedBatch" :cursor="cursor" :selected-day="selectedDay" @select-day="selectDay" @day="emit('day', $event, appliedBatch)" />
  <template v-if="data">
    <section class="analysis-overview" aria-label="本期概览">
      <article><span>写过日记的日子</span><strong>{{ count(data.totals.diary_days) }}</strong><small>按日期去重</small></article>
      <article><span>生活记录</span><strong>{{ count(data.monthly.reduce((sum, row) => sum + recordTotal(row), 0)) }}</strong><small>日记、随手记、每日事项、已完成任务、物品与足迹</small></article>
      <article><span>账单候选支出</span><strong>{{ finance ? money(finance.summary.candidate_expense) : '—' }}</strong><small>{{ finance ? count(finance.summary.candidate_expense_group_count) + ' 组线索 · 单个所选批次' : '尚无可用账单分析' }}</small></article>
    </section>
    <section class="panel range-analysis" aria-labelledby="range-analysis-title">
      <header><div><p class="analysis-kicker">多日整理 · 人工确认</p><h2 id="range-analysis-title">把选中的几天放在一起看</h2><p>图表继续按上方时段显示；这里可从其中另选连续 1 至 31 天，汇集证据后手动整理或主动生成草稿。不会因为打开页面而调用模型。</p></div><span v-if="rangeAnalysisLoaded">{{ rangeAnalysisDays }} 天 · {{ selectedBatch ? '含所选账单批次' : '未选账单批次' }}</span></header>
      <form class="range-analysis-controls" @submit.prevent="loadRangeAnalysis">
        <label>分析开始日期 <input v-model="rangeAnalysisFrom" type="date" :min="from" :max="to" required /></label>
        <label>分析结束日期 <input v-model="rangeAnalysisTo" type="date" :min="from" :max="to" required /></label>
        <button class="secondary" :disabled="rangeAnalysisBusy">{{ rangeAnalysisBusy ? '读取中…' : '载入证据与已保存分析' }}</button>
      </form>
      <p class="range-analysis-note">当前图表范围：{{ from }} 至 {{ to }}（最多 730 天）；多日整理只读取上述范围内最多 31 天。账单批次沿用上方选择，留空时证据会明确标注未选择。</p>
      <p v-if="rangeAnalysisError" class="error-banner" role="alert">{{ rangeAnalysisError }} <button v-if="rangeRecovery?.category==='authentication'||rangeRecovery?.category==='configuration'" type="button" :disabled="rangeConnectionLoading||rangeAnalysisBusy" @click="refreshRangeConnection">{{rangeConnectionLoading?'读取连接状态…':'刷新连接状态'}}</button></p><p v-if="rangeConnectionStatus" class="range-analysis-note" role="status">{{rangeConnectionStatus}}</p>
      <template v-if="rangeAnalysisLoaded">
        <p v-if="rangeAnalysisStale" class="stale-notice">保存时使用的来源已变化。现有正文不会被覆盖；请对照下方最新证据后修改并重新保存。</p>
        <p v-if="rangeEvidence?.memory_context" class="range-analysis-note">当前有效记忆 {{rangeEvidence.memory_context.selected_count}} 条 · 待复核排除 {{rangeEvidence.memory_context.excluded_needs_review}} 条 · 预算省略 {{rangeEvidence.memory_context.omitted_budget_or_limit}} 条。记忆仅作背景，不代表在所选日期发生；仅在点击下方生成按钮时发送给模型。</p>
        <label class="range-analysis-answer">这次想了解什么（可选）<textarea v-model="rangeQuestion" maxlength="1000" rows="2" :disabled="rangeAnalysisBusy" placeholder="例如：这段时间与之前相比，哪些习惯有变化？"/></label><label><input v-model="rangeIncludeHistory" type="checkbox" :disabled="rangeAnalysisBusy" />检索相关历史作为参考（默认开启）</label><small>仅主动生成时检索；历史作为背景，不当作本区间发生的事实。</small><div class="range-analysis-actions"><button type="button" :disabled="rangeAnalysisBusy" @click="generateRangeAnalysis">{{ rangeAnalysisBusy ? '生成中…' : '生成 AI 草稿' }}</button><small>仅此按钮会请求模型；模型不可用时，可继续手动填写、复制或保存。</small></div>
        <label class="range-analysis-answer">{{ rangeAnalysisGenerated ? '生成草稿（请核对后修改）' : '分析正文' }}<textarea v-model="rangeAnalysisBody" @paste="rangeAnalysisPaste" rows="11" maxlength="50000" placeholder="基于已列出的证据写下观察、未确认处和下一步。不要把计划、候选账单或前台观测当作已确认事实。" /></label>
        <AnalysisHistoryPanel v-if="rangeAnalysisBody||savedRangeAnalysis" :metadata="rangeMetadata" :history-stale="rangeHistoryStale" :current="rangeGenerationCurrent"/><div class="range-analysis-save"><label>来源标记 <select v-model="rangeAnalysisSource" @change="rangeAnalysisSource==='ChatGPT 手动整理'&&markRangeManual()"><option value="ChatGPT 手动整理">ChatGPT 手动整理</option><option value="Codex · ChatGPT">Codex · ChatGPT</option><option value="Antigravity · Google">Antigravity · Google</option><option value="API · 兼容通道">API · 兼容通道</option></select></label><button type="button" class="secondary" :disabled="!rangeAnalysisBody.trim()" @click="copyRangeAnalysis">{{ rangeAnalysisCopied ? '已复制' : '复制正文' }}</button><button type="button" class="secondary" :disabled="rangeAnalysisBusy || !rangeAnalysisBody.trim()" @click="saveRangeAnalysis">{{ savedRangeAnalysis ? '保存修改' : '保存这份分析' }}</button><small v-if="savedRangeAnalysis">已保存版本 {{ savedRangeAnalysis.revision }} · {{ savedRangeAnalysis.source_label }}</small></div>
        <details class="range-evidence" open><summary>查看本次汇集的证据（{{ rangeEvidence?.days.reduce((count, day) => count + day.evidence.length, 0) || 0 }} 条）</summary><div v-for="day in rangeEvidence?.days" :key="day.date" class="range-evidence-day"><h3>{{ day.date }}</h3><p v-if="!day.evidence.length" class="subtle">当天没有读到可展示的资料。</p><ul v-else><li v-for="evidence in day.evidence" :key="evidence.reference"><strong>{{ evidence.label }}</strong><span v-if="evidence.title"> · {{ evidence.title }}</span><p>{{ evidence.text }}</p></li></ul></div><p v-if="rangeEvidence?.omissions.length" class="range-omissions">有 {{ rangeEvidence.omissions.length }} 类资料因数量、长度或读取失败未完整进入正文；生成和手动整理都不应把它们当作已分析。</p></details>
      </template>
    </section>
    <section class="panel analysis-main" aria-labelledby="comparison-title">
      <div class="analysis-title"><div><p class="analysis-kicker">月度对照</p><h2 id="comparison-title">生活记录与候选支出</h2></div><p>上行：记录条数　下行：人民币金额<br />两行分别缩放，只对照时间，不表示相关性或因果。</p></div>
      <div class="analysis-legend"><span v-for="s in series" :key="s.key"><i :style="{ background: s.color }" />{{ s.label }}</span><span class="finance-dot"><i />账单候选支出</span></div>
      <div v-if="!combined.length" class="empty"><p>所选时间还没有可以显示的生活记录或账单线索。</p></div>
      <div v-else class="comparison-scroller"><div class="comparison-grid" role="list" aria-label="逐月生活记录与候选支出">
        <button v-for="row in combined" :key="row.month" type="button" role="listitem" class="comparison-month" :class="{ chosen: selectedMonth === row.month }" :aria-label="row.month + '，生活记录 ' + recordTotal(row.records) + ' 条，账单候选支出 ' + money(row.expense)" :aria-pressed="selectedMonth === row.month" @click="selectedMonth = row.month">
          <span class="month-name">{{ row.month.slice(0, 4) }}<b>{{ row.month.slice(5) }} 月</b></span>
          <span class="record-track" :title="recordTotal(row.records) + ' 条生活记录'"><span class="record-stack" :style="{ width: recordTotal(row.records) / recordMax * 100 + '%' }"><i v-for="s in series" :key="s.key" :style="{ width: (recordTotal(row.records) ? Number(row.records[s.key]) / recordTotal(row.records) * 100 : 0) + '%', background: s.color }" /></span></span>
          <span class="track-value">{{ count(recordTotal(row.records)) }} 条</span>
          <span class="expense-track" :title="money(row.expense)"><i :style="{ width: row.expense / expenseMax * 100 + '%' }" /></span>
          <span class="track-value">{{ finance ? money(row.expense) : '无账单' }}</span>
        </button>
      </div></div>
      <div v-if="chosenMonth" class="month-focus">
        <h3>{{ selectedMonth.slice(0, 4) }} 年 {{ Number(selectedMonth.slice(5)) }} 月</h3>
        <p>{{ recordTotal(chosenMonth.records) }} 条生活记录 · {{ finance ? chosenMonth.groups + ' 组账单候选支出，' + money(chosenMonth.expense) : '账单尚未接入此统计' }}</p>
        <div class="month-composition"><span v-for="s in series" :key="s.key"><i :style="{ background: s.color }" />{{ s.label }} {{ chosenMonth.records[s.key] }}</span></div>
        <div v-if="chosenDays.length" class="day-links"><p>这一月的账单线索 · 点日期看当天所有资料</p><button v-for="day in chosenDays" :key="day.key" type="button" @click="emit('day', day.key, selectedBatch)"><strong>{{ day.key.slice(8) }} 日</strong><span>{{ money(day.amount) }}</span><small>{{ day.group_count }} 组</small></button></div>
        <p v-else class="subtle">本月没有纳入候选支出的账单日期；可在生活时间里打开任意一天。</p>
      </div>
      <p v-if="financeError" class="analysis-hint">账单分析暂时无法读取：{{ financeError }}。生活记录仍可查看。</p>
      <p v-else-if="!batches.length" class="analysis-hint">尚未载入账单批次。载入后，月度候选支出会与生活记录并列显示。</p>
      <details class="analysis-method"><summary>数字如何计算</summary><p>日记按非空文档数计，同一天可以有多篇；任务只统计当前已完成状态。账单只分析所选的一个导入批次，按同平台交易编号和方向归组；已排除能识别的转账、退款、失败记录及重复导出行。它不是已确认消费或净收支，跨平台同笔交易还可能重复。</p></details>
    </section>
    <section class="panel manic-time-trend" aria-labelledby="manic-time-trend-title">
      <header class="manic-time-trend-head"><div><p class="analysis-kicker">电脑使用 · 独立来源</p><h2 id="manic-time-trend-title">ManicTime 前台应用趋势</h2><p>记录已同步日期中应用处于前台的时长，用来回看电脑使用。它不读取窗口标题或截图，也不等于 Steam 实际游玩时长。</p></div><p v-if="manicTime" class="manic-time-total"><strong>{{ duration(manicTime.total_seconds) }}</strong><span>{{ manicTime.recorded_days }} 个已记录日</span></p></header>
      <p v-if="manicTimeError" class="analysis-hint">电脑应用趋势暂时无法读取：{{ manicTimeError }}。其余生活与花销分析仍可使用。</p>
      <p v-else-if="!manicTime?.monthly.length" class="empty manic-time-empty">所选日期内还没有已同步的 ManicTime 前台应用记录。同步后，这里只显示电脑应用时长；Steam 接入后会作为另一项独立数据出现。</p>
      <template v-else>
        <div class="manic-time-layout">
          <div class="manic-time-months" role="list" aria-label="按月电脑应用前台时长">
            <button v-for="month in manicTime.monthly" :key="month.month" type="button" role="listitem" :class="{ chosen: manicTimeSelectedMonth === month.month }" :aria-pressed="manicTimeSelectedMonth === month.month" @click="manicTimeSelectedMonth = month.month">
              <span>{{ month.month.slice(0, 4) }}<b>{{ Number(month.month.slice(5)) }} 月</b></span><i><b :style="{ width: month.total_seconds / manicTimeMonthMax * 100 + '%' }" /></i><strong>{{ duration(month.total_seconds) }}</strong><small>{{ month.recorded_days }} 日</small>
            </button>
          </div>
          <aside class="manic-time-app-ranking" aria-label="前台应用时长排名"><h3>时长最多的应用</h3><ol><li v-for="(app, index) in manicTime.applications.slice(0, 8)" :key="app.common_id"><span><b>{{ index + 1 }}</b>{{ app.name }}</span><strong>{{ duration(app.seconds) }}</strong></li></ol><p v-if="!manicTime.applications.length" class="subtle">已同步日期没有可显示的应用名称。</p></aside>
        </div>
        <div v-if="manicTimeSelected" class="manic-time-days"><div><h3>{{ manicTimeSelected.month.slice(0, 4) }} 年 {{ Number(manicTimeSelected.month.slice(5)) }} 月</h3><p>{{ manicTimeSelected.recorded_days }} 个已记录日 · 合计 {{ duration(manicTimeSelected.total_seconds) }}</p></div><div><button v-for="day in manicTimeSelectedDays" :key="day.date" type="button" @click="emit('day', day.date, selectedBatch)"><strong>{{ day.date.slice(8) }} 日</strong><span>{{ duration(day.total_seconds) }}</span></button><p v-if="!manicTimeSelectedDays.length" class="subtle">本月没有可打开的已记录日。</p></div></div>
      </template>
    </section>
    <div class="analysis-secondary"><section class="panel analysis-category"><h2>物品与足迹</h2><p>手工登记的种类与数量。</p><div v-for="c in data.categories" :key="c.kind" class="category-stat"><span>{{ categoryNames[c.kind] || fallbackNames[c.kind] || c.kind }}</span><meter :value="c.count" :max="Math.max(1, ...data.categories.map(x => x.count))" /><strong>{{ c.count }}</strong></div><p v-if="!data.categories.length" class="subtle">登记物品并填写日期后，这里会出现分类。</p><p v-if="knownAmounts" class="subtle">物品手工登记金额：{{ money(registeredAmount) }}。这不是账单支出。</p></section>
      <section class="panel analysis-category"><h2>这份分析还缺什么</h2><p>ManicTime 应用前台时长已单独展示；Steam 实际游戏时长、AI 对话和屏幕截图尚未接入，也没有可靠的跨平台同笔支付配对。图表只描述现有记录，不能推断生活质量或支出原因。</p><details><summary>来源日期与数据覆盖</summary><p>{{ data.totals.future_sources }} 篇来源日期在未来 · {{ data.totals.undated_sources }} 篇日期未识别 · {{ data.totals.empty_sources }} 篇为空白 · {{ data.totals.undated_items }} 个物品/足迹条目未填写日期。</p><p>无法确定日期的原文留在资料库，不会强行分配到某一天。</p></details></section></div>
    <details class="panel analysis-extra"><summary>查看项目任务与物品的登记关系</summary><p>以下只并列显示同一项目关联的已完成任务、物品和手工登记金额，不代表任务完成带来了这些消费。</p><div class="table-scroll"><table><thead><tr><th>项目</th><th>已完成任务</th><th>关联物品</th><th>物品登记金额</th></tr></thead><tbody><tr v-for="p in data.projects" :key="p.id"><td>{{ p.title }}</td><td>{{ p.completed_tasks }}</td><td>{{ p.items }}</td><td>{{ p.known_amount_count ? money(p.recorded_amount) : '未登记' }}</td></tr></tbody></table></div><p v-if="!data.projects.length">尚无关联项目资料。</p></details>
  </template>
</template>

<style scoped>
.analysis-hero{
  padding:var(--space-2) 0 var(--space-5);
}
.analysis-kicker{
  margin:0 0 var(--space-2);
  color:var(--ink-3);
  font-size:var(--text-xs);
  font-weight:650;
  letter-spacing:.1em;
}
.analysis-hero h2{
  margin:0 0 var(--space-2);
  font-family:var(--font-display);
  font-size:var(--text-2xl);
  font-weight:700;
  letter-spacing:-.025em;
  line-height:var(--leading-tight);
  color:var(--ink);
}
.analysis-hero p:last-child{
  margin:0;
  max-width:66ch;
  font-size:var(--text-sm);
  color:var(--ink-3);
  line-height:var(--leading-ui);
}

.analysis-range{
  padding:var(--space-4) var(--space-5);
  margin-bottom:var(--space-5);
  border:1px solid var(--line);
  border-radius:var(--radius-lg);
  background:var(--surface);
  box-shadow:var(--shadow-xs);
}
.range-presets{
  display:flex;
  gap:var(--space-2);
  align-items:center;
  flex-wrap:wrap;
  margin-bottom:var(--space-3);
  padding-bottom:var(--space-3);
  border-bottom:1px solid var(--line-soft);
}
.range-presets>span{
  font-size:var(--text-xs);
  font-weight:650;
  color:var(--ink-3);
  margin-right:var(--space-1);
}
.range-presets button{
  min-height:32px;
  padding:0 var(--space-3);
  border:1px solid var(--line);
  border-radius:var(--radius-pill);
  background:var(--surface);
  color:var(--ink-2);
  font-size:var(--text-xs);
  font-weight:550;
  cursor:pointer;
  transition:border-color var(--motion-fast) var(--motion-ease),background-color var(--motion-fast) var(--motion-ease),color var(--motion-fast) var(--motion-ease);
}
.range-presets button:hover{
  border-color:var(--line-strong);
  color:var(--ink);
}
.range-presets button[aria-pressed=true]{
  border-color:var(--accent-line);
  background:var(--accent-soft);
  color:var(--accent-ink);
  font-weight:650;
}
.range-presets strong{
  margin-left:auto;
  padding:3px var(--space-3);
  border-radius:var(--radius-pill);
  background:var(--surface-2);
  border:1px solid var(--line-soft);
  font-size:var(--text-xs);
  color:var(--ink-2);
  font-weight:600;
  font-variant-numeric:tabular-nums;
}

.analysis-filter{
  display:flex;
  gap:var(--space-3);
  align-items:end;
  flex-wrap:wrap;
}
.analysis-filter label{
  display:flex;
  flex-direction:column;
  gap:var(--space-1);
  font-size:var(--text-xs);
  color:var(--ink-3);
  font-weight:550;
}
.analysis-filter input,.analysis-filter select{
  min-height:38px;
  max-width:240px;
  padding:0 var(--space-2);
  border:1px solid var(--line);
  border-radius:var(--radius-sm);
  background:var(--surface-2);
  color:var(--ink);
  font-size:var(--text-sm);
  font-variant-numeric:tabular-nums;
}
.analysis-filter button{min-height:38px}
.month-pair{display:flex;align-items:end;gap:var(--space-2)}
.month-pair>span{
  align-self:center;
  font-size:var(--text-xs);
  font-weight:600;
  color:var(--ink-2);
  white-space:nowrap;
}
.month-pair select{min-width:78px}
.batch-choice{min-width:200px;max-width:300px}
.batch-choice select{width:100%}
.exact-range{
  flex-basis:100%;
  font-size:var(--text-xs);
  color:var(--ink-3);
}
.exact-range>summary{
  cursor:pointer;
  width:max-content;
  color:var(--accent-ink);
  font-weight:600;
}
.exact-range>div{
  display:flex;
  gap:var(--space-3);
  flex-wrap:wrap;
  margin-top:var(--space-2);
}
.range-note{
  margin:var(--space-3) 0 0;
  font-size:var(--text-xs);
  color:var(--ink-3);
  line-height:var(--leading-ui);
}

.analysis-overview{
  display:grid;
  grid-template-columns:repeat(3,minmax(0,1fr));
  gap:var(--space-4);
  margin-bottom:var(--space-5);
}
.analysis-overview article{
  display:flex;
  flex-direction:column;
  gap:var(--space-2);
  min-width:0;
  padding:var(--space-5);
  border:1px solid var(--line);
  border-radius:var(--radius-lg);
  background:var(--surface);
  box-shadow:var(--shadow-xs);
}
.analysis-overview span{
  font-size:var(--text-xs);
  font-weight:600;
  color:var(--ink-3);
}
.analysis-overview strong{
  font-size:var(--text-3xl);
  line-height:1.15;
  font-weight:700;
  letter-spacing:-.03em;
  font-variant-numeric:tabular-nums;
  color:var(--ink);
  overflow-wrap:anywhere;
}
.analysis-overview small{
  font-size:var(--text-xs);
  color:var(--ink-3);
  line-height:1.5;
}

.analysis-main,.manic-time-trend,.range-analysis,.analysis-category,.analysis-extra{
  border-radius:var(--radius-lg);
}
.analysis-main{
  padding:var(--space-6);
  margin-bottom:var(--space-5);
}
.analysis-title{
  display:flex;
  justify-content:space-between;
  align-items:flex-end;
  gap:var(--space-4);
}
.analysis-title h2{
  margin:0;
  font-family:var(--font-display);
  font-size:var(--text-2xl);
  font-weight:700;
  letter-spacing:-.025em;
  color:var(--ink);
}
.analysis-title>p{
  margin:0;
  font-size:var(--text-xs);
  line-height:1.65;
  color:var(--ink-3);
  text-align:right;
}
.analysis-legend{
  display:flex;
  gap:var(--space-3);
  flex-wrap:wrap;
  margin:var(--space-4) 0;
  font-size:var(--text-xs);
  color:var(--ink-2);
}
.analysis-legend span,.month-composition span{
  display:inline-flex;
  align-items:center;
  gap:6px;
}
.analysis-legend i,.month-composition i{
  display:inline-block;
  width:8px;
  height:8px;
  border-radius:var(--radius-pill);
}
.analysis-legend .finance-dot i{background:var(--warning-solid)}
.comparison-scroller{overflow-x:auto}
.comparison-grid{
  display:flex;
  flex-direction:column;
  gap:4px;
  min-width:540px;
}
.comparison-month{
  width:100%;
  display:grid;
  grid-template-columns:90px minmax(100px,1fr) 74px minmax(100px,1fr) 110px;
  align-items:center;
  gap:var(--space-3);
  padding:var(--space-2) var(--space-3);
  border:1px solid transparent;
  border-radius:var(--radius-sm);
  background:transparent;
  color:var(--ink);
  text-align:left;
  cursor:pointer;
  transition:background-color var(--motion-fast) var(--motion-ease),border-color var(--motion-fast) var(--motion-ease);
}
.comparison-month:hover{
  background:var(--surface-2);
  border-color:var(--line-soft);
}
.comparison-month.chosen{
  background:var(--accent-soft);
  border-color:var(--accent-line);
}
.month-name{
  font-size:var(--text-xs);
  color:var(--ink-3);
  font-variant-numeric:tabular-nums;
}
.month-name b{
  display:block;
  color:var(--ink);
  font-size:var(--text-md);
}
.record-track,.expense-track{
  height:12px;
  display:block;
  background:var(--surface-3);
  border-radius:var(--radius-pill);
  overflow:hidden;
}
.record-stack{display:flex;height:100%;min-width:0}
.record-stack i{height:100%;display:block}
.expense-track i{
  height:100%;
  display:block;
  background:var(--warning-solid);
  border-radius:var(--radius-pill);
  min-width:0;
}
.track-value{
  font-size:var(--text-xs);
  color:var(--ink-2);
  font-variant-numeric:tabular-nums;
  white-space:nowrap;
}
.month-focus{
  margin-top:var(--space-5);
  padding:var(--space-5);
  border:1px solid var(--line-soft);
  border-radius:var(--radius-md);
  background:var(--surface-2);
}
.month-focus h3{
  margin:0 0 var(--space-1);
  font-size:var(--text-lg);
  font-weight:700;
  color:var(--ink);
}
.month-focus p{
  margin:0;
  font-size:var(--text-xs);
  color:var(--ink-2);
  font-variant-numeric:tabular-nums;
}
.month-composition{
  display:flex;
  gap:var(--space-3);
  flex-wrap:wrap;
  margin:var(--space-3) 0;
  font-size:var(--text-xs);
  color:var(--ink-2);
}
.day-links{
  padding-top:var(--space-3);
  border-top:1px solid var(--line-soft);
}
.day-links>p{
  margin:0 0 var(--space-2);
  font-weight:600;
  color:var(--ink-2);
}
.day-links button{
  display:inline-flex;
  align-items:center;
  gap:var(--space-2);
  margin:0 var(--space-2) var(--space-2) 0;
  padding:var(--space-2) var(--space-3);
  border:1px solid var(--line);
  border-radius:var(--radius-sm);
  background:var(--surface);
  color:var(--ink);
  font-variant-numeric:tabular-nums;
  cursor:pointer;
}
.day-links button:hover{
  border-color:var(--accent-line);
  background:var(--accent-soft);
}
.day-links button strong,.day-links button span{font-size:var(--text-xs)}
.day-links button small{font-size:var(--text-xs);color:var(--ink-3)}

.analysis-hint,.analysis-method,.subtle{
  font-size:var(--text-xs);
  color:var(--ink-3);
  line-height:1.7;
}
.analysis-hint{margin:var(--space-3) 0 0}
.analysis-method{margin-top:var(--space-4)}
.analysis-method p{max-width:790px}
.analysis-secondary{
  display:grid;
  grid-template-columns:1fr 1fr;
  gap:var(--space-4);
}
.analysis-category{padding:var(--space-5)}
.analysis-category h2{
  margin:0 0 var(--space-2);
  font-size:var(--text-lg);
  font-weight:700;
  color:var(--ink);
}
.analysis-category>p{
  font-size:var(--text-xs);
  line-height:1.75;
  color:var(--ink-2);
}
.analysis-category details{
  margin-top:var(--space-3);
  font-size:var(--text-xs);
  line-height:1.7;
  color:var(--ink-2);
}
.analysis-extra{
  padding:var(--space-5);
  margin-top:var(--space-5);
  font-size:var(--text-xs);
  line-height:1.7;
  color:var(--ink-2);
}
.analysis-extra>summary{
  cursor:pointer;
  font-size:var(--text-sm);
  font-weight:650;
  color:var(--ink);
}
.analysis-extra table{width:100%}

/* ── ManicTime Trend Card ─────────────────────────────────── */
.manic-time-trend{
  padding:var(--space-6);
  margin:var(--space-5) 0;
}
.manic-time-trend-head{
  display:flex;
  justify-content:space-between;
  gap:var(--space-5);
  align-items:flex-start;
  margin-bottom:var(--space-5);
}
.manic-time-trend-head h2{
  margin:0 0 var(--space-2);
  font-family:var(--font-display);
  font-size:var(--text-2xl);
  font-weight:700;
  letter-spacing:-.025em;
  color:var(--ink);
}
.manic-time-trend-head p:last-child{
  max-width:68ch;
  margin:0;
  color:var(--ink-3);
  font-size:var(--text-xs);
  line-height:1.7;
}
.manic-time-total{
  display:grid;
  justify-items:end;
  white-space:nowrap;
  margin:0;
  font-variant-numeric:tabular-nums;
}
.manic-time-total strong{
  font-size:var(--text-2xl);
  font-weight:700;
  letter-spacing:-.03em;
  color:var(--ink);
}
.manic-time-total span{
  margin-top:var(--space-1);
  font-size:var(--text-xs);
  color:var(--ink-3);
}
.manic-time-layout{
  display:grid;
  grid-template-columns:minmax(0,1fr) minmax(240px,.54fr);
  gap:var(--space-6);
  padding:var(--space-4) 0;
  border-top:1px solid var(--line-soft);
  border-bottom:1px solid var(--line-soft);
}
.manic-time-months{display:grid;gap:4px}
.manic-time-months button{
  display:grid;
  grid-template-columns:68px minmax(100px,1fr) 96px 40px;
  align-items:center;
  gap:var(--space-2);
  padding:var(--space-2);
  border:1px solid transparent;
  border-radius:var(--radius-sm);
  background:transparent;
  color:var(--ink);
  text-align:left;
  font-variant-numeric:tabular-nums;
  cursor:pointer;
}
.manic-time-months button:hover{
  background:var(--surface-2);
  border-color:var(--line-soft);
}
.manic-time-months button.chosen{
  background:var(--accent-soft);
  border-color:var(--accent-line);
}
.manic-time-months button>span{font-size:var(--text-xs);color:var(--ink-3)}
.manic-time-months button>span b{display:block;font-size:var(--text-md);color:var(--ink)}
.manic-time-months i{
  height:10px;
  border-radius:var(--radius-pill);
  background:var(--surface-3);
  overflow:hidden;
}
.manic-time-months i b{
  display:block;
  height:100%;
  border-radius:var(--radius-pill);
  background:var(--viz-1);
}
.manic-time-months strong{
  font-size:var(--text-xs);
  font-weight:600;
  color:var(--ink-2);
  white-space:nowrap;
}
.manic-time-months small{
  font-size:var(--text-xs);
  color:var(--ink-3);
  text-align:right;
}
.manic-time-app-ranking{
  border-left:1px solid var(--line-soft);
  padding-left:var(--space-5);
}
.manic-time-app-ranking h3,.manic-time-days h3{
  margin:0 0 var(--space-3);
  font-size:var(--text-md);
  font-weight:700;
  color:var(--ink);
}
.manic-time-app-ranking ol{list-style:none;padding:0;margin:0}
.manic-time-app-ranking li{
  display:flex;
  justify-content:space-between;
  gap:var(--space-3);
  padding:var(--space-2) 0;
  border-bottom:1px solid var(--line-soft);
  font-size:var(--text-xs);
  font-variant-numeric:tabular-nums;
}
.manic-time-app-ranking li span{
  min-width:0;
  overflow:hidden;
  text-overflow:ellipsis;
  white-space:nowrap;
  color:var(--ink-2);
}
.manic-time-app-ranking li span b{
  display:inline-grid;
  place-items:center;
  width:18px;
  height:18px;
  margin-right:var(--space-2);
  border-radius:var(--radius-pill);
  background:var(--surface-3);
  color:var(--ink-2);
  font-size:var(--text-xs);
}
.manic-time-app-ranking li strong{
  font-size:var(--text-xs);
  white-space:nowrap;
  color:var(--ink);
}
.manic-time-days{
  display:grid;
  grid-template-columns:190px minmax(0,1fr);
  gap:var(--space-5);
  padding-top:var(--space-4);
}
.manic-time-days p{
  margin:0;
  font-size:var(--text-xs);
  color:var(--ink-3);
  line-height:1.6;
}
.manic-time-days>div:last-child{
  display:flex;
  gap:var(--space-2);
  flex-wrap:wrap;
}
.manic-time-days button{
  display:grid;
  gap:2px;
  padding:var(--space-2) var(--space-3);
  border:1px solid var(--line);
  border-radius:var(--radius-sm);
  background:var(--surface);
  color:var(--ink-2);
  text-align:left;
  font-variant-numeric:tabular-nums;
  cursor:pointer;
}
.manic-time-days button:hover{
  border-color:var(--accent-line);
  background:var(--accent-soft);
}
.manic-time-days button strong,.manic-time-days button span{font-size:var(--text-xs)}
.manic-time-days button strong{color:var(--ink)}
.manic-time-empty{
  margin:0;
  padding:var(--space-4) 0;
  border-block:1px solid var(--line-soft);
}

/* ── AI Range Analysis Workspace ──────────────────────────── */
.range-analysis{
  padding:var(--space-6);
  margin:var(--space-5) 0;
}
.range-analysis>header{
  display:flex;
  justify-content:space-between;
  gap:var(--space-4);
  align-items:flex-start;
}
.range-analysis h2{
  margin:0 0 var(--space-2);
  font-family:var(--font-display);
  font-size:var(--text-2xl);
  font-weight:700;
  letter-spacing:-.025em;
  color:var(--ink);
}
.range-analysis header p:last-child{
  max-width:70ch;
  margin:0;
  color:var(--ink-3);
  font-size:var(--text-xs);
  line-height:1.7;
}
.range-analysis>header>span{
  padding:5px var(--space-3);
  border:1px solid var(--signal-line);
  border-radius:var(--radius-pill);
  background:var(--signal-soft);
  color:var(--signal-ink);
  font-size:var(--text-xs);
  font-weight:600;
  white-space:nowrap;
}
.range-analysis-controls{
  display:flex;
  gap:var(--space-3);
  align-items:end;
  flex-wrap:wrap;
  margin-top:var(--space-4);
  padding:var(--space-4);
  border:1px solid var(--line-soft);
  border-radius:var(--radius-md);
  background:var(--surface-2);
}
.range-analysis-controls label,.range-analysis-answer,.range-analysis-save label{
  display:flex;
  flex-direction:column;
  gap:var(--space-1);
  font-size:var(--text-xs);
  color:var(--ink-2);
  font-weight:600;
}
.range-analysis-controls input,.range-analysis-save select{
  min-height:38px;
  padding:0 var(--space-2);
  border:1px solid var(--line);
  border-radius:var(--radius-sm);
  background:var(--surface);
  color:var(--ink);
  font-size:var(--text-sm);
  font-variant-numeric:tabular-nums;
}
.range-analysis-note{
  margin:var(--space-3) 0 0;
  font-size:var(--text-xs);
  color:var(--ink-3);
  line-height:1.65;
}
.range-analysis .error-banner{margin-top:var(--space-3)}
.stale-notice{
  margin:var(--space-4) 0 0;
  padding:var(--space-3);
  border:1px solid var(--warning-line);
  border-radius:var(--radius-sm);
  background:var(--warning-bg);
  color:var(--warning);
  font-size:var(--text-xs);
  line-height:1.6;
}
.range-analysis-actions{
  display:flex;
  gap:var(--space-3);
  align-items:center;
  flex-wrap:wrap;
  margin-top:var(--space-4);
}
.range-analysis-actions>button{
  min-height:38px;
  padding:0 var(--space-4);
  border:1px solid var(--accent);
  border-radius:var(--radius-sm);
  background:var(--accent);
  color:var(--on-accent);
  font-size:var(--text-sm);
  font-weight:600;
  cursor:pointer;
}
.range-analysis-actions>button:hover:not(:disabled){background:var(--accent-hover)}
.range-analysis-actions>button:disabled{opacity:.55;cursor:not-allowed}
.range-analysis-actions small,.range-analysis-save small{
  font-size:var(--text-xs);
  color:var(--ink-3);
}
.range-analysis-answer{
  margin-top:var(--space-4);
  color:var(--ink);
  font-weight:650;
}
.range-analysis-answer textarea{
  width:100%;
  resize:vertical;
  min-height:200px;
  padding:var(--space-3);
  border:1px solid var(--line);
  border-radius:var(--radius-md);
  background:var(--surface);
  color:var(--ink);
  font-family:var(--font-sans);
  font-size:var(--text-sm);
  line-height:var(--leading-read);
}
.range-analysis-answer textarea:focus{
  outline:none;
  border-color:var(--accent);
  box-shadow:var(--ring);
}
.range-analysis-save{
  display:flex;
  gap:var(--space-3);
  align-items:end;
  flex-wrap:wrap;
  margin-top:var(--space-3);
  padding-top:var(--space-3);
  border-top:1px solid var(--line-soft);
}
.range-analysis-save select{min-width:170px}
.range-evidence{
  margin-top:var(--space-5);
  border-top:1px solid var(--line-soft);
  padding-top:var(--space-4);
  font-size:var(--text-xs);
  color:var(--ink-2);
}
.range-evidence>summary{
  cursor:pointer;
  font-size:var(--text-sm);
  font-weight:650;
  color:var(--ink);
}
.range-evidence-day{
  padding:var(--space-3) 0;
  border-bottom:1px solid var(--line-soft);
}
.range-evidence-day h3{
  margin:0 0 var(--space-2);
  font-size:var(--text-sm);
  font-weight:700;
  color:var(--ink);
  font-variant-numeric:tabular-nums;
}
.range-evidence-day ul{padding-left:18px;margin:0}
.range-evidence-day li{padding:4px 0}
.range-evidence-day li strong{color:var(--ink)}
.range-evidence-day li p{
  margin:4px 0 0;
  white-space:pre-wrap;
  color:var(--ink-2);
  line-height:1.65;
}
.range-omissions{
  margin:var(--space-3) 0 0;
  color:var(--ink-3);
  line-height:1.6;
}

@media (max-width:750px){
  .analysis-overview,.analysis-secondary{grid-template-columns:1fr}
  .analysis-overview{gap:var(--space-3)}
  .analysis-overview article{padding:var(--space-4)}
  .analysis-title{display:block}
  .analysis-title>p{text-align:left;margin-top:var(--space-2)}
  .analysis-main,.manic-time-trend,.range-analysis{padding:var(--space-4)}
  .analysis-range{padding:var(--space-4)}
  .range-presets strong{width:100%;margin-left:0}
  .month-pair{width:100%;flex-wrap:wrap}
  .month-pair>span{width:100%}
  .month-pair label{flex:1}
  .month-pair select{width:100%;max-width:none}
  .analysis-filter label{flex:1;min-width:110px}
  .analysis-filter input,.analysis-filter select{width:100%;max-width:none}
  .batch-choice{max-width:none;flex-basis:100%}
  .manic-time-trend-head{display:block}
  .manic-time-total{justify-items:start;margin-top:var(--space-3)}
  .manic-time-layout,.manic-time-days{grid-template-columns:1fr;gap:var(--space-4)}
  .manic-time-app-ranking{padding:var(--space-4) 0 0;border-left:0;border-top:1px solid var(--line-soft)}
  .manic-time-months button{grid-template-columns:58px minmax(75px,1fr) 82px 34px;gap:6px;padding-inline:4px}
  .range-analysis>header{display:block}
  .range-analysis>header>span{display:inline-block;margin-top:var(--space-3)}
  .range-analysis-controls label{flex:1;min-width:130px}
  .range-analysis-controls input{width:100%}
  .range-analysis-answer textarea{min-height:170px}
}
</style>
