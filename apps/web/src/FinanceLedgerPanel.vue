<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { mutate, request } from './api'
import SourceAssociationsPanel from './SourceAssociationsPanel.vue'

type Ref = { batch_id: string; group_id: string }
type Kind = 'refund_link' | 'transfer_pair' | 'cross_platform_same_amount'
type Candidate = { kind: Kind; group_refs: Ref[]; occurred_on: string; amount: number | string; reason: string }
type Relation = { id: string; kind: Kind; group_refs: Ref[]; keep_group_id: string | null; note: string; revision: number; active: boolean }
type Ledger = {
  summary: {
    gross_expense: number
    refund_income: number
    net_expense: number
    own_transfer_amount: number
    duplicate_excluded_amount: number
    event_count: number
    pending_group_count: number
  }
  monthly: { key: string; gross_expense: number; refund_income: number; net_expense: number }[]
  categories?: { key: string; amount: number }[]
  items: { id: string; group_id: string; kind: string; origin?: string; event_date: string; amount: number; title: string; category: string; revision: number }[]
  relations: Relation[]
}
type Preview = { eligible_count: number; eligible_amount: number; already_recorded_count: number; pending_count: number }

const props = defineProps<{ batch: string; cursor: number; view?: 'summary' | 'transactions' | 'organize' }>()
const emit = defineEmits<{ group: [id: string]; changed: [] }>()

const preview = ref<Preview | null>(null)
const ledger = ref<Ledger | null>(null)
const candidates = ref<Candidate[]>([])
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const notice = ref('')
const candidateError = ref('')
const candidateTotal = ref(0)
const candidateOffset = ref(0)
const candidateLoading = ref(false)
const notes = ref<Record<string, string>>({})
const kept = ref<Record<string, string>>({})

let generation = 0

const money = (n: number | string) => '¥' + Number(n || 0).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
const kindLabels: Record<Kind, string> = {
  refund_link: '关联这笔退款',
  transfer_pair: '确实是本人互转',
  cross_platform_same_amount: '同一次购买，只记一笔'
}
const itemLabels: Record<string, string> = {
  expense: '已整理支出',
  refund: '关联退款',
  own_transfer: '本人互转',
  duplicate: '同次购买排除'
}
const filterKindTabs = [
  { key: 'all', label: '全部类型' },
  { key: 'expense', label: '支出' },
  { key: 'refund', label: '退款' },
  { key: 'own_transfer', label: '本人互转' },
  { key: 'duplicate', label: '同次购买排除' }
] as const

function itemOrigin(item: Ledger['items'][number]) {
  return item.origin === 'rules_wechat_merchant_v1' ? '规则整理' : item.origin === 'user_relation' ? '本人关联确认' : ''
}
function key(candidate: Candidate) {
  return candidate.kind + ':' + candidate.group_refs.map(refItem => refItem.batch_id + '/' + refItem.group_id).sort().join('|')
}

const activeKeys = computed(
  () =>
    new Set(
      (ledger.value?.relations || [])
        .filter(item => item.active)
        .map(item => item.kind + ':' + item.group_refs.map(refItem => refItem.batch_id + '/' + refItem.group_id).sort().join('|'))
    )
)
const availableCandidates = computed(() => candidates.value.filter(item => item.group_refs.length === 2 && !activeKeys.value.has(key(item))))
const maxMonthly = computed(() => Math.max(1, ...(ledger.value?.monthly || []).map(row => Math.max(row.gross_expense, row.refund_income, Math.abs(row.net_expense)))))

const from = ref('')
const to = ref('')
const kind = ref('all')
const query = ref('')
const page = ref(0)

const invalidRange = computed(() => !!from.value && !!to.value && from.value > to.value)
const hasFilters = computed(() => !!from.value || !!to.value || kind.value !== 'all' || !!query.value.trim())
const filteredItems = computed(() =>
  invalidRange.value
    ? []
    : ledger.value?.items.filter(
        item =>
          (!from.value || item.event_date >= from.value) &&
          (!to.value || item.event_date <= to.value) &&
          (kind.value === 'all' || item.kind === kind.value) &&
          (!query.value || [item.title, item.category, item.kind].some(value => value?.toLowerCase().includes(query.value.trim().toLowerCase())))
      ) || []
)
const pageItems = computed(() => filteredItems.value.slice(page.value * 50, (page.value + 1) * 50))

function resetFilters() {
  from.value = ''
  to.value = ''
  kind.value = 'all'
  query.value = ''
}

watch([from, to, kind, query, () => props.batch], () => {
  page.value = 0
})

async function load() {
  const batch = props.batch
  const n = ++generation
  preview.value = null
  ledger.value = null
  candidates.value = []
  candidateOffset.value = 0
  candidateTotal.value = 0
  error.value = ''
  candidateError.value = ''
  notice.value = ''
  if (!batch) return
  loading.value = true
  const qBatch = encodeURIComponent(batch)
  const [p, l, c] = await Promise.allSettled([
    request<Preview>('/finance/ledger/preview?batch=' + qBatch),
    request<Ledger>('/finance/ledger?batch=' + qBatch),
    request<{ items: Candidate[]; total: number }>('/finance/relationship-candidates?batch=' + qBatch + '&offset=0')
  ])
  if (n !== generation || batch !== props.batch) return
  if (p.status === 'fulfilled') preview.value = p.value
  else error.value = '整理范围暂不可用：' + (p.reason as Error).message
  if (l.status === 'fulfilled') ledger.value = l.value
  else error.value = (error.value ? error.value + '；' : '') + '已整理记录暂不可用：' + (l.reason as Error).message
  if (c.status === 'fulfilled') {
    candidates.value = c.value.items
    candidateTotal.value = c.value.total
  } else candidateError.value = '关系线索暂不可用：' + (c.reason as Error).message
  loading.value = false
}

async function reload() {
  const batch = props.batch
  if (!batch) return
  const n = ++generation
  loading.value = true
  try {
    const [p, l, c] = await Promise.all([
      request<Preview>('/finance/ledger/preview?batch=' + encodeURIComponent(batch)),
      request<Ledger>('/finance/ledger?batch=' + encodeURIComponent(batch)),
      request<{ items: Candidate[]; total: number }>('/finance/relationship-candidates?batch=' + encodeURIComponent(batch) + '&offset=' + candidateOffset.value)
    ])
    if (n === generation && batch === props.batch) {
      preview.value = p
      ledger.value = l
      candidates.value = c.items
      candidateTotal.value = c.total
    }
  } catch (e) {
    if (n === generation) error.value = (e as Error).message
  } finally {
    if (n === generation) loading.value = false
  }
}

async function candidatePage(step: number) {
  const next = candidateOffset.value + step * 20
  if (next < 0 || next >= candidateTotal.value) return
  candidateOffset.value = next
  candidateLoading.value = true
  candidateError.value = ''
  const batch = props.batch
  const offset = next
  const n = generation
  try {
    const result = await request<{ items: Candidate[]; total: number }>(
      '/finance/relationship-candidates?batch=' + encodeURIComponent(batch) + '&offset=' + offset
    )
    if (batch === props.batch && n === generation && offset === candidateOffset.value) {
      candidates.value = result.items
      candidateTotal.value = result.total
    }
  } catch (e) {
    if (batch === props.batch && n === generation) candidateError.value = (e as Error).message
  } finally {
    if (batch === props.batch && n === generation) candidateLoading.value = false
  }
}

async function materialize() {
  if (!props.batch || saving.value || !preview.value?.eligible_count) return
  saving.value = true
  error.value = ''
  notice.value = ''
  const selected = props.batch
  try {
    await mutate('/finance/ledger/materialize', 'POST', { batch_id: selected })
    if (selected !== props.batch) return
    notice.value = '这批明确的普通支出已整理入账。可重复执行，不会重复计入。'
    await reload()
    emit('changed')
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    saving.value = false
  }
}

async function decide(candidate: Candidate) {
  const selected = props.batch
  const choice = kept.value[key(candidate)]
  if (candidate.kind === 'cross_platform_same_amount' && !choice) {
    error.value = '请先选择保留哪组账单。'
    return
  }
  if (!window.confirm(`确认“${kindLabels[candidate.kind]}”？这会更新所选批次的已整理净额，可在下方撤销。`)) return
  saving.value = true
  error.value = ''
  notice.value = ''
  try {
    await mutate('/finance/ledger/relations', 'POST', {
      batch_id: selected,
      kind: candidate.kind,
      group_ids: candidate.group_refs.map(refItem => refItem.group_id),
      ...(candidate.kind === 'cross_platform_same_amount' ? { keep_group_id: choice } : {}),
      note: notes.value[key(candidate)]?.trim() || `我确认这两组账单${kindLabels[candidate.kind]}。`
    })
    if (selected !== props.batch) return
    notice.value = '关系已记录，已整理金额已刷新。'
    await reload()
    emit('changed')
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    saving.value = false
  }
}

async function revoke(relation: Relation) {
  const reason = window.prompt('撤销原因（会保留来源和关系历史）', '此前关系判断有误')
  if (reason === null) return
  if (!reason.trim()) {
    error.value = '请填写撤销原因。'
    return
  }
  const selected = props.batch
  saving.value = true
  error.value = ''
  notice.value = ''
  try {
    await mutate('/finance/ledger/relations/' + encodeURIComponent(relation.id) + '/revoke', 'POST', { note: reason.trim() }, relation.revision)
    if (selected !== props.batch) return
    notice.value = '关系已撤销，已整理金额已刷新。'
    await reload()
    emit('changed')
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    saving.value = false
  }
}

watch(
  () => [props.batch, props.cursor] as const,
  () => {
    void load()
  },
  { immediate: true }
)
</script>

<template>
  <section class="ledger-panel" aria-label="所选批次的已整理经济记录">
    <header class="lp-head">
      <div>
        <p class="kicker">所选账单批次 · 已整理记录</p>
        <h2>{{ view === 'transactions' ? '已整理流水' : view === 'organize' ? '整理账单来源' : '已整理收支概览' }}</h2>
        <p v-if="view === 'organize'" class="lp-lead">
          当前规则批量识别明确的微信商户消费；支付宝等普通支出的批量规则会继续补充。退款、本人互转、同次购买只在有关系线索时请你判断。
        </p>
        <p v-else class="lp-lead">以下只覆盖当前账单批次的已整理经济记录，不代表所有账户的完整收支，并与手填流水、未整理账单候选分开统计。</p>
      </div>
      <span v-if="ledger && ledger.summary.event_count" class="lp-count-pill num">共 {{ ledger.summary.event_count.toLocaleString() }} 条记录</span>
    </header>

    <p v-if="!batch" class="hint">先选择并载入一个账单批次。</p>
    <p v-else-if="loading && !ledger" class="hint" role="status">正在读取整理范围…</p>
    <p v-if="error && (view === 'organize' || !ledger)" class="problem" role="alert">{{ error }}</p>
    <Transition name="lp-fade">
      <p v-if="notice && view === 'organize'" class="lp-success-bar" role="status">{{ notice }}</p>
    </Transition>

    <div v-if="view === 'organize' && preview" class="bulk-action">
      <div class="bulk-copy">
        <strong class="num">{{ preview.eligible_count.toLocaleString() }} 组明确的微信商户消费 · {{ money(preview.eligible_amount) }}</strong>
        <span class="num">
          已整理 {{ preview.already_recorded_count.toLocaleString() }} 组；另有 {{ preview.pending_count.toLocaleString() }} 组其他来源尚未纳入净额，无需逐行处理。仅关联问题需要你判断。
        </span>
      </div>
      <button class="primary lp-btn" type="button" :disabled="saving || !preview.eligible_count" @click="materialize">
        {{ saving ? '正在整理…' : preview.eligible_count ? '批量整理明确的微信消费' : '明确的微信消费已整理' }}
      </button>
    </div>

    <template v-if="ledger">
      <div v-if="view === 'summary' && ledger.summary.event_count" class="ledger-totals num">
        <article class="lp-hero">
          <small>已整理记录净支出</small>
          <strong>{{ money(ledger.summary.net_expense) }}</strong>
          <span>所选批次，退款已抵扣</span>
        </article>
        <article class="lp-stat">
          <small>已整理支出</small>
          <strong>{{ money(ledger.summary.gross_expense) }}</strong>
        </article>
        <article class="lp-stat">
          <small>关联退款</small>
          <strong>{{ money(ledger.summary.refund_income) }}</strong>
        </article>
        <article class="lp-stat">
          <small>本人互转（不计消费）</small>
          <strong>{{ money(ledger.summary.own_transfer_amount) }}</strong>
        </article>
        <article class="lp-stat">
          <small>同次购买避免重记</small>
          <strong>{{ money(ledger.summary.duplicate_excluded_amount) }}</strong>
        </article>
      </div>
      <p v-else-if="view === 'summary'" class="hint lp-empty-hint">当前批次尚无已整理记录。可在“数据整理”载入来源并整理明确消费。</p>

      <div v-if="view === 'summary' && ledger.monthly.length" class="monthly">
        <div class="lp-monthly-head">
          <h3>每月已整理金额</h3>
          <div class="lp-legend" aria-hidden="true">
            <span><i class="gross" />支出</span>
            <span><i class="refund" />退款</span>
            <span><i class="net" />净支出</span>
          </div>
        </div>
        <div class="lp-monthly-rows">
          <div v-for="row in ledger.monthly" :key="row.key" class="monthly-row num">
            <span class="lp-month-key">{{ row.key }}</span>
            <div class="lp-bar-col">
              <span class="lp-bar-track"><i class="gross" :style="{ width: (row.gross_expense / maxMonthly) * 100 + '%' }" /></span>
              <small>支出 {{ money(row.gross_expense) }}</small>
            </div>
            <div class="lp-bar-col">
              <span class="lp-bar-track"><i class="refund" :style="{ width: (row.refund_income / maxMonthly) * 100 + '%' }" /></span>
              <small>退款 {{ money(row.refund_income) }}</small>
            </div>
            <div class="lp-bar-col">
              <span class="lp-bar-track"><i class="net" :style="{ width: (Math.abs(row.net_expense) / maxMonthly) * 100 + '%' }" /></span>
              <small>净支出 {{ money(row.net_expense) }}</small>
            </div>
          </div>
        </div>
      </div>

      <details v-if="view === 'organize' && ledger.items.length" class="ledger-detail">
        <summary class="num">查看已整理记录 · {{ ledger.items.length }} 条</summary>
        <div class="lp-items-list">
          <article v-for="item in ledger.items" :key="item.id" class="ledger-item">
            <div class="lp-item-main">
              <div class="lp-item-title">
                <span class="lp-kind-pill" :class="`kind-${item.kind}`">{{ itemLabels[item.kind] || item.kind }}</span>
                <strong>{{ item.title || '账单标题未提供' }}</strong>
                <span v-if="itemOrigin(item)" class="lp-origin-pill">{{ itemOrigin(item) }}</span>
              </div>
              <small class="num">{{ item.event_date }} · {{ item.category || '类别未标注' }}</small>
            </div>
            <div class="lp-item-end">
              <b class="num">{{ money(item.amount) }}</b>
              <button type="button" class="lp-source-btn" @click="emit('group', item.group_id)">查看来源 →</button>
            </div>
            <SourceAssociationsPanel class="ledger-source-evidence" type="finance_ledger_event" :id="item.id" :cursor="cursor" />
          </article>
        </div>
      </details>

      <template v-if="view === 'transactions'">
        <div class="lp-tx-controls">
          <div class="lp-kind-seg" role="group" aria-label="按类型筛选已整理流水">
            <button
              v-for="tab in filterKindTabs"
              :key="tab.key"
              type="button"
              :class="['lp-seg-btn', { active: kind === tab.key }]"
              :aria-pressed="kind === tab.key"
              @click="kind = tab.key"
            >
              {{ tab.label }}
            </button>
          </div>

          <div class="ledger-filters">
            <label>
              <span>起始日期</span>
              <input v-model="from" type="date" />
            </label>
            <label>
              <span>结束日期</span>
              <input v-model="to" type="date" />
            </label>
            <label class="lp-search-field">
              <span>关键词</span>
              <input v-model="query" type="search" placeholder="标题或类别" />
            </label>
            <button v-if="hasFilters" type="button" class="text-button lp-clear-btn" @click="resetFilters">清空筛选</button>
          </div>
        </div>

        <p class="hint num">
          所选批次共 {{ ledger.items.length.toLocaleString() }} 条已整理记录；筛选匹配 {{ filteredItems.length.toLocaleString() }} 条，当前显示
          {{ filteredItems.length ? page * 50 + 1 : 0 }}–{{ Math.min((page + 1) * 50, filteredItems.length) }} 条。
        </p>

        <p v-if="invalidRange" class="problem" role="alert">结束日期不能早于起始日期。</p>
        <div v-else-if="pageItems.length" class="lp-items-list">
          <article v-for="item in pageItems" :key="item.id" class="ledger-item">
            <div class="lp-item-main">
              <div class="lp-item-title">
                <span class="lp-kind-pill" :class="`kind-${item.kind}`">{{ itemLabels[item.kind] || item.kind }}</span>
                <strong>{{ item.title || '账单标题未提供' }}</strong>
                <span v-if="itemOrigin(item)" class="lp-origin-pill">{{ itemOrigin(item) }}</span>
              </div>
              <small class="num">{{ item.event_date }} · {{ item.category || '类别未标注' }}</small>
            </div>
            <div class="lp-item-end">
              <b class="num">{{ money(item.amount) }}</b>
              <button type="button" class="lp-source-btn" @click="emit('group', item.group_id)">查看来源 →</button>
            </div>
            <SourceAssociationsPanel class="ledger-source-evidence" type="finance_ledger_event" :id="item.id" :cursor="cursor" />
          </article>
        </div>
        <p v-else class="hint lp-empty-hint">没有匹配的已整理流水。</p>

        <div v-if="filteredItems.length > 50" class="candidate-pager num">
          <button type="button" :disabled="page === 0" @click="page--">上一页</button>
          <span>{{ page * 50 + 1 }}–{{ Math.min((page + 1) * 50, filteredItems.length) }} / {{ filteredItems.length }}</span>
          <button type="button" :disabled="(page + 1) * 50 >= filteredItems.length" @click="page++">下一页</button>
        </div>
      </template>
    </template>

    <div v-if="view === 'organize' && batch" class="ledger-relations">
      <div class="lp-rel-head">
        <h3>需要判断的关系线索</h3>
        <p class="hint num">
          只需处理你能确认的关系；线索本身不会自动改变净额。当前显示原始线索 {{ candidateTotal ? candidateOffset + 1 : 0 }}–{{ Math.min(candidateOffset + 20, candidateTotal) }} / {{ candidateTotal }}，已经确认的关系会从本页隐藏。
        </p>
      </div>

      <p v-if="candidateError" class="problem">{{ candidateError }}</p>
      <p v-else-if="!loading && !availableCandidates.length" class="hint lp-empty-hint">当前页没有待判断的关系线索。其他未整理来源仍保留在原始账单中。</p>

      <div v-if="availableCandidates.length" class="lp-candidate-list">
        <article v-for="candidate in availableCandidates" :key="key(candidate)" class="candidate">
          <div class="lp-cand-top">
            <div>
              <strong>{{ kindLabels[candidate.kind] }}？</strong>
              <span class="num">{{ candidate.occurred_on || '日期未提供' }} · {{ money(candidate.amount) }} · {{ candidate.reason }}</span>
            </div>
            <div class="candidate-sources">
              <button
                v-for="(refItem, index) in candidate.group_refs"
                :key="refItem.batch_id + '/' + refItem.group_id"
                type="button"
                class="lp-source-btn"
                @click="emit('group', refItem.group_id)"
              >
                查看来源 {{ index + 1 }}
              </button>
            </div>
          </div>

          <div class="lp-cand-inputs">
            <label v-if="candidate.kind === 'cross_platform_same_amount'">
              <span>保留哪一组</span>
              <select v-model="kept[key(candidate)]">
                <option value="">请选择</option>
                <option v-for="(refItem, index) in candidate.group_refs" :key="refItem.group_id" :value="refItem.group_id">来源 {{ index + 1 }}</option>
              </select>
            </label>
            <label class="lp-note-input">
              <span>判断依据（可选）</span>
              <input v-model="notes[key(candidate)]" maxlength="500" :placeholder="'例如：核对两组来源后，确认' + kindLabels[candidate.kind]" />
            </label>
            <button class="secondary lp-btn lp-confirm-btn" type="button" :disabled="saving" @click="decide(candidate)">
              确认：{{ kindLabels[candidate.kind] }}
            </button>
          </div>
        </article>
      </div>

      <div v-if="candidateTotal > 20" class="candidate-pager">
        <button type="button" :disabled="candidateOffset === 0 || candidateLoading" @click="candidatePage(-1)">上一页</button>
        <button type="button" :disabled="candidateOffset + 20 >= candidateTotal || candidateLoading" @click="candidatePage(1)">更多关联问题</button>
      </div>

      <details v-if="ledger?.relations.length" class="ledger-detail">
        <summary class="num">已确认关系 · {{ ledger.relations.length }} 条（可撤销）</summary>
        <div class="lp-items-list">
          <article v-for="relation in ledger.relations" :key="relation.id" class="ledger-item">
            <div class="lp-item-main">
              <strong>{{ kindLabels[relation.kind] || relation.kind }}</strong>
              <small>{{ relation.note || '未填写说明' }}</small>
            </div>
            <button type="button" class="lp-source-btn danger" :disabled="saving" @click="revoke(relation)">撤销关系</button>
          </article>
        </div>
      </details>
    </div>
  </section>
</template>

<style scoped>
.ledger-panel {
  margin: var(--space-4) 0 var(--space-6);
  padding: var(--space-6);
  border: 1px solid var(--line);
  border-radius: var(--radius-xl);
  background: var(--surface);
  color: var(--ink);
  box-shadow: var(--shadow-xs);
  display: grid;
  gap: var(--space-4);
}
.lp-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-4);
  flex-wrap: wrap;
}
.kicker {
  margin: 0 0 var(--space-1);
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 700;
  letter-spacing: .14em;
}
.ledger-panel h2 {
  margin: 0 0 var(--space-2);
  font-size: var(--text-2xl);
  letter-spacing: -.02em;
}
.ledger-panel h3 {
  margin: 0;
  font-size: var(--text-lg);
}
.lp-lead,
.hint {
  margin: 0;
  color: var(--ink-3);
  font-size: var(--text-xs);
  line-height: 1.65;
}
.lp-count-pill {
  padding: var(--space-1) var(--space-3);
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 600;
  white-space: nowrap;
}
.num {
  font-variant-numeric: tabular-nums;
}
.lp-empty-hint {
  padding: var(--space-4);
  border: 1px dashed var(--line);
  border-radius: var(--radius-md);
  background: var(--surface-2);
  text-align: center;
}
.problem {
  margin: 0;
  color: var(--danger);
  font-size: var(--text-xs);
}
.lp-success-bar {
  margin: 0;
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--success-line);
  border-radius: var(--radius-md);
  background: var(--success-bg);
  color: var(--success);
  font-size: var(--text-xs);
  font-weight: 550;
}
.lp-btn {
  flex: none;
  transition: transform var(--motion-fast) var(--motion-ease-spring), background var(--motion-fast) var(--motion-ease), border-color var(--motion-fast) var(--motion-ease);
}
.lp-btn:active:not(:disabled) {
  transform: scale(.97);
}
.bulk-action {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-4);
  padding: var(--space-4) var(--space-5);
  border: 1px solid var(--accent-line);
  border-radius: var(--radius-lg);
  background: var(--surface-2);
}
.bulk-copy {
  display: grid;
  gap: var(--space-1);
}
.bulk-copy strong {
  font-size: var(--text-lg);
  color: var(--ink);
}
.bulk-copy span {
  font-size: var(--text-xs);
  color: var(--ink-2);
  line-height: 1.6;
}
.ledger-totals {
  display: grid;
  grid-template-columns: 1.35fr repeat(4, minmax(0, 1fr));
  gap: var(--space-3);
}
.lp-hero,
.lp-stat {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  min-width: 0;
  padding: var(--space-4);
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  background: var(--surface-2);
  transition: transform var(--motion-control) var(--motion-ease-spring), border-color var(--motion-fast) var(--motion-ease), box-shadow var(--motion-control) var(--motion-ease);
}
.lp-stat:hover {
  transform: translateY(-2px);
  border-color: var(--line-strong);
  box-shadow: var(--shadow-sm);
}
.lp-hero {
  background: var(--brand-ink);
  border-color: var(--brand-ink-soft);
  color: var(--on-brand);
  box-shadow: var(--shadow-ink);
}
.lp-hero small,
.lp-hero span {
  font-size: var(--text-xs);
  color: color-mix(in srgb, var(--on-brand) 76%, transparent);
}
.lp-hero strong {
  font-size: clamp(var(--text-xl), 2vw, var(--text-3xl));
  font-weight: 700;
  line-height: 1.1;
  color: var(--on-brand);
  overflow-wrap: anywhere;
}
.lp-stat small {
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.lp-stat strong {
  font-size: clamp(var(--text-lg), 1.6vw, var(--text-2xl));
  font-weight: 650;
  color: var(--ink);
  line-height: 1.15;
  overflow-wrap: anywhere;
}
.monthly {
  display: grid;
  gap: var(--space-3);
  padding: var(--space-4);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-lg);
  background: var(--surface-2);
}
.lp-monthly-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.lp-legend {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.lp-legend span {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.lp-legend i {
  width: 10px;
  height: 6px;
  border-radius: var(--radius-pill);
  display: inline-block;
}
.lp-monthly-rows {
  display: grid;
  gap: var(--space-2);
}
.monthly-row {
  display: grid;
  grid-template-columns: 78px repeat(3, minmax(0, 1fr));
  gap: var(--space-3);
  align-items: center;
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  background: var(--surface);
  border: 1px solid var(--line-soft);
  font-size: var(--text-xs);
  transition: border-color var(--motion-fast) var(--motion-ease);
}
.monthly-row:hover {
  border-color: var(--line-strong);
}
.lp-month-key {
  font-weight: 650;
  color: var(--ink);
}
.lp-bar-col {
  display: grid;
  gap: 4px;
  min-width: 0;
}
.lp-bar-track {
  display: block;
  height: 7px;
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  overflow: hidden;
}
.lp-bar-track i {
  display: block;
  height: 100%;
  min-width: 2px;
  border-radius: var(--radius-pill);
  transition: width var(--motion-panel) var(--ease-out-expo);
}
.gross {
  background: var(--viz-1);
}
.refund {
  background: var(--viz-2);
}
.net {
  background: var(--brand-ink);
}
.monthly-row small {
  color: var(--ink-3);
  font-size: var(--text-xs);
}
.lp-tx-controls {
  display: grid;
  gap: var(--space-3);
}
.lp-kind-seg {
  display: inline-flex;
  gap: 2px;
  padding: 3px;
  border-radius: var(--radius-md);
  background: var(--surface-3);
  justify-self: start;
  max-width: 100%;
  overflow-x: auto;
}
.lp-seg-btn {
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
.lp-seg-btn:hover {
  color: var(--ink);
}
.lp-seg-btn:active {
  transform: scale(.96);
}
.lp-seg-btn.active {
  background: var(--surface);
  color: var(--ink);
  box-shadow: var(--shadow-xs);
}
.ledger-filters {
  display: flex;
  align-items: flex-end;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.ledger-filters label {
  display: grid;
  gap: var(--space-1);
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 600;
}
.ledger-filters input {
  min-height: 36px;
  padding: var(--space-1) var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: var(--text-sm);
}
.lp-search-field {
  flex: 1 1 200px;
}
.lp-search-field input {
  width: 100%;
  box-sizing: border-box;
}
.lp-clear-btn {
  min-height: 36px;
}
.lp-items-list {
  display: grid;
  gap: var(--space-2);
}
.ledger-item {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface);
  font-size: var(--text-xs);
  transition: border-color var(--motion-fast) var(--motion-ease), background var(--motion-fast) var(--motion-ease);
}
.ledger-item:hover {
  border-color: var(--line-strong);
  background: var(--surface-2);
}
.lp-item-main {
  display: grid;
  gap: 4px;
  flex: 1 1 240px;
  min-width: 0;
}
.lp-item-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.lp-item-title strong {
  font-size: var(--text-sm);
  color: var(--ink);
  overflow-wrap: anywhere;
}
.lp-item-main small {
  color: var(--ink-3);
}
.lp-kind-pill {
  padding: 2px var(--space-2);
  border-radius: var(--radius-pill);
  font-size: var(--text-xs);
  font-weight: 600;
  background: var(--surface-3);
  color: var(--ink-2);
}
.lp-kind-pill.kind-expense {
  background: var(--tone-slate-soft);
  color: var(--tone-slate);
}
.lp-kind-pill.kind-refund {
  background: var(--warning-bg);
  color: var(--warning);
}
.lp-kind-pill.kind-own_transfer {
  background: var(--accent-soft);
  color: var(--accent-ink);
}
.lp-origin-pill {
  padding: 1px var(--space-2);
  border-radius: var(--radius-xs);
  background: var(--surface-2);
  border: 1px solid var(--line-soft);
  color: var(--ink-3);
  font-size: var(--text-xs);
}
.lp-item-end {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  flex-shrink: 0;
}
.lp-item-end b {
  font-size: var(--text-md);
  color: var(--ink);
  white-space: nowrap;
}
.lp-source-btn {
  padding: 5px var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 550;
  cursor: pointer;
  white-space: nowrap;
  transition: border-color var(--motion-fast) var(--motion-ease), background var(--motion-fast) var(--motion-ease), color var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease-spring);
}
.lp-source-btn:hover:not(:disabled) {
  border-color: var(--line-strong);
  background: var(--surface-2);
  color: var(--ink);
}
.lp-source-btn:active:not(:disabled) {
  transform: scale(.96);
}
.lp-source-btn.danger:hover:not(:disabled) {
  border-color: var(--danger-line);
  background: var(--danger-bg);
  color: var(--danger);
}
.ledger-source-evidence {
  flex: 0 0 100%;
  width: 100%;
}
.ledger-detail {
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  padding: var(--space-3) var(--space-4);
  background: var(--surface-2);
}
.ledger-detail summary {
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: var(--text-sm);
  font-weight: 650;
  color: var(--ink);
  list-style: none;
}
.ledger-detail summary::-webkit-details-marker {
  display: none;
}
.ledger-detail summary::after {
  content: '▾';
  color: var(--ink-3);
  transition: transform var(--motion-control) var(--motion-ease);
}
.ledger-detail[open] summary::after {
  transform: rotate(180deg);
}
.ledger-detail .lp-items-list {
  margin-top: var(--space-3);
}
.ledger-relations {
  padding-top: var(--space-4);
  border-top: 1px solid var(--line-soft);
  display: grid;
  gap: var(--space-3);
}
.lp-rel-head {
  display: grid;
  gap: var(--space-1);
}
.lp-candidate-list {
  display: grid;
  gap: var(--space-3);
}
.candidate {
  display: grid;
  gap: var(--space-3);
  padding: var(--space-4);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface-2);
}
.lp-cand-top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.lp-cand-top > div:first-child {
  display: grid;
  gap: 4px;
}
.lp-cand-top strong {
  font-size: var(--text-md);
  color: var(--ink);
}
.lp-cand-top span {
  font-size: var(--text-xs);
  color: var(--ink-2);
}
.candidate-sources {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.lp-cand-inputs {
  display: flex;
  align-items: flex-end;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.lp-cand-inputs label {
  display: grid;
  gap: 4px;
  font-size: var(--text-xs);
  font-weight: 600;
  color: var(--ink-2);
}
.lp-note-input {
  flex: 1 1 240px;
}
.lp-cand-inputs input,
.lp-cand-inputs select {
  min-height: 36px;
  padding: var(--space-1) var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: var(--text-sm);
}
.lp-confirm-btn {
  min-height: 36px;
}
.candidate-pager {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: var(--space-3);
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.candidate-pager button {
  padding: 6px var(--space-4);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink-2);
  cursor: pointer;
}
.candidate-pager button:hover:not(:disabled) {
  border-color: var(--line-strong);
  background: var(--surface-2);
  color: var(--ink);
}
.lp-fade-enter-active,
.lp-fade-leave-active {
  transition: opacity var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease);
}
.lp-fade-enter-from,
.lp-fade-leave-to {
  opacity: 0;
  transform: translateY(-4px);
}
@media (max-width: 1020px) {
  .ledger-totals {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .lp-hero {
    grid-column: 1 / -1;
  }
  .monthly-row {
    grid-template-columns: 70px 1fr;
  }
}
@media (max-width: 650px) {
  .ledger-panel {
    padding: var(--space-4);
    border-radius: var(--radius-lg);
  }
  .bulk-action {
    align-items: stretch;
    flex-direction: column;
  }
  .lp-item-end {
    width: 100%;
    justify-content: space-between;
  }
}
@media (prefers-reduced-motion: reduce) {
  .ledger-panel *,
  .ledger-panel *::before,
  .ledger-panel *::after {
    animation: none !important;
    transition: none !important;
  }
}
</style>
