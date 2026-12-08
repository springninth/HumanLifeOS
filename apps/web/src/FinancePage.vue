<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { request, mutate } from './api'
import FinanceReviewQueue from './FinanceReviewQueue.vue'
import FinanceReviewNote from './FinanceReviewNote.vue'
import FinanceAccounts from './FinanceAccounts.vue'
import FinanceAccountEvents from './FinanceAccountEvents.vue'
import FinanceDashboard from './FinanceDashboard.vue'
import FinanceLedgerPanel from './FinanceLedgerPanel.vue'
import ManualFinancePanel from './ManualFinancePanel.vue'
import { safeReturnHash, validRouteDate } from './route'
import type { FinanceTab } from './route'

type AccountOverview = { id: string; platform: string; name: string; owner: string; notes: string; active: boolean }
type Batch = { id: string; source_batch: string; group_count: number; observation_count: number; file_count: number }
type Party = { id: string; revision: number; platform: string; alias: string; relationship: string; notes: string; active: boolean }
type Group = {
  id: string
  batch_id?: string
  platform: string
  transaction_id: string
  direction: string
  observation_count: number
  variant_count: number
  last_time: string
  event_dates?: string[]
  parties: string[]
  amounts: string[]
  statuses: string[]
  hints: { alias: string; text: string; mapping_revision: number }[]
  observations?: {
    file: string
    sheet: string | null
    row: number
    counterparty: string
    normalized: { time: string; amount: string; status: string }
    raw: Record<string, unknown>
  }[]
}
type GroupRef = { batch_id: string; group_id: string }
type RefundCandidateRef = { group_id: string; batch_id: string }
type RelationshipKind = 'refund_link' | 'transfer_pair' | 'cross_platform_same_amount'
type RelationshipCandidate = { kind: RelationshipKind; group_refs: GroupRef[]; occurred_on: string; amount: number | string; reason: string }
type RelationshipSummary = {
  candidate_count: number
  by_kind: { refund_link: number; transfer_pair: number; cross_platform_same_amount: number }
  shown: number
  truncated: boolean
  review_required: boolean
  net_effect: 'none'
}
type RelationshipCandidates = {
  batch_id: string
  mode: 'relationship_candidates_only'
  summary: RelationshipSummary
  items: RelationshipCandidate[]
  total: number
  offset: number
}
type UploadedImport = {
  batch_name: string
  files: string[]
  file_count: number
  row_count: number
  from: string | null
  to: string | null
  warnings: string[]
  stage_ready: boolean
  duplicate: boolean
  staged: boolean
}

const props = defineProps<{
  cursor: number
  seedGroup?: string
  seedBatch?: string
  seedCounter?: number
  initialTab?: FinanceTab
  seedManualDate?: string
  seedManualRecordId?: string
  returnTo?: string
}>()
const emit = defineEmits<{
  changed: []
  history: [id: string]
  day: [date: string, batch: string]
  tabChange: [value: FinanceTab]
  manualDateChange: [date: string]
  openEvent: [id: string]
  openFinance: [date: string, id: string]
  back: []
}>()

const todayStr = () => new Date().toLocaleDateString('sv-SE')
const tabItems = [
  { id: 'overview' as const, label: '总览' },
  { id: 'transactions' as const, label: '流水' },
  { id: 'analysis' as const, label: '分析' },
  { id: 'accounts' as const, label: '账户' },
  { id: 'organize' as const, label: '数据整理' }
]
const subModes = [
  { id: 'bills' as const, label: '账单来源' },
  { id: 'relationships' as const, label: '候选关系' },
  { id: 'review' as const, label: '待查线索' },
  { id: 'parties' as const, label: '对方备注' },
  { id: 'accounts' as const, label: '账号来源' },
  { id: 'account-events' as const, label: '账号内账单记录' }
]

const tab = ref<FinanceTab>(props.initialTab || 'overview')
const manualDate = ref(props.seedManualDate && validRouteDate(props.seedManualDate) ? props.seedManualDate : todayStr())
const financeReturn = computed(() => safeReturnHash(props.returnTo))
const isManualToday = computed(() => manualDate.value === todayStr())
const tabsNav = ref<HTMLElement | null>(null)
const tabSlider = ref({ x: 0, w: 0, ready: false })
let tabObserver: ResizeObserver | undefined

function measureTab() {
  const el = tabsNav.value?.querySelector<HTMLElement>('.selected')
  if (el) tabSlider.value = { x: el.offsetLeft, w: el.offsetWidth, ready: true }
}

function onTabKey(event: KeyboardEvent) {
  const index = tabItems.findIndex(item => item.id === tab.value)
  let next = -1
  if (event.key === 'ArrowRight') next = (index + 1) % tabItems.length
  else if (event.key === 'ArrowLeft') next = (index - 1 + tabItems.length) % tabItems.length
  else if (event.key === 'Home') next = 0
  else if (event.key === 'End') next = tabItems.length - 1
  if (next < 0) return
  event.preventDefault()
  selectTab(tabItems[next]!.id)
  void nextTick(() => {
    const el = tabsNav.value?.querySelector<HTMLElement>('.selected')
    el?.focus()
    el?.scrollIntoView({ block: 'nearest', inline: 'nearest' })
  })
}

function shiftManualDate(step: number) {
  const base = validRouteDate(manualDate.value) ? manualDate.value : todayStr()
  const [y, m, d] = base.split('-').map(Number)
  const next = new Date(y!, m! - 1, d! + step)
  manualDate.value = `${next.getFullYear()}-${String(next.getMonth() + 1).padStart(2, '0')}-${String(next.getDate()).padStart(2, '0')}`
}

function jumpManualToday() {
  manualDate.value = todayStr()
}

watch(
  () => props.seedManualDate,
  value => {
    if (value && validRouteDate(value) && value !== manualDate.value) manualDate.value = value
  }
)
watch(manualDate, value => {
  if (validRouteDate(value) && value !== props.seedManualDate) emit('manualDateChange', value)
})

function selectTab(value: FinanceTab) {
  if (tab.value !== value) closeDetail()
  tab.value = value
  emit('tabChange', value)
}

async function openAccountSetup() {
  selectTab('organize')
  mode.value = 'accounts'
  await nextTick()
  if (financeTools.value) {
    financeTools.value.open = true
    await nextTick()
    financeTools.value.scrollIntoView({ behavior: 'smooth', block: 'start' })
  }
}

watch(
  () => props.initialTab,
  value => {
    if (value && value !== tab.value) {
      closeDetail()
      tab.value = value
    }
  }
)
watch(tab, () => void nextTick(measureTab))
watch(tabsNav, el => {
  tabObserver?.disconnect()
  if (el) {
    tabObserver?.observe(el)
    void nextTick(measureTab)
  }
})

const accountsOverview = ref<AccountOverview[]>([])
const accountError = ref('')
async function loadAccountsOverview() {
  try {
    const r = await request<{ items: AccountOverview[] }>('/finance/accounts')
    accountsOverview.value = r.items
    accountError.value = ''
  } catch (e) {
    accountError.value = (e as Error).message
  }
}

const available = ref<string[]>([])
const batches = ref<Batch[]>([])
const selected = ref('')
const sourceBatch = ref('')
const parties = ref<Party[]>([])
const items = ref<Group[]>([])
const platform = ref('all')
const filter = ref('all')
const q = ref('')
const offset = ref(0)
const total = ref(0)
const busy = ref(false)
const loading = ref(false)
const error = ref('')
const notice = ref('')
const mode = ref<'bills' | 'relationships' | 'parties' | 'review' | 'accounts' | 'account-events'>('bills')
const detail = ref<Group | null>(null)
const refundReturn = ref<RefundCandidateRef | null>(null)
const edit = ref<Partial<Party> | null>(null)
const relationships = ref<RelationshipCandidates | null>(null)
const relationshipOffset = ref(0)
const relationshipLoading = ref(false)
const relationshipError = ref('')
const financeTools = ref<HTMLDetailsElement | null>(null)
const relationshipPanel = ref<HTMLElement | null>(null)
const uploadInput = ref<HTMLInputElement | null>(null)
const uploading = ref(false)
const uploadError = ref('')
const uploaded = ref<UploadedImport | null>(null)
const dragging = ref(false)

const platforms: Record<string, string> = { wechat: '微信', alipay: '支付宝' }
const relations: Record<string, string> = {
  self: '本人其他账号',
  father: '父亲',
  mother: '母亲',
  employer: '工资 / 勤工助学单位',
  other: '其他',
  unknown: '尚未确认'
}
const relationshipKind: Record<RelationshipKind, string> = {
  refund_link: '退款关联线索',
  transfer_pair: '互转关联线索',
  cross_platform_same_amount: '跨平台同额线索'
}

let generation = 0
let detailGeneration = 0
let relationshipGeneration = 0
let pendingSeedBatch = ''

async function load() {
  const n = ++generation
  loading.value = true
  try {
    const [b, p] = await Promise.all([
      request<{ available: string[]; items: Batch[] }>('/finance/batches'),
      request<{ items: Party[] }>('/finance/parties')
    ])
    if (n !== generation) return
    available.value = b.available
    batches.value = b.items
    parties.value = p.items
    if (!sourceBatch.value) sourceBatch.value = b.available[0] || ''
    if (pendingSeedBatch) {
      if (b.items.some(item => item.id === pendingSeedBatch)) selectBatch(pendingSeedBatch)
      else error.value = '所选账单批次已不存在，请重新选择。'
      pendingSeedBatch = ''
    }
    if (!selected.value && b.items.length) selected.value = b.items[0]!.id
    if (selected.value) {
      const r = await request<{ items: Group[]; total: number }>(
        `/finance/groups?batch=${selected.value}&platform=${platform.value}&filter=${filter.value}&q=${encodeURIComponent(q.value)}&offset=${offset.value}`
      )
      if (n === generation) {
        items.value = r.items
        total.value = r.total
      }
    }
  } catch (e) {
    if (n === generation) error.value = (e as Error).message
  } finally {
    if (n === generation) loading.value = false
  }
}

async function stage() {
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    const result = await mutate(`/finance/batches/${sourceBatch.value}/stage`, 'POST')
    closeDetail()
    selected.value = result.item.id
    offset.value = 0
    notice.value = '预览资料已保存。重复载入不会新增副本，也不会写入正式收支。'
    await load()
    emit('changed')
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}

function formatDateRange(result: UploadedImport) {
  if (!result.from && !result.to) return '未识别到可用日期'
  return result.from === result.to ? result.from || '未识别到可用日期' : `${result.from || '未知'} 至 ${result.to || '未知'}`
}
function chooseFiles() {
  uploadInput.value?.click()
}
function receiveSelected(event: Event) {
  const input = event.target as HTMLInputElement
  void receiveFiles([...(input.files || [])])
  input.value = ''
}
function receiveDrop(event: DragEvent) {
  dragging.value = false
  void receiveFiles([...(event.dataTransfer?.files || [])])
}

async function receiveFiles(files: File[]) {
  uploadError.value = ''
  uploaded.value = null
  if (!files.length) return
  if (files.length > 10) {
    uploadError.value = '一次最多接收 10 个账单文件。'
    return
  }
  const unsupported = files.find(file => !/^((微信|支付宝).*)\.(csv|xlsx)$/i.test(file.name))
  if (unsupported) {
    uploadError.value = `“${unsupported.name}”不是可识别的微信或支付宝 CSV/XLSX 导出文件。银行 PDF、ZIP 和手工汇总账本暂不支持网页接收。`
    return
  }
  uploading.value = true
  try {
    const body = new FormData()
    files.forEach(file => body.append('files', file, file.name))
    const response = await fetch('/api/v1/finance/imports', { method: 'POST', body, signal: AbortSignal.timeout(100000) })
    const result = await response.json().catch(() => ({ message: '账单接收未返回可用结果。' }))
    if (!response.ok) throw new Error(result.message || '账单接收未完成，请保留原文件后重试。')
    uploaded.value = result as UploadedImport
    sourceBatch.value = uploaded.value.batch_name
    notice.value = uploaded.value.duplicate
      ? '这批原始文件已经接收过，已复用原先的预检结果。'
      : '已完成本机预检；先查看范围和提示，再决定是否载入。'
    await load()
  } catch (e) {
    uploadError.value = (e as Error).message || '暂时无法连接本机服务，请保留原文件后重试。'
  } finally {
    uploading.value = false
  }
}

async function stageUploaded() {
  if (!uploaded.value) return
  busy.value = true
  uploadError.value = ''
  error.value = ''
  try {
    const result = await mutate(`/finance/imports/${encodeURIComponent(uploaded.value.batch_name)}/stage`, 'POST')
    selected.value = result.item.id
    offset.value = 0
    sourceBatch.value = uploaded.value.batch_name
    notice.value = '账单来源已载入。图表和按日资料现在可以查看这批账单；跨批相同交易仍不会自动合并。'
    uploaded.value = { ...uploaded.value, staged: true }
    await load()
    emit('changed')
  } catch (e) {
    uploadError.value = (e as Error).message
  } finally {
    busy.value = false
  }
}

async function open(g: Group, preserveRefundReturn = false) {
  const n = ++detailGeneration
  if (!preserveRefundReturn) refundReturn.value = null
  error.value = ''
  try {
    const item = (await request<{ item: Group }>('/finance/groups/' + g.id)).item
    if (n !== detailGeneration) return false
    selectTab('organize')
    detail.value = item
    if (item.batch_id) selected.value = item.batch_id
    return true
  } catch (e) {
    if (n === detailGeneration) error.value = (e as Error).message
    return false
  }
}

async function openAccountEventGroup(refItem: GroupRef) {
  selected.value = refItem.batch_id
  await open({ id: refItem.group_id } as Group)
}
async function openRefundCandidate(candidate: RefundCandidateRef) {
  if (!detail.value) return
  const origin = { group_id: detail.value.id, batch_id: detail.value.batch_id || selected.value }
  selected.value = candidate.batch_id
  if (await open({ id: candidate.group_id } as Group, true)) refundReturn.value = origin
}
async function returnToRefund() {
  const origin = refundReturn.value
  if (!origin) return
  if (await open({ id: origin.group_id } as Group, true)) refundReturn.value = null
}

async function loadRelationships() {
  const batch = selected.value
  if (!batch) {
    relationships.value = null
    relationshipError.value = ''
    return
  }
  const n = ++relationshipGeneration
  relationshipLoading.value = true
  relationshipError.value = ''
  try {
    const result = await request<RelationshipCandidates>(
      `/finance/relationship-candidates?batch=${encodeURIComponent(batch)}&offset=${relationshipOffset.value}`
    )
    if (n === relationshipGeneration && selected.value === batch) relationships.value = result
  } catch (e) {
    if (n === relationshipGeneration) {
      relationships.value = null
      relationshipError.value = (e as Error).message
    }
  } finally {
    if (n === relationshipGeneration) relationshipLoading.value = false
  }
}

async function showRelationships() {
  mode.value = 'relationships'
  if (financeTools.value) financeTools.value.open = true
  await nextTick()
  relationshipPanel.value?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  void loadRelationships()
}
function chooseSubMode(next: typeof mode.value) {
  if (next === 'relationships') {
    void showRelationships()
    return
  }
  mode.value = next
}
async function openRelationshipGroup(refItem: GroupRef) {
  selected.value = refItem.batch_id
  await open({ id: refItem.group_id } as Group)
}
function relationshipPage(step: number) {
  relationshipOffset.value = Math.max(0, relationshipOffset.value + step * 20)
  void loadRelationships()
}
function money(value: number | string) {
  return '¥' + Number(value || 0).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
}
function closeDetail() {
  detailGeneration++
  detail.value = null
  refundReturn.value = null
}
function selectBatch(id: string) {
  if (selected.value !== id) {
    selected.value = id
    relationshipOffset.value = 0
    relationships.value = null
    relationshipError.value = ''
    closeDetail()
  }
}
function groupDates(g: Group) {
  const dates = [...new Set([...(g.event_dates || []), ...(g.observations || []).map(o => o.normalized.time.slice(0, 10))].filter(Boolean))].sort()
  return dates.length ? dates : ([g.last_time?.slice(0, 10)].filter(Boolean) as string[])
}
function openDay(g: Group, date?: string) {
  const batch = g.batch_id || selected.value
  if (!batch) return
  closeDetail()
  emit('day', date || groupDates(g)[0]!, batch)
}
function mapParty(alias = '', p = platform.value === 'alipay' ? 'alipay' : 'wechat') {
  const existing = parties.value.find(x => x.alias === alias && x.platform === p)
  edit.value = existing ? { ...existing } : { platform: p, alias, relationship: 'unknown', notes: '', active: true }
  error.value = ''
}
async function save() {
  if (!edit.value) return
  busy.value = true
  error.value = ''
  const p = edit.value
  try {
    await mutate(
      '/finance/parties' + (p.id ? '/' + p.id : ''),
      p.id ? 'PATCH' : 'POST',
      { platform: p.platform, alias: p.alias, relationship: p.relationship, notes: p.notes || '', active: !!p.active },
      p.id ? p.revision : undefined
    )
    edit.value = null
    await load()
    if (detail.value) await open(detail.value, true)
    emit('changed')
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
function search() {
  offset.value = 0
  void load()
}

function onGlobalKeydown(event: KeyboardEvent) {
  if (event.key !== 'Escape') return
  if (edit.value && !busy.value) {
    edit.value = null
    return
  }
  if (detail.value) {
    closeDetail()
  }
}

watch([selected, platform, filter], search)
watch(selected, () => {
  relationshipOffset.value = 0
  relationships.value = null
  relationshipError.value = ''
  if (mode.value === 'relationships') void loadRelationships()
})
watch(
  () => props.cursor,
  () => {
    void loadAccountsOverview()
    void load()
    if (detail.value) void open(detail.value, true)
    if (mode.value === 'relationships') void loadRelationships()
  }
)
watch(
  [() => props.seedGroup, () => props.seedCounter],
  ([id]) => {
    if (id) {
      selectTab('organize')
      void open({ id } as Group)
    } else if (props.seedBatch) {
      selectTab('organize')
      pendingSeedBatch = props.seedBatch
      void load()
    }
  },
  { immediate: true }
)

onMounted(() => {
  window.addEventListener('keydown', onGlobalKeydown)
  if (typeof ResizeObserver !== 'undefined') tabObserver = new ResizeObserver(() => measureTab())
  if (tabsNav.value) tabObserver?.observe(tabsNav.value)
  void nextTick(measureTab)
  void load()
  void loadAccountsOverview()
})
onUnmounted(() => {
  window.removeEventListener('keydown', onGlobalKeydown)
  tabObserver?.disconnect()
})
</script>

<template>
  <div class="finance-page">
    <header class="fp-header">
      <div class="fp-header-top">
        <div class="fp-brand">
          <div class="fp-eyebrow-row">
            <span class="eyebrow">LIFEOS · 财务</span>
            <button v-if="financeReturn" type="button" class="fp-back-pill" @click="emit('back')">
              <span aria-hidden="true">←</span> 返回原位置
            </button>
          </div>
          <h1>财务</h1>
        </div>

        <div class="fp-command-right">
          <div class="fp-batch-pill">
            <label class="fp-batch-label">
              <span>账单批次</span>
              <span class="fp-batch-count num">{{ batches.length }} 批</span>
              <select v-model="selected" aria-label="分析的账单批次">
                <option v-if="!batches.length" value="" disabled>尚未载入批次</option>
                <option v-for="b in batches" :key="b.id" :value="b.id">
                  {{ b.source_batch }} · {{ b.group_count.toLocaleString() }} 组
                </option>
              </select>
            </label>
          </div>
          <span class="fp-batch-hint">每次分析单个来源批次；跨平台合并仍在建设</span>
        </div>
      </div>

      <nav
        ref="tabsNav"
        class="fp-seg-tabs"
        role="tablist"
        aria-label="财务子视图"
        @keydown="onTabKey"
      >
        <span
          class="fp-tab-slider"
          :class="{ ready: tabSlider.ready }"
          :style="{ '--x': tabSlider.x + 'px', '--w': tabSlider.w + 'px' }"
          aria-hidden="true"
        />
        <button
          v-for="item in tabItems"
          :key="item.id"
          type="button"
          role="tab"
          :class="{ selected: tab === item.id }"
          :aria-selected="tab === item.id"
          :aria-current="tab === item.id ? 'page' : undefined"
          @click="selectTab(item.id)"
        >
          {{ item.label }}
        </button>
      </nav>
    </header>

    <Transition name="fp-fade">
      <p v-if="error && !edit" class="error-banner" role="alert">{{ error }}</p>
    </Transition>
    <Transition name="fp-fade">
      <p v-if="notice" class="notice fp-notice" role="status">{{ notice }}</p>
    </Transition>

    <Transition name="finance-tab" mode="out-in">
      <div :key="tab" class="fp-tab-stage">
        <!-- 总览 -->
        <template v-if="tab === 'overview'">
          <FinanceLedgerPanel
            :batch="selected"
            :cursor="cursor"
            view="summary"
            @group="id => open({ id } as Group)"
            @changed="emit('changed')"
          />
        </template>

        <!-- 流水 -->
        <template v-else-if="tab === 'transactions'">
          <section class="panel manual-finance-entry" aria-label="手填流水日期">
            <div class="mf-date-bar">
              <div>
                <p class="eyebrow">手动记录 · 独立口径</p>
                <h2>按日手填流水</h2>
                <p class="mf-date-desc">下方手填流水按所选日期读取，与导入账单及已整理记录分开显示，不会相加。</p>
              </div>
              <div class="mf-date-stepper" role="group" aria-label="切换手填流水日期">
                <button type="button" class="step-btn" aria-label="前一天" @click="shiftManualDate(-1)">‹</button>
                <input v-model="manualDate" type="date" aria-label="手填流水日期" class="num" />
                <button type="button" class="step-btn" aria-label="后一天" @click="shiftManualDate(1)">›</button>
                <button v-if="!isManualToday" type="button" class="today-btn" @click="jumpManualToday">今天</button>
              </div>
            </div>
            <ManualFinancePanel
              v-if="validRouteDate(manualDate)"
              :date="manualDate"
              :cursor="cursor"
              :selected-id="seedManualRecordId"
              @changed="emit('changed')"
              @open-event="id => emit('openEvent', id)"
              @open-finance="(date, id) => emit('openFinance', date, id)"
            />
            <p v-else role="status" class="inline-note">请选择有效日期。</p>
          </section>

          <FinanceLedgerPanel
            :batch="selected"
            :cursor="cursor"
            view="transactions"
            @group="id => open({ id } as Group)"
            @changed="emit('changed')"
          />
        </template>

        <!-- 分析 -->
        <template v-else-if="tab === 'analysis'">
          <FinanceDashboard
            :batch="selected"
            :cursor="cursor"
            @day="date => emit('day', date, selected)"
            @group="id => open({ id } as Group)"
          />
        </template>

        <!-- 账户 -->
        <template v-else-if="tab === 'accounts'">
          <section class="panel finance-account-overview" aria-label="账户概览">
            <header class="fp-acc-head">
              <div>
                <p class="eyebrow">账户身份目录</p>
                <h2>账户</h2>
                <p>这里只展示已登记的账户身份；余额和全账户收支尚未接入。账号来源与归属可在“数据整理”维护。</p>
              </div>
              <button v-if="accountsOverview.length" class="secondary fp-btn" type="button" @click="openAccountSetup">
                在数据整理中维护 →
              </button>
            </header>

            <p v-if="accountError" class="form-error" role="alert">{{ accountError }}</p>
            <div v-else-if="!accountsOverview.length" class="empty">
              <p>尚无已登记账户。可在“数据整理”建立并核对真实账户。</p>
              <button class="secondary fp-btn" type="button" @click="openAccountSetup">前往数据整理</button>
            </div>
            <div v-else class="fp-account-grid">
              <article
                v-for="account in accountsOverview"
                :key="account.id"
                class="fp-account-card"
                :class="{ inactive: !account.active }"
              >
                <div class="fp-acc-top">
                  <strong>{{ account.name }}</strong>
                  <span class="fp-acc-state">
                    <i :class="['fp-status-dot', { active: account.active }]" aria-hidden="true" />
                    {{ account.active ? '启用' : '停用' }}
                  </span>
                </div>
                <div class="fp-acc-badges">
                  <span class="fp-pill platform">{{ platforms[account.platform] || account.platform }}</span>
                  <span class="fp-pill" :class="{ self: account.owner === 'self' }">
                    {{ account.owner === 'self' ? '本人' : account.owner === 'other' ? '其他人' : '所有人尚未确认' }}
                  </span>
                </div>
                <small v-if="account.notes" class="fp-acc-note">{{ account.notes }}</small>
              </article>
            </div>
          </section>
        </template>

        <!-- 数据整理 -->
        <template v-else-if="tab === 'organize'">
          <section class="finance-upload" aria-labelledby="finance-upload-title">
            <div class="finance-upload-copy">
              <p class="eyebrow">持续接入</p>
              <h2 id="finance-upload-title">导入新的微信 / 支付宝账单</h2>
              <p>把当天或一段时间的原始导出文件拖到这里，系统先预检日期和行数；确认后才载入图表与“我的每一天”。你不需要先把文件交给 GPT 电脑端。</p>
            </div>
            <div
              class="finance-dropzone"
              :class="{ dragging, disabled: uploading }"
              tabindex="0"
              role="button"
              aria-label="选择或拖入微信支付宝账单文件"
              @click="chooseFiles"
              @keydown.enter.prevent="chooseFiles"
              @keydown.space.prevent="chooseFiles"
              @dragenter.prevent="dragging = true"
              @dragover.prevent="dragging = true"
              @dragleave.prevent="dragging = false"
              @drop.prevent="receiveDrop"
            >
              <input ref="uploadInput" class="visually-hidden" type="file" accept=".csv,.xlsx" multiple @change="receiveSelected" />
              <svg class="dropzone-icon" viewBox="0 0 24 24" width="24" height="24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <path d="M12 16V4" />
                <path d="m7 9 5-5 5 5" />
                <path d="M4 16v2a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-2" />
              </svg>
              <strong>{{ uploading ? '正在本机预检…' : '选择文件或直接拖进来' }}</strong>
              <span>微信 / 支付宝原始 CSV、XLSX · 最多 10 个文件</span>
            </div>
            <p class="inline-note finance-upload-note">
              文件名目前需以“微信”或“支付宝”开头。银行 PDF、压缩包和手工汇总表暂时不能在这里解析；原始文件不会覆盖已有批次。相同文件再次导入会复用已有预检结果。
            </p>
            <Transition name="fp-reveal">
              <p v-if="uploadError" class="form-error finance-upload-error" role="alert">{{ uploadError }}</p>
            </Transition>
            <Transition name="fp-reveal">
              <div v-if="uploaded" class="finance-upload-result" role="status">
                <div class="upload-result-meta">
                  <strong>{{ uploaded.duplicate ? '已找到相同的账单批次' : '账单预检完成' }}</strong>
                  <span class="num">{{ uploaded.file_count }} 个文件 · {{ uploaded.row_count.toLocaleString() }} 行 · {{ formatDateRange(uploaded) }}</span>
                </div>
                <ul v-if="uploaded.warnings.length">
                  <li v-for="warning in uploaded.warnings" :key="warning">{{ warning }}</li>
                </ul>
                <div class="upload-result-actions">
                  <button v-if="!uploaded.staged" class="primary fp-btn" :disabled="busy || !uploaded.stage_ready" @click="stageUploaded">
                    {{ busy ? '正在载入…' : '确认载入这批账单' }}
                  </button>
                  <button v-else class="secondary fp-btn" @click="financeTools && (financeTools.open = true)">
                    已载入 · 查看来源与核对
                  </button>
                </div>
              </div>
            </Transition>
          </section>

          <FinanceLedgerPanel
            :batch="selected"
            :cursor="cursor"
            view="organize"
            @group="id => open({ id } as Group)"
            @changed="emit('changed')"
          />

          <section class="relationship-entry" aria-labelledby="relationship-entry-title">
            <div class="rel-entry-copy">
              <p class="eyebrow">关系线索</p>
              <h2 id="relationship-entry-title">自动汇集可能相关的账单</h2>
              <p>系统把可能的退款、本人账号互转和跨平台同额记录放在一起供快速查看；不需要逐行处理。它们只是候选关系，不会改变现有候选金额、净额或任何已保存记录。</p>
              <div v-if="relationships" class="rel-mini-pills num">
                <span>退款 {{ relationships.summary.by_kind.refund_link.toLocaleString() }}</span>
                <span>互转 {{ relationships.summary.by_kind.transfer_pair.toLocaleString() }}</span>
                <span>跨平台同额 {{ relationships.summary.by_kind.cross_platform_same_amount.toLocaleString() }}</span>
              </div>
            </div>
            <div class="relationship-entry-action">
              <strong v-if="relationshipLoading">正在查找…</strong>
              <strong v-else-if="relationships" class="num">{{ relationships.total.toLocaleString() }} 条候选关系</strong>
              <strong v-else>按当前批次查找</strong>
              <button class="primary fp-btn" :disabled="!selected || relationshipLoading" @click="showRelationships">查看候选关系</button>
            </div>
          </section>

          <details ref="financeTools" class="finance-tools">
            <summary>
              <span>导入与核对账单来源</span>
              <small class="tools-hint">追查单笔来源、补充账号身份或重新导入</small>
            </summary>
            <div class="tools-body">
              <p class="tools-intro">图表会自动汇总已接收的账单。需要追查单笔来源、补充账号身份或重新导入时，在这里展开核对。</p>

              <section class="panel finance-intake">
                <div class="section-heading">
                  <h2>已接收的账单文件</h2>
                  <span class="pill">尚未计入收支</span>
                </div>
                <div class="module-toolbar">
                  <select v-model="sourceBatch" aria-label="本地接收批次">
                    <option value="" disabled>暂无可载入批次</option>
                    <option v-for="b in available" :key="b" :value="b">{{ b }}</option>
                  </select>
                  <button class="primary fp-btn" :disabled="busy || !sourceBatch" @click="stage">
                    {{ busy ? '检查并载入…' : '载入账单来源' }}
                  </button>
                </div>
                <p class="inline-note">
                  载入后可以逐笔查看文件、工作表和行号，并比较重复来源或字段差异。目前支持已完成本地预检的微信/支付宝 CSV 与 Excel；银行 PDF、压缩包和手工汇总账本尚不能这样载入。
                </p>
                <div class="fp-batch-list">
                  <div v-for="b in batches" :key="b.id" class="finance-batch" :class="{ active: selected === b.id }">
                    <button type="button" class="text-button" @click="selectBatch(b.id)">
                      {{ b.source_batch }}
                    </button>
                    <span v-if="selected === b.id" class="pill active">当前查看</span>
                    <span class="fp-batch-stats num">
                      {{ b.file_count }} 个文件 · {{ b.observation_count.toLocaleString() }} 行账单来源 · {{ b.group_count.toLocaleString() }} 组同编号记录
                    </span>
                  </div>
                </div>
              </section>

              <div class="submode-bar">
                <div class="submode-switch" role="tablist" aria-label="来源核对子视图">
                  <button
                    v-for="item in subModes"
                    :key="item.id"
                    type="button"
                    role="tab"
                    :class="{ selected: mode === item.id }"
                    :aria-selected="mode === item.id"
                    @click="chooseSubMode(item.id)"
                  >
                    {{ item.label }}
                  </button>
                </div>
                <span v-if="loading" class="fp-loading-pill" role="status">读取中…</span>
              </div>

              <Transition name="finance-sub" mode="out-in">
                <div :key="mode" class="submode-stage">
                  <template v-if="mode === 'bills'">
                    <form class="module-toolbar finance-filters" @submit.prevent="search">
                      <select v-model="platform" aria-label="账单平台">
                        <option value="all">全部平台</option>
                        <option value="wechat">微信</option>
                        <option value="alipay">支付宝</option>
                      </select>
                      <select v-model="filter" aria-label="账单来源筛选">
                        <option value="all">全部账单组</option>
                        <option value="repeated">有重复来源</option>
                        <option value="variants">时间 / 金额 / 状态有差异</option>
                      </select>
                      <input v-model="q" aria-label="搜索账单" maxlength="200" placeholder="搜索对方、商品、备注或交易号" />
                      <button class="secondary fp-btn" type="submit">搜索</button>
                    </form>
                    <p class="inline-note num">
                      {{ total.toLocaleString() }} 组同编号记录，不代表已去重的消费笔数。日期显示组内最新时间；点“查看来源”可比较各文件记录。
                    </p>
                    <div class="panel finance-table">
                      <table>
                        <thead>
                          <tr>
                            <th>时间 / 平台</th>
                            <th>对方 / 身份线索</th>
                            <th>账单原列金额 / 方向</th>
                            <th>状态 / 来源</th>
                            <th>操作</th>
                          </tr>
                        </thead>
                        <tbody>
                          <tr v-for="g in items" :key="g.id">
                            <td class="num">
                              {{ g.last_time }}
                              <small><span class="fp-pill platform">{{ platforms[g.platform] }}</span></small>
                            </td>
                            <td>
                              <strong>{{ g.parties.join(' / ') || '未记载' }}</strong>
                              <small v-for="h in g.hints" :key="h.alias">{{ h.text }}</small>
                            </td>
                            <td class="num">
                              <strong>{{ g.amounts.join(' / ') }}</strong>
                              <small>{{ g.direction || '未标注' }}</small>
                            </td>
                            <td>
                              {{ g.statuses.join(' / ') }}
                              <small class="num">
                                {{ g.observation_count }} 份来源记录
                                <span v-if="g.variant_count > 1"> · {{ g.variant_count }} 种记录版本</span>
                              </small>
                            </td>
                            <td class="fp-table-actions">
                              <button type="button" class="text-button" @click="open(g)">查看来源</button>
                              <button type="button" class="text-button" @click="openDay(g)">查看这一天</button>
                            </td>
                          </tr>
                        </tbody>
                      </table>
                      <div v-if="!items.length" class="empty">
                        <p>{{ selected ? '没有匹配的账单来源。' : '载入账单来源后，可在这里查找和核对。' }}</p>
                      </div>
                    </div>
                    <div v-if="total > 50" class="pagination num">
                      <button type="button" :disabled="offset === 0" @click="offset -= 50; load()">上一页</button>
                      <span>{{ offset + 1 }}–{{ Math.min(offset + 50, total) }} / {{ total }}</span>
                      <button type="button" :disabled="offset + 50 >= total" @click="offset += 50; load()">下一页</button>
                    </div>
                  </template>

                  <template v-else-if="mode === 'relationships'">
                    <section ref="relationshipPanel" class="panel relationship-panel">
                      <header>
                        <div>
                          <p class="eyebrow">当前批次</p>
                          <h2>候选经济关系</h2>
                          <p>按退款、互转和跨平台同额自动汇集。打开任一原始来源可自行判断；这里不会确认消费、自动对账或计算净额。</p>
                        </div>
                        <button class="secondary fp-btn" :disabled="relationshipLoading" @click="loadRelationships">重新查找</button>
                      </header>
                      <p v-if="relationshipError" class="form-error" role="alert">候选关系暂时无法读取：{{ relationshipError }}</p>
                      <p v-else-if="relationshipLoading" class="inline-note" role="status">正在读取候选关系…</p>
                      <template v-else-if="relationships">
                        <div class="relationship-summary num">
                          <strong>{{ relationships.total.toLocaleString() }} 条候选关系</strong>
                          <span>退款 {{ relationships.summary.by_kind.refund_link.toLocaleString() }} 条</span>
                          <span>互转 {{ relationships.summary.by_kind.transfer_pair.toLocaleString() }} 条</span>
                          <span>跨平台同额 {{ relationships.summary.by_kind.cross_platform_same_amount.toLocaleString() }} 条</span>
                        </div>
                        <div v-if="relationships.summary.by_kind.refund_link === 0" class="relationship-refund-empty">
                          <div>
                            <strong>没有找到可按当前规则配对的退款</strong>
                            <p>这不代表没有退款；退款原始线索仍在“待查线索”中，可能因为日期、金额或来源信息不足而未形成配对。</p>
                          </div>
                          <button class="secondary fp-btn" @click="mode = 'review'">查看待查线索</button>
                        </div>
                        <div v-if="relationships.items.length" class="relationship-list">
                          <article v-for="(candidate, index) in relationships.items" :key="`${candidate.kind}-${candidate.occurred_on}-${index}`">
                            <div class="relationship-label">
                              <span>{{ relationshipKind[candidate.kind] }}</span>
                              <strong class="num">{{ money(candidate.amount) }}</strong>
                              <small class="num">{{ candidate.occurred_on || '日期未提供' }} · {{ candidate.reason }}</small>
                            </div>
                            <div class="relationship-sources">
                              <button
                                v-for="refItem in candidate.group_refs"
                                :key="`${refItem.batch_id}-${refItem.group_id}`"
                                class="secondary fp-btn"
                                @click="openRelationshipGroup(refItem)"
                              >
                                查看原始来源 {{ candidate.group_refs.length > 1 ? '· ' + (candidate.group_refs.indexOf(refItem) + 1) : '' }}
                              </button>
                            </div>
                          </article>
                        </div>
                        <div v-else class="empty">
                          <h3>当前批次还没有候选关系</h3>
                          <p>这不表示账单已经完成对账或不存在退款/互转，只表示当前规则没有找到可展示的关系线索。</p>
                        </div>
                        <div v-if="relationships.total > 20" class="pagination num">
                          <button type="button" :disabled="relationshipOffset === 0" @click="relationshipPage(-1)">上一页</button>
                          <span>{{ relationshipOffset + 1 }}–{{ Math.min(relationshipOffset + 20, relationships.total) }} / {{ relationships.total }}</span>
                          <button type="button" :disabled="relationshipOffset + 20 >= relationships.total" @click="relationshipPage(1)">下一页</button>
                        </div>
                      </template>
                      <div v-else class="empty">
                        <p>{{ selected ? '点击“重新查找”读取当前批次的候选关系。' : '先选择或载入一个账单批次。' }}</p>
                      </div>
                    </section>
                  </template>

                  <FinanceReviewQueue v-else-if="mode === 'review'" :batch="selected" :cursor="cursor" @open="open({ id: $event } as Group)" />
                  <FinanceAccounts v-else-if="mode === 'accounts'" :batch="selected" :cursor="cursor" @changed="emit('changed')" />
                  <FinanceAccountEvents
                    v-else-if="mode === 'account-events'"
                    :cursor="cursor"
                    @accounts="mode = 'accounts'"
                    @group="openAccountEventGroup"
                    @day="(date, batch) => emit('day', date, batch)"
                  />

                  <template v-else-if="mode === 'parties'">
                    <div class="module-toolbar">
                      <p class="inline-note fp-party-intro">
                        只按指定平台和完全相同的对方名称匹配。昵称可能重名，未确认时保持“尚未确认”。这是身份线索，不会自动改账。
                      </p>
                      <button class="primary fp-btn" @click="mapParty()">＋ 添加对方身份</button>
                    </div>
                    <div v-if="!parties.length" class="empty panel">
                      <h3>先认清资金来自谁</h3>
                      <p>可从账单来源详情中选择对方，标记本人其他账号、父母或工资单位。中国银行是常用工资卡这一背景不会被用来自动判定每笔入账。</p>
                    </div>
                    <div v-else class="fp-party-grid">
                      <article v-for="p in parties" :key="p.id" class="panel finance-party">
                        <div class="fp-party-body">
                          <div class="fp-acc-top">
                            <h2>{{ p.alias }}</h2>
                            <span class="fp-acc-state">
                              <i :class="['fp-status-dot', { active: p.active }]" aria-hidden="true" />
                              {{ p.active ? '已启用' : '已停用' }}
                            </span>
                          </div>
                          <div class="fp-acc-badges">
                            <span class="fp-pill platform">{{ platforms[p.platform] }}</span>
                            <span class="fp-pill">{{ relations[p.relationship] }}</span>
                          </div>
                          <p v-if="p.notes" class="fp-acc-note">{{ p.notes }}</p>
                        </div>
                        <div class="fp-party-actions">
                          <button class="secondary fp-btn" @click="edit = { ...p }; error = ''">编辑身份</button>
                          <button class="text-button" @click="emit('history', p.id)">修订历史</button>
                        </div>
                      </article>
                    </div>
                  </template>
                </div>
              </Transition>
            </div>
          </details>
        </template>
      </div>
    </Transition>

    <!-- Source Detail Modal -->
    <Transition name="modal-pop">
      <div v-if="detail" class="modal-backdrop" @click.self="closeDetail">
        <section class="modal finance-modal" role="dialog" aria-modal="true" aria-labelledby="finance-detail-title">
          <header class="fp-modal-head">
            <h2 id="finance-detail-title">查看这组账单来源</h2>
            <div class="fp-modal-head-actions">
              <button v-if="refundReturn" class="secondary fp-btn" @click="returnToRefund">返回退款线索</button>
              <button class="text-button" @click="closeDetail">关闭来源</button>
            </div>
          </header>
          <p class="fp-modal-meta num">{{ platforms[detail.platform] }} · 账单编号 {{ detail.transaction_id }}</p>
          <p class="inline-note fp-modal-pad">
            此编号下的每一行都作为一份来源记录保留。来源相同可能是重复导出；字段有差异时会列出各版本供核对。系统不会自动选定最终金额、确认收支或把账单改写成日记。
          </p>
          <div class="fp-modal-chips">
            <button v-for="d in groupDates(detail)" :key="d" class="secondary fp-btn num" @click="openDay(detail!, d)">
              查看 {{ d }} 的素材
            </button>
            <button v-for="alias in detail.parties" :key="alias" class="secondary fp-btn" @click="mapParty(alias, detail!.platform)">
              设置身份：{{ alias }}
            </button>
          </div>
          <p v-if="groupDates(detail).length > 1" class="notice fp-modal-pad">同一编号的来源涉及多个日期，请分别核对。</p>
          <p v-for="h in detail.hints" :key="h.alias" class="notice fp-modal-pad">{{ h.text }} · 映射版本{{ h.mapping_revision }}</p>

          <FinanceReviewNote :key="detail.id" :group="detail.id" :cursor="cursor" @changed="emit('changed')" @candidate="openRefundCandidate" />

          <article v-for="(o, n) in detail.observations" :key="n" class="finance-observation">
            <h3 class="num">来源 {{ n + 1 }}：{{ o.file }}</h3>
            <p class="inline-note num">{{ o.sheet || 'CSV' }} · 第{{ o.row }}行</p>
            <dl>
              <template v-for="(value, keyName) in o.raw" :key="keyName">
                <template v-if="keyName !== '_row' && keyName !== ''">
                  <dt>{{ keyName }}</dt>
                  <dd>{{ value === null || value === undefined || value === '' ? '—' : value }}</dd>
                </template>
              </template>
            </dl>
          </article>
        </section>
      </div>
    </Transition>

    <!-- Party Identity Modal -->
    <Transition name="modal-pop">
      <div v-if="edit" class="modal-backdrop finance-edit" @click.self="!busy && (edit = null)">
        <section class="modal finance-modal finance-party-modal" role="dialog" aria-modal="true" aria-labelledby="finance-party-title">
          <header class="fp-modal-head">
            <h2 id="finance-party-title">设置对方身份</h2>
            <button class="text-button" :disabled="busy" @click="edit = null">关闭设置</button>
          </header>
          <form class="fp-party-form" @submit.prevent="save">
            <label>
              平台
              <select v-model="edit.platform" aria-label="身份平台">
                <option value="wechat">微信</option>
                <option value="alipay">支付宝</option>
              </select>
            </label>
            <label>
              账单中的对方名称
              <input v-model="edit.alias" required maxlength="200" aria-label="对方名称" />
            </label>
            <label>
              与我的关系
              <select v-model="edit.relationship" aria-label="对方关系">
                <option v-for="(label, keyName) in relations" :key="keyName" :value="keyName">{{ label }}</option>
              </select>
            </label>
            <label>
              补充说明
              <textarea v-model="edit.notes" maxlength="1000" rows="3" aria-label="身份说明" />
            </label>
            <label class="finance-check">
              <input v-model="edit.active" type="checkbox" />
              <span>启用此身份映射</span>
            </label>
            <p class="inline-note">
              父母关系只在明确收入方向时提示家庭支持线索，仍需核对用途；本人关系不等于已完成转账配对。并发修改冲突时保留此表单，请关闭后重新打开最新版本进行比较。
            </p>
            <p v-if="error" class="form-error" role="alert">{{ error }}</p>
            <footer>
              <button class="primary fp-btn" :disabled="busy">{{ busy ? '保存中…' : '保存身份' }}</button>
            </footer>
          </form>
        </section>
      </div>
    </Transition>
  </div>
</template>

<style scoped>
.finance-page {
  display: grid;
  gap: var(--space-5);
  min-width: 0;
}
.num {
  font-variant-numeric: tabular-nums;
}
.eyebrow {
  margin: 0;
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 700;
  letter-spacing: .16em;
  text-transform: uppercase;
}
/* ── Editorial Header & Command Bar ──────────────────── */
.fp-header {
  display: grid;
  gap: var(--space-4);
}
.fp-header-top {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--space-4);
  flex-wrap: wrap;
}
.fp-brand {
  display: grid;
  gap: var(--space-1);
}
.fp-eyebrow-row {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.fp-brand h1 {
  margin: 0;
  font-size: var(--text-hero-title);
  letter-spacing: -.03em;
  line-height: 1.1;
  color: var(--ink);
}
.fp-back-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-pill);
  background: var(--surface);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 550;
  cursor: pointer;
  transition: border-color var(--motion-fast) var(--motion-ease), background var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease-spring);
}
.fp-back-pill:hover {
  border-color: var(--line-strong);
  background: var(--surface-2);
  color: var(--ink);
}
.fp-back-pill:active {
  transform: scale(.96);
}
.fp-command-right {
  display: grid;
  justify-items: end;
  gap: var(--space-1);
  max-width: 100%;
}
.fp-batch-pill {
  max-width: 100%;
  padding: var(--space-1) var(--space-2) var(--space-1) var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-pill);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
}
.fp-batch-label {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  font-size: var(--text-xs);
  font-weight: 600;
  color: var(--ink-2);
  margin: 0;
}
.fp-batch-count {
  padding: 2px var(--space-2);
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-3);
  font-size: var(--text-xs);
  white-space: nowrap;
}
.fp-batch-label select {
  min-height: 32px;
  min-width: 170px;
  max-width: min(360px, 60vw);
  padding: 2px var(--space-3) 2px var(--space-2);
  border: 0;
  border-radius: var(--radius-pill);
  background: var(--surface-2);
  color: var(--ink);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
}
.fp-batch-label select:focus {
  outline: none;
  box-shadow: var(--ring);
}
.fp-batch-hint {
  font-size: var(--text-xs);
  color: var(--ink-3);
}
/* ── Sliding Segmented Pill Navigation ───────────────── */
.fp-seg-tabs {
  position: relative;
  display: inline-flex;
  gap: 2px;
  max-width: 100%;
  padding: 4px;
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  border: 1px solid var(--line-soft);
  overflow-x: auto;
  scrollbar-width: none;
  justify-self: start;
}
.fp-seg-tabs::-webkit-scrollbar {
  display: none;
}
.fp-seg-tabs button {
  position: relative;
  z-index: 1;
  min-height: 36px;
  padding: 0 var(--space-5);
  border: 0;
  border-radius: var(--radius-pill);
  background: transparent;
  color: var(--ink-3);
  font-size: var(--text-sm);
  font-weight: 600;
  white-space: nowrap;
  cursor: pointer;
  transition: color var(--motion-control) var(--motion-ease), transform var(--motion-fast) var(--motion-ease-spring);
}
.fp-seg-tabs button:hover {
  color: var(--ink);
}
.fp-seg-tabs button:active {
  transform: scale(.96);
}
.fp-seg-tabs button.selected {
  color: var(--ink);
}
.fp-seg-tabs button:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: -2px;
}
.fp-tab-slider {
  position: absolute;
  top: 4px;
  bottom: 4px;
  left: 0;
  width: var(--w, 0);
  transform: translateX(var(--x, 0));
  border-radius: var(--radius-pill);
  background: var(--surface);
  box-shadow: var(--shadow-sm);
  opacity: 0;
  pointer-events: none;
  transition: transform var(--motion-control) var(--motion-ease-spring), width var(--motion-control) var(--motion-ease), opacity var(--motion-fast) var(--motion-ease);
}
.fp-tab-slider.ready {
  opacity: 1;
}
.fp-notice {
  margin: 0;
}
.fp-tab-stage {
  display: grid;
  gap: var(--space-5);
  min-width: 0;
}
/* Tab & Submode Transitions */
.finance-tab-enter-active,
.finance-tab-leave-active,
.finance-sub-enter-active,
.finance-sub-leave-active {
  transition: opacity var(--motion-control) var(--motion-ease), transform var(--motion-control) var(--motion-ease);
}
.finance-tab-enter-from,
.finance-sub-enter-from {
  opacity: 0;
  transform: translateY(8px);
}
.finance-tab-leave-to,
.finance-sub-leave-to {
  opacity: 0;
  transform: translateY(-4px);
}
.fp-btn {
  transition: transform var(--motion-fast) var(--motion-ease-spring), background var(--motion-fast) var(--motion-ease), border-color var(--motion-fast) var(--motion-ease);
}
.fp-btn:active:not(:disabled) {
  transform: scale(.97);
}
/* ── Transactions: Manual Date Stepper ───────────────── */
.manual-finance-entry {
  padding: var(--space-5);
  border-radius: var(--radius-xl);
  display: grid;
  gap: var(--space-3);
}
.mf-date-bar {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-4);
  flex-wrap: wrap;
}
.mf-date-bar h2 {
  margin: var(--space-1) 0;
  font-size: var(--text-xl);
}
.mf-date-desc {
  margin: 0;
  color: var(--ink-3);
  font-size: var(--text-xs);
  line-height: 1.6;
}
.mf-date-stepper {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
  padding: 4px;
  border: 1px solid var(--line);
  border-radius: var(--radius-pill);
  background: var(--surface-2);
}
.step-btn {
  width: 32px;
  height: 32px;
  border: 0;
  border-radius: var(--radius-pill);
  background: var(--surface);
  color: var(--ink-2);
  font-size: var(--text-xl);
  line-height: 1;
  cursor: pointer;
  box-shadow: var(--shadow-xs);
  transition: background var(--motion-fast) var(--motion-ease), color var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease-spring);
}
.step-btn:hover {
  background: var(--accent-soft);
  color: var(--accent-ink);
}
.step-btn:active {
  transform: scale(.92);
}
.mf-date-stepper input {
  min-height: 32px;
  padding: 2px var(--space-2);
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink);
  font: inherit;
  font-size: var(--text-sm);
  font-weight: 600;
}
.mf-date-stepper input:focus {
  outline: none;
  box-shadow: var(--ring);
}
.today-btn {
  min-height: 30px;
  padding: 0 var(--space-3);
  border: 0;
  border-radius: var(--radius-pill);
  background: var(--accent-soft);
  color: var(--accent-ink);
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
  transition: background var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease-spring);
}
.today-btn:hover {
  background: var(--accent-soft-2);
}
.today-btn:active {
  transform: scale(.95);
}
/* ── Accounts Card Grid ──────────────────────────────── */
.finance-account-overview {
  padding: var(--space-6);
  border-radius: var(--radius-xl);
  display: grid;
  gap: var(--space-5);
}
.fp-acc-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-4);
  flex-wrap: wrap;
}
.fp-acc-head h2 {
  margin: var(--space-1) 0;
  font-size: var(--text-2xl);
}
.fp-acc-head p:last-child {
  margin: 0;
  color: var(--ink-3);
  font-size: var(--text-xs);
  line-height: 1.65;
}
.fp-account-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(min(100%, 280px), 1fr));
  gap: var(--space-4);
}
.fp-account-card {
  display: grid;
  align-content: start;
  gap: var(--space-3);
  padding: var(--space-5);
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  background: var(--surface-2);
  transition: transform var(--motion-control) var(--motion-ease-spring), border-color var(--motion-fast) var(--motion-ease), box-shadow var(--motion-control) var(--motion-ease);
}
.fp-account-card:hover {
  transform: translateY(-2px);
  border-color: var(--line-strong);
  box-shadow: var(--shadow-sm);
}
.fp-account-card.inactive {
  opacity: .72;
}
.fp-acc-top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-2);
}
.fp-acc-top strong,
.fp-acc-top h2 {
  margin: 0;
  font-size: var(--text-lg);
  color: var(--ink);
  overflow-wrap: anywhere;
}
.fp-acc-state {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: var(--text-xs);
  color: var(--ink-3);
  white-space: nowrap;
}
.fp-status-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--ink-4);
}
.fp-status-dot.active {
  background: var(--success);
}
.fp-acc-badges {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.fp-pill {
  display: inline-flex;
  align-items: center;
  padding: 2px var(--space-3);
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 600;
}
.fp-pill.platform {
  background: var(--accent-soft);
  color: var(--accent-ink);
}
.fp-pill.self {
  background: var(--signal-soft);
  color: var(--signal-ink);
}
.fp-acc-note {
  margin: 0;
  color: var(--ink-2);
  font-size: var(--text-xs);
  line-height: 1.65;
  overflow-wrap: anywhere;
}
/* ── Organize: Bill Import Card ──────────────────────── */
.finance-upload {
  display: grid;
  grid-template-columns: minmax(250px, 1fr) minmax(280px, .95fr);
  gap: var(--space-4) var(--space-6);
  padding: var(--space-6);
  border: 1px solid var(--line);
  border-radius: var(--radius-xl);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
}
.finance-upload-copy h2 {
  margin: var(--space-1) 0 var(--space-2);
  color: var(--ink);
  font-size: var(--text-2xl);
  letter-spacing: -.02em;
}
.finance-upload-copy > p:last-child {
  margin: 0;
  color: var(--ink-2);
  font-size: var(--text-sm);
  line-height: 1.7;
}
.finance-dropzone {
  display: flex;
  min-height: 124px;
  padding: var(--space-5);
  cursor: pointer;
  align-items: center;
  justify-content: center;
  flex-direction: column;
  gap: var(--space-2);
  border: 1.5px dashed var(--line-strong);
  border-radius: var(--radius-lg);
  background: var(--surface-2);
  color: var(--ink-2);
  text-align: center;
  transition: border-color var(--motion-control) var(--motion-ease), background var(--motion-control) var(--motion-ease), box-shadow var(--motion-control) var(--motion-ease), transform var(--motion-fast) var(--motion-ease-spring);
}
.dropzone-icon {
  color: var(--accent);
  transition: transform var(--motion-control) var(--motion-ease-spring);
}
.finance-dropzone:hover,
.finance-dropzone:focus-visible {
  border-color: var(--accent);
  background: var(--accent-soft);
  outline: none;
}
.finance-dropzone:hover .dropzone-icon,
.finance-dropzone.dragging .dropzone-icon {
  transform: translateY(-3px);
}
.finance-dropzone.dragging {
  border-color: var(--accent);
  background: var(--accent-soft);
  box-shadow: var(--ring);
  transform: scale(1.01);
}
.finance-dropzone.disabled {
  cursor: wait;
  opacity: .72;
}
.finance-dropzone strong {
  font-size: var(--text-md);
  color: var(--ink);
}
.finance-dropzone span {
  color: var(--ink-3);
  font-size: var(--text-xs);
}
.finance-upload-note,
.finance-upload-error {
  grid-column: 1 / -1;
  margin: 0;
}
.finance-upload-result {
  grid-column: 1 / -1;
  display: flex;
  align-items: center;
  gap: var(--space-3) var(--space-5);
  justify-content: space-between;
  flex-wrap: wrap;
  padding: var(--space-4) var(--space-5);
  border: 1px solid var(--accent-line);
  border-radius: var(--radius-md);
  background: var(--surface-2);
}
.upload-result-meta {
  display: grid;
  gap: 4px;
  color: var(--ink);
}
.upload-result-meta span,
.finance-upload-result li {
  color: var(--ink-2);
  font-size: var(--text-xs);
  line-height: 1.55;
}
.finance-upload-result ul {
  flex: 1 1 260px;
  margin: 0;
  padding-left: var(--space-5);
}
.upload-result-actions {
  display: flex;
  gap: var(--space-2);
}
.visually-hidden {
  position: absolute;
  width: 1px;
  height: 1px;
  padding: 0;
  margin: -1px;
  overflow: hidden;
  clip: rect(0, 0, 0, 0);
  white-space: nowrap;
  border: 0;
}
/* ── Organize: Relationship Discovery Card ───────────── */
.relationship-entry {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-5);
  padding: var(--space-5) var(--space-6);
  border: 1px solid var(--line);
  border-radius: var(--radius-xl);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
}
.rel-entry-copy {
  max-width: 760px;
  display: grid;
  gap: var(--space-2);
}
.relationship-entry h2,
.relationship-panel h2 {
  margin: 0;
  color: var(--ink);
  font-size: var(--text-xl);
}
.relationship-entry p,
.relationship-panel header p {
  margin: 0;
  color: var(--ink-2);
  font-size: var(--text-sm);
  line-height: 1.65;
}
.rel-mini-pills {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
  margin-top: var(--space-1);
}
.rel-mini-pills span {
  padding: 3px var(--space-3);
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 550;
}
.relationship-entry-action {
  display: flex;
  flex: 0 0 auto;
  flex-direction: column;
  align-items: flex-end;
  gap: var(--space-2);
}
.relationship-entry-action strong {
  color: var(--ink);
  font-size: var(--text-md);
  white-space: nowrap;
}
/* ── Organize: Expandable Tools Workspace ────────────── */
.finance-tools {
  padding: var(--space-5) var(--space-6);
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-xl);
  box-shadow: var(--shadow-xs);
}
.finance-tools > summary {
  cursor: pointer;
  display: flex;
  align-items: center;
  gap: var(--space-3);
  font-size: var(--text-lg);
  font-weight: 700;
  color: var(--ink);
  list-style: none;
}
.finance-tools > summary::-webkit-details-marker {
  display: none;
}
.finance-tools > summary::after {
  content: '▾';
  margin-left: auto;
  color: var(--ink-3);
  transition: transform var(--motion-control) var(--motion-ease);
}
.finance-tools[open] > summary::after {
  transform: rotate(180deg);
}
.tools-hint {
  font-size: var(--text-xs);
  font-weight: 500;
  color: var(--ink-3);
}
.tools-body {
  margin-top: var(--space-4);
  padding-top: var(--space-4);
  border-top: 1px solid var(--line-soft);
  display: grid;
  gap: var(--space-5);
}
.tools-intro {
  margin: 0;
  font-size: var(--text-sm);
  color: var(--ink-3);
}
.finance-intake {
  padding: var(--space-5);
  background: var(--surface-2);
  display: grid;
  gap: var(--space-3);
}
.finance-intake .section-heading,
.finance-intake .module-toolbar,
.finance-intake .inline-note {
  margin-bottom: 0;
}
.fp-batch-list {
  display: grid;
  gap: var(--space-2);
}
.finance-batch {
  display: flex;
  gap: var(--space-3);
  align-items: center;
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface);
  font-size: var(--text-sm);
  flex-wrap: wrap;
  transition: border-color var(--motion-fast) var(--motion-ease);
}
.finance-batch.active {
  border-color: var(--accent-line);
  background: var(--accent-soft);
}
.fp-batch-stats {
  color: var(--ink-3);
  font-size: var(--text-xs);
  margin-left: auto;
}
.submode-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.submode-switch {
  display: inline-flex;
  gap: 2px;
  padding: 3px;
  border-radius: var(--radius-md);
  background: var(--surface-3);
  max-width: 100%;
  overflow-x: auto;
  scrollbar-width: none;
}
.submode-switch::-webkit-scrollbar {
  display: none;
}
.submode-switch button {
  min-height: 34px;
  padding: 0 var(--space-3);
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 600;
  white-space: nowrap;
  cursor: pointer;
  transition: background var(--motion-fast) var(--motion-ease), color var(--motion-fast) var(--motion-ease), box-shadow var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease-spring);
}
.submode-switch button:hover {
  color: var(--ink);
}
.submode-switch button:active {
  transform: scale(.96);
}
.submode-switch button.selected {
  background: var(--surface);
  color: var(--ink);
  box-shadow: var(--shadow-xs);
}
.fp-loading-pill {
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.submode-stage {
  display: grid;
  gap: var(--space-4);
  min-width: 0;
}
.finance-filters {
  margin-bottom: 0;
  flex-wrap: wrap;
}
.finance-filters input {
  flex: 1 1 180px;
  min-width: 120px;
}
.finance-table {
  overflow-x: auto;
  border-radius: var(--radius-md);
}
.finance-table table {
  width: 100%;
  margin: 0;
  border-collapse: collapse;
  font-size: var(--text-sm);
}
.finance-table th {
  text-align: left;
  padding: var(--space-3) var(--space-4);
  background: var(--surface-2);
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 600;
  border-bottom: 1px solid var(--line);
  white-space: nowrap;
}
.finance-table td {
  text-align: left;
  padding: var(--space-3) var(--space-4);
  border-bottom: 1px solid var(--line-soft);
  vertical-align: top;
  min-width: 108px;
  max-width: 240px;
  overflow-wrap: anywhere;
  transition: background var(--motion-fast) var(--motion-ease);
}
.finance-table tbody tr:hover td {
  background: var(--surface-2);
}
.finance-table small {
  display: block;
  color: var(--ink-3);
  margin-top: var(--space-1);
  line-height: 1.55;
  font-size: var(--text-xs);
}
.fp-table-actions {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--space-2);
}
/* ── Relationships Submode ───────────────────────────── */
.relationship-panel {
  padding: var(--space-5);
  display: grid;
  gap: var(--space-4);
}
.relationship-panel > header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--space-4);
}
.relationship-summary {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  flex-wrap: wrap;
}
.relationship-summary strong,
.relationship-summary span {
  padding: var(--space-1) var(--space-3);
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 600;
}
.relationship-summary strong {
  background: var(--brand-ink);
  color: var(--on-brand);
}
.relationship-refund-empty {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-4);
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--warning-line);
  border-radius: var(--radius-md);
  background: var(--warning-bg);
}
.relationship-refund-empty strong {
  color: var(--warning);
  font-size: var(--text-sm);
}
.relationship-refund-empty p {
  margin: var(--space-1) 0 0;
  color: var(--ink-2);
  font-size: var(--text-xs);
  line-height: 1.55;
}
.relationship-list {
  display: grid;
  gap: var(--space-2);
}
.relationship-list article {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-4);
  padding: var(--space-4);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface-2);
  transition: border-color var(--motion-fast) var(--motion-ease);
}
.relationship-list article:hover {
  border-color: var(--line-strong);
}
.relationship-label {
  display: grid;
  grid-template-columns: auto auto;
  align-items: center;
  gap: 4px var(--space-3);
  min-width: 0;
}
.relationship-label > span {
  width: max-content;
  padding: 2px var(--space-2);
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 600;
}
.relationship-label strong {
  color: var(--ink);
  font-size: var(--text-md);
}
.relationship-label small {
  grid-column: 1 / -1;
  color: var(--ink-3);
  font-size: var(--text-xs);
  line-height: 1.55;
  overflow-wrap: anywhere;
}
.relationship-sources {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: var(--space-2);
}
/* ── Parties Submode ─────────────────────────────────── */
.fp-party-intro {
  margin: 0;
  flex: 1 1 280px;
}
.fp-party-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(min(100%, 320px), 1fr));
  gap: var(--space-3);
}
.finance-party {
  padding: var(--space-5);
  display: grid;
  align-content: space-between;
  gap: var(--space-4);
  transition: border-color var(--motion-fast) var(--motion-ease), box-shadow var(--motion-control) var(--motion-ease), transform var(--motion-control) var(--motion-ease-spring);
}
.finance-party:hover {
  border-color: var(--line-strong);
  box-shadow: var(--shadow-sm);
  transform: translateY(-1px);
}
.fp-party-body {
  display: grid;
  gap: var(--space-2);
}
.fp-party-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  padding-top: var(--space-3);
  border-top: 1px solid var(--line-soft);
}
/* ── Modals ──────────────────────────────────────────── */
.modal-backdrop {
  position: fixed;
  inset: 0;
  background: var(--overlay);
  -webkit-backdrop-filter: blur(6px);
  backdrop-filter: blur(6px);
  z-index: 70;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: var(--space-5);
}
.finance-edit {
  z-index: 120;
}
.finance-modal {
  max-height: 90vh;
  overflow-y: auto;
  overflow-wrap: anywhere;
  width: min(820px, 100%);
  padding: 0 0 var(--space-5);
  border-radius: var(--radius-xl);
  background: var(--surface);
  box-shadow: var(--shadow-pop);
}
.finance-party-modal {
  width: min(560px, 100%);
}
.fp-modal-head {
  position: sticky;
  top: 0;
  z-index: 2;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-4);
  padding: var(--space-5) var(--space-6);
  background: var(--surface);
  border-bottom: 1px solid var(--line-soft);
}
.fp-modal-head h2 {
  margin: 0;
  font-size: var(--text-xl);
}
.fp-modal-head-actions {
  display: flex;
  align-items: center;
  gap: var(--space-3);
}
.fp-modal-meta {
  margin: var(--space-4) var(--space-6) 0;
  font-size: var(--text-sm);
  font-weight: 600;
  color: var(--ink);
}
.fp-modal-pad {
  margin: var(--space-3) var(--space-6) 0;
}
.fp-modal-chips {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
  margin: var(--space-4) var(--space-6) 0;
}
.finance-observation {
  margin: var(--space-4) var(--space-6) 0;
  padding: var(--space-4);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface-2);
}
.finance-observation h3 {
  margin: 0 0 var(--space-1);
  font-size: var(--text-md);
}
.finance-observation .inline-note {
  margin-bottom: var(--space-3);
}
.finance-observation dl {
  display: grid;
  grid-template-columns: 120px minmax(0, 1fr);
  gap: var(--space-2) var(--space-3);
  margin: 0;
  font-size: var(--text-sm);
}
.finance-observation dt {
  color: var(--ink-3);
  font-size: var(--text-xs);
}
.finance-observation dd {
  margin: 0;
  white-space: pre-wrap;
}
.fp-party-form {
  padding: var(--space-4) var(--space-6) 0;
  display: grid;
  gap: var(--space-3);
}
.fp-party-form label {
  margin: 0;
}
.finance-check {
  display: inline-flex;
  flex-direction: row !important;
  align-items: center;
  gap: var(--space-2);
}
.finance-check input {
  width: auto;
}
/* Transitions */
.fp-fade-enter-active,
.fp-fade-leave-active,
.fp-reveal-enter-active,
.fp-reveal-leave-active {
  transition: opacity var(--motion-control) var(--motion-ease), transform var(--motion-control) var(--motion-ease);
}
.fp-fade-enter-from,
.fp-fade-leave-to,
.fp-reveal-enter-from,
.fp-reveal-leave-to {
  opacity: 0;
  transform: translateY(-4px);
}
.modal-pop-enter-active,
.modal-pop-leave-active {
  transition: opacity var(--motion-control) var(--motion-ease);
}
.modal-pop-enter-active .modal,
.modal-pop-leave-active .modal {
  transition: transform var(--motion-control) var(--motion-ease-spring), opacity var(--motion-control) var(--motion-ease);
}
.modal-pop-enter-from,
.modal-pop-leave-to {
  opacity: 0;
}
.modal-pop-enter-from .modal,
.modal-pop-leave-to .modal {
  opacity: 0;
  transform: translateY(10px) scale(.97);
}
@media (max-width: 780px) {
  .fp-command-right {
    justify-items: start;
    width: 100%;
  }
  .fp-batch-pill {
    width: 100%;
    box-sizing: border-box;
  }
  .fp-batch-label {
    flex-wrap: wrap;
  }
  .fp-batch-label select {
    flex: 1;
    max-width: 100%;
  }
  .finance-upload {
    grid-template-columns: 1fr;
    padding: var(--space-5);
  }
}
@media (max-width: 650px) {
  .fp-seg-tabs button {
    padding: 0 var(--space-3);
  }
  .manual-finance-entry,
  .finance-account-overview,
  .finance-tools {
    padding: var(--space-4);
    border-radius: var(--radius-lg);
  }
  .mf-date-stepper {
    width: 100%;
    justify-content: space-between;
  }
  .relationship-entry,
  .relationship-panel > header,
  .relationship-refund-empty,
  .relationship-list article {
    align-items: stretch;
    flex-direction: column;
  }
  .relationship-entry-action {
    align-items: flex-start;
  }
  .relationship-sources {
    justify-content: flex-start;
  }
  .tools-hint {
    display: none;
  }
  .modal-backdrop {
    padding: var(--space-3);
    align-items: flex-end;
  }
  .fp-modal-head,
  .fp-party-form {
    padding-left: var(--space-4);
    padding-right: var(--space-4);
  }
  .fp-modal-meta,
  .fp-modal-pad,
  .fp-modal-chips,
  .finance-observation {
    margin-left: var(--space-4);
    margin-right: var(--space-4);
  }
  .finance-observation dl {
    grid-template-columns: 1fr;
    gap: var(--space-1);
  }
}
@media (prefers-reduced-motion: reduce) {
  .finance-page *,
  .finance-page *::before,
  .finance-page *::after {
    animation: none !important;
    transition: none !important;
    scroll-behavior: auto !important;
  }
}
</style>
