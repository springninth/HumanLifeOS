<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import Icon from './Icon.vue'
import { evidenceDisplay } from './evidence-display'
import { request } from './api'
import { readDayContext } from './day-context-cache'
import { markStartup, startupClock } from './startup-performance'
import { createDashboardRefresh } from './dashboard-refresh'
import { addDays, monthGrid, moveMonth } from './day-explorer-dates'
import type { State } from './api'

type Counts = Record<string, number>
type Day = Counts & { date: string }
type Range = { from: string; to: string; days: Day[] }
type Evidence = {
  id?: string
  source_type?: string
  source_capture_id?: string | null
  record_origin?: string
  label?: string
  title?: string
  text?: string
  content?: string
  body?: string
  preview?: string
  content_doc?: any
  source_label?: string
}
type DayContext = { date: string; evidence: Evidence[] }

const props = defineProps<{ cursor: number; state: State; ready: boolean }>()
const emit = defineEmits<{
  day: [date: string]
  event: [id: string]
  task: [id: string]
  project: [id: string]
  compose: [date: string]
  navigate: [page: 'life' | 'timeline' | 'projects' | 'journal' | 'analytics' | 'finance' | 'collections' | 'review' | 'data' | 'captures' | 'steam']
}>()

const today = new Date().toLocaleDateString('sv-SE')
const inspectedDate = ref<string | null>(null)
const ribbonHost = ref<HTMLElement | null>(null)
const data = ref<Range | null>(null)
const dayItems = ref<DayContext[]>([])
const loading = ref(false)
const error = ref('')
let generation = 0

// Interactive visual calendar jump popover (replaces clunky raw date input)
const pickerOpen = ref(false)
const pickerMonth = ref(today)
const pickerWrap = ref<HTMLElement | null>(null)
const pickerCells = computed(() => monthGrid(pickerMonth.value))
const pickerTitle = computed(() => `${pickerMonth.value.slice(0, 4)} 年 ${Number(pickerMonth.value.slice(5, 7))} 月`)

function togglePicker() {
  pickerOpen.value = !pickerOpen.value
  if (pickerOpen.value) pickerMonth.value = today
}
function closePicker() { pickerOpen.value = false }
function pickDate(date: string) {
  pickerOpen.value = false
  emit('day', date)
}
function shiftPickerMonth(delta: number) {
  pickerMonth.value = moveMonth(pickerMonth.value, delta)
}
function onDocPointerDown(event: PointerEvent) {
  if (!pickerOpen.value) return
  if (pickerWrap.value && !pickerWrap.value.contains(event.target as Node)) pickerOpen.value = false
}
function onDocKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape' && pickerOpen.value) pickerOpen.value = false
}

function localDate(date: Date) { return date.toLocaleDateString('sv-SE') }
function coverage(day: Counts) {
  return Object.entries(day).reduce((sum, [key, value]) => sum + (key !== 'date' && key !== 'finance_groups' ? Number(value || 0) : 0), 0)
}
function labelFor(item: Evidence) {
  const type = item.source_type || ''
  return item.label || ({
    source: '日记原文',
    journal: '日记',
    capture: '随手记',
    daily_event: '事项',
    planned_task: '任务',
    task: '任务',
    collection: '藏品与足迹',
  } as Record<string, string>)[type] || '记录'
}
function toneFor(type?: string) {
  if (type === 'source' || type === 'journal' || type === 'capture') return 'prose'
  if (type === 'daily_event') return 'event'
  if (type === 'task' || type === 'planned_task') return 'task'
  return 'neutral'
}
function display(item: Evidence) {
  return evidenceDisplay(item.content_doc, String(item.text || item.content || item.body || item.preview || ''), labelFor(item))
}
function raw(item: Evidence) { return display(item).plain.replace(/\s+/g, ' ').trim() }
function importedProjection(item: Evidence) {
  if (item.source_type !== 'capture' || item.record_origin !== 'imported') return null
  let current: { heading: string; items: string[] } | null = null
  const groups: { heading: string; items: string[] }[] = []
  for (const line of String(item.text || item.content || item.body || '').split(/\r?\n/)) {
    const heading = line.match(/^#{1,6}\s+(.+)$/)
    if (heading) {
      const title = heading[1].trim()
      current = !/索引|内容日期|日期记录|来源|说明|总览|摘要/.test(title) ? { heading: title, items: [] } : null
      if (current) groups.push(current)
      continue
    }
    const bullet = line.match(/^\s*[-*+]\s+(.+)$/)
    if (bullet && current && current.items.length < 2) current.items.push(bullet[1].trim())
  }
  return groups.find(group => group.items.length) || null
}

const evidenceByDate = computed(() => new Map(dayItems.value.map(day => [day.date, day.evidence || []])))
const coverageMap = computed(() => new Map((data.value?.days || []).map(day => [day.date, coverage(day)])))
function visible(date: string) {
  return (evidenceByDate.value.get(date) || []).filter(item => !(item.source_type === 'capture' && item.record_origin === 'imported' && /保研事项\s*[·・]\s*内容日期/.test(item.label || '') && !importedProjection(item)))
}
function titleFor(item: Evidence) {
  const projected = importedProjection(item)
  if (projected) return projected.heading
  if (item.source_type === 'capture') return display(item).title
  const title = String(item.title || '').trim()
  return (!title || title === '随手记' || /^\d{4}-\d\d-\d\d$/.test(title)) ? display(item).title : title
}
function summaryFor(item: Evidence) {
  const projected = importedProjection(item)
  if (projected) return projected.items.join(' · ')
  return item.source_type === 'capture' || !item.title || /^\d{4}-\d\d-\d\d$/.test(item.title) ? display(item).preview : raw(item)
}
function dateName(date: string) {
  const [, month, day] = date.split('-')
  return `${Number(month)} 月 ${Number(day)} 日`
}
function weekday(date: string) {
  return new Date(date + 'T12:00:00').toLocaleDateString('zh-CN', { weekday: 'short' })
}

const recentEntries = computed(() => {
  const seen = new Set<string>()
  const selected: { date: string; item: Evidence }[] = []
  const days = [...dayItems.value].sort((a, b) => b.date.localeCompare(a.date))
  const unique = days.map(day => {
    const formalSources = new Set((day.evidence || []).filter(item => item.source_type === 'daily_event' && item.source_capture_id).map(item => item.source_capture_id))
    return { date: day.date, items: visible(day.date).filter(item => !(item.source_type === 'capture' && item.id && formalSources.has(item.id))) }
  })
  function collect(perDayLimit: number) {
    for (const day of unique) {
      let added = 0
      for (const item of day.items) {
        const key = item.id ? `${item.source_type || 'record'}:${item.id}` : `${day.date}:${item.source_type || 'record'}:${titleFor(item)}:${summaryFor(item).slice(0, 120)}`
        if (seen.has(key)) continue
        selected.push({ date: day.date, item }); seen.add(key); added++
        if (selected.length === 6) return
        if (added >= perDayLimit) break
      }
    }
  }
  collect(2)
  if (selected.length < 6) collect(6)
  return selected.sort((a, b) => b.date.localeCompare(a.date))
})

const recentDayCount = computed(() => new Set(recentEntries.value.map(entry => entry.date)).size)
const outstandingTasks = computed(() => props.state.tasks.filter(task => task.status !== 'done' && task.status !== 'cancelled' && !task.deleted_at))
const pendingTasks = computed(() => [...outstandingTasks.value].sort((a, b) => {
  const left = a.planned_date || '9999-12-31', right = b.planned_date || '9999-12-31'
  return left.localeCompare(right) || a.created_at.localeCompare(b.created_at)
}).slice(0, 4))

function taskSchedule(task: { planned_date?: string | null }) {
  const date = task.planned_date
  if (!date) return '未排期'
  if (date < today) return '已逾期'
  if (date === today) return '今天'
  const [, month, day] = date.split('-')
  return `${Number(month)}/${Number(day)}`
}

const activeProjects = computed(() => props.state.projects.filter(project => project.status === 'active' && !project.deleted_at).slice(0, 3))

const quickSpaces = computed(() => [
  { page: 'life', icon: 'clock', title: '生活时间' },
  { page: 'analytics', icon: 'chart', title: '生活趋势' },
  { page: 'finance', icon: 'wallet', title: '财务' },
  { page: 'journal', icon: 'book', title: '日记资料' },
  { page: 'collections', icon: 'box', title: '藏品与足迹' },
  { page: 'steam', icon: 'game', title: '游戏' },
  { page: 'projects', icon: 'folder', title: `项目 (${activeProjects.value.length})` },
  { page: 'review', icon: 'check', title: '待确认' },
  { page: 'captures', icon: 'inbox', title: `记录检索 (${props.state.capture_count})` },
  { page: 'data', icon: 'database', title: '系统状态' },
] as const)

function openRecent(entry: { date: string; item: Evidence }) {
  if (entry.item.source_type === 'daily_event' && entry.item.id) emit('event', entry.item.id)
  else emit('day', entry.date)
}

let firstDashboardRangeStarted = false
async function load() {
  const n = ++generation
  loading.value = true; error.value = ''
  const end = new Date(today + 'T12:00:00'), start = new Date(end)
  start.setDate(start.getDate() - 89)
  const begin = startupClock(), measure = !firstDashboardRangeStarted
  if (measure) firstDashboardRangeStarted = true
  try {
    const result = await request<Range>(`/context/range?from=${localDate(start)}&to=${today}`)
    if (measure) markStartup('dashboard_context_api', startupClock() - begin, true)
    if (n !== generation) return
    data.value = result
    markStartup('dashboard_ready')
    await new Promise<void>(resolve => requestAnimationFrame(() => resolve()))
    if (n !== generation) return
    const dates = [...result.days].filter(day => coverage(day) > 0).reverse().slice(0, 6).map(day => day.date)
    const contexts: DayContext[] = new Array(dates.length)
    let next = 0
    async function readRecent() {
      while (next < dates.length && n === generation) {
        const index = next++, date = dates[index]!
        const url = `/context/day?date=${date}`
        contexts[index] = await readDayContext(props.cursor, url, () => request<DayContext>(url)).catch(() => ({ date, evidence: [] }))
        if (n === generation) dayItems.value = contexts.filter((item): item is DayContext => !!item)
      }
    }
    await Promise.all([readRecent(), readRecent()])
    if (n === generation) dayItems.value = contexts
  } catch (e) {
    if (measure) markStartup('dashboard_context_api', startupClock() - begin, false)
    if (n === generation) error.value = (e as Error).message
  } finally {
    if (n === generation) loading.value = false
  }
}

let initialScroll = true
const refresh = createDashboardRefresh(async () => {
  await load()
  if (initialScroll) {
    initialScroll = false
    await nextTick(showLatestActivity)
  }
})
watch([() => props.ready, () => props.cursor], () => refresh.update(props.ready, props.cursor))
function showLatestActivity() {
  const element = ribbonHost.value
  if (element && element.scrollWidth > element.clientWidth) element.scrollLeft = element.scrollWidth - element.clientWidth
}

onMounted(() => {
  refresh.update(props.ready, props.cursor)
  window.addEventListener('pointerdown', onDocPointerDown)
  window.addEventListener('keydown', onDocKeydown)
})
onUnmounted(() => {
  generation++
  refresh.dispose()
  window.removeEventListener('pointerdown', onDocPointerDown)
  window.removeEventListener('keydown', onDocKeydown)
})

const hour = new Date().getHours()
const greeting = hour < 5 ? '夜深了' : hour < 11 ? '早上好' : hour < 14 ? '中午好' : hour < 18 ? '下午好' : '晚上好'
const longDate = new Date().toLocaleDateString('zh-CN', { year: 'numeric', month: 'long', day: 'numeric', weekday: 'long' })

const ribbon = computed(() => {
  const map = coverageMap.value
  const cells: { date: string; level: number; n: number }[] = []
  for (let i = 89; i >= 0; i--) {
    const d = new Date()
    d.setDate(d.getDate() - i)
    const date = localDate(d)
    const n = map.get(date) || 0
    cells.push({ date, n, level: n === 0 ? 0 : n < 3 ? 1 : n < 6 ? 2 : n < 10 ? 3 : 4 })
  }
  return cells
})
const activeDays = computed(() => ribbon.value.filter(c => c.n > 0).length)
const todayCount = computed(() => coverage(data.value?.days.find(cell => cell.date === today) || {}))
const lastActiveDay = computed(() => [...ribbon.value].reverse().find(cell => cell.n > 0)?.date || null)
const inspectedDay = computed(() => ribbon.value.find(cell => cell.date === inspectedDate.value) || [...ribbon.value].reverse().find(cell => cell.n > 0) || ribbon.value[ribbon.value.length - 1])

function onRibbonKeydown(event: KeyboardEvent, date: string) {
  const rows = window.matchMedia('(max-width:680px)').matches ? 6 : 5
  const movement: Record<string, number> = { ArrowRight: rows, ArrowLeft: -rows, ArrowDown: 1, ArrowUp: -1 }
  const delta = movement[event.key]
  if (delta === undefined) return
  const index = ribbon.value.findIndex(cell => cell.date === date)
  const next = index + delta
  if (next < 0 || next >= ribbon.value.length) return
  event.preventDefault()
  inspectedDate.value = ribbon.value[next].date
  const buttons = (event.currentTarget as HTMLElement).parentElement?.querySelectorAll<HTMLButtonElement>('.cell')
  buttons?.[next]?.focus()
}
</script>

<template>
  <div class="home">
    <header class="home-head">
      <div class="home-greeting">
        <p class="home-date">{{ longDate }}</p>
        <h1>{{ greeting }}</h1>
        <p class="home-pulse">
          <span v-if="data" class="pulse-item"><i class="pulse-dot" :class="{ active: todayCount > 0 }"></i>{{ todayCount ? `今天已留痕 ${todayCount} 项` : '今天还没有记录' }}</span>
          <span v-if="data" class="pulse-sep" aria-hidden="true">·</span>
          <span v-if="data" class="pulse-item">近 90 天有 {{ activeDays }} 天留下生活痕迹</span>
          <span v-else class="pulse-item">正在连接你的近期生活档案…</span>
        </p>
      </div>

      <div class="home-actions">
        <div ref="pickerWrap" class="date-popover-host">
          <button
            type="button"
            class="date-trigger"
            :aria-expanded="pickerOpen"
            aria-label="选择任意日期跳转"
            @click="togglePicker"
          >
            <Icon name="calendar" :size="16" />
            <span>跳到某一天</span>
            <Icon name="chevron-down" :size="14" />
          </button>

          <Transition name="popover-fade">
            <div v-if="pickerOpen" class="date-popover" role="dialog" aria-label="选择跳转日期">
              <div class="popover-shortcuts">
                <button type="button" @click="pickDate(today)">今天</button>
                <button type="button" @click="pickDate(addDays(today, -1))">昨天</button>
                <button type="button" @click="pickDate(addDays(today, -7))">7 天前</button>
              </div>
              <div class="popover-nav">
                <button type="button" aria-label="上个月" @click="shiftPickerMonth(-1)"><Icon name="chevron-left" :size="15" /></button>
                <strong>{{ pickerTitle }}</strong>
                <button type="button" aria-label="下个月" @click="shiftPickerMonth(1)"><Icon name="chevron" :size="15" /></button>
              </div>
              <div class="popover-weekdays" aria-hidden="true">
                <span v-for="w in ['一','二','三','四','五','六','日']" :key="w">{{ w }}</span>
              </div>
              <div class="popover-grid">
                <template v-for="(cell, idx) in pickerCells" :key="cell || 'b-' + idx">
                  <span v-if="!cell" aria-hidden="true"></span>
                  <button
                    v-else
                    type="button"
                    class="popover-day"
                    :class="{ today: cell === today, recorded: (coverageMap.get(cell) || 0) > 0 }"
                    :aria-label="`${cell}${coverageMap.get(cell) ? `，${coverageMap.get(cell)} 项记录` : ''}`"
                    @click="pickDate(cell)"
                  >
                    <span>{{ Number(cell.slice(8)) }}</span>
                  </button>
                </template>
              </div>
            </div>
          </Transition>
        </div>

        <button class="compose-cta" type="button" @click="emit('compose', today)">
          <Icon name="edit" :size="16" />
          <span>写下今天</span>
        </button>
      </div>
    </header>

    <p v-if="error" class="error-banner" role="alert">
      <span>主界面暂时无法读取资料：{{ error }}</span>
      <button type="button" class="text-button" @click="load">重试</button>
    </p>

    <div class="home-layout">
      <div class="home-main">
        <!-- 90-Day Living Rhythm -->
        <section class="surface-card rhythm-card" aria-label="最近 90 天生活节律">
          <div class="card-head">
            <div class="card-title-group">
              <span class="kicker">90 天节律</span>
              <h2>{{ data ? activeDays : '—' }} <small>天有生活记录</small></h2>
            </div>
            <div class="legend" aria-hidden="true">
              <span>少</span>
              <i class="l0"></i><i class="l1"></i><i class="l2"></i><i class="l3"></i><i class="l4"></i>
              <span>多</span>
            </div>
          </div>

          <div v-if="loading && !data" class="rhythm-skeleton" role="status" aria-live="polite">
            <span v-for="i in 18" :key="i" class="skeleton-bar"></span>
          </div>

          <div v-else-if="error && !data" class="empty-block" role="status">
            <strong>暂时无法读取最近 90 天记录</strong>
            <button type="button" class="secondary" @click="load">重新加载</button>
          </div>

          <div v-else-if="data && activeDays === 0" class="empty-block">
            <strong>最近 90 天还没有记录</strong>
            <p>写下一件小事，时间节律就会从这里开始生长。</p>
            <button type="button" class="primary" @click="emit('compose', today)">写下今天</button>
          </div>

          <template v-else-if="data">
            <div
              ref="ribbonHost"
              class="ribbon"
              role="group"
              :aria-label="`最近 90 天中 ${activeDays} 天有记录`"
              @mouseleave="inspectedDate = null"
            >
              <button
                v-for="cell in ribbon"
                :key="cell.date"
                type="button"
                :class="['cell', `l${cell.level}`, { inspected: inspectedDay?.date === cell.date, 'is-today': cell.date === today }]"
                :tabindex="inspectedDay?.date === cell.date ? 0 : -1"
                :title="`${cell.date} · ${cell.n} 项`"
                :aria-label="`${cell.date}，${cell.n} 条记录`"
                @mouseenter="inspectedDate = cell.date"
                @focus="inspectedDate = cell.date"
                @keydown="onRibbonKeydown($event, cell.date)"
                @click="emit('day', cell.date)"
              ></button>
            </div>

            <div v-if="inspectedDay" class="rhythm-inspector">
              <div class="inspector-meta">
                <span class="inspector-tag">{{ inspectedDate ? '预览日期' : lastActiveDay ? '最近活跃' : '今天' }}</span>
                <strong>{{ dateName(inspectedDay.date) }}</strong>
                <span class="inspector-week">{{ weekday(inspectedDay.date) }}</span>
                <span class="inspector-count">{{ inspectedDay.n > 0 ? `${inspectedDay.n} 项生活资料` : '暂无记录' }}</span>
              </div>
              <button type="button" class="inspector-open" @click="emit('day', inspectedDay.date)">
                <span>打开这一天</span>
                <Icon name="arrow" :size="14" />
              </button>
            </div>
          </template>
        </section>

        <!-- Recent Editorial Moments -->
        <section class="surface-card feed-card" aria-label="最近发生">
          <div class="card-head">
            <div class="card-title-group">
              <span class="kicker">最近片段</span>
              <h2>最近发生 <small v-if="recentDayCount && !loading">来自 {{ recentDayCount }} 天</small></h2>
            </div>
            <button type="button" class="link-btn" @click="emit('navigate', 'life')">
              <span>进入生活时间</span>
              <Icon name="chevron" :size="14" />
            </button>
          </div>

          <div v-if="error && !dayItems.length" class="empty-block" role="status">
            <strong>最近片段暂时无法读取</strong>
            <button type="button" class="secondary" @click="emit('navigate', 'life')">打开生活时间</button>
          </div>

          <div v-else-if="loading && !dayItems.length" class="feed-skeleton" aria-live="polite">
            <div v-for="i in 3" :key="i" class="skeleton-row">
              <span class="sk-date"></span>
              <div class="sk-lines"><span></span><span></span></div>
            </div>
          </div>

          <ol v-else-if="recentEntries.length" class="moment-feed">
            <li v-for="entry in recentEntries" :key="`${entry.date}:${entry.item.source_type}:${entry.item.id || titleFor(entry.item)}`">
              <button type="button" class="moment-row" @click="openRecent(entry)">
                <div class="moment-date">
                  <b>{{ Number(entry.date.slice(8)) }}</b>
                  <span>{{ Number(entry.date.slice(5, 7)) }}月 · {{ weekday(entry.date) }}</span>
                </div>
                <div class="moment-body">
                  <div class="moment-top">
                    <strong>{{ titleFor(entry.item) }}</strong>
                    <span class="moment-badge" :class="toneFor(entry.item.source_type)">{{ labelFor(entry.item) }}</span>
                  </div>
                  <p v-if="summaryFor(entry.item)">{{ summaryFor(entry.item).slice(0, 130) }}{{ summaryFor(entry.item).length > 130 ? '…' : '' }}</p>
                </div>
                <Icon class="moment-chevron" name="chevron" :size="15" />
              </button>
            </li>
          </ol>

          <div v-else class="empty-block">
            <strong>这里还没有最近的生活片段</strong>
            <p>写下的随手记、日记和事项都会在这里安静汇聚。</p>
            <button type="button" class="primary" @click="emit('compose', today)">写下第一条记录</button>
          </div>
        </section>
      </div>

      <!-- Right Contextual Column -->
      <aside class="home-rail">
        <!-- Sculpted Today Sheet -->
        <section class="today-sheet" aria-label="今日卡片">
          <div class="sheet-top">
            <span class="sheet-badge">TODAY</span>
            <span class="sheet-week">{{ weekday(today) }} · {{ today.slice(0, 4) }}</span>
          </div>
          <div class="sheet-date-display">
            <span class="sheet-num">{{ Number(today.slice(8)) }}</span>
            <div class="sheet-sub">
              <strong>{{ Number(today.slice(5, 7)) }} 月</strong>
              <span>{{ data ? (todayCount ? `已留痕 ${todayCount} 项` : '等待记录') : '读取中' }}</span>
            </div>
          </div>
          <div class="sheet-actions">
            <button type="button" class="sheet-primary" @click="emit('compose', today)">
              <span>写下今天</span>
              <Icon name="arrow" :size="15" />
            </button>
            <button type="button" class="sheet-secondary" @click="emit('day', today)">
              回看今日生活
            </button>
          </div>
        </section>

        <!-- Tasks & Projects Combined Focus Card -->
        <section class="surface-card focus-card" aria-label="待办与进行中项目">
          <div class="focus-section">
            <div class="focus-head">
              <h3>下一步任务 <span v-if="outstandingTasks.length" class="focus-count">{{ outstandingTasks.length }}</span></h3>
              <button type="button" class="link-btn" @click="emit('navigate', 'projects')">全部 <Icon name="chevron" :size="13" /></button>
            </div>
            <ul v-if="pendingTasks.length" class="task-list">
              <li v-for="task in pendingTasks" :key="task.id">
                <button type="button" class="task-item" @click="emit('task', task.id)">
                  <i class="task-ring" aria-hidden="true"></i>
                  <span class="task-title">{{ task.title }}</span>
                  <span class="task-due" :class="{ overdue: !!task.planned_date && task.planned_date < today, today: task.planned_date === today }">{{ taskSchedule(task) }}</span>
                </button>
              </li>
            </ul>
            <p v-else class="quiet-empty">当前没有待推进的任务。</p>
          </div>

          <div class="focus-divider" aria-hidden="true"></div>

          <div class="focus-section">
            <div class="focus-head">
              <h3>正在推进</h3>
              <button type="button" class="link-btn" @click="emit('navigate', 'projects')">工作区 <Icon name="chevron" :size="13" /></button>
            </div>
            <div v-if="activeProjects.length" class="project-list">
              <button v-for="project in activeProjects" :key="project.id" type="button" class="project-item" @click="emit('project', project.id)">
                <span class="project-icon-box"><Icon name="folder" :size="16" /></span>
                <span class="project-copy">
                  <strong>{{ project.title }}</strong>
                  <small>{{ project.description || '打开查看项目进展' }}</small>
                </span>
                <Icon class="project-chevron" name="chevron" :size="14" />
              </button>
            </div>
            <p v-else class="quiet-empty">暂无进行中的项目，可在项目工作区开启。</p>
          </div>
        </section>
      </aside>
    </div>

    <!-- Quiet Space Shortcuts -->
    <nav class="space-dock" aria-label="更多生活领域">
      <span class="space-dock-label">全部入口</span>
      <div class="space-dock-pills">
        <button v-for="item in quickSpaces" :key="item.page" type="button" class="space-pill" @click="emit('navigate', item.page)">
          <Icon :name="item.icon" :size="14" />
          <span>{{ item.title }}</span>
        </button>
      </div>
    </nav>
  </div>
</template>

<style scoped>
.home {
  display: grid;
  gap: var(--space-6);
  min-width: 0;
}

/* ── Open Editorial Masthead ─────────────────────────────── */
.home-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--space-6);
  flex-wrap: wrap;
  padding: var(--space-2) 0 var(--space-4);
  border-bottom: 1px solid var(--line-soft);
}

.home-greeting { min-width: 0; }
.home-date {
  color: var(--ink-3);
  font-size: var(--text-sm);
  font-weight: 550;
  letter-spacing: .02em;
}
.home-head h1 {
  margin-top: var(--space-1);
  color: var(--ink);
  font-size: var(--text-hero-title);
  font-weight: 720;
  line-height: 1.15;
  letter-spacing: -.04em;
}
.home-pulse {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
  margin-top: var(--space-2);
  color: var(--ink-3);
  font-size: var(--text-sm);
}
.pulse-item { display: inline-flex; align-items: center; gap: 7px; }
.pulse-dot {
  width: 7px;
  height: 7px;
  border-radius: var(--radius-pill);
  background: var(--line-strong);
}
.pulse-dot.active { background: var(--signal-ink); }
.pulse-sep { color: var(--line-strong); }

.home-actions {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  flex-wrap: wrap;
}

/* ── Interactive Date Popover ────────────────────────────── */
.date-popover-host { position: relative; }
.date-trigger {
  height: 40px;
  padding: 0 var(--space-4);
  border: 1px solid var(--line);
  border-radius: var(--radius-pill);
  background: var(--surface);
  color: var(--ink-2);
  font-size: var(--text-sm);
  font-weight: 580;
  box-shadow: var(--shadow-xs);
}
.date-trigger:hover {
  border-color: var(--line-strong);
  color: var(--ink);
  box-shadow: var(--shadow-sm);
}

.date-popover {
  position: absolute;
  top: calc(100% + 8px);
  right: 0;
  z-index: var(--z-overlay);
  width: 300px;
  padding: var(--space-4);
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  background: var(--surface);
  box-shadow: var(--shadow-lg);
}

.popover-shortcuts {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 6px;
  margin-bottom: var(--space-3);
}
.popover-shortcuts button {
  height: 30px;
  padding: 0 var(--space-2);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-sm);
  background: var(--bg);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 600;
}
.popover-shortcuts button:hover {
  border-color: var(--accent-line);
  background: var(--accent-soft);
  color: var(--accent-ink);
}

.popover-nav {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: var(--space-2);
}
.popover-nav strong {
  color: var(--ink);
  font-size: var(--text-sm);
  font-weight: 650;
  font-variant-numeric: tabular-nums;
}
.popover-nav button {
  width: 30px;
  height: 30px;
  padding: 0;
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-3);
}
.popover-nav button:hover { background: var(--surface-3); color: var(--ink); }

.popover-weekdays,
.popover-grid {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
  gap: 3px;
  text-align: center;
}
.popover-weekdays {
  margin-bottom: 4px;
  color: var(--ink-4);
  font-size: var(--text-xs);
  font-weight: 600;
}
.popover-day {
  position: relative;
  height: 34px;
  padding: 0;
  border: 1px solid transparent;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-2);
  font-size: var(--text-sm);
  font-variant-numeric: tabular-nums;
}
.popover-day:hover { background: var(--surface-3); color: var(--ink); }
.popover-day.today {
  border-color: var(--accent-line);
  background: var(--accent-soft);
  color: var(--accent-ink);
  font-weight: 700;
}
.popover-day.recorded::after {
  content: '';
  position: absolute;
  bottom: 4px;
  left: 50%;
  width: 4px;
  height: 4px;
  border-radius: var(--radius-pill);
  background: var(--accent);
  transform: translateX(-50%);
}

.popover-fade-enter-active,
.popover-fade-leave-active {
  transition: opacity var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease);
}
.popover-fade-enter-from,
.popover-fade-leave-to { opacity: 0; transform: translateY(-6px) scale(.98); }

.compose-cta {
  height: 40px;
  padding: 0 var(--space-5);
  border: 0;
  border-radius: var(--radius-pill);
  background: var(--accent);
  color: var(--on-accent);
  font-size: var(--text-sm);
  font-weight: 650;
  box-shadow: var(--shadow-action-ring);
}
.compose-cta:hover {
  background: var(--accent-hover);
  transform: translateY(-1px);
}

/* ── Main Asymmetric Grid ────────────────────────────────── */
.home-layout {
  display: grid;
  grid-template-columns: minmax(0, 1.75fr) minmax(300px, 1fr);
  gap: var(--space-6);
  align-items: start;
}

.home-main,
.home-rail {
  display: grid;
  gap: var(--space-5);
  min-width: 0;
}

.surface-card {
  min-width: 0;
  padding: var(--space-6);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-xl);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
}

.card-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--space-4);
  margin-bottom: var(--space-5);
}
.card-title-group { min-width: 0; }
.kicker {
  display: block;
  margin-bottom: 4px;
  color: var(--ink-4);
  font-size: var(--text-xs);
  font-weight: 650;
  letter-spacing: .08em;
}
.card-head h2 {
  color: var(--ink);
  font-size: var(--text-2xl);
  font-weight: 700;
  letter-spacing: -.03em;
  font-variant-numeric: tabular-nums;
}
.card-head h2 small {
  color: var(--ink-3);
  font-size: var(--text-sm);
  font-weight: 500;
  letter-spacing: 0;
}

.link-btn {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 5px 10px;
  border: 0;
  border-radius: var(--radius-pill);
  background: transparent;
  color: var(--accent-ink);
  font-size: var(--text-xs);
  font-weight: 600;
}
.link-btn:hover { background: var(--accent-soft); }

/* ── 90-Day Living Rhythm ────────────────────────────────── */
.legend {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: var(--ink-4);
  font-size: var(--text-xs);
}
.legend i {
  width: 11px;
  height: 11px;
  border-radius: var(--radius-xs);
}

.ribbon {
  display: grid;
  grid-template-rows: repeat(5, 1fr);
  grid-auto-flow: column;
  gap: 6px;
  padding: 4px 2px;
}

.cell {
  position: relative;
  width: 100%;
  height: 22px;
  min-width: 0;
  padding: 0;
  border: 1px solid transparent;
  border-radius: var(--radius-xs);
  transition: transform var(--dur-fast) var(--ease-out-expo), box-shadow var(--dur-fast) var(--ease);
}
.cell:hover,
.cell.inspected {
  z-index: 2;
  transform: scale(1.18);
  box-shadow: var(--shadow-inspected-ink);
}
.cell.is-today { border-color: var(--brand-ink); }
.l0 { background: var(--surface-3); }
.l1 { background: var(--accent-soft-2); }
.l2 { background: color-mix(in srgb, var(--accent) 48%, var(--surface)); }
.l3 { background: var(--accent); }
.l4 { background: var(--brand-ink); }

.rhythm-inspector {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
  margin-top: var(--space-5);
  padding-top: var(--space-4);
  border-top: 1px solid var(--line-soft);
}
.inspector-meta {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.inspector-tag {
  padding: 2px 8px;
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 600;
}
.inspector-meta strong {
  color: var(--ink);
  font-size: var(--text-md);
  font-weight: 650;
  font-variant-numeric: tabular-nums;
}
.inspector-week,
.inspector-count {
  color: var(--ink-3);
  font-size: var(--text-sm);
}

.inspector-open {
  height: 34px;
  padding: 0 var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-pill);
  background: var(--surface);
  color: var(--ink);
  font-size: var(--text-xs);
  font-weight: 600;
}
.inspector-open:hover {
  border-color: var(--accent-line);
  background: var(--accent-soft);
  color: var(--accent-ink);
}

/* ── Editorial Moment Feed ───────────────────────────────── */
.moment-feed {
  display: grid;
  margin: 0;
  padding: 0;
  list-style: none;
}
.moment-feed li + li { border-top: 1px solid var(--line-soft); }

.moment-row {
  display: grid;
  grid-template-columns: 84px minmax(0, 1fr) 18px;
  align-items: center;
  gap: var(--space-4);
  width: 100%;
  padding: var(--space-4) var(--space-3);
  margin: 0 calc(var(--space-3) * -1);
  border: 0;
  border-radius: var(--radius-md);
  background: transparent;
  text-align: left;
  transition: background-color var(--dur-fast) var(--ease), transform var(--dur-fast) var(--ease);
}
.moment-row:hover {
  background: var(--bg);
  transform: translateX(3px);
}

.moment-date {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding-right: var(--space-3);
  border-right: 1px solid var(--line-soft);
}
.moment-date b {
  color: var(--ink);
  font-size: var(--text-2xl);
  font-weight: 700;
  line-height: 1.05;
  letter-spacing: -.03em;
  font-variant-numeric: tabular-nums;
}
.moment-date span {
  color: var(--ink-3);
  font-size: var(--text-xs);
  white-space: nowrap;
}

.moment-body { min-width: 0; display: grid; gap: 4px; }
.moment-top {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  min-width: 0;
}
.moment-top strong {
  overflow: hidden;
  color: var(--ink);
  font-size: var(--text-md);
  font-weight: 620;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.moment-badge {
  flex: none;
  padding: 2px 8px;
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 600;
}
.moment-badge.prose { background: var(--accent-soft); color: var(--accent-ink); }
.moment-badge.event { background: var(--signal-soft); color: var(--signal-ink); }
.moment-badge.task { background: var(--warning-bg); color: var(--warning); }

.moment-body p {
  display: -webkit-box;
  overflow: hidden;
  color: var(--ink-3);
  font-size: var(--text-sm);
  line-height: var(--leading-ui);
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
}

.moment-chevron {
  color: var(--ink-4);
  transition: transform var(--dur-fast) var(--ease), color var(--dur-fast) var(--ease);
}
.moment-row:hover .moment-chevron {
  color: var(--accent);
  transform: translateX(3px);
}

/* ── Sculpted Today Sheet (Right Rail Top) ───────────────── */
.today-sheet {
  position: relative;
  display: grid;
  gap: var(--space-5);
  padding: var(--space-6);
  border-radius: var(--radius-xl);
  background: linear-gradient(155deg, var(--brand-ink-soft), var(--brand-ink) 56%, var(--brand-ink-deep));
  color: var(--on-brand);
  box-shadow: var(--shadow-today-card);
  overflow: hidden;
}

.sheet-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-bottom: var(--space-3);
  border-bottom: 1px solid color-mix(in srgb, var(--on-brand) 14%, transparent);
}
.sheet-badge {
  padding: 3px 9px;
  border-radius: var(--radius-pill);
  background: var(--accent);
  color: var(--on-accent);
  font-size: var(--text-xs);
  font-weight: 700;
  letter-spacing: .12em;
}
.sheet-week {
  color: var(--on-brand-muted);
  font-size: var(--text-xs);
  font-weight: 550;
  font-variant-numeric: tabular-nums;
}

.sheet-date-display {
  display: flex;
  align-items: baseline;
  gap: var(--space-4);
}
.sheet-num {
  color: var(--on-brand);
  font-size: var(--text-day);
  font-weight: 700;
  line-height: .88;
  letter-spacing: -.06em;
  font-variant-numeric: tabular-nums;
}
.sheet-sub { display: grid; gap: 4px; }
.sheet-sub strong { color: var(--on-brand); font-size: var(--text-xl); font-weight: 650; }
.sheet-sub span { color: var(--on-brand-muted); font-size: var(--text-sm); }

.sheet-actions { display: grid; gap: var(--space-2); }
.sheet-primary {
  justify-content: space-between;
  height: 44px;
  padding: 0 var(--space-5);
  border: 0;
  border-radius: var(--radius-md);
  background: var(--accent);
  color: var(--on-accent);
  font-size: var(--text-sm);
  font-weight: 650;
}
.sheet-primary:hover { background: var(--accent-hover); transform: translateY(-1px); }

.sheet-secondary {
  height: 38px;
  padding: 0 var(--space-4);
  border: 1px solid color-mix(in srgb, var(--on-brand) 18%, transparent);
  border-radius: var(--radius-md);
  background: color-mix(in srgb, var(--on-brand) 6%, transparent);
  color: var(--on-brand);
  font-size: var(--text-sm);
  font-weight: 550;
}
.sheet-secondary:hover { background: color-mix(in srgb, var(--on-brand) 13%, transparent); }

/* ── Focus Card (Tasks & Projects) ───────────────────────── */
.focus-card { display: grid; gap: var(--space-5); }
.focus-section { display: grid; gap: var(--space-3); }
.focus-divider { height: 1px; background: var(--line-soft); }

.focus-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
}
.focus-head h3 {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  color: var(--ink);
  font-size: var(--text-md);
  font-weight: 650;
}
.focus-count {
  padding: 1px 7px;
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 650;
  font-variant-numeric: tabular-nums;
}

.task-list { display: grid; gap: 2px; margin: 0; padding: 0; list-style: none; }
.task-item {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  width: 100%;
  padding: var(--space-2) var(--space-2);
  margin: 0 calc(var(--space-2) * -1);
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  text-align: left;
}
.task-item:hover { background: var(--bg); }
.task-ring {
  flex: none;
  width: 16px;
  height: 16px;
  border: 1.5px solid var(--line-strong);
  border-radius: var(--radius-pill);
}
.task-item:hover .task-ring { border-color: var(--accent); }
.task-title {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  color: var(--ink);
  font-size: var(--text-sm);
  font-weight: 550;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.task-due {
  flex: none;
  padding: 2px 7px;
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-variant-numeric: tabular-nums;
}
.task-due.overdue { background: var(--danger-bg); color: var(--danger); font-weight: 600; }
.task-due.today { background: var(--accent-soft); color: var(--accent-ink); font-weight: 600; }

.project-list { display: grid; gap: var(--space-2); }
.project-item {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  width: 100%;
  padding: var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--bg);
  text-align: left;
}
.project-item:hover {
  border-color: var(--accent-line);
  background: var(--accent-soft);
}
.project-icon-box {
  display: grid;
  place-items: center;
  flex: none;
  width: 34px;
  height: 34px;
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--accent);
}
.project-copy { flex: 1; min-width: 0; display: grid; gap: 2px; }
.project-copy strong {
  overflow: hidden;
  color: var(--ink);
  font-size: var(--text-sm);
  font-weight: 620;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.project-copy small {
  overflow: hidden;
  color: var(--ink-3);
  font-size: var(--text-xs);
  text-overflow: ellipsis;
  white-space: nowrap;
}
.project-chevron { color: var(--ink-4); flex: none; }

.quiet-empty {
  color: var(--ink-3);
  font-size: var(--text-sm);
  padding: var(--space-2) 0;
}

/* ── Quiet Bottom Space Dock ─────────────────────────────── */
.space-dock {
  display: flex;
  align-items: center;
  gap: var(--space-4);
  flex-wrap: wrap;
  padding-top: var(--space-4);
  border-top: 1px solid var(--line-soft);
}
.space-dock-label {
  color: var(--ink-4);
  font-size: var(--text-xs);
  font-weight: 650;
  letter-spacing: .06em;
  white-space: nowrap;
}
.space-dock-pills {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.space-pill {
  height: 34px;
  padding: 0 var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-pill);
  background: var(--surface);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 560;
}
.space-pill:hover {
  border-color: var(--accent-line);
  background: var(--accent-soft);
  color: var(--accent-ink);
}

/* ── Empty & Skeleton States ─────────────────────────────── */
.empty-block {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--space-3);
  padding: var(--space-6);
  border-radius: var(--radius-md);
  background: var(--bg);
  color: var(--ink-3);
  font-size: var(--text-sm);
}
.empty-block strong { color: var(--ink); font-size: var(--text-md); }

.rhythm-skeleton {
  display: grid;
  grid-template-columns: repeat(18, minmax(0, 1fr));
  gap: 6px;
  height: 122px;
}
.skeleton-bar {
  border-radius: var(--radius-xs);
  background: var(--surface-3);
  animation: pulse-soft 1.4s ease-in-out infinite;
}

.feed-skeleton { display: grid; gap: var(--space-4); }
.skeleton-row { display: grid; grid-template-columns: 76px minmax(0, 1fr); gap: var(--space-4); align-items: center; }
.sk-date { height: 42px; border-radius: var(--radius-sm); background: var(--surface-3); animation: pulse-soft 1.4s ease-in-out infinite; }
.sk-lines { display: grid; gap: 8px; }
.sk-lines span { height: 14px; border-radius: var(--radius-xs); background: var(--surface-3); animation: pulse-soft 1.4s ease-in-out infinite; }
.sk-lines span:last-child { width: 65%; }

@keyframes pulse-soft {
  0%, 100% { opacity: .55; }
  50% { opacity: 1; }
}

/* ── Responsive ──────────────────────────────────────────── */
@media (max-width: 1080px) {
  .home-layout { grid-template-columns: 1fr; }
  .home-rail { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 720px) {
  .home-rail { grid-template-columns: 1fr; }
  .surface-card, .today-sheet { padding: var(--space-5); border-radius: var(--radius-lg); }
  .sheet-num { font-size: var(--text-day-compact); }
  .date-popover { left: 0; right: auto; width: min(300px, calc(100vw - 32px)); }
  .moment-row { grid-template-columns: 64px minmax(0, 1fr); gap: var(--space-3); }
  .moment-chevron { display: none; }
  .ribbon {
    grid-template-rows: repeat(6, 22px);
    grid-auto-columns: 24px;
    overflow-x: auto;
    padding-bottom: var(--space-2);
  }
  .cell { width: 24px; height: 22px; }
}
@media (prefers-reduced-motion: reduce) {
  .skeleton-bar, .sk-date, .sk-lines span { animation: none; }
  .moment-row:hover, .compose-cta:hover, .sheet-primary:hover, .cell:hover, .cell.inspected { transform: none; }
}
</style>
