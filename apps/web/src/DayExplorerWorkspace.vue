<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import Icon from './Icon.vue'
import { request } from './api'
import { readDayWindow } from './day-explorer-cache'
import DayStoryCard from './DayStoryCard.vue'
import { cleanTechnicalPreview, evidenceDisplay, withoutRepeatedHeading } from './evidence-display'
import { validRouteDate } from './route'
import { rememberReadingPosition, restoreReadingPosition } from './reading-return'
import { addDays, boundedRange, dayCount, dates, monthRange, moveMonth, monthGrid } from './day-explorer-dates'

const props = defineProps<{ cursor: number; ready?: boolean; seedDate?: string; seedCounter?: number; initialMode?: 'day' | 'month' }>()
const emit = defineEmits<{
  detail: [date: string, batch: string]
  focusChange: [date: string]
  composeRecord: [date: string]
  composeEvent: [date: string]
  read: [item: Evidence]
  health: [date: string]
  finance: [date: string]
}>()

type ExplorerState = { from: string; to: string; focus: string; mode: 'day' | 'multi' | 'month' }
const today = () => new Date().toLocaleDateString('sv-SE')
const storageKey = 'djlife-day-explorer-view'

function getSaved(): ExplorerState | null {
  try {
    const s = JSON.parse(sessionStorage.getItem(storageKey) || 'null') as ExplorerState
    if (s && validRouteDate(s.from) && validRouteDate(s.to) && validRouteDate(s.focus) && dayCount(s.from, s.to) >= 1 && dayCount(s.from, s.to) <= 31 && s.focus >= s.from && s.focus <= s.to && ['day', 'multi', 'month'].includes(s.mode)) return s
  } catch { /* ignore */ }
  return null
}

function fromHash(): ExplorerState | null {
  const [path, query] = location.hash.split('?')
  if (!path?.startsWith('#/day/')) return null
  const q = new URLSearchParams(query || '')
  const from = q.get('from') || '', to = q.get('to') || '', focus = path.slice(6)
  if (!validRouteDate(from) || !validRouteDate(to) || !validRouteDate(focus) || dayCount(from, to) < 1 || dayCount(from, to) > 31 || focus < from || focus > to) return null
  return { from, to, focus, mode: q.get('mode') === 'month' ? 'month' : from === to ? 'day' : 'multi' }
}

const returning = !!sessionStorage.getItem(storageKey + ':return')
const initial = fromHash() || (returning ? getSaved() : null)
const restoredReading = returning && sessionStorage.getItem(storageKey + ':reading') === 'sources' ? 'sources' : 'overview'
const storedOffset = returning ? Number(sessionStorage.getItem(storageKey + ':offset') || 0) : 0
const restoredOffset = Number.isSafeInteger(storedOffset) && storedOffset >= 0 ? Math.floor(storedOffset / 50) * 50 : 0
sessionStorage.removeItem(storageKey + ':return')
sessionStorage.removeItem(storageKey + ':offset')
let pendingReadingReturn = returning

const first = validRouteDate(props.seedDate || '') ? props.seedDate! : today()
const selected = ref<ExplorerState>(initial || { from: first, to: first, focus: first, mode: props.initialMode === 'month' ? 'month' : 'day' })
if (!initial && props.initialMode === 'month') selected.value = { ...monthRange(first), focus: first, mode: 'month' }

const anchor = ref(selected.value.focus)
const railCenter = ref(selected.value.focus)
const rail = ref<HTMLElement | null>(null)
const loading = ref(false)
const error = ref('')
const offset = ref(restoredOffset)
const readingMode = ref<'overview' | 'sources'>(restoredReading)
const onlyWritingDays = ref(false)
const readingRegion = ref<HTMLElement | null>(null)
const readingHoldHeight = ref(0)
const dateMotionDirection = ref<1 | -1>(1)
const dateMotionName = computed(() => dateMotionDirection.value === 1 ? 'archive-date-forward' : 'archive-date-backward')

// Visual Month/Year Jump Popover
const monthPickerOpen = ref(false)
const pickerYear = ref(Number(railCenter.value.slice(0, 4)))
const monthPickerHost = ref<HTMLElement | null>(null)
function toggleMonthPicker() {
  monthPickerOpen.value = !monthPickerOpen.value
  if (monthPickerOpen.value) pickerYear.value = Number(railCenter.value.slice(0, 4))
}
function pickYearMonth(monthNumber: number) {
  const y = Math.min(9999, Math.max(1970, Math.floor(pickerYear.value || Number(today().slice(0, 4)))))
  const target = `${String(y).padStart(4, '0')}-${String(monthNumber).padStart(2, '0')}-01`
  monthPickerOpen.value = false
  jump(target)
}
function onWindowPointerDown(e: PointerEvent) {
  if (monthPickerOpen.value && monthPickerHost.value && !monthPickerHost.value.contains(e.target as Node)) monthPickerOpen.value = false
}
function onWindowKeydown(e: KeyboardEvent) {
  if (e.key === 'Escape' && monthPickerOpen.value) monthPickerOpen.value = false
}

const railFrom = computed(() => {
  const preferred = addDays(railCenter.value, -15)
  return preferred > selected.value.from ? selected.value.from : preferred < addDays(selected.value.to, -30) ? addDays(selected.value.to, -30) : preferred
})
const railTo = computed(() => addDays(railFrom.value, 30))
const railDates = computed(() => dates(railFrom.value, railTo.value))
const calendarCells = computed(() => monthGrid(railCenter.value))
const selectedCount = computed(() => dayCount(selected.value.from, selected.value.to))

type Evidence = { date: string; source_type: string; id: string; title?: string; text?: string; body?: string; label?: string; reference?: string; revision?: number; status?: string }
type DayRailInfo = {
  date: string
  counts: Record<string, number>
  record_count: number
  summary: { text: string; source_type: string; reference: string } | null
  cover: { collection_id: string; image_id: string; url: string } | null
  health: { sleep_minutes: number | null; steps: number | null; coverage: string }
  computer: { total_seconds: number | null; available: boolean }
}
type ExplorerResponse = {
  rail: { days: DayRailInfo[] }
  selection: { from: string; to: string; items: Evidence[]; total: number; offset: number; limit: number; has_more: boolean }
  stats: {
    records: { total: number; by_type: Record<string, number> }
    spending: { manual_expense_amount: number | null; manual_count: number; candidate_expense_amount: number | null; candidate_count: number | null; batch_id: string | null; mode: string }
    computer: { total_seconds: number | null; covered_days: number }
    sleep: { total_asleep_minutes: number | null; covered_days: number }
    steps: { total: number | null; covered_days: number }
  }
}

const data = ref<ExplorerResponse | null>(null)
const generation = ref(0)
const lastRailDays = ref<DayRailInfo[]>([])
const railMap = computed(() => new Map(lastRailDays.value.map(item => [item.date, item])))

const groups = computed(() => {
  const map = new Map<string, Evidence[]>()
  for (const item of data.value?.selection.items || []) {
    const group = map.get(item.date) || []
    group.push(item)
    map.set(item.date, group)
  }
  return [...map.entries()].sort((a, b) => a[0].localeCompare(b[0]))
})

const highlightPriority: Record<string, number> = {
  daily_event: 0, journal: 1, source: 2, capture: 3, collection: 4,
  task: 5, planned_task: 5, project: 6, finance_manual_record: 7, finance_ledger_event: 7,
}
function highlightGroup(type: string) {
  if (type === 'source' || type === 'journal') return 'journal'
  if (type === 'planned_task' || type === 'task') return 'task'
  if (type.startsWith('finance_')) return 'finance'
  return type
}
function selectHighlights(candidates: Evidence[], limit: number) {
  const ordered = [...candidates].sort((a, b) => (highlightPriority[a.source_type] ?? 9) - (highlightPriority[b.source_type] ?? 9))
  const selection: Evidence[] = [], seen = new Set<string>()
  for (const item of ordered) {
    const group = highlightGroup(item.source_type)
    if (seen.has(group)) continue
    selection.push(item); seen.add(group)
    if (selection.length === limit) return selection
  }
  for (const item of ordered) {
    if (!selection.includes(item)) selection.push(item)
    if (selection.length === limit) break
  }
  return selection
}

const overviewDays = computed(() => {
  const grouped = new Map(groups.value)
  return dates(selected.value.from, selected.value.to).map(date => {
    const info = railMap.value.get(date) || null
    const items = selectHighlights(grouped.get(date) || [], selectedCount.value === 1 ? 4 : 2)
    return { date, info, items }
  }).filter(day => {
    const hasContent = selectedCount.value === 1 || !!day.items.length || !!day.info?.record_count || day.info?.health.sleep_minutes != null || day.info?.health.steps != null || !!day.info?.computer.available || !!day.info?.cover
    if (!hasContent) return false
    if (onlyWritingDays.value && selectedCount.value > 1) {
      return hasHumanWriting(day.info) || day.items.some(item => ['source', 'journal', 'capture'].includes(item.source_type))
    }
    return true
  })
})

function hasHumanWriting(info?: DayRailInfo | null) {
  if (!info) return false
  const c = info.counts || {}
  return Boolean((c.source_diaries || 0) + (c.manual_journals || 0) + (c.captures || 0))
    || ['source', 'journal', 'capture'].includes(info.summary?.source_type || '')
}
function hasTelemetryOnly(info?: DayRailInfo | null) {
  return Boolean(info && hasAnyData(info) && !hasHumanWriting(info))
}
const focusInfo = computed(() => railMap.value.get(selected.value.focus) || null)
const railWritingDates = computed(() =>
  lastRailDays.value.filter(day => hasHumanWriting(day)).map(day => day.date).sort()
)
const prevWritingDate = computed(() => {
  const list = railWritingDates.value
  for (let i = list.length - 1; i >= 0; i--) {
    if (list[i]! < selected.value.focus) return list[i]!
  }
  return ''
})
const nextWritingDate = computed(() => {
  const list = railWritingDates.value
  for (let i = 0; i < list.length; i++) {
    if (list[i]! > selected.value.focus) return list[i]!
  }
  return ''
})
function toggleOnlyWritingDays() {
  onlyWritingDays.value = !onlyWritingDays.value
}
function hasWriting(info?: DayRailInfo | null) {
  if (!info) return false
  const c = info.counts || {}
  return Boolean((c.source_diaries || 0) + (c.manual_journals || 0) + (c.captures || 0) + (c.daily_events || 0))
}
function hasHealthSignal(info?: DayRailInfo | null) {
  return Boolean(info && (info.health.sleep_minutes != null || info.health.steps != null))
}
function hasActivitySignal(info?: DayRailInfo | null) {
  if (!info) return false
  const c = info.counts || {}
  return Boolean(info.computer.available || (c.finance_manual_records || 0) + (c.finance_groups || 0) + (c.collections || 0))
}
function hasAnyData(info?: DayRailInfo | null) {
  return Boolean(info && (info.record_count > 0 || hasHealthSignal(info) || hasActivitySignal(info) || info.cover?.url))
}

const kinds: Record<string, string> = {
  source: '日记原文', journal: '日记', capture: '随手记', daily_event: '事项',
  record_link: '经历关联', planned_task: '计划任务', task: '任务', collection: '藏品与足迹',
  finance_manual_record: '手填流水', finance_observation: '账单线索', finance: '账单线索',
}
function previewTitle(item: Evidence) {
  const clean = cleanTechnicalPreview(item.body || item.text || '')
  const explicit = cleanTechnicalPreview(item.title || '')
  if (item.source_type === 'source') return '当天的日记原文'
  if (item.source_type === 'journal') return '这一天写的日记'
  return explicit && explicit !== '随手记' && explicit !== 'direct' && explicit !== 'imported'
    ? evidenceDisplay(null, explicit, kind(item.source_type)).title
    : evidenceDisplay(null, clean, kind(item.source_type)).title
}
function previewBody(item: Evidence) {
  const clean = cleanTechnicalPreview(item.body || item.text || '')
  const title = previewTitle(item)
  const body = withoutRepeatedHeading(null, clean, title).markdown
  if (body === clean && body.startsWith(title)) {
    const rest = body.slice(title.length).replace(/^[。！？!?，,；;：:\s]+/, '')
    return rest || ''
  }
  return body
}
function sourceExcerpt(item: Evidence) {
  return previewBody(item)
    .replace(/!\[[^\]]*\]\([^)]+\)/g, '')
    .replace(/\[([^\]]+)\]\([^)]+\)/g, '$1')
    .replace(/^\s*#{1,6}\s/gm, '').replace(/[*_`>]/g, '')
    .replace(/\s+/g, ' ').trim().slice(0, 360)
}
function railSummary(text: string) {
  const clean = cleanTechnicalPreview(text)
  if (!clean) return ''
  const display = evidenceDisplay(null, clean, '')
  return [display.title, display.preview].filter(Boolean).join(' · ')
}
function kind(type: string) { return kinds[type] || '生活记录' }
function entryAction(type: string) {
  return type === 'source' ? '阅读原文' : type === 'journal' ? '编辑这篇日记' : type === 'capture' ? '打开随记' : '打开记录'
}
function shortDate(date: string) { return `${Number(date.slice(5, 7))}月${Number(date.slice(8, 10))}日` }
function weekday(date: string) { return '周' + '日一二三四五六'[new Date(date + 'T12:00:00').getDay()] }
function minutes(value: number | null | undefined) { return value == null ? '—' : `${Math.floor(value / 60)}h ${Math.round(value % 60)}m` }
function seconds(value: number | null | undefined) { return value == null ? '—' : `${Math.floor(value / 3600)}h ${Math.round(value % 3600 / 60)}m` }
function amount(value: number | null | undefined, count: number | null) { return !count || value == null ? '—' : `¥${value.toFixed(2)}` }

let scrollAfterPage = false
async function load() {
  const n = ++generation.value
  loading.value = true; error.value = ''; data.value = null
  try {
    const q = new URLSearchParams({ from: railFrom.value, to: railTo.value, selected_from: selected.value.from, selected_to: selected.value.to, offset: String(offset.value), limit: '50' })
    const result = await readDayWindow<ExplorerResponse>(String(props.cursor) + '|' + q, () => request<ExplorerResponse>('/day-explorer?' + q, { timeoutMs: 60000 }))
    if (n === generation.value) {
      if (offset.value > 0 && offset.value >= result.selection.total) {
        offset.value = Math.max(0, Math.floor((result.selection.total - 1) / 50) * 50)
        void load()
        return
      }
      lastRailDays.value = result.rail.days
      data.value = result
      if (scrollAfterPage) {
        scrollAfterPage = false
        void nextTick(() => readingRegion.value?.scrollIntoView({ block: 'start', behavior: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth' }))
      }
      if (pendingReadingReturn) {
        pendingReadingReturn = false
        void nextTick(() => window.requestAnimationFrame(() => restoreReadingPosition('life')))
      }
    }
  } catch (e) {
    if (n === generation.value) { data.value = null; error.value = e instanceof Error ? e.message : '读取失败' }
  } finally {
    if (n === generation.value) loading.value = false
  }
}

function page(delta: number) { offset.value = Math.max(0, offset.value + delta * 50); scrollAfterPage = true; void load() }
function showOverview() { readingMode.value = 'overview'; if (offset.value) { offset.value = 0; void load() } }
function persist() {
  sessionStorage.setItem(storageKey, JSON.stringify(selected.value))
  history.replaceState(null, '', `#/day/${selected.value.focus}?view=overview&from=${selected.value.from}&to=${selected.value.to}&mode=${selected.value.mode}`)
}
function setRange(from: string, to: string, focus: string, mode: ExplorerState['mode']) {
  if (focus !== selected.value.focus) dateMotionDirection.value = focus > selected.value.focus ? 1 : -1
  if (data.value && readingRegion.value) readingHoldHeight.value = Math.min(680, Math.max(240, readingRegion.value.getBoundingClientRect().height))
  selected.value = { from, to, focus, mode }
  emit('focusChange', focus)
  persist()
  offset.value = 0
  void load()
}
function choose(date: string, extend = false) {
  if (!validRouteDate(date)) return
  if (extend) {
    const range = boundedRange(anchor.value, date)
    setRange(range.from, range.to, date < range.from ? range.from : date > range.to ? range.to : date, 'multi')
  } else {
    anchor.value = date
    setRange(date, date, date, 'day')
  }
}
function chooseMode(mode: 'day' | 'multi' | 'month') {
  if (mode === 'day') { choose(selected.value.focus); return }
  if (mode === 'month') {
    const range = monthRange(selected.value.focus)
    anchor.value = range.from
    railCenter.value = addDays(range.from, 14)
    setRange(range.from, range.to, selected.value.focus, 'month')
    return
  }
  selected.value = { ...selected.value, mode: 'multi' }
  persist()
}
function selectQuickSpan(daysBack: number) {
  const end = selected.value.focus || today()
  const start = addDays(end, -(daysBack - 1))
  anchor.value = start
  railCenter.value = addDays(start, Math.floor(daysBack / 2))
  setRange(start, end, end, 'multi')
}
function navigate(offsetMonths: number) {
  const d = moveMonth(railCenter.value, offsetMonths)
  railCenter.value = d
  if (selected.value.mode === 'month') {
    const range = monthRange(d)
    anchor.value = range.from
    railCenter.value = addDays(range.from, 14)
    setRange(range.from, range.to, d, 'month')
  } else {
    choose(d)
  }
}
function jump(date: string) {
  if (!validRouteDate(date)) return
  railCenter.value = date
  anchor.value = date
  if (selected.value.mode === 'month') {
    const range = monthRange(date)
    setRange(range.from, range.to, date, 'month')
  } else {
    choose(date)
  }
  void nextTick(() => scrollFocus())
}
function shiftFocusedDay(delta: number) {
  if (selected.value.mode !== 'day') return
  const next = addDays(selected.value.focus, delta)
  railCenter.value = next
  choose(next)
  void nextTick(scrollFocus)
}
function scrollRailBy(delta: number) {
  rail.value?.scrollBy({ left: delta, behavior: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth' })
}
function scrollFocus() {
  if (selected.value.mode === 'month') return
  const container = rail.value
  const card = container?.querySelector<HTMLElement>(`[data-date="${selected.value.focus}"]`)
  if (container && card) {
    const railRect = container.getBoundingClientRect(), cardRect = card.getBoundingClientRect()
    container.scrollLeft += cardRect.left - railRect.left - (container.clientWidth - cardRect.width) / 2
  }
}

let suppressClick = false
let drag: { id: number; start: string; target: string; startX: number; moved: boolean; previous: ExplorerState } | null = null
function pointerDown(e: PointerEvent, date: string) {
  if (e.pointerType === 'touch' || e.button !== 0) return
  drag = { id: e.pointerId, start: e.shiftKey ? anchor.value : date, target: date, startX: e.clientX, moved: false, previous: { ...selected.value } }
  ;(e.currentTarget as HTMLElement).setPointerCapture(e.pointerId)
}
function pointerMove(e: PointerEvent) {
  if (!drag || drag.id !== e.pointerId) return
  const target = (document.elementFromPoint(e.clientX, e.clientY) as HTMLElement | null)?.closest<HTMLElement>('[data-date]')?.dataset.date
  if (Math.abs(e.clientX - drag.startX) > 4) drag.moved = true
  if (target && drag.moved) {
    drag.target = target
    const range = boundedRange(drag.start, target)
    selected.value = { ...range, focus: target < range.from ? range.from : target > range.to ? range.to : target, mode: 'multi' }
  }
  if (rail.value) {
    const box = rail.value.getBoundingClientRect()
    if (e.clientX < box.left + 35) rail.value.scrollLeft -= 18
    else if (e.clientX > box.right - 35) rail.value.scrollLeft += 18
  }
}
function pointerUp(e: PointerEvent) {
  if (!drag || drag.id !== e.pointerId) return
  const d = drag; drag = null; suppressClick = true
  if (d.moved) {
    anchor.value = d.start
    const range = boundedRange(d.start, d.target)
    setRange(range.from, range.to, d.target < range.from ? range.from : d.target > range.to ? range.to : d.target, 'multi')
  } else {
    choose(d.target, e.shiftKey || selected.value.mode === 'multi')
  }
}
function cancelPointer() { if (drag) { selected.value = drag.previous; drag = null } }
function clickDate(e: MouseEvent, date: string) {
  if (suppressClick) { suppressClick = false; return }
  choose(date, e.shiftKey || selected.value.mode === 'multi')
}
function keyboard(e: KeyboardEvent, date: string) {
  if (e.key !== 'ArrowLeft' && e.key !== 'ArrowRight') return
  e.preventDefault()
  const next = addDays(date, e.key === 'ArrowLeft' ? -1 : 1)
  if (next < railFrom.value || next > railTo.value) railCenter.value = next
  choose(next, e.shiftKey)
  void nextTick(() => {
    rail.value?.querySelector<HTMLElement>(`[data-date="${next}"]`)?.focus({ preventScroll: true })
    scrollFocus()
  })
}
function boundaries(which: 'from' | 'to', value: string) {
  if (!validRouteDate(value)) return
  const other = which === 'from' ? selected.value.to : selected.value.from
  anchor.value = other
  const r = boundedRange(other, value)
  railCenter.value = value
  setRange(r.from, r.to, value < r.from ? r.from : value > r.to ? r.to : value, r.from === r.to ? 'day' : 'multi')
}
function rememberDeparture() {
  sessionStorage.setItem(storageKey, JSON.stringify(selected.value))
  sessionStorage.setItem(storageKey + ':reading', readingMode.value)
  sessionStorage.setItem(storageKey + ':offset', String(offset.value))
  sessionStorage.setItem(storageKey + ':return', '1')
  rememberReadingPosition('life')
}
function openDetail(date: string) { rememberDeparture(); emit('detail', date, '') }
function composeRecord(date: string) { rememberDeparture(); emit('composeRecord', date) }
function openEvidence(item: Evidence) { if (item.source_type !== 'capture') rememberDeparture(); emit('read', item) }

function onHash() {
  const s = fromHash()
  if (s) {
    if (s.from === selected.value.from && s.to === selected.value.to && s.focus === selected.value.focus && s.mode === selected.value.mode) return
    sessionStorage.removeItem(storageKey + ':return')
    pendingReadingReturn = false
    selected.value = s
    emit('focusChange', s.focus)
    anchor.value = s.from
    railCenter.value = s.focus
    offset.value = 0
    void load()
    void nextTick(scrollFocus)
  }
}

watch(() => props.seedCounter, () => {
  const d = props.seedDate
  if (d && validRouteDate(d) && !fromHash()) { railCenter.value = d; choose(d) }
})
watch(() => [props.cursor, props.ready], () => { if (props.ready !== false) void load() })
onMounted(() => {
  emit('focusChange', selected.value.focus)
  persist()
  window.addEventListener('hashchange', onHash)
  window.addEventListener('pointerdown', onWindowPointerDown)
  window.addEventListener('keydown', onWindowKeydown)
  if (props.ready !== false) void load()
  void nextTick(scrollFocus)
})
onUnmounted(() => {
  window.removeEventListener('hashchange', onHash)
  window.removeEventListener('pointerdown', onWindowPointerDown)
  window.removeEventListener('keydown', onWindowKeydown)
})
</script>

<template>
  <div class="explorer">
    <!-- Clean Top Header -->
    <header class="explorer-header">
      <div class="explorer-title-group">
        <h1>生活时间</h1>
        <div class="view-switch" role="group" aria-label="时间视图">
          <button type="button" :class="{ active: selected.mode === 'day' }" :aria-pressed="selected.mode === 'day'" @click="chooseMode('day')">单日</button>
          <button type="button" :class="{ active: selected.mode === 'multi' }" :aria-pressed="selected.mode === 'multi'" @click="chooseMode('multi')">多日</button>
          <button type="button" :class="{ active: selected.mode === 'month' }" :aria-pressed="selected.mode === 'month'" @click="chooseMode('month')">月视图</button>
        </div>
      </div>
      <div class="explorer-head-actions">
        <button type="button" class="today-pill" @click="jump(today())">回到今天</button>
        <button type="button" class="write-cta" @click="composeRecord(selected.focus)">
          <Icon name="edit" :size="15" />
          <span>写下生活</span>
        </button>
      </div>
    </header>

    <!-- Tactile Timeline Filmstrip / Month Grid -->
    <section class="rail-surface" aria-label="选择日期">
      <div class="rail-toolbar">
        <div class="rail-month-controls">
          <button type="button" class="rail-step-btn" aria-label="上个月" @click="navigate(-1)">
            <Icon name="chevron-left" :size="16" />
          </button>

          <div ref="monthPickerHost" class="month-picker-host">
            <button type="button" class="month-trigger" :aria-expanded="monthPickerOpen" @click="toggleMonthPicker">
              <strong>{{ railCenter.slice(0, 4) }} 年 {{ Number(railCenter.slice(5, 7)) }} 月</strong>
              <Icon name="chevron-down" :size="14" />
            </button>
            <Transition name="popover-fade">
              <div v-if="monthPickerOpen" class="month-popover" role="dialog" aria-label="选择年月">
                <div class="year-stepper">
                  <button type="button" aria-label="上一年" @click="pickerYear--"><Icon name="chevron-left" :size="15" /></button>
                  <strong>{{ pickerYear }} 年</strong>
                  <button type="button" aria-label="下一年" @click="pickerYear++"><Icon name="chevron" :size="15" /></button>
                </div>
                <div class="month-matrix">
                  <button
                    v-for="m in 12"
                    :key="m"
                    type="button"
                    :class="{ current: Number(railCenter.slice(0, 4)) === pickerYear && Number(railCenter.slice(5, 7)) === m }"
                    @click="pickYearMonth(m)"
                  >{{ m }} 月</button>
                </div>
              </div>
            </Transition>
          </div>

          <button type="button" class="rail-step-btn" aria-label="下个月" @click="navigate(1)">
            <Icon name="chevron" :size="16" />
          </button>
        </div>

        <div class="rail-tools-right">
          <button
            type="button"
            class="writing-only-toggle"
            :class="{ active: onlyWritingDays }"
            :aria-pressed="onlyWritingDays"
            @click="toggleOnlyWritingDays"
          >
            <Icon name="edit" :size="13" />
            <span>只看有我写的日子</span>
          </button>
          <div v-if="onlyWritingDays" class="writing-jump-group" role="group" aria-label="跳转有写作的日期">
            <button
              type="button"
              class="writing-jump-btn"
              :disabled="!prevWritingDate"
              :title="prevWritingDate ? `跳到 ${prevWritingDate}` : '当前时间窗口内没有更早的写作日'"
              @click="prevWritingDate && jump(prevWritingDate)"
            >← 上一写作日</button>
            <button
              type="button"
              class="writing-jump-btn"
              :disabled="!nextWritingDate"
              :title="nextWritingDate ? `跳到 ${nextWritingDate}` : '当前时间窗口内没有更晚的写作日'"
              @click="nextWritingDate && jump(nextWritingDate)"
            >下一写作日 →</button>
          </div>
          <span v-if="selected.mode !== 'month'" class="rail-legend" aria-hidden="true">
            <i class="dot-prose"></i>文字
            <i class="dot-health"></i>健康
            <i class="dot-activity"></i>消费/活动
          </span>
          <div v-if="selected.mode !== 'month'" class="rail-scroll-btns">
            <button type="button" class="rail-step-btn" aria-label="向左滚动日期轨" @click="scrollRailBy(-380)"><Icon name="chevron-left" :size="15" /></button>
            <button type="button" class="rail-step-btn" aria-label="向右滚动日期轨" @click="scrollRailBy(380)"><Icon name="chevron" :size="15" /></button>
          </div>
        </div>
      </div>

      <div v-if="selected.mode === 'month'" class="week-header" aria-hidden="true">
        <span v-for="w in ['周一','周二','周三','周四','周五','周六','周日']" :key="w">{{ w }}</span>
      </div>

      <div
        ref="rail"
        :class="['date-rail', { 'month-grid': selected.mode === 'month' }]"
        aria-label="日期卡片，点击选择，按住 Shift 扩展；也可拖选连续日期"
        @pointermove="pointerMove"
        @pointerup="pointerUp"
        @pointercancel="cancelPointer"
      >
        <template v-for="(date, index) in selected.mode === 'month' ? calendarCells : railDates" :key="date || 'blank-' + index">
          <span v-if="!date" aria-hidden="true"></span>
          <button
            v-else
            :data-date="date"
            type="button"
            :class="[
              'date-card',
              {
                selected: date >= selected.from && date <= selected.to,
                focus: date === selected.focus,
                'is-today': date === today(),
                'has-data': hasAnyData(railMap.get(date)),
                'has-cover': !!railMap.get(date)?.cover?.url,
                'has-writing': hasHumanWriting(railMap.get(date)),
                'telemetry-only': hasTelemetryOnly(railMap.get(date)),
                'writing-highlight': onlyWritingDays && hasHumanWriting(railMap.get(date)),
                'writing-dimmed': onlyWritingDays && !hasHumanWriting(railMap.get(date)) && date !== selected.focus,
              },
            ]"
            :aria-pressed="date >= selected.from && date <= selected.to"
            :aria-label="`${date} ${weekday(date)}，${railMap.has(date) ? railMap.get(date)?.record_count + ' 项记录' : '点击查看'}`"
            @pointerdown="pointerDown($event, date)"
            @click="clickDate($event, date)"
            @keydown="keyboard($event, date)"
          >
            <div class="date-card-top">
              <strong class="date-num">{{ Number(date.slice(8)) }}</strong>
              <span class="date-sub">{{ selected.mode === 'month' ? (date === today() ? '今' : '') : weekday(date) }}</span>
            </div>

            <img
              v-if="selected.mode !== 'month' && railMap.get(date)?.cover?.url"
              :src="railMap.get(date)?.cover?.url"
              alt=""
              loading="lazy"
              class="date-thumb"
            />

            <span
              v-else-if="selected.mode !== 'month' && railMap.get(date)?.summary?.text && railSummary(railMap.get(date)!.summary!.text)"
              class="date-excerpt"
            >{{ railSummary(railMap.get(date)!.summary!.text) }}</span>

            <div class="date-signals" aria-hidden="true">
              <i v-if="hasWriting(railMap.get(date))" class="sig-dot dot-prose"></i>
              <i v-if="hasHealthSignal(railMap.get(date))" class="sig-dot dot-health"></i>
              <i v-if="hasActivitySignal(railMap.get(date))" class="sig-dot dot-activity"></i>
              <span v-if="railMap.get(date)?.record_count" class="sig-count">{{ railMap.get(date)!.record_count }}</span>
            </div>
          </button>
        </template>
      </div>

      <!-- Multi-day Quick Range Controls -->
      <div v-if="selected.mode === 'multi'" class="selection-bar">
        <div class="selection-summary">
          <strong>{{ shortDate(selected.from) }} — {{ shortDate(selected.to) }}</strong>
          <span class="selection-pill">{{ selectedCount }} 天</span>
        </div>
        <div class="selection-quick">
          <button type="button" @click="selectQuickSpan(3)">近 3 天</button>
          <button type="button" @click="selectQuickSpan(7)">近 7 天</button>
          <button type="button" @click="selectQuickSpan(14)">近 14 天</button>
        </div>
        <div class="range-inputs">
          <input type="date" aria-label="开始日期" :value="selected.from" @change="boundaries('from', ($event.target as HTMLInputElement).value)" />
          <span>至</span>
          <input type="date" aria-label="结束日期" :value="selected.to" @change="boundaries('to', ($event.target as HTMLInputElement).value)" />
        </div>
      </div>
    </section>

    <p v-if="error" class="error-banner" role="alert">
      <span>读取未完成：{{ error }}</span>
      <button type="button" class="text-button" @click="load">重试</button>
    </p>

    <!-- Main Reading + Context Stage -->
    <div class="content-grid" :class="{ 'single-day': selectedCount === 1 }">
      <div
        ref="readingRegion"
        class="reading-stage"
        :class="{ 'is-loading': loading }"
        :aria-busy="loading"
        :style="loading && readingHoldHeight ? { minHeight: `${readingHoldHeight}px` } : undefined"
      >
        <div v-if="loading" class="reading-progress" role="status" aria-label="正在读取所选日期"></div>

        <div class="reading-heading">
          <div class="day-title-nav">
            <button v-if="selected.mode === 'day'" class="day-step" type="button" aria-label="查看前一天" title="前一天" @click="shiftFocusedDay(-1)">
              <Icon name="chevron-left" :size="17" />
            </button>
            <Transition :name="dateMotionName" mode="out-in">
              <h2 :key="selected.from + '|' + selected.to">
                {{ selected.from === selected.to ? shortDate(selected.from) : `${shortDate(selected.from)} — ${shortDate(selected.to)}` }}
              </h2>
            </Transition>
            <button v-if="selected.mode === 'day'" class="day-step" type="button" aria-label="查看后一天" title="后一天" @click="shiftFocusedDay(1)">
              <Icon name="chevron" :size="17" />
            </button>
            <span class="selection-badge">{{ selectedCount === 1 ? weekday(selected.focus) : `${selectedCount} 天` }}</span>
            <span v-if="selectedCount === 1 && data && hasHumanWriting(focusInfo)" class="day-layer-pill is-writing">有我写的文字</span>
            <span v-else-if="selectedCount === 1 && data && hasTelemetryOnly(focusInfo)" class="day-layer-pill is-telemetry">这一天仅含设备/账单数据</span>
          </div>

          <div class="reading-mode" role="group" aria-label="生活时间浏览方式">
            <button type="button" :class="{ active: readingMode === 'overview' }" :aria-pressed="readingMode === 'overview'" @click="showOverview">经历概览</button>
            <button type="button" :class="{ active: readingMode === 'sources' }" :aria-pressed="readingMode === 'sources'" @click="readingMode = 'sources'">全部来源</button>
          </div>
        </div>

        <div v-if="loading && !data" class="reading-skeleton" role="status" aria-live="polite">
          <div class="sk-title"></div>
          <div class="sk-metrics"><span></span><span></span><span></span></div>
          <div class="sk-cards"><span></span><span></span></div>
        </div>

        <template v-else-if="readingMode === 'overview'">
          <div v-if="!loading && data && !overviewDays.length" class="empty-reading">
            <strong>{{ onlyWritingDays ? '所选时段内暂无我写下的文字' : '这段时间安静如白纸' }}</strong>
            <p>{{ onlyWritingDays ? '可以关闭「只看有我写的日子」查看设备/账单数据，或直接写下这一天的记录。' : '可以切换其他日期回看，或直接写下这一天的记录。' }}</p>
            <button type="button" class="primary" @click="composeRecord(selected.focus)">写下这一天</button>
          </div>
          <TransitionGroup name="archive-story" tag="div" class="archive-story-list">
            <DayStoryCard
              v-for="day in overviewDays"
              :key="day.date"
              :data-reading-anchor="'day:' + day.date"
              :date="day.date"
              :info="day.info"
              :items="day.items"
              :compact="selectedCount > 1"
              :hide-date-heading="selectedCount === 1"
              @detail="openDetail"
              @read="openEvidence"
              @compose="composeRecord"
              @health="emit('health', $event)"
              @finance="emit('finance', $event)"
            />
          </TransitionGroup>
          <div v-if="data && data.selection.total > data.selection.items.length" class="overview-more">
            <button type="button" class="text-button" @click="readingMode = 'sources'">查看全部 {{ data.selection.total }} 条来源 →</button>
          </div>
        </template>

        <template v-else>
          <div v-if="!loading && data && !data.selection.items.length" class="empty-reading">
            <strong>这段时间暂无原始记录</strong>
            <p>可以切换日期，或写下一条记录。</p>
          </div>
          <section v-for="[date, items] in groups" :key="date" :data-reading-anchor="'day:' + date" class="reading-day source-day-group">
            <header class="source-day-head">
              <div><strong>{{ shortDate(date) }}</strong><span>{{ weekday(date) }}</span></div>
              <button type="button" class="text-button" @click="openDetail(date)">打开这一天 <Icon name="chevron" :size="13" /></button>
            </header>
            <div class="source-entries">
              <article
                v-for="(item, index) in items"
                :key="item.source_type + ':' + item.id + ':' + index"
                :data-reading-anchor="'entry:' + item.source_type + ':' + item.id"
                class="entry source-entry"
              >
                <span class="entry-kind-pill">{{ kind(item.source_type) }}</span>
                <div class="entry-body">
                  <h3>{{ previewTitle(item) }}</h3>
                  <p v-if="sourceExcerpt(item)" class="entry-excerpt">{{ sourceExcerpt(item) }}</p>
                  <button type="button" class="entry-open-btn" @click="openEvidence(item)">
                    {{ entryAction(item.source_type) }} <Icon name="chevron" :size="13" />
                  </button>
                </div>
              </article>
            </div>
          </section>
          <div v-if="data && data.selection.total > 50" class="pagination">
            <button type="button" class="secondary" :disabled="offset === 0 || loading" @click="page(-1)">上一页</button>
            <span>显示 {{ offset + 1 }}–{{ Math.min(offset + data.selection.items.length, data.selection.total) }} / {{ data.selection.total }}</span>
            <button type="button" class="secondary" :disabled="!data.selection.has_more || loading" @click="page(1)">下一页</button>
          </div>
        </template>
      </div>

      <!-- Contextual Period / Day Side Panel -->
      <aside class="context-rail">
        <component :is="selectedCount === 1 ? 'details' : 'section'" class="period-panel" :class="{ 'single-day-context': selectedCount === 1 }">
          <summary v-if="selectedCount === 1" class="day-context-trigger">
            <span>收支与事件线索</span>
            <Icon name="chevron-down" :size="15" />
          </summary>

          <div v-if="selectedCount > 1" class="period-heading">
            <span class="period-kicker">时段汇总</span>
            <h2>{{ selectedCount }} 天概览</h2>
            <p>{{ shortDate(selected.from) }} — {{ shortDate(selected.to) }}</p>
          </div>

          <template v-if="data">
            <div v-if="selectedCount > 1 || readingMode === 'sources'" class="stat-grid">
              <div class="stat-tile">
                <span>生活资料</span>
                <strong>{{ data.stats.records.total }}</strong>
                <small>项记录</small>
              </div>
              <div class="stat-tile">
                <span>电脑前台</span>
                <strong>{{ data.stats.computer.covered_days ? seconds(data.stats.computer.total_seconds) : '—' }}</strong>
                <small>{{ data.stats.computer.covered_days }} 天有数据</small>
              </div>
              <div class="stat-tile">
                <span>睡眠合计</span>
                <strong>{{ data.stats.sleep.covered_days ? minutes(data.stats.sleep.total_asleep_minutes) : '—' }}</strong>
                <small>{{ data.stats.sleep.covered_days }} 天有数据</small>
              </div>
              <div class="stat-tile">
                <span>累计步数</span>
                <strong>{{ data.stats.steps.covered_days && data.stats.steps.total != null ? data.stats.steps.total.toLocaleString('zh-CN') : '—' }}</strong>
                <small>{{ data.stats.steps.covered_days }} 天有数据</small>
              </div>
            </div>

            <section class="period-section">
              <h3>收支口径</h3>
              <div class="spend-rows">
                <div class="spend-row">
                  <span>手填支出 <small>({{ data.stats.spending.manual_count }})</small></span>
                  <strong>{{ amount(data.stats.spending.manual_expense_amount, data.stats.spending.manual_count) }}</strong>
                </div>
                <div class="spend-row">
                  <span>账单候选 <small v-if="data.stats.spending.batch_id">({{ data.stats.spending.candidate_count }})</small></span>
                  <strong>{{ data.stats.spending.batch_id ? amount(data.stats.spending.candidate_expense_amount, data.stats.spending.candidate_count) : '暂无批次' }}</strong>
                </div>
              </div>
              <small class="spend-note">手填与导入候选分列，未确认前不相加。</small>
            </section>

            <section class="period-section">
              <h3>时段事项</h3>
              <div v-if="data.selection.items.some(i => i.source_type === 'daily_event')" class="event-list">
                <button
                  v-for="item in data.selection.items.filter(i => i.source_type === 'daily_event').slice(0, 6)"
                  :key="item.id"
                  type="button"
                  class="event-link"
                  @click="openDetail(item.date)"
                >
                  <span class="event-date">{{ shortDate(item.date) }}</span>
                  <strong>{{ item.title || item.label || '事项' }}</strong>
                </button>
                <small v-if="data.selection.has_more" class="spend-note">当前仅展示本页事项</small>
              </div>
              <p v-else class="quiet-text">当前页暂无记录事项</p>
            </section>
          </template>
          <p v-else-if="!loading" class="quiet-text">尚无可读取的时段汇总。</p>
        </component>
      </aside>
    </div>
  </div>
</template>

<style scoped>
.explorer {
  display: grid;
  gap: var(--space-5);
  min-width: 0;
}

/* ── Top Header ──────────────────────────────────────────── */
.explorer-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-4);
  flex-wrap: wrap;
}
.explorer-title-group {
  display: flex;
  align-items: center;
  gap: var(--space-5);
  flex-wrap: wrap;
}
.explorer-header h1 {
  margin: 0;
  color: var(--ink);
  font-family: var(--font-display);
  font-size: var(--text-3xl);
  font-weight: 720;
  letter-spacing: -.04em;
}
.explorer-title-group .view-switch {
  margin-left: 0;
  padding: 3px;
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  border: 1px solid var(--line-soft);
}
.explorer-title-group .view-switch button {
  height: 32px;
  padding: 0 var(--space-4);
  border-radius: var(--radius-pill);
  font-size: var(--text-sm);
}

.explorer-head-actions {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}
.today-pill {
  height: 38px;
  padding: 0 var(--space-4);
  border: 1px solid var(--line);
  border-radius: var(--radius-pill);
  background: var(--surface);
  color: var(--ink-2);
  font-size: var(--text-sm);
  font-weight: 560;
}
.today-pill:hover { border-color: var(--line-strong); color: var(--ink); }

.write-cta {
  height: 38px;
  padding: 0 var(--space-4);
  border: 0;
  border-radius: var(--radius-pill);
  background: var(--accent);
  color: var(--on-accent);
  font-size: var(--text-sm);
  font-weight: 620;
  box-shadow: var(--shadow-action-ring);
}
.write-cta:hover { background: var(--accent-hover); transform: translateY(-1px); }

/* ── Timeline Filmstrip / Month Grid ─────────────────────── */
.rail-surface {
  padding: var(--space-4) var(--space-5);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-xl);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
  min-width: 0;
}

.rail-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
  margin-bottom: var(--space-3);
}
.rail-month-controls {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.rail-step-btn {
  width: 32px;
  height: 32px;
  padding: 0;
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-pill);
  background: var(--bg);
  color: var(--ink-2);
}
.rail-step-btn:hover { border-color: var(--line-strong); background: var(--surface-3); color: var(--ink); }

.month-picker-host { position: relative; }
.month-trigger {
  height: 34px;
  padding: 0 var(--space-3);
  border: 1px solid transparent;
  border-radius: var(--radius-pill);
  background: transparent;
  color: var(--ink);
  font-size: var(--text-md);
  font-weight: 680;
  font-variant-numeric: tabular-nums;
}
.month-trigger:hover { background: var(--surface-3); }

.month-popover {
  position: absolute;
  top: calc(100% + 8px);
  left: 0;
  z-index: var(--z-overlay);
  width: 248px;
  padding: var(--space-4);
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  background: var(--surface);
  box-shadow: var(--shadow-lg);
}
.year-stepper {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: var(--space-3);
}
.year-stepper strong { color: var(--ink); font-size: var(--text-md); font-variant-numeric: tabular-nums; }
.year-stepper button { width: 30px; height: 30px; padding: 0; border: 0; border-radius: var(--radius-sm); background: var(--surface-3); color: var(--ink-2); }
.year-stepper button:hover { background: var(--surface-4); color: var(--ink); }
.month-matrix {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 6px;
}
.month-matrix button {
  height: 34px;
  padding: 0;
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-sm);
  background: var(--bg);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 600;
}
.month-matrix button:hover { border-color: var(--accent-line); background: var(--accent-soft); color: var(--accent-ink); }
.month-matrix button.current { border-color: var(--accent); background: var(--accent); color: var(--on-accent); }

.popover-fade-enter-active,
.popover-fade-leave-active { transition: opacity var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease); }
.popover-fade-enter-from,
.popover-fade-leave-to { opacity: 0; transform: translateY(-6px) scale(.98); }

.rail-tools-right {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-3);
}
.writing-only-toggle {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
  height: 30px;
  padding: 0 var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-pill);
  background: var(--bg);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
  transition: background-color var(--motion-control) var(--motion-ease),
              border-color var(--motion-control) var(--motion-ease),
              color var(--motion-control) var(--motion-ease);
}
.writing-only-toggle:hover {
  border-color: var(--signal-line);
  background: var(--signal-soft);
  color: var(--signal-ink);
}
.writing-only-toggle.active {
  border-color: var(--signal-line);
  background: var(--signal-soft);
  color: var(--signal-ink);
}
.writing-jump-group {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
}
.writing-jump-btn {
  height: 28px;
  padding: 0 var(--space-2);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-pill);
  background: var(--surface);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
}
.writing-jump-btn:hover:not(:disabled) {
  border-color: var(--accent-line);
  background: var(--accent-soft);
  color: var(--accent-ink);
}
.writing-jump-btn:disabled {
  opacity: .45;
  cursor: default;
}
.rail-legend {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--ink-4);
  font-size: var(--text-xs);
}
.rail-legend i {
  width: 7px;
  height: 7px;
  margin-left: 6px;
  border-radius: var(--radius-pill);
}
.rail-legend i:first-child { margin-left: 0; }
.rail-scroll-btns { display: inline-flex; gap: 4px; }

.dot-prose { background: var(--accent); }
.dot-health { background: var(--signal-ink); }
.dot-activity { background: var(--warning-solid); }

.week-header {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
  padding: var(--space-1) 0 var(--space-2);
  color: var(--ink-4);
  font-size: var(--text-xs);
  font-weight: 600;
  text-align: center;
}

.date-rail {
  display: flex;
  gap: var(--space-2);
  overflow-x: auto;
  overscroll-behavior-x: contain;
  padding: var(--space-1) 2px var(--space-3);
  scrollbar-width: thin;
  touch-action: pan-x;
}
.date-rail.month-grid {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
  gap: 6px;
  overflow: visible;
  padding-bottom: var(--space-1);
  touch-action: pan-y;
}

.date-card {
  position: relative;
  flex: 0 0 116px;
  min-width: 0;
  min-height: 112px;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  gap: 6px;
  padding: var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--bg);
  color: var(--ink-3);
  text-align: left;
  cursor: pointer;
  user-select: none;
  transition: transform var(--dur-fast) var(--ease-out-expo), border-color var(--dur-fast) var(--ease), background-color var(--dur-fast) var(--ease), box-shadow var(--dur-fast) var(--ease);
}
.date-card.has-data {
  background: var(--surface);
  color: var(--ink);
  border-color: var(--line);
}
.date-card:hover {
  transform: translateY(-2px);
  border-color: var(--line-strong);
  box-shadow: var(--shadow-sm);
}
.date-card.selected {
  border-color: var(--accent-line);
  background: var(--accent-soft);
  color: var(--ink);
}
.date-card.writing-highlight {
  border-color: var(--signal-line);
  background: var(--signal-soft);
}
.date-card.writing-dimmed {
  opacity: .38;
}
.date-card.focus {
  border-color: var(--accent);
  background: var(--surface);
  box-shadow: var(--shadow-date-focus-raised);
}

.date-card-top {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 4px;
}
.date-num {
  color: var(--ink);
  font-size: var(--text-xl);
  font-weight: 700;
  line-height: 1;
  letter-spacing: -.03em;
  font-variant-numeric: tabular-nums;
}
.date-card:not(.has-data):not(.selected):not(.focus) .date-num { color: var(--ink-3); font-weight: 600; }
.date-card.is-today .date-num { color: var(--accent); }
.date-sub { color: var(--ink-4); font-size: var(--text-xs); font-weight: 550; }
.date-card.focus .date-sub { color: var(--accent-ink); font-weight: 650; }

.date-thumb {
  width: 100%;
  height: 52px;
  object-fit: cover;
  border-radius: var(--radius-xs);
}
.date-excerpt {
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  color: var(--ink-2);
  font-size: var(--text-xs);
  line-height: 1.4;
}

.date-signals {
  display: flex;
  align-items: center;
  gap: 4px;
  min-height: 14px;
  margin-top: auto;
}
.sig-dot {
  width: 6px;
  height: 6px;
  border-radius: var(--radius-pill);
}
.sig-count {
  margin-left: auto;
  color: var(--ink-4);
  font-size: var(--text-xs);
  font-variant-numeric: tabular-nums;
}
.date-card.focus .sig-count { color: var(--accent-ink); font-weight: 650; }

.date-rail.month-grid .date-card {
  min-height: 68px;
  padding: var(--space-2) var(--space-3);
}
.date-rail.month-grid .date-num { font-size: var(--text-md); }

.selection-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
  margin-top: var(--space-3);
  padding-top: var(--space-3);
  border-top: 1px solid var(--line-soft);
}
.selection-summary { display: inline-flex; align-items: center; gap: var(--space-2); }
.selection-summary strong { color: var(--ink); font-size: var(--text-sm); font-variant-numeric: tabular-nums; }
.selection-pill {
  padding: 2px 9px;
  border-radius: var(--radius-pill);
  background: var(--accent-soft);
  color: var(--accent-ink);
  font-size: var(--text-xs);
  font-weight: 650;
}
.selection-quick { display: inline-flex; gap: 6px; }
.selection-quick button {
  height: 30px;
  padding: 0 var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-pill);
  background: var(--bg);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 560;
}
.selection-quick button:hover { border-color: var(--accent-line); background: var(--accent-soft); color: var(--accent-ink); }
.range-inputs {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  color: var(--ink-3);
  font-size: var(--text-xs);
}
.range-inputs input { min-height: 32px; padding: 4px 8px; font-size: var(--text-xs); }

/* ── Main Reading + Context Layout ───────────────────────── */
.content-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 310px;
  gap: var(--space-6);
  align-items: start;
}
.content-grid.single-day { grid-template-columns: minmax(0, 1fr) 290px; }

.reading-stage {
  position: relative;
  min-width: 0;
  padding: var(--space-6) var(--space-8);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-xl);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
  overflow: hidden;
  transition: opacity var(--motion-fast) ease;
}

.reading-progress {
  position: absolute;
  top: 0;
  left: 0;
  right: 0;
  height: 2.5px;
  background: var(--accent-soft);
  overflow: hidden;
}
.reading-progress::after {
  content: '';
  position: absolute;
  inset: 0 auto 0 0;
  width: 38%;
  border-radius: var(--radius-pill);
  background: var(--accent);
  animation: progress-slide 1.1s var(--motion-ease) infinite alternate;
}
@keyframes progress-slide {
  from { transform: translateX(0); }
  to { transform: translateX(170%); }
}

.reading-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-4);
  flex-wrap: wrap;
  padding-bottom: var(--space-4);
  border-bottom: 1px solid var(--line-soft);
}

.day-title-nav {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  min-width: 0;
}
.day-title-nav h2 {
  margin: 0;
  color: var(--ink);
  font-size: var(--text-2xl);
  font-weight: 720;
  letter-spacing: -.035em;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.day-step {
  width: 34px;
  height: 34px;
  padding: 0;
  flex: none;
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-pill);
  background: var(--bg);
  color: var(--ink-2);
}
.day-step:hover { border-color: var(--accent-line); background: var(--accent-soft); color: var(--accent-ink); }
.day-step:active { transform: scale(.94); }

.selection-badge {
  padding: 3px 10px;
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 600;
}
.day-layer-pill {
  padding: 3px 10px;
  border-radius: var(--radius-pill);
  font-size: var(--text-xs);
  font-weight: 600;
  white-space: nowrap;
}
.day-layer-pill.is-writing {
  border: 1px solid var(--signal-line);
  background: var(--signal-soft);
  color: var(--signal-ink);
}
.day-layer-pill.is-telemetry {
  border: 1px solid var(--line-soft);
  background: var(--surface-3);
  color: var(--ink-3);
}

.reading-mode {
  display: inline-flex;
  gap: 2px;
  padding: 3px;
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-pill);
  background: var(--surface-3);
}
.reading-mode button {
  height: 30px;
  padding: 0 var(--space-3);
  border: 0;
  border-radius: var(--radius-pill);
  background: transparent;
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 600;
}
.reading-mode button.active {
  background: var(--surface);
  color: var(--ink);
  box-shadow: var(--shadow-xs);
}

/* ── Source Stream View ──────────────────────────────────── */
.source-day-group {
  margin-top: var(--space-6);
}
.source-day-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--space-3);
  padding-bottom: var(--space-2);
  border-bottom: 1px solid var(--line-soft);
}
.source-day-head strong { color: var(--ink); font-size: var(--text-lg); font-weight: 700; }
.source-day-head span { margin-left: var(--space-2); color: var(--ink-3); font-size: var(--text-xs); }

.source-entries { display: grid; }
.source-entry {
  display: grid;
  grid-template-columns: 92px minmax(0, 1fr);
  gap: var(--space-4);
  align-items: start;
  padding: var(--space-4) 0;
  border-bottom: 1px solid var(--line-soft);
}
.entry-kind-pill {
  justify-self: start;
  padding: 3px 9px;
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 600;
  white-space: nowrap;
}
.entry-body { min-width: 0; display: grid; gap: 6px; }
.entry-body h3 { margin: 0; color: var(--ink); font-size: var(--text-md); font-weight: 640; }
.entry-excerpt {
  margin: 0;
  color: var(--ink-2);
  font-size: var(--text-sm);
  line-height: var(--leading-read);
  overflow-wrap: anywhere;
}
.entry-open-btn {
  justify-self: start;
  gap: 4px;
  padding: 4px 0;
  border: 0;
  background: transparent;
  color: var(--accent-ink);
  font-size: var(--text-xs);
  font-weight: 620;
}
.entry-open-btn:hover { text-decoration: underline; }

.overview-more { display: flex; justify-content: flex-end; margin-top: var(--space-4); }

/* ── Context Rail ────────────────────────────────────────── */
.context-rail { position: sticky; top: calc(var(--topbar-h) + var(--space-4)); min-width: 0; }
.period-panel {
  padding: var(--space-5);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-xl);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
}
.day-context-trigger {
  display: flex;
  align-items: center;
  justify-content: space-between;
  list-style: none;
  color: var(--ink);
  font-size: var(--text-sm);
  font-weight: 650;
  cursor: pointer;
}
.day-context-trigger::-webkit-details-marker { display: none; }
.period-panel[open] .day-context-trigger {
  margin-bottom: var(--space-4);
  padding-bottom: var(--space-3);
  border-bottom: 1px solid var(--line-soft);
}
.period-panel[open] .day-context-trigger svg { transform: rotate(180deg); }
.day-context-trigger svg { color: var(--ink-3); transition: transform var(--dur-fast) var(--ease); }

.period-heading { margin-bottom: var(--space-4); }
.period-kicker { display: block; margin-bottom: 4px; color: var(--ink-4); font-size: var(--text-xs); font-weight: 650; letter-spacing: .06em; }
.period-heading h2 { margin: 0; color: var(--ink); font-size: var(--text-xl); font-weight: 700; }
.period-heading p { margin: 4px 0 0; color: var(--ink-3); font-size: var(--text-xs); font-variant-numeric: tabular-nums; }

.stat-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-2);
  margin-bottom: var(--space-4);
}
.stat-tile {
  display: grid;
  gap: 3px;
  padding: var(--space-3);
  border-radius: var(--radius-md);
  background: var(--bg);
  border: 1px solid var(--line-soft);
}
.stat-tile span { color: var(--ink-3); font-size: var(--text-xs); }
.stat-tile strong { color: var(--ink); font-size: var(--text-lg); font-weight: 700; font-variant-numeric: tabular-nums; }
.stat-tile small { color: var(--ink-4); font-size: var(--text-xs); }

.period-section {
  padding-top: var(--space-4);
  margin-top: var(--space-4);
  border-top: 1px solid var(--line-soft);
}
.period-section:first-of-type { margin-top: 0; }
.single-day-context .period-section:first-of-type { padding-top: 0; border-top: 0; }
.period-section h3 {
  margin: 0 0 var(--space-3);
  color: var(--ink);
  font-size: var(--text-sm);
  font-weight: 650;
}

.spend-rows { display: grid; gap: var(--space-2); }
.spend-row {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--space-2);
  font-size: var(--text-sm);
  color: var(--ink-2);
}
.spend-row small { color: var(--ink-4); font-size: var(--text-xs); }
.spend-row strong { color: var(--ink); font-weight: 680; font-variant-numeric: tabular-nums; }
.spend-note { display: block; margin-top: var(--space-2); color: var(--ink-4); font-size: var(--text-xs); line-height: 1.5; }

.event-list { display: grid; gap: 4px; }
.event-link {
  display: flex;
  align-items: baseline;
  gap: var(--space-2);
  width: 100%;
  padding: var(--space-2);
  margin: 0 calc(var(--space-2) * -1);
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  text-align: left;
}
.event-link:hover { background: var(--bg); }
.event-date { flex: none; color: var(--ink-4); font-size: var(--text-xs); font-variant-numeric: tabular-nums; }
.event-link strong {
  overflow: hidden;
  color: var(--ink);
  font-size: var(--text-sm);
  font-weight: 560;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.quiet-text { margin: 0; color: var(--ink-3); font-size: var(--text-sm); }

/* ── Empty & Skeleton ────────────────────────────────────── */
.empty-reading {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--space-3);
  padding: var(--space-10) var(--space-2);
  color: var(--ink-3);
  font-size: var(--text-sm);
}
.empty-reading strong { color: var(--ink); font-size: var(--text-lg); }

.reading-skeleton { display: grid; gap: var(--space-5); padding: var(--space-6) 0; }
.sk-title { width: 220px; height: 28px; border-radius: var(--radius-sm); background: var(--surface-3); animation: pulse-soft 1.4s ease-in-out infinite; }
.sk-metrics { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: var(--space-3); }
.sk-metrics span { height: 54px; border-radius: var(--radius-md); background: var(--surface-3); animation: pulse-soft 1.4s ease-in-out infinite; }
.sk-cards { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: var(--space-3); }
.sk-cards span { height: 120px; border-radius: var(--radius-md); background: var(--surface-3); animation: pulse-soft 1.4s ease-in-out infinite; }
@keyframes pulse-soft { 0%, 100% { opacity: .55; } 50% { opacity: 1; } }

/* ── Transitions ─────────────────────────────────────────── */
.archive-date-forward-enter-active, .archive-date-forward-leave-active,
.archive-date-backward-enter-active, .archive-date-backward-leave-active {
  transition: opacity var(--motion-fast) ease, transform var(--motion-fast) var(--motion-ease);
}
.archive-date-forward-enter-from { opacity: 0; transform: translateX(8px); }
.archive-date-forward-leave-to { opacity: 0; transform: translateX(-6px); }
.archive-date-backward-enter-from { opacity: 0; transform: translateX(-8px); }
.archive-date-backward-leave-to { opacity: 0; transform: translateX(6px); }

.archive-story-list { display: grid; gap: var(--space-2); min-width: 0; }
.archive-story-enter-active { transition: opacity var(--motion-panel) var(--motion-ease), transform var(--motion-panel) var(--motion-ease); }
.archive-story-leave-active { transition: opacity var(--motion-fast) ease; }
.archive-story-enter-from { opacity: 0; transform: translateY(10px); }
.archive-story-leave-to { opacity: 0; }

/* ── Responsive ──────────────────────────────────────────── */
@media (max-width: 1020px) {
  .content-grid, .content-grid.single-day { grid-template-columns: 1fr; }
  .context-rail { position: static; }
}
@media (max-width: 680px) {
  .rail-surface { padding: var(--space-3); border-radius: var(--radius-lg); }
  .reading-stage { padding: var(--space-4); border-radius: var(--radius-lg); }
  .period-panel { padding: var(--space-4); border-radius: var(--radius-lg); }
  .rail-legend, .rail-scroll-btns { display: none; }
  .date-rail:not(.month-grid) { scroll-snap-type: x proximity; scroll-padding-inline: var(--space-3); }
  .date-rail:not(.month-grid) .date-card { flex-basis: 102px; min-height: 98px; scroll-snap-align: center; padding: var(--space-2); }
  .date-rail.month-grid .date-card { min-height: 50px; padding: var(--space-1); align-items: center; }
  .source-entry { grid-template-columns: 1fr; gap: var(--space-2); }
  .reading-mode { width: 100%; }
  .reading-mode button { flex: 1; }
  .sk-cards { grid-template-columns: 1fr; }
}
@media (prefers-reduced-motion: reduce) {
  .reading-progress::after, .sk-title, .sk-metrics span, .sk-cards span { animation: none; }
  .date-card:hover, .write-cta:hover { transform: none; }
  .writing-only-toggle { transition: none; }
}
</style>
