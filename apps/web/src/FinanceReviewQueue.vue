<script setup lang="ts">
import { ref, watch } from 'vue'
import { request } from './api'

type Item = {
  id: string
  platform: string
  last_time: string
  observation_count: string
  parties: string[]
  amounts: string[]
  direction: string
  reasons: { code: string; label: string; evidence: string[] }[]
  review_status: string
  review_notes: string
  review_stale: boolean
}
type Result = {
  items: Item[]
  total: number
  summary: { groups: number; attention: number; pending_attention: number; states: Record<string, number> }
  reason_counts: Record<string, number>
}

const props = defineProps<{ batch: string; cursor: number }>()
const emit = defineEmits<{ open: [id: string] }>()

const result = ref<Result | null>(null)
const reason = ref('attention')
const status = ref('pending')
const q = ref('')
const offset = ref(0)
const loading = ref(false)
const error = ref('')

const labels: Record<string, string> = {
  amount: '金额差异',
  date: '跨日期',
  status: '状态差异',
  refund: '退款线索',
  transfer: '资金往来 / 投资',
  unsettled: '未完成等状态',
  fee: '手续费',
  repeated: '重复来源'
}
const states: Record<string, string> = { pending: '待核对', deferred: '暂缓', reviewed: '已核对' }
const statusTabs = [
  { key: 'all', label: '全部进度' },
  { key: 'pending', label: '待核对' },
  { key: 'deferred', label: '暂缓' },
  { key: 'reviewed', label: '已核对' }
] as const

let generation = 0

async function load() {
  const n = ++generation
  result.value = null
  error.value = ''
  if (!props.batch) return
  loading.value = true
  try {
    const p = new URLSearchParams({ batch: props.batch, reason: reason.value, status: status.value, q: q.value, offset: String(offset.value) })
    const r = await request<Result>('/finance/review-queue?' + p)
    if (n === generation) result.value = r
  } catch (e) {
    if (n === generation) error.value = (e as Error).message
  } finally {
    if (n === generation) loading.value = false
  }
}

function search() {
  offset.value = 0
  void load()
}

function choose(code: string) {
  reason.value = reason.value === code ? 'attention' : code
  status.value = 'all'
  search()
}

function pickStatus(code: string) {
  if (status.value === code) return
  status.value = code
  search()
}

watch([() => props.batch, () => props.cursor], search, { immediate: true })
</script>

<template>
  <section class="review-workbench">
    <header class="rw-head">
      <div>
        <p class="rw-eyebrow">核对队列</p>
        <h2>先看清需要核对的部分</h2>
        <p class="rw-lead">按原始状态、分类和退款/手续费字段识别线索；不按同金额猜测两笔是互转。重复导出已归组，无其他问题的组不会仅因副本多就进入默认待核对列表。</p>
      </div>
    </header>

    <p v-if="!batch" class="notice">先载入一个账单批次。</p>
    <p v-if="error" role="alert" class="error-banner">{{ error }}</p>
    <p v-if="loading" class="rw-loading" role="status">正在整理核对线索…</p>

    <div v-if="result" class="review-stats">
      <article class="rw-stat">
        <span>本批编号方向组</span>
        <strong class="num">{{ result.summary.groups.toLocaleString() }}</strong>
      </article>
      <article class="rw-stat">
        <span>有核对线索</span>
        <strong class="num">{{ result.summary.attention.toLocaleString() }}</strong>
      </article>
      <article class="rw-stat accent">
        <span>线索组待核对</span>
        <strong class="num">{{ result.summary.pending_attention.toLocaleString() }}</strong>
      </article>
      <article class="rw-stat">
        <span>已核对 / 暂缓（全批）</span>
        <strong class="num">{{ result.summary.states.reviewed || 0 }} / {{ result.summary.states.deferred || 0 }}</strong>
      </article>
    </div>

    <div v-if="result" class="rw-chip-block">
      <div class="reason-chips" role="group" aria-label="按线索类型快速筛选">
        <button
          v-for="(label, code) in labels"
          :key="code"
          type="button"
          :class="['reason-chip', { active: reason === code }]"
          :aria-pressed="reason === code"
          @click="choose(code)"
        >
          <span>{{ label }}</span>
          <b class="num">{{ result.reason_counts[code] || 0 }}</b>
        </button>
      </div>
      <p class="rw-hint">上方数量覆盖当前整个批次，类别可能重叠，不能相加当交易笔数或金额。点击类别查看全部进度；下方列表再按筛选条件缩小。</p>
    </div>

    <form class="rw-toolbar" @submit.prevent="search">
      <div class="rw-status-seg" role="group" aria-label="筛选核对进度">
        <button
          v-for="tab in statusTabs"
          :key="tab.key"
          type="button"
          :class="['rw-seg-btn', { active: status === tab.key }]"
          :aria-pressed="status === tab.key"
          @click="pickStatus(tab.key)"
        >
          {{ tab.label }}
        </button>
      </div>
      <div class="rw-search-group">
        <select v-model="reason" aria-label="核对线索类型" @change="search">
          <option value="attention">需核对的线索</option>
          <option value="all">全部编号组</option>
          <option v-for="(label, code) in labels" :key="code" :value="code">{{ label }}</option>
        </select>
        <input v-model="q" aria-label="搜索核对账单" maxlength="200" placeholder="对方、商品、备注或交易号" />
        <button class="secondary rw-search-btn" type="submit">搜索核对记录</button>
      </div>
    </form>

    <template v-if="result">
      <p class="rw-hint num">筛选后 {{ result.total.toLocaleString() }} 组；日期从新到旧。同组原始金额可能有多个版本，尚不计算净额。</p>
      <div v-if="result.items.length" class="rw-list">
        <article v-for="g in result.items" :key="g.id" class="panel review-row">
          <div class="rw-row-main">
            <div class="rw-row-top">
              <h3>{{ g.parties.join(' / ') || '未记载对方' }}</h3>
              <span class="rw-platform-pill">{{ g.platform === 'wechat' ? '微信' : '支付宝' }}</span>
              <span v-if="g.review_stale" class="rw-stale-pill">规则更新，需重新核对</span>
            </div>
            <p class="rw-meta num">{{ g.last_time }} · 原列 {{ g.amounts.join(' / ') }} 元 · {{ g.direction || '未标注' }}</p>
            <div class="rw-tags">
              <span v-for="r in g.reasons" :key="r.code" class="rw-reason-tag">{{ r.label }}</span>
              <span v-if="!g.reasons.length" class="rw-reason-tag muted">未发现规则线索</span>
              <small class="num">{{ g.observation_count }} 份来源</small>
            </div>
            <p v-if="g.review_notes" class="rw-note preserve">核对备注：{{ g.review_notes }}</p>
          </div>
          <div class="rw-row-end">
            <span class="pill" :class="g.review_status === 'reviewed' ? 'done' : g.review_status === 'pending' ? 'paused' : ''">{{ states[g.review_status] }}</span>
            <button type="button" class="secondary rw-open-btn" @click="emit('open', g.id)">核对这组 →</button>
          </div>
        </article>
      </div>
      <div v-else class="empty panel">
        <h3>当前筛选下没有记录</h3>
        <p>这表示没有匹配的编号组，不代表全部账目已完成核对。</p>
      </div>
      <div v-if="result.total > 50" class="pagination num">
        <button type="button" :disabled="offset === 0" @click="offset -= 50; load()">上一页</button>
        <span>{{ offset + 1 }}–{{ Math.min(offset + 50, result.total) }} / {{ result.total }}</span>
        <button type="button" :disabled="offset + 50 >= result.total" @click="offset += 50; load()">下一页</button>
      </div>
    </template>
  </section>
</template>

<style scoped>
.review-workbench {
  display: grid;
  gap: var(--space-4);
}
.rw-eyebrow {
  margin: 0 0 var(--space-1);
  font-size: var(--text-xs);
  font-weight: 700;
  letter-spacing: .16em;
  color: var(--ink-3);
}
.rw-head h2 {
  margin: 0 0 var(--space-2);
  font-size: var(--text-xl);
  color: var(--ink);
}
.rw-lead,
.rw-hint,
.rw-loading {
  margin: 0;
  color: var(--ink-3);
  font-size: var(--text-xs);
  line-height: 1.65;
}
.num {
  font-variant-numeric: tabular-nums;
}
.review-stats {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: var(--space-3);
}
.rw-stat {
  display: grid;
  gap: var(--space-2);
  padding: var(--space-4);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
  transition: transform var(--motion-control) var(--motion-ease-spring), border-color var(--motion-fast) var(--motion-ease);
}
.rw-stat:hover {
  transform: translateY(-1px);
  border-color: var(--line-strong);
}
.rw-stat.accent {
  background: var(--surface-2);
  border-color: var(--accent-line);
}
.rw-stat span {
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.rw-stat strong {
  font-size: var(--text-2xl);
  font-weight: 650;
  color: var(--ink);
  line-height: 1.15;
}
.rw-stat.accent strong {
  color: var(--accent-ink);
}
.rw-chip-block {
  display: grid;
  gap: var(--space-2);
}
.reason-chips {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.reason-chip {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  min-height: 34px;
  padding: 0 var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-pill);
  background: var(--surface);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 550;
  cursor: pointer;
  transition: background var(--motion-fast) var(--motion-ease), border-color var(--motion-fast) var(--motion-ease), color var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease-spring);
}
.reason-chip:hover {
  border-color: var(--line-strong);
  background: var(--surface-2);
  color: var(--ink);
}
.reason-chip:active {
  transform: scale(.96);
}
.reason-chip.active {
  border-color: var(--accent);
  background: var(--accent-soft);
  color: var(--accent-ink);
}
.reason-chip b {
  padding: 1px 7px;
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 600;
}
.reason-chip.active b {
  background: var(--accent);
  color: var(--on-accent);
}
.rw-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
}
.rw-status-seg {
  display: inline-flex;
  gap: 2px;
  padding: 3px;
  border-radius: var(--radius-md);
  background: var(--surface-3);
  max-width: 100%;
  overflow-x: auto;
}
.rw-seg-btn {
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
.rw-seg-btn:hover {
  color: var(--ink);
}
.rw-seg-btn:active {
  transform: scale(.96);
}
.rw-seg-btn.active {
  background: var(--surface);
  color: var(--ink);
  box-shadow: var(--shadow-xs);
}
.rw-search-group {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-2);
  flex: 1 1 320px;
  justify-content: flex-end;
}
.rw-search-group select,
.rw-search-group input {
  min-height: 36px;
  padding: var(--space-1) var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: var(--text-sm);
}
.rw-search-group input {
  flex: 1 1 180px;
  min-width: 0;
}
.rw-search-btn:active,
.rw-open-btn:active {
  transform: scale(.97);
}
.rw-list {
  display: grid;
  gap: var(--space-3);
}
.review-row {
  padding: var(--space-4) var(--space-5);
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--space-4);
  font-size: var(--text-sm);
  transition: border-color var(--motion-fast) var(--motion-ease), box-shadow var(--motion-control) var(--motion-ease), transform var(--motion-control) var(--motion-ease-spring);
}
.review-row:hover {
  border-color: var(--line-strong);
  box-shadow: var(--shadow-sm);
  transform: translateY(-1px);
}
.rw-row-main {
  display: grid;
  gap: var(--space-2);
  min-width: 0;
  flex: 1;
}
.rw-row-top {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.rw-row-top h3 {
  margin: 0;
  font-size: var(--text-md);
  color: var(--ink);
  overflow-wrap: anywhere;
}
.rw-platform-pill {
  padding: 2px var(--space-2);
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 600;
}
.rw-stale-pill {
  padding: 2px var(--space-2);
  border-radius: var(--radius-pill);
  background: var(--warning-bg);
  color: var(--warning);
  font-size: var(--text-xs);
  font-weight: 600;
}
.rw-meta {
  margin: 0;
  color: var(--ink-2);
  font-size: var(--text-xs);
  overflow-wrap: anywhere;
}
.rw-tags {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.rw-reason-tag {
  padding: 2px var(--space-2);
  border-radius: var(--radius-xs);
  background: var(--surface-2);
  border: 1px solid var(--line-soft);
  color: var(--ink-2);
  font-size: var(--text-xs);
}
.rw-reason-tag.muted {
  color: var(--ink-3);
}
.rw-tags small {
  color: var(--ink-3);
  font-size: var(--text-xs);
}
.rw-note {
  margin: 0;
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  background: var(--surface-2);
  color: var(--ink-2);
  font-size: var(--text-xs);
  line-height: 1.6;
}
.rw-row-end {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  flex-shrink: 0;
}
@media (max-width: 820px) {
  .review-stats {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .rw-search-group {
    justify-content: flex-start;
  }
}
@media (max-width: 650px) {
  .review-row {
    flex-direction: column;
    padding: var(--space-4);
  }
  .rw-row-end {
    width: 100%;
    justify-content: space-between;
  }
}
@media (prefers-reduced-motion: reduce) {
  .review-workbench *,
  .review-workbench *::before,
  .review-workbench *::after {
    animation: none !important;
    transition: none !important;
  }
}
</style>
