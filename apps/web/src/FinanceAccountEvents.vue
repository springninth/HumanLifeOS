<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { request } from './api'

type Platform = 'wechat' | 'alipay'
type Account = { id: string; platform: Platform; name: string; owner: 'self' | 'other' | 'unknown'; active: boolean }
type GroupRef = { batch_id: string; group_id: string }
type Observation = {
  batch_id: string
  source_batch: string
  content_hash: string
  group_id: string
  source_key: string
  file: string
  sheet: string | null
  row: number
  normalized: { time: string; amount: string; status: string; direction: string }
  raw: Record<string, unknown>
  counterparty: string
}
type RefundEvidence = {
  mode: 'source_hint_only'
  has_hint: boolean
  refund_amounts: string[]
  payment_amounts: string[]
  status_values: string[]
  amount_relation: 'none' | 'equal' | 'partial' | 'exceeds' | 'ambiguous'
  unparseable_refund_values: string[]
}
type EventItem = {
  event_key: string
  account_id: string
  platform: Platform
  transaction_id: string
  direction: string
  first_time: string
  last_time: string
  dates: string[]
  amounts: string[]
  statuses: string[]
  observation_count: number
  batch_count: number
  source_count: number
  variant_count: number
  group_refs: GroupRef[]
  refund_evidence?: RefundEvidence | null
  observations?: Observation[]
}
type Summary = {
  event_count: number
  repeated_count: number
  variant_count: number
  observation_count: number
  batch_count: number
  source_count: number
  refund_hint_count?: number
}
type Result = { account: Account | null; summary: Summary; items: EventItem[]; total: number; mode: 'source_events_only' }

const props = defineProps<{ cursor: number }>()
const emit = defineEmits<{ group: [ref: GroupRef]; day: [date: string, batch: string]; accounts: [] }>()

const accounts = ref<Account[]>([])
const accountId = ref('')
const result = ref<Result | null>(null)
const filter = ref<'all' | 'repeated' | 'variants' | 'refund'>('all')
const q = ref('')
const offset = ref(0)
const loading = ref(false)
const error = ref('')
const detail = ref<EventItem | null>(null)
const detailLoading = ref(false)
const pageSize = 50
const platforms: Record<Platform, string> = { wechat: '微信', alipay: '支付宝' }
const filterTabs = [
  { key: 'all', label: '全部来源事件' },
  { key: 'repeated', label: '多份观察' },
  { key: 'variants', label: '多种记录版本' },
  { key: 'refund', label: '有退款来源线索' }
] as const

let generation = 0
let detailGeneration = 0

const selfAccounts = computed(() => accounts.value.filter(account => account.active && account.owner === 'self'))
function accountLabel(account: Account) {
  return `${platforms[account.platform]} · ${account.name}`
}
function invalidateDetail() {
  detailGeneration++
  detail.value = null
  detailLoading.value = false
}

async function loadAccounts() {
  const n = ++generation
  invalidateDetail()
  result.value = null
  loading.value = true
  error.value = ''
  try {
    const response = await request<{ items: Account[] }>('/finance/accounts')
    if (n !== generation) return
    accounts.value = response.items
    const eligible = response.items.filter(account => account.active && account.owner === 'self')
    if (accountId.value && !eligible.some(account => account.id === accountId.value)) accountId.value = ''
    if (!accountId.value && eligible.length) accountId.value = eligible[0]!.id
    if (!accountId.value) return
    await loadEvents(n)
  } catch (e) {
    if (n === generation) error.value = (e as Error).message
  } finally {
    if (n === generation) loading.value = false
  }
}

async function loadEvents(expected?: number) {
  const n = expected ?? ++generation
  invalidateDetail()
  result.value = null
  if (!accountId.value) {
    error.value = ''
    return
  }
  loading.value = true
  error.value = ''
  try {
    const params = new URLSearchParams({ account: accountId.value, filter: filter.value, q: q.value, offset: String(offset.value) })
    const response = await request<Result>('/finance/account-events?' + params)
    if (n === generation) result.value = response
  } catch (e) {
    if (n === generation) error.value = (e as Error).message
  } finally {
    if (n === generation) loading.value = false
  }
}

function search() {
  offset.value = 0
  void loadEvents()
}
function chooseAccount() {
  offset.value = 0
  void loadEvents()
}
function setFilter(next: 'all' | 'repeated' | 'variants' | 'refund') {
  if (filter.value === next) return
  filter.value = next
}

async function open(item: EventItem) {
  const n = ++detailGeneration
  detail.value = null
  detailLoading.value = true
  error.value = ''
  try {
    const response = await request<{ item: EventItem }>(
      '/finance/account-events/' + encodeURIComponent(item.event_key) + '?account=' + encodeURIComponent(accountId.value)
    )
    if (n === detailGeneration) detail.value = response.item
  } catch (e) {
    if (n === detailGeneration) error.value = (e as Error).message
  } finally {
    if (n === detailGeneration) detailLoading.value = false
  }
}

function closeDetail() {
  invalidateDetail()
}
function showGroup(refItem: GroupRef) {
  closeDetail()
  emit('group', refItem)
}
function groupLabel(refItem: GroupRef) {
  return detail.value?.observations?.find(observation => observation.batch_id === refItem.batch_id)?.source_batch?.trim() || refItem.batch_id
}
function eventDate(observation: Observation) {
  return observation.normalized.time?.slice(0, 10) || ''
}
function showDay(observation: Observation) {
  const date = eventDate(observation)
  if (!date) return
  closeDetail()
  emit('day', date, observation.batch_id)
}

const relationLabels: Record<RefundEvidence['amount_relation'], string> = {
  none: '未形成金额关系',
  equal: '候选金额相等',
  partial: '候选退款金额较少',
  exceeds: '候选退款金额较多',
  ambiguous: '金额关系不明'
}
function refundEvidence(item: EventItem) {
  return item.refund_evidence?.has_hint ? item.refund_evidence : null
}

function onKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape' && (detail.value || detailLoading.value)) {
    closeDetail()
  }
}

watch([filter], search)
watch(() => props.cursor, () => { void loadAccounts() })
onMounted(() => {
  window.addEventListener('keydown', onKeydown)
  void loadAccounts()
})
onUnmounted(() => {
  window.removeEventListener('keydown', onKeydown)
})
</script>

<template>
  <section class="account-events">
    <p class="ae-scope-note">这里只读查看已绑定本人账户的来源事件，会跨所有已保存批次核对相同平台、流水号和收支方向。它不是正式消费，也不等于净支出；金额、状态或日期差异会完整保留。</p>
    <p v-if="error" class="error-banner" role="alert">{{ error }}</p>

    <section class="panel account-event-intro">
      <div class="section-heading">
        <div>
          <p class="ae-eyebrow">跨批次追溯</p>
          <h2>账户内来源事件</h2>
          <p class="ae-sub">先选本人且启用的账户，再从来源观察追溯每一批原始行。</p>
        </div>
        <button type="button" class="secondary ae-btn" @click="emit('accounts')">账户与来源</button>
      </div>

      <div v-if="!selfAccounts.length && !loading" class="empty">
        <h3>还没有可读取的本人账户</h3>
        <p>请先到“账户与来源”创建并启用账户，标记所有人为“本人”，再将账单来源绑定到该账户。这里不会自动猜测账户归属或创建正式数据。</p>
        <button type="button" class="primary" @click="emit('accounts')">前往账户与来源</button>
      </div>

      <label v-else class="ae-picker">
        <span>本人账户</span>
        <select v-model="accountId" aria-label="选择本人账户" :disabled="loading" @change="chooseAccount">
          <option v-for="account in selfAccounts" :key="account.id" :value="account.id">{{ accountLabel(account) }}</option>
        </select>
      </label>
    </section>

    <template v-if="accountId">
      <div v-if="result" class="event-stats">
        <article class="ae-stat">
          <span>来源事件</span>
          <strong class="num">{{ result.summary.event_count.toLocaleString() }}</strong>
        </article>
        <article class="ae-stat">
          <span>多份观察</span>
          <strong class="num">{{ result.summary.repeated_count.toLocaleString() }}</strong>
        </article>
        <article class="ae-stat">
          <span>多种记录版本</span>
          <strong class="num">{{ result.summary.variant_count.toLocaleString() }}</strong>
        </article>
        <article class="ae-stat">
          <span>原始观察</span>
          <strong class="num">{{ result.summary.observation_count.toLocaleString() }}</strong>
        </article>
        <article class="ae-stat">
          <span>覆盖批次</span>
          <strong class="num">{{ result.summary.batch_count.toLocaleString() }}</strong>
        </article>
        <article class="ae-stat">
          <span>来源流</span>
          <strong class="num">{{ result.summary.source_count.toLocaleString() }}</strong>
        </article>
        <article class="ae-stat refund-stat">
          <span>退款来源线索（非配对）</span>
          <strong class="num">{{ (result.summary.refund_hint_count ?? 0).toLocaleString() }}</strong>
        </article>
      </div>

      <form class="event-filters" @submit.prevent="search">
        <div class="ae-seg" role="group" aria-label="来源事件筛选">
          <button
            v-for="tab in filterTabs"
            :key="tab.key"
            type="button"
            :class="['ae-seg-btn', { active: filter === tab.key }]"
            :aria-pressed="filter === tab.key"
            @click="setFilter(tab.key)"
          >
            {{ tab.label }}
          </button>
        </div>
        <div class="ae-search-box">
          <input v-model="q" maxlength="200" aria-label="搜索来源事件" placeholder="搜索流水号、状态或金额" />
          <button type="submit" class="secondary ae-btn" :disabled="loading">搜索</button>
          <span v-if="loading" class="ae-loading-text" role="status">读取中…</span>
        </div>
      </form>

      <p v-if="result" class="ae-sub num">筛选后 {{ result.total.toLocaleString() }} 个来源事件。相同事件仍按每个批次和原始来源保留，不会合并为正式交易。</p>

      <div v-if="result" class="panel event-table">
        <table>
          <thead>
            <tr>
              <th>时间 / 平台</th>
              <th>流水号 / 收支</th>
              <th>金额与状态</th>
              <th>覆盖范围</th>
              <th>操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in result.items" :key="item.event_key">
              <td class="num">
                {{ item.first_time === item.last_time ? item.last_time : item.first_time + ' 至 ' + item.last_time }}
                <small><span class="ae-platform-tag">{{ platforms[item.platform] }}</span></small>
              </td>
              <td>
                <span class="num">{{ item.transaction_id }}</span>
                <small>{{ item.direction || '未标注' }}</small>
                <span v-if="refundEvidence(item)" class="refund-badge">退款线索</span>
              </td>
              <td class="num">
                <strong>{{ item.amounts.join(' / ') || '—' }}</strong>
                <small>{{ item.statuses.join(' / ') || '未记载' }}<span v-if="item.variant_count > 1"> · {{ item.variant_count }} 种记录版本</span></small>
              </td>
              <td class="num">{{ item.observation_count }} 份观察 · {{ item.batch_count }} 批次 · {{ item.source_count }} 来源流</td>
              <td>
                <button type="button" class="text-button" @click="open(item)">查看原始证据</button>
              </td>
            </tr>
          </tbody>
        </table>
        <div v-if="!result.items.length && !loading" class="empty">
          <p>当前筛选下没有来源事件。它只反映已绑定这个本人账户的来源，不代表没有消费或没有账单。</p>
        </div>
      </div>

      <div v-if="result && result.total > pageSize" class="pagination num">
        <button type="button" :disabled="offset === 0 || loading" @click="offset -= pageSize; loadEvents()">上一页</button>
        <span>{{ offset + 1 }}–{{ Math.min(offset + pageSize, result.total) }} / {{ result.total }}</span>
        <button type="button" :disabled="offset + pageSize >= result.total || loading" @click="offset += pageSize; loadEvents()">下一页</button>
      </div>
    </template>

    <Transition name="modal-pop">
      <div v-if="detail || detailLoading" class="modal-backdrop" @click.self="closeDetail">
        <section class="modal account-event-modal" role="dialog" aria-modal="true" aria-labelledby="account-event-title">
          <header class="ae-modal-head">
            <h2 id="account-event-title">来源事件原始证据</h2>
            <button type="button" class="text-button" @click="closeDetail">关闭</button>
          </header>
          <p v-if="detailLoading" class="ae-modal-pad ae-sub" role="status">正在读取每批原始证据…</p>
          <template v-else-if="detail">
            <p class="ae-modal-pad ae-modal-meta num">{{ platforms[detail.platform] }} · {{ detail.transaction_id }} · {{ detail.direction || '未标注' }}</p>
            <p class="ae-modal-pad ae-sub">金额：{{ detail.amounts.join(' / ') || '—' }}；状态：{{ detail.statuses.join(' / ') || '未记载' }}。以下每行都保留其批次、来源文件及原列，差异不自动裁决。</p>

            <section v-if="refundEvidence(detail)" class="refund-evidence">
              <h3>退款来源线索</h3>
              <p class="ae-sub">仅是来源字段提示；多个版本分别列出且不相加，未与原支付确认配对，也不用于计算净支出。</p>
              <dl>
                <dt>来源行交易金额</dt>
                <dd class="num">{{ refundEvidence(detail)?.payment_amounts.join(' / ') || '未识别' }}</dd>
                <dt>退款列候选金额</dt>
                <dd class="num">{{ refundEvidence(detail)?.refund_amounts.join(' / ') || '未记载' }}</dd>
                <dt>退款状态</dt>
                <dd>{{ refundEvidence(detail)?.status_values.join(' / ') || '未记载' }}</dd>
                <dt>候选金额关系</dt>
                <dd>
                  {{ relationLabels[refundEvidence(detail)!.amount_relation] || '金额关系不明' }}
                  <span v-if="refundEvidence(detail)?.amount_relation === 'ambiguous'">（候选值不唯一或无法可靠比较）</span>
                </dd>
                <template v-if="refundEvidence(detail)?.unparseable_refund_values.length">
                  <dt>无法解析的退款原值</dt>
                  <dd>{{ refundEvidence(detail)?.unparseable_refund_values.join(' / ') }}</dd>
                </template>
              </dl>
              <p class="source-hint">这是候选关系提示，不表示已配对或已确认退款。请查看下方每一条账单原行中的退款列。</p>
            </section>

            <section class="event-groups">
              <h3>已有编号组来源</h3>
              <p class="ae-sub">原组按旧口径显示全部观察，账户归属请以本页逐条证据为准。</p>
              <div class="ae-group-btns">
                <button v-for="refItem in detail.group_refs" :key="refItem.batch_id + refItem.group_id" type="button" class="secondary ae-btn" @click="showGroup(refItem)">
                  打开 {{ groupLabel(refItem) }} 的来源组
                </button>
              </div>
            </section>

            <article
              v-for="(observation, index) in detail.observations"
              :key="observation.batch_id + observation.source_key + observation.row + index"
              class="event-observation"
            >
              <div class="section-heading">
                <div>
                  <h3>证据 {{ index + 1 }}：{{ observation.file }}</h3>
                  <p class="ae-sub num">批次 {{ observation.source_batch || observation.batch_id }} · {{ observation.sheet || 'CSV' }} · 第{{ observation.row }}行 · {{ observation.counterparty || '未记载对方' }}</p>
                </div>
                <button type="button" class="secondary ae-btn" :disabled="!eventDate(observation)" @click="showDay(observation)">
                  查看 {{ eventDate(observation) || '这一天' }} 的素材
                </button>
              </div>
              <p class="ae-sub">每日素材仍按单批旧组展示，可能含其他账户；账户范围以本页逐条证据为准。</p>
              <dl>
                <dt>标准化时间</dt>
                <dd class="num">{{ observation.normalized.time || '—' }}</dd>
                <dt>标准化金额</dt>
                <dd class="num">{{ observation.normalized.amount || '—' }}</dd>
                <dt>标准化状态</dt>
                <dd>{{ observation.normalized.status || '—' }}</dd>
                <dt>收支方向</dt>
                <dd>{{ observation.normalized.direction || '—' }}</dd>
                <template v-for="(value, key) in observation.raw" :key="key">
                  <template v-if="key !== '_row' && key !== ''">
                    <dt>{{ key }}</dt>
                    <dd>{{ value === null || value === undefined || value === '' ? '—' : value }}</dd>
                  </template>
                </template>
              </dl>
            </article>
          </template>
        </section>
      </div>
    </Transition>
  </section>
</template>

<style scoped>
.account-events {
  display: grid;
  gap: var(--space-4);
}
.ae-scope-note {
  margin: 0;
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface-2);
  color: var(--ink-2);
  font-size: var(--text-xs);
  line-height: 1.65;
}
.ae-eyebrow {
  margin: 0 0 var(--space-1);
  font-size: var(--text-xs);
  font-weight: 700;
  letter-spacing: .16em;
  color: var(--ink-3);
}
.ae-sub {
  margin: 0;
  color: var(--ink-3);
  font-size: var(--text-xs);
  line-height: 1.65;
}
.num {
  font-variant-numeric: tabular-nums;
}
.account-event-intro {
  padding: var(--space-5);
  display: grid;
  gap: var(--space-4);
}
.account-event-intro .section-heading {
  margin-bottom: 0;
}
.account-event-intro h2 {
  margin: 0 0 var(--space-1);
  font-size: var(--text-xl);
}
.ae-picker {
  display: grid;
  gap: var(--space-2);
  max-width: 440px;
}
.ae-picker span {
  font-size: var(--text-xs);
  font-weight: 600;
  color: var(--ink-2);
}
.ae-picker select {
  width: 100%;
  min-height: 38px;
  padding: var(--space-1) var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: var(--text-sm);
}
.event-stats {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: var(--space-3);
}
.ae-stat {
  display: grid;
  gap: var(--space-2);
  padding: var(--space-4);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
  transition: transform var(--motion-control) var(--motion-ease-spring), border-color var(--motion-fast) var(--motion-ease);
}
.ae-stat:hover {
  transform: translateY(-1px);
  border-color: var(--line-strong);
}
.ae-stat span {
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.ae-stat strong {
  font-size: var(--text-2xl);
  font-weight: 650;
  color: var(--ink);
  line-height: 1.15;
}
.ae-stat.refund-stat {
  background: var(--warning-bg);
  border-color: var(--warning-line);
}
.ae-stat.refund-stat strong {
  color: var(--warning);
}
.event-filters {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
}
.ae-seg {
  display: inline-flex;
  gap: 2px;
  padding: 3px;
  border-radius: var(--radius-md);
  background: var(--surface-3);
  max-width: 100%;
  overflow-x: auto;
}
.ae-seg-btn {
  min-height: 32px;
  padding: 0 var(--space-3);
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 550;
  white-space: nowrap;
  cursor: pointer;
  transition: background var(--motion-fast) var(--motion-ease), color var(--motion-fast) var(--motion-ease), box-shadow var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease-spring);
}
.ae-seg-btn:hover {
  color: var(--ink);
}
.ae-seg-btn:active {
  transform: scale(.96);
}
.ae-seg-btn.active {
  background: var(--surface);
  color: var(--ink);
  box-shadow: var(--shadow-xs);
}
.ae-search-box {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
  flex: 1 1 260px;
  justify-content: flex-end;
}
.ae-search-box input {
  flex: 1 1 180px;
  min-width: 0;
  min-height: 36px;
  padding: var(--space-1) var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: var(--text-sm);
}
.ae-loading-text {
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.ae-btn {
  transition: transform var(--motion-fast) var(--motion-ease-spring), border-color var(--motion-fast) var(--motion-ease), background var(--motion-fast) var(--motion-ease);
}
.ae-btn:active:not(:disabled) {
  transform: scale(.97);
}
.event-table {
  overflow-x: auto;
  border-radius: var(--radius-md);
}
.event-table table {
  width: 100%;
  margin: 0;
  border-collapse: collapse;
  font-size: var(--text-sm);
}
.event-table th {
  text-align: left;
  padding: var(--space-3) var(--space-4);
  background: var(--surface-2);
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 600;
  border-bottom: 1px solid var(--line);
  white-space: nowrap;
}
.event-table td {
  text-align: left;
  padding: var(--space-3) var(--space-4);
  border-bottom: 1px solid var(--line-soft);
  vertical-align: top;
  min-width: 120px;
  max-width: 280px;
  overflow-wrap: anywhere;
  transition: background var(--motion-fast) var(--motion-ease);
}
.event-table tbody tr:hover td {
  background: var(--surface-2);
}
.event-table small {
  display: block;
  color: var(--ink-3);
  margin-top: var(--space-1);
  line-height: 1.55;
  font-size: var(--text-xs);
}
.ae-platform-tag {
  display: inline-block;
  padding: 1px var(--space-2);
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 550;
}
.refund-badge {
  display: inline-block;
  margin-top: var(--space-1);
  padding: 2px var(--space-2);
  border-radius: var(--radius-pill);
  background: var(--warning-bg);
  color: var(--warning);
  font-size: var(--text-xs);
  font-weight: 650;
}
.modal-backdrop {
  position: fixed;
  inset: 0;
  background: var(--overlay);
  -webkit-backdrop-filter: blur(6px);
  backdrop-filter: blur(6px);
  z-index: 120;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: var(--space-5);
}
.account-event-modal {
  max-height: 90vh;
  overflow-y: auto;
  width: min(900px, 100%);
  padding: 0 0 var(--space-5);
  border-radius: var(--radius-xl);
  background: var(--surface);
  box-shadow: var(--shadow-pop);
  overflow-wrap: anywhere;
}
.ae-modal-head {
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
.ae-modal-head h2 {
  margin: 0;
  font-size: var(--text-xl);
}
.ae-modal-pad {
  margin: var(--space-3) var(--space-6) 0;
}
.ae-modal-meta {
  font-size: var(--text-sm);
  font-weight: 600;
  color: var(--ink);
}
.refund-evidence {
  margin: var(--space-4) var(--space-6);
  padding: var(--space-4);
  border: 1px solid var(--warning-line);
  border-radius: var(--radius-md);
  background: var(--warning-bg);
  display: grid;
  gap: var(--space-3);
}
.refund-evidence h3 {
  margin: 0;
  font-size: var(--text-read);
}
.refund-evidence dl {
  display: grid;
  grid-template-columns: 150px minmax(0, 1fr);
  gap: var(--space-2);
  margin: 0;
  font-size: var(--text-sm);
}
.refund-evidence dd {
  margin: 0;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.refund-evidence .source-hint {
  margin: 0;
  font-size: var(--text-xs);
  font-weight: 600;
  color: var(--warning);
}
.event-groups {
  margin: var(--space-4) var(--space-6);
  padding: var(--space-4) 0;
  border-top: 1px solid var(--line-soft);
  border-bottom: 1px solid var(--line-soft);
  display: grid;
  gap: var(--space-2);
}
.event-groups h3,
.event-observation h3 {
  margin: 0;
  font-size: var(--text-md);
}
.ae-group-btns {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
  margin-top: var(--space-1);
}
.event-observation {
  margin: var(--space-4) var(--space-6) 0;
  padding: var(--space-4);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface-2);
  display: grid;
  gap: var(--space-3);
}
.event-observation .section-heading {
  margin-bottom: 0;
  align-items: flex-start;
}
.event-observation dl {
  display: grid;
  grid-template-columns: 130px minmax(0, 1fr);
  gap: var(--space-2) var(--space-3);
  margin: 0;
  font-size: var(--text-sm);
}
.event-observation dt {
  color: var(--ink-3);
  font-size: var(--text-xs);
}
.event-observation dd {
  margin: 0;
  white-space: pre-wrap;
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
@media (max-width: 750px) {
  .ae-search-box {
    justify-content: flex-start;
  }
  .event-observation .section-heading {
    flex-direction: column;
  }
  .refund-evidence dl,
  .event-observation dl {
    grid-template-columns: 1fr;
    gap: var(--space-1);
  }
}
@media (max-width: 650px) {
  .modal-backdrop {
    padding: var(--space-3);
    align-items: flex-end;
  }
  .ae-modal-head,
  .ae-modal-pad,
  .refund-evidence,
  .event-groups,
  .event-observation {
    margin-left: var(--space-4);
    margin-right: var(--space-4);
  }
  .ae-modal-head {
    margin: 0;
    padding: var(--space-4);
  }
}
@media (prefers-reduced-motion: reduce) {
  .account-events *,
  .account-events *::before,
  .account-events *::after {
    animation: none !important;
    transition: none !important;
  }
}
</style>
