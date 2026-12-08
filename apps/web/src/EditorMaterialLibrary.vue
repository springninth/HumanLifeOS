<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { request } from './api'
import { resolveReferences, type ReferenceOption, type ReferenceTarget, type ReferenceType } from './inline-references'
import MarkdownReader from './MarkdownReader.vue'
import MaterialCalendar from './MaterialCalendar.vue'
import { validRouteDate } from './route'
import { addDays } from './day-explorer-dates'

export type MaterialChoice =
  | { kind: 'reference'; target: ReferenceTarget; title: string }
  | { kind: 'image'; id: string; url: string; name: string }
type Category = 'collection' | 'game' | 'finance' | 'project' | 'task' | 'image' | 'manictime'
type BrowseType = ReferenceType | 'finance'
type MaterialItem = Omit<ReferenceOption, 'target_type'> & { target_type: ReferenceType; account?: string; appid?: number; installed?: boolean; cumulative_minutes?: number | null; last_played_at?: string | null; observed_at?: string }
type ImageItem = { id: string; name: string; url: string; size: number }
type Filter = { search: string; date: string; from: string; to: string; min: string; max: string; category: string; source: 'all' | 'manual' | 'ledger'; gameSource: 'steam' | 'collection'; account: string; scroll: number }
const emptyFilter = (): Filter => ({ search: '', date: '', from: '', to: '', min: '', max: '', category: '', source: 'all', gameSource: 'steam', account: '', scroll: 0 })
const props = withDefaults(defineProps<{ date: string; disabled?: boolean; editingType?: ReferenceType | null; active?: boolean }>(), { active: true })
const emit = defineEmits<{ insert: [items: MaterialChoice[]]; create: [initial: 'finance' | 'collection', kind?: string]; close: [] }>()
const categories: { id: Category; label: string }[] = [
  { id: 'collection', label: '物品' }, { id: 'game', label: '游戏' }, { id: 'image', label: '图片' },
  { id: 'finance', label: '账单' }, { id: 'project', label: '项目' }, { id: 'task', label: '任务' }, { id: 'manictime', label: '电脑前台' },
]
const categoryFor = (type?: ReferenceType | null): Category => type === 'steam' ? 'game' : type === 'manictime_app' ? 'manictime' : type === 'project' ? 'project' : type === 'task' ? 'task' : type === 'finance_manual_record' || type === 'finance_ledger_event' ? 'finance' : 'collection'
const category = ref<Category>(categoryFor(props.editingType))
const states = ref<Record<Category, Filter>>({ collection: emptyFilter(), game: emptyFilter(), image: emptyFilter(), finance: emptyFilter(), project: emptyFilter(), task: emptyFilter(), manictime: emptyFilter() })
states.value.game.gameSource = props.editingType === 'collection' ? 'collection' : 'steam'
states.value.finance.source = props.editingType === 'finance_manual_record' ? 'manual' : props.editingType === 'finance_ledger_event' ? 'ledger' : 'all'
// Daily materials should start alongside the date being written, while remaining easy to browse across dates.
if (validRouteDate(props.date)) { states.value.finance.date = props.date; states.value.manictime.date = props.date }
const filter = computed(() => states.value[category.value])
const items = ref<MaterialItem[]>([]), images = ref<ImageItem[]>([]), chosen = ref(new Map<string, MaterialChoice>())
const knownSteamAccounts = ref<string[]>([])
const preview = ref<{ item: MaterialItem; body: Record<string, unknown> | null } | null>(null), imagePreview = ref<ImageItem | null>(null)
const previewIndex = computed(() => imagePreview.value
  ? images.value.findIndex(item => item.id === imagePreview.value?.id)
  : preview.value ? items.value.findIndex(item => keyOf(item) === keyOf(preview.value!.item)) : -1)
const previewTotal = computed(() => imagePreview.value ? images.value.length : items.value.length)
function stepPreview(delta: -1 | 1) {
  const index = previewIndex.value + delta
  if (index < 0 || index >= previewTotal.value) return
  if (imagePreview.value) showImage(images.value[index]!, true)
  else void showPreview(items.value[index]!, true)
}
const busy = ref(false), error = ref(''), previewBusy = ref(false), previewError = ref(''), showCalendar = ref(false), showMoreFilters = ref(false)
const offset = ref(0), hasMore = ref(false), total = ref<number | null>(null), pageCount = ref<number | null>(null), page = ref(1), pageEntry = ref('1')
const scrollHost = ref<HTMLElement | null>(null)
const previewBackButton = ref<HTMLButtonElement | null>(null)
let previewReturnFocus: HTMLElement | null = null
let previewReturnKey: string | null = null
function focusPreviewBack() { void nextTick(() => previewBackButton.value?.focus()) }
const categoryBar = ref<HTMLElement | null>(null), categoryBarHeight = ref(72)
const cached = new Map<Category, { items: MaterialItem[]; images: ImageItem[]; offset: number; hasMore: boolean; total: number | null; pageCount: number | null; page: number }>()
let generation = 0, previewGeneration = 0, searchTimer: ReturnType<typeof setTimeout> | null = null, alive = true
let steamAccountsRequested = false
let categoryBarObserver: ResizeObserver | null = null, pendingPreviousScroll: number | null = null, restoringScroll = false, scrollRestoreGeneration = 0
const canCreate = computed(() => !props.editingType && (category.value === 'collection' || category.value === 'finance' || category.value === 'game' && filter.value.gameSource === 'collection'))
const pickedCount = computed(() => chosen.value.size)
const showSelectionDetails = ref(false)
const selectedChoices = computed(() => [...chosen.value.entries()].map(([key, choice]) => ({
  key,
  title: choice.kind === 'image' ? choice.name : choice.title,
  description: choice.kind === 'image' ? '图片' : '生活资料',
})))
const resultSummary = computed(() => {
  if (busy.value) return '正在读取…'
  if (error.value) return '读取失败'
  if (total.value !== null) return `共 ${total.value} 项`
  return `已加载 ${category.value === 'image' ? images.value.length : items.value.length} 项`
})
function removeSelected(key: string) {
  const updated = new Map(chosen.value)
  updated.delete(key)
  chosen.value = updated
  if (!updated.size) showSelectionDetails.value = false
}
function clearSelection() { chosen.value = new Map(); showSelectionDetails.value = false }
const isFinance = computed(() => category.value === 'finance')
const isDailyMaterial = computed(() => category.value === 'finance' || category.value === 'manictime')
const selectedDateLabel = computed(() => filter.value.date || (filter.value.from && filter.value.to ? `${filter.value.from} — ${filter.value.to}` : '') || '所有日期')
const steamAccounts = computed(() => [''].concat([...new Set(knownSteamAccounts.value)].sort((a,b)=>a.localeCompare(b,'zh-CN'))))
const rangeCalendar = computed(() => isFinance.value || category.value === 'manictime')
const dateLabel = computed(() => category.value === 'game' && filter.value.gameSource === 'steam' ? '快照日期' : category.value === 'finance' ? '交易日期' : category.value === 'manictime' ? '观测日期' : '记录日期')
const extraFilterSummary = computed(() => [filter.value.min ? `最低 ${formatAmount(Number(filter.value.min))}` : '', filter.value.max ? `最高 ${formatAmount(Number(filter.value.max))}` : '', filter.value.category ? `类别 ${filter.value.category}` : ''].filter(Boolean).join(' · '))
const financeGroups = computed(() => { const groups: { date: string; rows: MaterialItem[] }[] = []; for (const item of items.value) { const date = item.date || '未注明日期'; let group = groups.find(part => part.date === date); if (!group) { group = { date, rows: [] }; groups.push(group) } group.rows.push(item) } return groups })
const manicGroups = computed(() => { const groups: { date: string; rows: MaterialItem[] }[] = []; for (const item of items.value) { const date = item.date || '未注明日期'; let group = groups.find(part => part.date === date); if (!group) { group = { date, rows: [] }; groups.push(group) } group.rows.push(item) } return groups })
const sourceTitle = (item: MaterialItem) => ({ steam: 'Steam 游戏', collection: item.kind === 'game' ? '游戏藏品' : '物品', project: '项目', task: '任务', finance_manual_record: '手填账单', finance_ledger_event: '已整理账单', manictime_app: '电脑前台观测' }[item.target_type])
const dateBasisLabel = (basis?: string | null) => ({ created: '创建日', completed: '完成日', planned: '计划日', occurred: '发生日', event: '交易日', snapshot_observed: '快照日', observation_day: '观测日' }[basis || ''] || '')
const statusLabel = (value?: string) => ({ active: '进行中', todo: '待办', planned: '计划中', in_progress: '进行中', completed: '已完成', done: '已完成', archived: '已归档', cancelled: '已取消', paused: '已暂停' }[value || ''] || value || '状态未记录')
const formatAmount = (amount: number) => `¥${Number(amount).toFixed(2)}`
const formatDuration = (seconds?: number) => seconds == null ? '时长未记录' : seconds >= 3600 ? `${(seconds / 3600).toFixed(1)} 小时` : `${Math.round(seconds / 60)} 分钟`
function manicShare(item: MaterialItem) {
  const total = item.total_day_seconds || 0, seconds = item.seconds || 0
  return total > 0 ? Math.min(100, Math.max(0, seconds / total * 100)) : 0
}
const formatSize = (size: number) => size < 1024 * 1024 ? `${Math.max(1, Math.round(size / 1024))} KB` : `${(size / 1024 / 1024).toFixed(1)} MB`
function formatShanghaiTime(value: unknown) { if (typeof value !== 'string' || !value) return ''; const date = new Date(value); return Number.isNaN(date.getTime()) ? value : new Intl.DateTimeFormat('zh-CN', { timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false }).format(date) }
function keyOf(item: MaterialItem) { return `${item.target_type}:${item.id}` }
function setMaterialDay(value: string) {
  if (!validRouteDate(value)) return
  filter.value.date = value
  filter.value.from = ''
  filter.value.to = ''
  showCalendar.value = false
}
function shiftMaterialDay(delta: number) {
  const current = filter.value.date || filter.value.from || props.date
  if (validRouteDate(current)) setMaterialDay(addDays(current, delta))
}
function clearMaterialDate() {
  filter.value.date = ''
  filter.value.from = ''
  filter.value.to = ''
  showCalendar.value = false
}
async function loadSteamAccounts() {
  if (steamAccountsRequested) return
  steamAccountsRequested = true
  try {
    const response = await request<{ profiles?: { account?: string }[] }>('/steam/local/status')
    if (!alive) return
    const names = (response.profiles || []).map(profile => profile.account || '').filter(Boolean)
    knownSteamAccounts.value = [...new Set([...knownSteamAccounts.value, ...names])]
  } catch { /* Old snapshots can still be discovered through the reference options. */ }
}

function choiceOf(item: MaterialItem): MaterialChoice {
  const title = item.target_type === 'manictime_app' ? `${item.date || '日期未记录'} · ${item.title} 前台观测 ${formatDuration(item.seconds)}`
    : (item.target_type === 'finance_manual_record' || item.target_type === 'finance_ledger_event') && item.amount != null ? `${item.title} · ${formatAmount(item.amount)}` : item.title
  return { kind: 'reference', target: { type: item.target_type, id: item.id }, title }
}
function imageChoice(item: ImageItem): MaterialChoice { return { kind: 'image', id: item.id, url: item.url, name: item.name } }
function toggleChoice(item: MaterialItem) { const next = new Map(chosen.value), key = keyOf(item); next.has(key) ? next.delete(key) : next.set(key, choiceOf(item)); chosen.value = next }
function toggleImage(item: ImageItem) { const next = new Map(chosen.value), key = `image:${item.id}`; next.has(key) ? next.delete(key) : next.set(key, imageChoice(item)); chosen.value = next }
function insert(choice: MaterialChoice) {
  if (props.disabled) return
  emit('insert', [choice])
  const key = choice.kind === 'image' ? `image:${choice.id}` : `${choice.target.type}:${choice.target.id}`
  if (chosen.value.has(key)) removeSelected(key)
  if (preview.value || imagePreview.value) closePreview(false)
}
function insertChosen() {
  if (props.disabled || !chosen.value.size) return
  emit('insert', [...chosen.value.values()])
  clearSelection()
  if (preview.value || imagePreview.value) closePreview(false)
}
function dragStart(event: DragEvent, choice: MaterialChoice) { if (!event.dataTransfer || props.disabled) return; event.dataTransfer.effectAllowed = 'copy'; event.dataTransfer.setData('application/x-djlife-editor-material', JSON.stringify(choice)); event.dataTransfer.setData('text/plain', choice.kind === 'image' ? choice.name : choice.title) }
function dismissPreview() { previewGeneration++; preview.value = null; imagePreview.value = null; previewError.value = ''; previewBusy.value = false }
function closePreview(restoreFocus = true) {
  const savedScroll = filter.value.scroll
  const savedKey = previewReturnKey
  dismissPreview()
  void nextTick(() => {
    if (scrollHost.value) scrollHost.value.scrollTop = savedScroll
    if (restoreFocus) {
      const matching = savedKey
        ? Array.from(scrollHost.value?.querySelectorAll<HTMLButtonElement>('button[data-preview-key]') ?? []).find(button => button.dataset.previewKey === savedKey)
        : null
      const target = previewReturnFocus?.isConnected ? previewReturnFocus : matching
      target?.scrollIntoView({ block: 'nearest' })
      target?.focus({ preventScroll: true })
    }
    previewReturnFocus = null
    previewReturnKey = null
  })
}
async function showPreview(item: MaterialItem, adjacent = false) {
  if (!adjacent) {
    previewReturnFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null
    filter.value.scroll = scrollHost.value?.scrollTop || 0
  } else previewReturnFocus = null
  previewReturnKey = keyOf(item)
  const current = ++previewGeneration
  preview.value = { item, body: null }; imagePreview.value = null; previewError.value = ''; previewBusy.value = false
  if (!adjacent) focusPreviewBack()
  if (!item.available) return
  previewBusy.value = true
  try {
    const result = await resolveReferences([{ ref_id: crypto.randomUUID(), targets: [{ type: item.target_type, id: item.id }] }])
    const target = result[0]?.targets[0]
    if (!alive || current !== previewGeneration) return
    if (target?.available && target.item) preview.value = { item, body: target.item }
    else if (target) preview.value = { item: { ...item, available: false }, body: target.item || null }
  } catch (cause) { if (alive && current === previewGeneration) previewError.value = cause instanceof Error ? cause.message : '完整预览暂不可读。' }
  finally { if (alive && current === previewGeneration) previewBusy.value = false }
}
function showImage(item: ImageItem, adjacent = false) {
  if (!adjacent) {
    previewReturnFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null
    filter.value.scroll = scrollHost.value?.scrollTop || 0
  } else previewReturnFocus = null
  previewReturnKey = `image:${item.id}`
  imagePreview.value = item
  preview.value = null
  if (!adjacent) focusPreviewBack()
}
const detailText = computed(() => { const item = preview.value?.item, body = preview.value?.body; if (!item || !body || item.target_type === 'manictime_app') return ''; const value = item.target_type === 'collection' ? body.notes : item.target_type === 'project' ? body.description : body.note ?? body.notes; return typeof value === 'string' ? value : '' })
const detailRows = computed(() => {
  const item = preview.value?.item, body = preview.value?.body
  if (!item) return []
  const get = (key: string) => body?.[key] ?? item[key as keyof MaterialItem]
  if (item.target_type === 'steam') return [
    { label: 'Steam 账号', value: get('account') }, { label: 'App ID', value: get('appid') },
    { label: '快照时间（上海）', value: formatShanghaiTime(get('observed_at')) }, { label: '安装状态', value: get('installed') ? '已安装' : '未安装' },
    { label: '累计游玩', value: get('cumulative_minutes') == null ? '未提供' : `${(Number(get('cumulative_minutes')) / 60).toFixed(1)} 小时；不是当日时长` },
    { label: '上次游玩（上海）', value: formatShanghaiTime(get('last_played_at')) },
  ].filter(row => row.value != null && row.value !== '')
  if (item.target_type === 'manictime_app') return [
    { label: '观测日期', value: get('date') }, { label: '该软件前台观测', value: formatDuration(Number(get('seconds'))) },
    { label: '当天全部软件前台观测', value: formatDuration(Number(get('total_day_seconds'))) }, { label: '来源版本', value: get('source_version') },
    { label: '口径', value: '前台窗口观测，不代表注意力、人工活动或 Steam 游玩量' },
  ]
  return [
    { label: dateBasisLabel(String(get('date_basis') || '')) || '日期', value: get('date') ?? get('event_date') ?? get('occurred_on') ?? get('planned_date') },
    { label: '金额', value: get('amount') == null ? null : formatAmount(Number(get('amount'))) },
    { label: '类别', value: get('category') || get('kind') }, { label: '状态', value: get('status') ? statusLabel(String(get('status'))) : null },
    { label: '所属项目', value: get('project_title') }, { label: '商家 / 对象', value: get('merchant') },
    { label: '记录来源', value: get('source_label') }, { label: '原始来源', value: get('origin') }, { label: '平台', value: get('platform') }, { label: '批次', value: get('batch_id') },
  ].filter(row => row.value != null && row.value !== '')
})
function queryFor(type: BrowseType, requestedOffset: number) {
  const f = filter.value, query = new URLSearchParams({ type, q: f.search, offset: String(requestedOffset) })
  if (f.date) query.set('date', f.date)
  if (rangeCalendar.value) { if (f.from) query.set('from', f.from); if (f.to) query.set('to', f.to) }
  if (type === 'steam' && f.account) query.set('account', f.account)
  if (type === 'collection') query.set('kind', category.value === 'game' ? 'game' : 'non_game')
  if (isFinance.value) { if (f.min) query.set('min_amount', f.min); if (f.max) query.set('max_amount', f.max); if (f.category) query.set('category', f.category); if (f.source !== 'all') query.set('source', f.source) }
  return query
}
function typesForCategory(): BrowseType[] {
  if (category.value === 'finance') return ['finance']
  if (category.value === 'game') return [filter.value.gameSource === 'steam' ? 'steam' : 'collection']
  return [category.value === 'manictime' ? 'manictime_app' : category.value as ReferenceType]
}
async function load(reset = true, requestedOffset = 0) {
  if (busy.value && !reset) return
  const current = ++generation, requestedCategory = category.value
  if (reset) { items.value = []; images.value = []; hasMore.value = false; total.value = null; pageCount.value = null; offset.value = requestedOffset; page.value = Math.floor(requestedOffset / 25) + 1; pageEntry.value = String(page.value) }
  busy.value = true; error.value = ''
  try {
    if (requestedCategory === 'image') {
      const query = new URLSearchParams({ kind: 'image', q: filter.value.search, offset: String(offset.value) })
      const result = await request<{ items: ImageItem[]; offset: number; has_more: boolean; total?: number }>('/editor-assets?' + query)
      if (!alive || current !== generation) return
      images.value = [...images.value, ...result.items]; hasMore.value = result.has_more; total.value = result.total ?? null; offset.value += 25; page.value = Math.floor((offset.value - 1) / 25) + 1
      return
    }
    const results = await Promise.all(typesForCategory().map(async type => ({ type, ...await request<{ items: MaterialItem[]; offset: number; has_more: boolean; total?: number; page_count?: number }>('/editor-reference-options?' + queryFor(type, offset.value)) })))
    if (!alive || current !== generation) return
    const incoming = results.flatMap(result => result.items.map(item => ({ ...item, target_type: result.type === 'finance' ? item.target_type : result.type })))
    items.value = [...items.value, ...incoming]
    if (requestedCategory === 'game' && filter.value.gameSource === 'steam') {
      const accounts = incoming.map(item=>item.account||'').filter(Boolean)
      knownSteamAccounts.value = [...new Set([...knownSteamAccounts.value,...accounts])]
    }
    total.value = results.every(result => Number.isInteger(result.total) && Number(result.total) >= 0) ? results.reduce((sum, result) => sum + Number(result.total), 0) : null
    pageCount.value = results.every(result => Number.isInteger(result.page_count) && Number(result.page_count) >= 0) ? Math.max(0, ...results.map(result => Number(result.page_count))) : null
    hasMore.value = results.some(result => result.has_more)
    page.value = Math.floor(offset.value / 25) + 1; pageEntry.value = String(page.value); offset.value += 25
  } catch (cause) { if (alive && current === generation) error.value = cause instanceof Error ? cause.message : '素材暂不可读。' }
  finally { if (alive && current === generation) busy.value = false }
}
function scheduleLoad() { if (searchTimer) clearTimeout(searchTimer); searchTimer = setTimeout(() => void load(), 220) }
function jumpPage() { const requested = Number(pageEntry.value), count = pageCount.value; if (count == null || !Number.isInteger(requested) || requested < 1 || requested > count) { pageEntry.value = String(page.value); return } if (scrollHost.value) scrollHost.value.scrollTop = 0; filter.value.scroll = 0; void load(true, (requested - 1) * 25) }
function onScroll() { if (!props.active || !scrollHost.value || preview.value || imagePreview.value || restoringScroll) return; filter.value.scroll = scrollHost.value.scrollTop; const host = scrollHost.value; if (hasMore.value && !busy.value && host.scrollTop + host.clientHeight >= host.scrollHeight - 160) void load(false) }
function selectCategory(next: Category) { if (next === category.value) return; pendingPreviousScroll = preview.value || imagePreview.value ? filter.value.scroll : scrollHost.value?.scrollTop ?? 0; category.value = next; if (next === 'game' && states.value.game.gameSource === 'steam') void loadSteamAccounts() }
function keepSelectedCategoryVisible() {
  const bar = categoryBar.value
  const tab = bar?.querySelector<HTMLButtonElement>('button[aria-selected="true"]')
  if (!bar || !tab) return
  const begin = tab.offsetLeft
  const end = begin + tab.offsetWidth
  const left = bar.scrollLeft
  const right = left + bar.clientWidth
  if (begin < left || end > right) {
    bar.scrollTo({ left: Math.max(0, begin - (bar.clientWidth - tab.offsetWidth) / 2), behavior: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth' })
  }
}
function categoryKeydown(event: KeyboardEvent) {
  if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return
  const available = categories.filter(tab => !props.editingType || categoryFor(props.editingType) === tab.id || (props.editingType === 'collection' && tab.id === 'game'))
  const current = available.findIndex(tab => tab.id === category.value)
  const next = event.key === 'Home' ? 0 : event.key === 'End' ? available.length - 1 : event.key === 'ArrowRight' ? (current + 1) % available.length : (current + available.length - 1) % available.length
  const target = available[next]
  if (!target) return
  event.preventDefault()
  selectCategory(target.id)
  void nextTick(() => categoryBar.value?.querySelector<HTMLButtonElement>(`button[data-category="${target.id}"]`)?.focus())
}
function applyCalendar(value: { date: string; from: string; to: string }) { filter.value.date = value.date; filter.value.from = value.from; filter.value.to = value.to; if (!rangeCalendar.value || value.to) showCalendar.value = false }
function clearExtraFilters() { filter.value.min = ''; filter.value.max = ''; filter.value.category = ''; showMoreFilters.value = false }
watch(category, async (next, previous) => {
  restoringScroll = true
  const restoreGeneration = ++scrollRestoreGeneration
  if (searchTimer) clearTimeout(searchTimer)
  states.value[previous].scroll = pendingPreviousScroll ?? (preview.value || imagePreview.value ? states.value[previous].scroll : scrollHost.value?.scrollTop ?? 0)
  pendingPreviousScroll = null
  cached.set(previous, { items: items.value, images: images.value, offset: offset.value, hasMore: hasMore.value, total: total.value, pageCount: pageCount.value, page: page.value })
  dismissPreview(); showCalendar.value = false
  const saved = cached.get(next)
  if (saved) { generation++; items.value = saved.items; images.value = saved.images; offset.value = saved.offset; hasMore.value = saved.hasMore; total.value = saved.total; pageCount.value = saved.pageCount; page.value = saved.page; pageEntry.value = String(saved.page); busy.value = false; error.value = '' }
  else void load()
  await nextTick(); if (scrollHost.value) scrollHost.value.scrollTop = states.value[next].scroll
  keepSelectedCategoryVisible()
  requestAnimationFrame(() => { if (restoreGeneration === scrollRestoreGeneration) restoringScroll = false })
})
for (const tab of categories) watch(() => { const f = states.value[tab.id]; return [f.search, f.date, f.from, f.to, f.min, f.max, f.category, f.source, f.gameSource, f.account] }, () => { cached.delete(tab.id); states.value[tab.id].scroll = 0; if (category.value === tab.id) { if (scrollHost.value) scrollHost.value.scrollTop = 0; scheduleLoad() } })
watch(() => props.active, async active => {
  if (!active) { if (!preview.value && !imagePreview.value) filter.value.scroll = scrollHost.value?.scrollTop ?? filter.value.scroll; return }
  restoringScroll = true
  const restoreGeneration = ++scrollRestoreGeneration
  await nextTick()
  if (scrollHost.value) scrollHost.value.scrollTop = filter.value.scroll
  requestAnimationFrame(() => { if (restoreGeneration === scrollRestoreGeneration) restoringScroll = false })
})
watch(() => states.value.game.gameSource, value => { if (value === 'steam' && category.value === 'game') void loadSteamAccounts() })
watch(() => props.editingType, type => { clearSelection(); category.value = categoryFor(type); states.value.game.gameSource = type === 'collection' ? 'collection' : 'steam'; states.value.finance.source = type === 'finance_manual_record' ? 'manual' : type === 'finance_ledger_event' ? 'ledger' : 'all'; cached.clear(); void load() })
watch(() => props.date, (next, previous) => {
  if (!validRouteDate(next)) return
  for (const id of ['finance','manictime'] as const) {
    const f = states.value[id]
    if (f.date === previous && !f.from && !f.to) f.date = next
  }
})
onMounted(() => { void nextTick(keepSelectedCategoryVisible); if (category.value === 'game' && states.value.game.gameSource === 'steam') void loadSteamAccounts(); scrollHost.value = document.querySelector<HTMLElement>('#editor-inspector'); scrollHost.value?.addEventListener('scroll', onScroll, { passive: true }); if (categoryBar.value) { if (categoryBar.value.offsetHeight > 0) categoryBarHeight.value = categoryBar.value.offsetHeight; categoryBarObserver = new ResizeObserver(entries => { const height = entries[0]?.target instanceof HTMLElement ? entries[0].target.offsetHeight : 0; if (height > 0) categoryBarHeight.value = height }); categoryBarObserver.observe(categoryBar.value) } void load() })
onBeforeUnmount(() => { alive = false; generation++; previewGeneration++; if (searchTimer) clearTimeout(searchTimer); scrollHost.value?.removeEventListener('scroll', onScroll); categoryBarObserver?.disconnect() })
</script>

<template>
  <section class="material-library" aria-label="插入内容" :style="{'--material-category-height': categoryBarHeight + 'px'}">
    <div v-show="!preview && !imagePreview" ref="categoryBar" class="material-categories" role="tablist" aria-label="素材类别" @keydown="categoryKeydown"><button v-for="tab in categories" :key="tab.id" :data-category="tab.id" type="button" role="tab" :aria-selected="category===tab.id" :tabindex="category===tab.id?0:-1" :class="{active:category===tab.id}" :disabled="!!editingType && categoryFor(editingType)!==tab.id && !(editingType==='collection' && tab.id==='game')" @click="selectCategory(tab.id)">{{ tab.label }}</button></div>
    <template v-if="!preview && !imagePreview">
      <div class="tools">
        <label class="search">搜索<input v-model="filter.search" type="search" :placeholder="isFinance?'商家、对象或备注':category==='manictime'?'搜索软件名称':'搜索名称或说明'" /></label>
        <div v-if="category==='game'" class="pills"><button v-for="source in [{id:'steam',label:'Steam'},{id:'collection',label:'游戏藏品'}]" :key="source.id" type="button" :aria-pressed="filter.gameSource===source.id" :class="{active:filter.gameSource===source.id}" :disabled="!!editingType" @click="filter.gameSource=source.id as Filter['gameSource']">{{ source.label }}</button></div>
        <div v-if="category==='game' && filter.gameSource==='steam'" class="pills" aria-label="Steam 账号"><button v-for="account in steamAccounts" :key="account" type="button" :aria-pressed="filter.account===account" :class="{active:filter.account===account}" @click="filter.account=account">{{ account || '全部账号' }}</button></div>
        <div v-if="category==='finance'" class="pills" aria-label="账单来源"><button v-for="source in [{id:'all',label:'全部'},{id:'manual',label:'手填'},{id:'ledger',label:'已整理'}]" :key="source.id" type="button" :aria-pressed="filter.source===source.id" :class="{active:filter.source===source.id}" :disabled="!!editingType" @click="filter.source=source.id as Filter['source']">{{ source.label }}</button></div>
        <div v-if="isDailyMaterial && !editingType" class="context-date" aria-label="按日期浏览生活素材">
          <div class="context-date-title"><strong>{{ selectedDateLabel }}</strong><span>{{ category==='finance'?'当天账单':'当天电脑活动' }}</span></div>
          <div class="context-date-actions">
            <button type="button" title="前一天" aria-label="查看前一天的素材" @click="shiftMaterialDay(-1)">‹</button>
            <button type="button" :disabled="!validRouteDate(date)" @click="setMaterialDay(date)">写作当天</button>
            <button type="button" title="后一天" aria-label="查看后一天的素材" @click="shiftMaterialDay(1)">›</button>
            <button type="button" :class="{active:!filter.date&&!filter.from&&!filter.to}" @click="clearMaterialDate">全部日期</button>
          </div>
        </div>
        <div v-if="category!=='image'" class="date-control"><button type="button" :aria-expanded="showCalendar" @click="showCalendar=!showCalendar">{{ filter.date || filter.from ? `${dateLabel}：${filter.date || filter.from}${filter.to && filter.to !== filter.from ? ` 至 ${filter.to}` : ''}` : `筛选${dateLabel}` }} <span>{{ showCalendar?'收起':'选择' }}</span></button><button v-if="filter.date || filter.from" type="button" @click="applyCalendar({date:'',from:'',to:''})">清除</button></div>
        <MaterialCalendar v-if="showCalendar && category!=='image'" :date="filter.date" :from="filter.from" :to="filter.to" :record-date="date" :range="rangeCalendar" @change="applyCalendar" />
        <div v-if="category==='finance'" class="extra-filter-control"><button type="button" :aria-expanded="showMoreFilters" aria-controls="material-extra-filters" @click="showMoreFilters=!showMoreFilters">{{ showMoreFilters?'收起更多筛选':'更多筛选' }}</button><span v-if="extraFilterSummary">{{ extraFilterSummary }}</span><button v-if="extraFilterSummary" type="button" @click="clearExtraFilters">清除</button></div>
        <div v-if="category==='finance' && showMoreFilters" id="material-extra-filters" class="finance-fields"><label>最低金额<input v-model="filter.min" type="number" min="0" step="0.01" inputmode="decimal" placeholder="不限" /></label><label>最高金额<input v-model="filter.max" type="number" min="0" step="0.01" inputmode="decimal" placeholder="不限" /></label><label class="category-field">类别<input v-model="filter.category" type="search" placeholder="输入类别" /></label></div>
        <div class="list-heading"><strong>{{ categories.find(tab=>tab.id===category)?.label }}</strong><span class="material-result-count" role="status">{{resultSummary}}</span><button v-if="canCreate" type="button" :disabled="disabled" @click="emit('create',category==='finance'?'finance':'collection',category==='game'?'game':undefined)">{{ category==='finance'?'新建账单':category==='game'?'新建游戏':'新建物品' }}</button></div>
      </div>
      <p v-if="error" class="message error" role="alert">{{ error }} <button type="button" @click="load()">重试</button></p>
      <p v-if="busy" class="message" role="status">正在读取素材…</p>
      <p v-if="!busy && !error && (category==='image' ? !images.length : !items.length)" class="message">{{ category==='image'?'尚无已关联的图片。':'没有符合条件的已登记资料。' }} <button v-if="isDailyMaterial&&(filter.date||filter.from||filter.to)" type="button" @click="clearMaterialDate">查看全部日期</button></p>
      <div v-if="category==='finance' && pageCount != null" class="pager finance-pager"><span>{{ pageCount ? `第 ${page} / ${pageCount} 页 · 共 ${total} 条` : '共 0 条' }}</span><label v-if="pageCount">跳至第 <input v-model="pageEntry" type="number" min="1" :max="pageCount" @keydown.enter="jumpPage" /> 页</label><button v-if="pageCount" type="button" @click="jumpPage">跳转</button></div>
      <div v-if="category==='image'" class="visual-grid image-grid" aria-label="图片素材"><article v-for="item in images" :key="item.id" :class="{selected:chosen.has('image:'+item.id)}" draggable="true" @dragstart="dragStart($event,imageChoice(item))"><button type="button" class="visual-main" :data-preview-key="`image:${item.id}`" @click="showImage(item)"><img :src="item.url" :alt="item.name" loading="lazy" /><strong>{{ item.name }}</strong></button><div class="item-actions"><button type="button" class="pick-button" :aria-pressed="chosen.has('image:'+item.id)" :disabled="disabled" @click="toggleImage(item)">{{chosen.has('image:'+item.id)?'已选中':'加入多选'}}</button><button type="button" :disabled="disabled" @click="insert(imageChoice(item))">插入正文</button></div></article></div>
      <div v-else-if="category==='collection' || category==='game'" class="visual-grid" aria-label="物品与游戏素材"><article v-for="item in items" :key="keyOf(item)" :class="{unavailable:!item.available,selected:chosen.has(keyOf(item))}" :draggable="item.available && !disabled" @dragstart="dragStart($event,choiceOf(item))"><button type="button" class="visual-main" :data-preview-key="keyOf(item)" @click="showPreview(item)"><img v-if="item.image_url" :src="item.image_url" :alt="item.title" loading="lazy" /><div v-else class="no-cover"><span>{{ sourceTitle(item) }}</span></div><strong>{{ item.title }}</strong><small v-if="item.target_type==='steam'">{{ item.account }} · {{ item.installed?'已安装':'未安装' }} · {{ item.cumulative_minutes==null?'累计时长未知':`${(item.cumulative_minutes/60).toFixed(1)} 小时累计` }}</small><small v-else>{{ item.date || '日期未记录' }} · {{ dateBasisLabel(item.date_basis) }}</small></button><div class="item-actions"><button type="button" class="pick-button" :aria-pressed="chosen.has(keyOf(item))" :disabled="disabled||!item.available" @click="toggleChoice(item)">{{chosen.has(keyOf(item))?'已选中':'加入多选'}}</button><button type="button" :disabled="disabled||!item.available" @click="insert(choiceOf(item))">插入正文</button></div></article></div>
      <div v-else-if="category==='finance'" class="finance-list" aria-label="账单流水"><section v-for="group in financeGroups" :key="group.date" class="finance-day"><h3>{{ group.date }} <span>{{ group.rows.length }} 条{{ pageCount != null && pageCount>1?'（已加载）':'' }}</span></h3><article v-for="item in group.rows" :key="keyOf(item)" :draggable="item.available && !disabled" @dragstart="dragStart($event,choiceOf(item))"><label class="row-pick"><input type="checkbox" :checked="chosen.has(keyOf(item))" :disabled="disabled||!item.available" :aria-label="'选择 '+item.title" @change="toggleChoice(item)" /></label><button type="button" class="row-main" :data-preview-key="keyOf(item)" @click="showPreview(item)"><strong>{{ item.merchant || item.title }}</strong><span>{{ item.category || '未分类' }} · {{ item.origin || item.source_label || '来源未记录' }}<template v-if="item.platform"> · {{ item.platform }}</template></span></button><strong class="amount">{{ item.amount == null ? '金额未记录' : formatAmount(item.amount) }}</strong><button type="button" class="row-insert" :disabled="disabled||!item.available" @click="insert(choiceOf(item))">插入</button></article></section></div>
      <div v-else-if="category==='manictime'" class="record-list" aria-label="按日排列的电脑前台观测"><section v-for="group in manicGroups" :key="group.date" class="record-day"><h3>{{ group.date }} <span>{{ group.rows.length }} 个软件{{ pageCount != null && pageCount>1?'（已加载）':'' }}</span></h3><article v-for="item in group.rows" :key="keyOf(item)" :draggable="item.available && !disabled" @dragstart="dragStart($event,choiceOf(item))"><label class="row-pick"><input type="checkbox" :checked="chosen.has(keyOf(item))" :disabled="disabled||!item.available" :aria-label="'选择 '+item.title" @change="toggleChoice(item)" /></label><button type="button" class="row-main" :data-preview-key="keyOf(item)" @click="showPreview(item)"><strong>{{ item.title }}</strong><span>前台观测 {{ formatDuration(item.seconds) }} · 当天全部 {{ formatDuration(item.total_day_seconds) }}</span><span v-if="manicShare(item)>0" class="usage-track" :aria-label="`占当日记录的前台总时长 ${manicShare(item).toFixed(0)}%`"><span :style="{width:manicShare(item)+'%'}"></span></span></button><button type="button" class="row-insert" :disabled="disabled||!item.available" @click="insert(choiceOf(item))">插入</button></article></section><p v-if="items.length" class="message">前台观测不代表注意力、人工活动或 Steam 游玩量。</p></div>
      <div v-else class="record-list" aria-label="项目与任务"><article v-for="item in items" :key="keyOf(item)" :draggable="item.available && !disabled" @dragstart="dragStart($event,choiceOf(item))"><label class="row-pick"><input type="checkbox" :checked="chosen.has(keyOf(item))" :disabled="disabled||!item.available" :aria-label="'选择 '+item.title" @change="toggleChoice(item)" /></label><button type="button" class="row-main" :data-preview-key="keyOf(item)" @click="showPreview(item)"><strong>{{ item.title }}</strong><span>{{ statusLabel(item.status) }}<template v-if="item.project_title"> · {{ item.project_title }}</template><template v-if="item.date"> · {{ item.date }} {{ dateBasisLabel(item.date_basis) }}</template></span><span v-if="item.summary" class="summary">{{ item.summary }}</span></button><button type="button" class="row-insert" :disabled="disabled||!item.available" @click="insert(choiceOf(item))">插入</button></article></div>
      <div v-if="category!=='finance' && category!=='image' && pageCount != null && pageCount>1" class="pager"><span>第 {{ page }} / {{ pageCount }} 页 · 共 {{ total }} 条</span></div>
      <div v-else-if="category!=='finance' && category!=='image' && pageCount == null && items.length" class="pager"><span>已加载 {{ items.length }} 条{{ hasMore?'，滚动到底继续读取':'' }}</span></div>
      <button v-if="hasMore" type="button" class="more" :disabled="busy" @click="load(false)">{{ busy?'读取中…':'加载下一页' }}</button>
    </template>
    <section v-else class="preview" aria-label="素材预览" @keydown.esc.stop.prevent="closePreview()">
      <header class="preview-top"><button ref="previewBackButton" type="button" @click="closePreview()">← 返回素材</button><span>{{ imagePreview?'图片':sourceTitle(preview!.item) }}</span></header>
      <nav v-if="previewTotal>1" class="preview-navigation" aria-label="预览相邻素材">
        <button type="button" :disabled="previewIndex<=0" @click="stepPreview(-1)">‹ 上一项</button>
        <span>{{previewIndex+1}} / {{previewTotal}}</span>
        <button type="button" :disabled="previewIndex>=previewTotal-1" @click="stepPreview(1)">下一项 ›</button>
      </nav><template v-if="imagePreview"><img class="preview-image" :src="imagePreview.url" :alt="imagePreview.name" /><h3>{{ imagePreview.name }}</h3><p class="message">{{ formatSize(imagePreview.size) }} · 已关联图片</p><div class="preview-actions"><button type="button" class="preview-pick" :aria-pressed="chosen.has('image:'+imagePreview.id)" :disabled="disabled" @click="toggleImage(imagePreview)">{{chosen.has('image:'+imagePreview.id)?'✓ 已加入多选':'加入多选'}}</button><button type="button" class="primary" :disabled="disabled" @click="insert(imageChoice(imagePreview))">插入正文</button></div></template><template v-else-if="preview"><img v-if="preview.item.image_url" class="preview-image" :src="preview.item.image_url" :alt="preview.item.title" /><h3>{{ preview.item.title }}</h3><dl><template v-for="row in detailRows" :key="row.label"><dt>{{ row.label }}</dt><dd>{{ row.value }}</dd></template></dl><p v-if="previewBusy" class="message" role="status">正在读取完整记录…</p><p v-if="previewError" class="message error" role="alert">{{ previewError }} <button type="button" @click="showPreview(preview!.item)">重试</button></p><MarkdownReader v-if="detailText" class="full-text" :source="detailText" :show-source="false" /><p v-else-if="!previewBusy && !previewError && preview.item.target_type!=='manictime_app'" class="message">这条记录没有更多文字说明。</p><p v-if="!preview.item.available" class="message error">原记录当前不可用，无法插入。</p><div class="preview-actions"><button type="button" class="preview-pick" :aria-pressed="chosen.has(keyOf(preview.item))" :disabled="disabled||!preview.item.available" @click="toggleChoice(preview.item)">{{chosen.has(keyOf(preview.item))?'✓ 已加入多选':'加入多选'}}</button><button type="button" class="primary" :disabled="disabled||!preview.item.available" @click="insert(choiceOf(preview.item))">插入正文</button></div></template></section>
    <Transition name="material-selection">
      <footer v-if="pickedCount" class="selection" aria-label="已选生活素材">
        <div class="selection-summary">
          <strong>已选 {{ pickedCount }} 项资料</strong>
          <button type="button" class="selection-detail-toggle" :aria-expanded="showSelectionDetails" aria-controls="material-selection-list" @click="showSelectionDetails=!showSelectionDetails">{{showSelectionDetails?'收起清单':'核对清单'}} <span aria-hidden="true">{{showSelectionDetails?'⌃':'⌄'}}</span></button>
        </div>
        <Transition name="material-selection-details">
          <div v-show="showSelectionDetails" id="material-selection-list" class="selection-items" role="list">
            <div v-for="choice in selectedChoices" :key="choice.key" class="selection-item" role="listitem">
              <span class="selection-type">{{choice.description}}</span>
              <span class="selection-item-name" :title="choice.title">{{choice.title}}</span>
              <button type="button" :aria-label="`移除${choice.title}`" @click="removeSelected(choice.key)">移除</button>
            </div>
          </div>
        </Transition>
        <div class="selection-actions">
          <button type="button" class="selection-insert" :disabled="disabled" @click="insertChosen">插入 {{pickedCount}} 项到正文</button>
          <button type="button" class="selection-clear" @click="clearSelection">清空</button>
        </div>
      </footer>
    </Transition>
  </section>
</template>

<style scoped>
.material-library{display:grid;gap:var(--space-3);min-width:0;container-type:inline-size}.material-categories{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:var(--space-1)}button{font:inherit;cursor:pointer}button:disabled{opacity:.48;cursor:default}.material-categories button,.pills button,.date-control button,.list-heading button,.item-actions button,.row-insert,.pager button,.more,.preview header button,.selection button{min-height:30px;padding:4px 7px;border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface);color:var(--ink-2);font-size:var(--text-xs)}.material-categories button.active,.pills button.active{border-color:var(--accent-line);background:var(--accent-soft);color:var(--accent)}.tools{display:grid;gap:var(--space-2)}.search,.finance-fields label{display:grid;gap:3px;color:var(--ink-3);font-size:var(--text-xs)}.search input,.finance-fields input,.pager input{box-sizing:border-box;min-width:0;width:100%;min-height:32px;padding:5px 7px;border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface);color:var(--ink);font:inherit;font-size:var(--text-sm)}.pills,.date-control{display:flex;flex-wrap:wrap;gap:var(--space-1)}.pills button{min-height:27px}.date-control button span{color:var(--ink-3)}.finance-fields{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:var(--space-2)}.finance-fields .category-field{grid-column:1/-1}.list-heading{display:flex;align-items:center;justify-content:space-between;gap:var(--space-2);padding-top:var(--space-1);border-top:1px solid var(--line-soft)}.list-heading strong{font-size:var(--text-sm)}.list-heading button,.item-actions button,.row-insert,.pager button,.preview header button,.selection button{color:var(--accent)}.message{margin:0;color:var(--ink-3);font-size:var(--text-xs);line-height:1.5}.message.error{color:var(--danger)}.message button{border:0;background:transparent;color:var(--accent);font:inherit}.visual-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(min(100%,140px),1fr));gap:var(--space-2)}.visual-grid article{display:grid;align-content:start;min-width:0;overflow:hidden;border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface)}.visual-grid article.unavailable{opacity:.6}.visual-main{display:grid;align-content:start;gap:var(--space-1);width:100%;min-width:0;padding:0;border:0;background:transparent;color:var(--ink);text-align:left}.visual-main img,.no-cover{width:100%;height:108px;object-fit:cover;background:var(--surface-2)}.image-grid .visual-main img{height:112px;object-fit:contain}.no-cover{display:grid;place-items:center;color:var(--ink-3);font-size:var(--text-xs)}.visual-main strong,.visual-main small{padding-inline:var(--space-2);overflow-wrap:anywhere}.visual-main strong{font-size:var(--text-sm);line-height:1.3}.visual-main small{color:var(--ink-3);font-size:var(--text-xs);line-height:1.35}.item-actions{display:flex;align-items:center;justify-content:space-between;gap:var(--space-1);margin-top:auto;padding:var(--space-2)}.item-actions label{display:flex;align-items:center;gap:var(--space-1);font-size:var(--text-xs);color:var(--ink-3)}.finance-list,.record-list{display:grid;gap:var(--space-2)}.finance-day{display:grid;gap:0}.finance-day h3{display:flex;justify-content:space-between;margin:0;padding:var(--space-2) 0;border-bottom:1px solid var(--line);font-size:var(--text-sm)}.finance-day h3 span{color:var(--ink-3);font-size:var(--text-xs);font-weight:400}.finance-day article,.record-list article{display:grid;grid-template-columns:auto minmax(0,1fr) auto auto;align-items:center;gap:var(--space-2);padding:var(--space-2) 0;border-bottom:1px solid var(--line-soft)}.record-list article{grid-template-columns:auto minmax(0,1fr) auto}.row-pick input{width:16px;height:16px}.row-main{display:grid;gap:2px;min-width:0;padding:0;border:0;background:transparent;color:var(--ink);text-align:left}.row-main strong{font-size:var(--text-sm);overflow-wrap:anywhere}.row-main span{color:var(--ink-3);font-size:var(--text-xs);line-height:1.35}.row-main .summary{display:-webkit-box;-webkit-box-orient:vertical;-webkit-line-clamp:2;overflow:hidden}.amount{font-size:var(--text-sm);font-variant-numeric:tabular-nums;white-space:nowrap}.row-insert{white-space:nowrap}.pager{display:flex;align-items:center;flex-wrap:wrap;gap:var(--space-2);color:var(--ink-3);font-size:var(--text-xs)}.pager label{display:flex;align-items:center;gap:var(--space-1)}.pager input{width:52px;min-height:28px}.more{justify-self:start}.preview{display:grid;gap:var(--space-3);min-width:0}.preview header{display:flex;align-items:center;justify-content:space-between;gap:var(--space-2);color:var(--ink-3);font-size:var(--text-xs)}.preview h3{margin:0;font-size:var(--text-lg);overflow-wrap:anywhere}.preview-image{width:100%;max-height:260px;object-fit:contain;background:var(--surface-2);border-radius:var(--radius-sm)}.preview dl{display:grid;grid-template-columns:auto minmax(0,1fr);gap:var(--space-1) var(--space-3);margin:0;font-size:var(--text-xs);line-height:1.45}.preview dt{color:var(--ink-3)}.preview dd{margin:0;overflow-wrap:anywhere}.full-text{max-height:38vh;overflow:auto;padding:var(--space-3);border-block:1px solid var(--line-soft);font-size:var(--text-sm)}.primary{justify-self:start;min-height:34px;padding:5px var(--space-4);border:1px solid var(--accent);border-radius:var(--radius-sm);background:var(--accent);color:var(--on-accent);font-size:var(--text-sm)}.selection{position:sticky;bottom:0;display:flex;align-items:center;flex-wrap:wrap;gap:var(--space-2);padding:var(--space-2);border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface);font-size:var(--text-xs)}.selection span{margin-right:auto}button:focus-visible,input:focus-visible{outline:2px solid var(--accent);outline-offset:2px}@container (max-width:380px){.finance-day article{grid-template-columns:auto minmax(0,1fr) auto}.finance-day .amount{grid-column:2;justify-self:start}.finance-day .row-insert{grid-column:3;grid-row:1/3}.visual-grid{grid-template-columns:repeat(auto-fill,minmax(min(100%,120px),1fr))}}
.record-day{display:grid;gap:0}.record-day h3{display:flex;justify-content:space-between;margin:0;padding:var(--space-2) 0;border-bottom:1px solid var(--line);font-size:var(--text-sm)}.record-day h3 span{color:var(--ink-3);font-size:var(--text-xs);font-weight:400}
.visual-main,.row-main{justify-content:stretch;justify-items:start;align-items:stretch;width:100%;box-sizing:border-box;text-align:left}.visual-main img,.visual-main .no-cover{justify-self:stretch}.visual-main strong,.visual-main small{justify-self:start;text-align:left}.row-main{align-content:center}.row-main strong,.row-main span{justify-self:start;text-align:left}.finance-day .amount{justify-self:end;min-width:86px;text-align:right}.extra-filter-control{display:flex;align-items:center;flex-wrap:wrap;gap:var(--space-1);color:var(--ink-3);font-size:var(--text-xs)}.extra-filter-control button{min-height:28px;padding:4px 7px;border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface);color:var(--accent);font-size:var(--text-xs)}.extra-filter-control span{min-width:0;overflow-wrap:anywhere}.finance-fields{padding:var(--space-2);border:1px solid var(--line-soft);border-radius:var(--radius-sm);background:var(--surface-2)}.finance-pager{position:sticky;top:0;z-index:2;padding:var(--space-2) 0;border-block:1px solid var(--line-soft);background:var(--surface)}
.context-date{display:grid;gap:8px;padding:11px 12px;border:1px solid var(--accent-line);border-radius:var(--radius-md);background:var(--accent-soft)}
.context-date-title{display:flex;justify-content:space-between;align-items:baseline;gap:8px;flex-wrap:wrap}
.context-date-title strong{font-size:var(--text-sm);color:var(--accent-ink);font-variant-numeric:tabular-nums}
.context-date-title span{font-size:var(--text-xs);color:var(--ink-3)}
.context-date-actions{display:flex;align-items:center;flex-wrap:wrap;gap:5px}
.context-date-actions button{min-height:30px;padding:4px 9px;border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface);color:var(--ink-2);font-size:var(--text-xs)}
.context-date-actions button:hover:not(:disabled),.context-date-actions button.active{border-color:var(--accent-line);color:var(--accent-ink);background:var(--surface)}
.context-date-actions button:first-child,.context-date-actions button:nth-child(3){font-size:var(--text-lg);line-height:1}
.visual-grid article{transition:border-color .16s var(--ease),box-shadow .16s var(--ease)}
.visual-grid article:hover,.visual-grid article:focus-within{border-color:var(--accent-line);box-shadow:var(--shadow-sm)}
.visual-grid article.selected{border-color:var(--accent);background:var(--accent-soft)}
.item-actions .pick-button{border-color:transparent;background:transparent;color:var(--ink-3);font-weight:550}
.item-actions .pick-button[aria-pressed="true"]{border-color:var(--accent-line);background:var(--accent-soft);color:var(--accent-ink)}
.usage-track{display:block;width:100%;height:5px;margin-top:5px;border-radius:var(--radius-pill);background:var(--surface-4);overflow:hidden}
.usage-track>span{display:block;height:100%;border-radius:inherit;background:var(--accent);min-width:2px}
.visual-main{min-height:100%;cursor:zoom-in}
.visual-main:focus-visible,.row-main:focus-visible{outline:2px solid var(--accent);outline-offset:-2px}
.item-actions{border-top:1px solid var(--line-soft)}
.item-actions button:hover,.row-insert:hover{background:var(--accent-soft)}
.material-categories{position:sticky;top:0;z-index:4;align-self:start;padding-block:var(--space-1);background:var(--surface)}.finance-pager{top:calc(var(--material-category-height) + var(--space-1));z-index:3}

/* Linen materials: browse quietly, review the exact selected objects, then insert. */
.material-categories {
  gap: 5px;
  padding: 7px 0 10px;
  border-bottom: 1px solid var(--line-soft);
}
.material-categories button {
  min-height: 38px;
  border-color: transparent;
  border-radius: var(--radius-md);
  background: transparent;
  color: var(--ink-3);
  transition: background-color var(--motion-control) var(--motion-ease),
              color var(--motion-control) var(--motion-ease),
              transform var(--motion-fast) ease;
}
.material-categories button.active {
  border-color: var(--signal-line);
  background: var(--signal-soft);
  color: var(--signal-ink);
  font-weight: 650;
}
.material-categories button:active { transform: scale(.975); }
.tools { gap: var(--space-3); }
.search { font-size: var(--text-sm); font-weight: 600; color: var(--ink-2); }
.search input {
  min-height: 42px;
  margin-top: 5px;
  padding: 8px var(--space-3);
  border-radius: var(--radius-md);
  background: var(--surface);
  box-shadow: var(--shadow-material-input);
  transition: border-color var(--motion-control) var(--motion-ease), box-shadow var(--motion-control) var(--motion-ease);
}
.search input:focus { border-color: var(--accent); box-shadow: var(--ring); outline: none; }
.list-heading { gap: var(--space-2); flex-wrap: wrap; padding-top: var(--space-2); }
.list-heading strong { font-size: var(--text-md); letter-spacing: -.02em; }
.material-result-count { margin-right: auto; color: var(--ink-3); font-size: var(--text-xs); font-variant-numeric: tabular-nums; }
.visual-grid { gap: var(--space-3); }
.visual-grid article { border-radius: var(--radius-md); transition: border-color var(--motion-control) var(--motion-ease), box-shadow var(--motion-panel) var(--motion-ease), transform var(--motion-panel) var(--motion-ease); }
@media (hover:hover) and (pointer:fine) {
  .visual-grid article:hover { transform: translateY(-2px); box-shadow: var(--shadow-editorial); }
}
.visual-grid article.selected { border-color: var(--signal-line); background: var(--signal-soft); }
.visual-grid article.selected .item-actions { border-top-color: var(--signal-line); }
.item-actions .pick-button[aria-pressed="true"] { border-color: var(--signal-line); background: var(--signal-soft); color: var(--signal-ink); }
.preview { gap: var(--space-4); }
.preview header { padding-bottom: var(--space-3); border-bottom: 1px solid var(--line-soft); }
.preview-image { border-radius: var(--radius-md); }
.selection {
  z-index: 5;
  display: grid;
  gap: var(--space-3);
  padding: var(--space-3);
  border: 1px solid var(--signal-line);
  border-radius: var(--radius-lg);
  background: color-mix(in srgb, var(--brand-paper) 96%, transparent);
  box-shadow: var(--shadow-material-drawer);
  -webkit-backdrop-filter: saturate(1.08) blur(16px);
  backdrop-filter: saturate(1.08) blur(16px);
}
.selection-summary { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: var(--space-2); }
.selection-summary strong { color: var(--ink); font-size: var(--text-sm); font-weight: 700; }
.selection .selection-detail-toggle {
  border: 0;
  background: transparent;
  color: var(--accent-ink);
  font-weight: 600;
}
.selection-detail-toggle span { display: inline-block; transition: transform var(--motion-control) var(--motion-ease); }
.selection-detail-toggle[aria-expanded="true"] span { transform: translateY(-2px); }
.selection-items { display: grid; gap: var(--space-1); max-height: 180px; overflow: auto; padding: var(--space-1) 0; border-block: 1px solid var(--line-soft); }
.selection-item { display: flex; gap: var(--space-2); align-items: center; min-width: 0; padding: 7px 4px; border-bottom: 1px solid var(--line-soft); }
.selection-item:last-child { border-bottom: none; }
.selection-type { flex: none; padding: 3px 7px; border-radius: var(--radius-xs); background: var(--signal-soft); color: var(--signal-ink); font-size: var(--text-xs); }
.selection-item-name { flex: 1; min-width: 0; color: var(--ink-2); font-size: var(--text-xs); overflow-wrap: anywhere; }
.selection .selection-item button { flex: none; border-color: transparent; color: var(--accent-ink); }
.selection-actions { display: flex; align-items: center; justify-content: space-between; gap: var(--space-2); }
.selection .selection-insert {
  min-height: 40px;
  flex: 1;
  padding: 9px var(--space-3);
  border: 1px solid var(--accent);
  border-radius: var(--radius-md);
  background: var(--accent);
  color: var(--on-accent);
  font-size: var(--text-sm);
  font-weight: 650;
}
.selection .selection-insert:hover:not(:disabled) { background: var(--accent-hover); }
.selection .selection-clear { flex: none; min-height: 40px; padding: 8px var(--space-3); border-color: transparent; color: var(--ink-3); }
.material-selection-enter-active,.material-selection-leave-active,
.material-selection-details-enter-active,.material-selection-details-leave-active {
  transition: opacity var(--motion-control) var(--motion-ease), transform var(--motion-control) var(--motion-ease);
}
.material-selection-enter-from,.material-selection-leave-to { opacity: 0; transform: translateY(12px); }
.material-selection-details-enter-from,.material-selection-details-leave-to { opacity: 0; transform: translateY(-5px); }
@container (max-width:380px) {
  .material-categories button { padding-inline: 3px; }
  .selection-item { flex-wrap: wrap; }
  .selection-item-name { flex-basis: calc(100% - 90px); }
}
@media (prefers-reduced-motion: reduce) {
  .material-categories button,.visual-grid article,
  .material-selection-enter-active,.material-selection-leave-active,
  .material-selection-details-enter-active,.material-selection-details-leave-active { transition: none; }
  .material-categories button:active,.visual-grid article:hover { transform: none; }
}


/* One tactile horizontal category rail replaces cramped multi-row navigation. */
.material-categories {
  display: flex;
  flex-wrap: nowrap;
  gap: var(--space-2);
  align-items: center;
  overflow-x: auto;
  overflow-y: hidden;
  scroll-padding-inline: var(--space-3);
  scroll-snap-type: x proximity;
  overscroll-behavior-x: contain;
  scrollbar-width: thin;
  padding-inline: 1px;
  -webkit-overflow-scrolling: touch;
}
.material-categories button {
  flex: 0 0 auto;
  min-width: 62px;
  padding-inline: var(--space-3);
  scroll-snap-align: center;
  white-space: nowrap;
}
@container (max-width:380px) {
  .material-categories button { min-height: 42px; padding-inline: var(--space-3); }
  .selection { padding: var(--space-2); }
  .selection-actions .selection-insert { min-height: 44px; }
  .selection-actions .selection-clear { min-height: 44px; }
}
@media (prefers-reduced-motion:reduce) {
  .material-categories { scroll-behavior: auto; }
}


/* A material preview is part of the same reading surface, not a nested scroll page. */
.preview-navigation { display: flex; align-items: center; justify-content: space-between; gap: var(--space-2); }
.preview-navigation span { color: var(--ink-3); font-size: var(--text-xs); font-variant-numeric: tabular-nums; }
.preview-navigation button,.preview-pick { min-height: 38px; padding: var(--space-2) var(--space-3); border: 1px solid var(--line); border-radius: var(--radius-sm); background: var(--surface); color: var(--ink-2); font-size: var(--text-sm); }
.preview-navigation button:hover:not(:disabled),.preview-pick:hover:not(:disabled) { border-color: var(--accent-line); background: var(--accent-soft); }
.preview-pick[aria-pressed="true"] { border-color: var(--signal-line); background: var(--signal-soft); color: var(--signal-ink); }
.preview-actions { display: flex; flex-wrap: wrap; gap: var(--space-2); align-items: center; }
.preview-actions .primary { min-height: 38px; flex: 1; justify-content: center; }
.preview .full-text { max-height: none; overflow: visible; line-height: var(--leading-read); }
@container (max-width: 380px) {
  .preview-navigation button,.preview-pick,.preview-actions .primary { min-height: 44px; }
}
</style>
