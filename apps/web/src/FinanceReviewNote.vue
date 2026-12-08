<script setup lang="ts">
import { ref, watch } from 'vue'
import { request, mutate } from './api'

type Review = { id: string; revision: number; status: string; notes: string; rule_version: number }
type Reason = { code: string; label: string; evidence: string[] }
type RefundEvidence = {
  mode: 'source_hint_only'
  has_hint: boolean
  refund_amounts: string[]
  payment_amounts: string[]
  status_values: string[]
  amount_relation: 'none' | 'equal' | 'partial' | 'exceeds' | 'ambiguous'
  unparseable_refund_values: string[]
}
type RefundCandidate = {
  group_id: string
  batch_id: string
  platform: string
  transaction_id: string
  last_time: string
  direction: string
  amounts: string[]
  statuses: string[]
  observation_count: number
  match_kind: 'same_merchant_order'
}
type RefundCandidates = {
  mode: 'same_merchant_order_hint_only'
  group_id: string
  batch_id: string
  reason: 'not_refund_hint' | 'no_merchant_order' | 'no_match' | 'matched'
  summary: { candidate_count: number; shown: number; truncated: boolean }
  items: RefundCandidate[]
}

const props = defineProps<{ group: string; cursor: number }>()
const emit = defineEmits<{ changed: []; candidate: [candidate: RefundCandidate] }>()

const item = ref<Review | null>(null)
const status = ref('pending')
const notes = ref('')
const reasons = ref<Reason[]>([])
const refundEvidence = ref<RefundEvidence | null>(null)
const refundCandidates = ref<RefundCandidates | null>(null)
const ruleVersion = ref(1)
const error = ref('')
const refundCandidatesError = ref('')
const notice = ref('')
const loading = ref(false)
const refundCandidatesLoading = ref(false)
const busy = ref(false)
const dirty = ref(false)
const external = ref(false)
const history = ref<{ revision: number; snapshot: Review; created_at: string }[] | null>(null)

const labels: Record<string, string> = { pending: '待核对', deferred: '暂缓', reviewed: '已核对' }
const statusOrder = ['pending', 'deferred', 'reviewed'] as const
const relationLabels: Record<RefundEvidence['amount_relation'], string> = {
  none: '未形成金额关系',
  equal: '候选金额相等',
  partial: '候选退款金额较少',
  exceeds: '候选退款金额较多',
  ambiguous: '金额关系不明'
}

let generation = 0

function selectStatus(value: string) {
  if (busy.value) return
  status.value = value
  dirty.value = true
}

async function loadRefundCandidates(gen: number) {
  refundCandidatesLoading.value = true
  refundCandidatesError.value = ''
  try {
    const r = await request<RefundCandidates>('/finance/groups/' + props.group + '/refund-candidates')
    if (gen !== generation) return
    refundCandidates.value = r
  } catch (e) {
    if (gen === generation) refundCandidatesError.value = (e as Error).message
  } finally {
    if (gen === generation) refundCandidatesLoading.value = false
  }
}

async function load() {
  const gen = ++generation
  loading.value = true
  error.value = ''
  refundCandidates.value = null
  refundCandidatesError.value = ''
  refundCandidatesLoading.value = false
  try {
    const r = await request<{ item: Review | null; reasons: Reason[]; refund_evidence?: RefundEvidence | null; rule_version: number }>(
      '/finance/groups/' + props.group + '/review'
    )
    if (gen !== generation) return
    item.value = r.item
    status.value = r.item?.status || 'pending'
    notes.value = r.item?.notes || ''
    reasons.value = r.reasons
    refundEvidence.value = r.refund_evidence || null
    ruleVersion.value = r.rule_version
    dirty.value = false
    external.value = false
    history.value = null
    if (refundEvidence.value?.has_hint) void loadRefundCandidates(gen)
  } catch (e) {
    if (gen === generation) error.value = (e as Error).message
  } finally {
    if (gen === generation) loading.value = false
  }
}

async function save() {
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    await mutate('/finance/groups/' + props.group + '/review', 'PUT', { status: status.value, notes: notes.value }, item.value?.revision || 0)
    await load()
    notice.value = '核对记录已保存，每日素材会同步显示。'
    emit('changed')
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}

async function showHistory() {
  if (history.value) {
    history.value = null
    return
  }
  try {
    history.value = (await request<{ items: typeof history.value }>('/history/finance_review/' + props.group)).items
  } catch (e) {
    error.value = (e as Error).message
  }
}

watch(
  () => props.group,
  () => {
    dirty.value = false
    notice.value = ''
    void load()
  },
  { immediate: true }
)
watch(
  () => props.cursor,
  () => {
    if (dirty.value) {
      external.value = true
      return
    }
    void load()
  }
)
</script>

<template>
  <section class="review-note">
    <header class="rn-head">
      <div>
        <h3>这组账单的核对记录</h3>
        <p class="rn-lead">这里记录处理进度和依据。已核对不代表已配对、已入账或生活经历已确认；原始账单保持不变。</p>
      </div>
      <span class="rn-status-pill" :class="`tone-${status}`">{{ labels[status] || status }}</span>
    </header>

    <p v-if="loading" class="rn-loading" role="status">读取核对记录…</p>
    <template v-else>
      <div v-if="reasons.length" class="rn-reasons">
        <details v-for="r in reasons" :key="r.code" class="rn-reason">
          <summary>
            <span>{{ r.label }}</span>
            <small class="rn-count">{{ r.evidence.length }} 条依据</small>
          </summary>
          <ul>
            <li v-for="e in r.evidence" :key="e">{{ e }}</li>
          </ul>
        </details>
      </div>
      <p v-else class="rn-empty-reason">当前规则未发现这几类线索；不代表账目已经核实。</p>

      <section v-if="refundEvidence?.has_hint" class="refund-evidence" aria-label="退款来源线索">
        <h4>退款来源线索</h4>
        <p class="rn-subnote">
          这是旧来源组级线索，来源组尚未按本人账户拆分，可能混有不同账户，不能据此认定为本人退款。以下内容只从本来源组的账单字段提取，可能包含同一笔交易的多个导出版本；金额不相加，也没有确认与原支付配对，因此不代表正式退款或净支出。
        </p>
        <dl class="rn-dl">
          <dt>来源行交易金额</dt>
          <dd class="num">{{ refundEvidence.payment_amounts.join(' / ') || '未识别' }}</dd>
          <dt>退款列候选金额</dt>
          <dd class="num">{{ refundEvidence.refund_amounts.join(' / ') || '未记载' }}</dd>
          <dt>退款状态</dt>
          <dd>{{ refundEvidence.status_values.join(' / ') || '未记载' }}</dd>
          <dt>候选金额关系</dt>
          <dd>
            {{ relationLabels[refundEvidence.amount_relation] || '金额关系不明' }}
            <span v-if="refundEvidence.amount_relation === 'ambiguous'">（候选值不唯一或无法可靠比较）</span>
          </dd>
          <template v-if="refundEvidence.unparseable_refund_values.length">
            <dt>无法解析的退款原值</dt>
            <dd>{{ refundEvidence.unparseable_refund_values.join(' / ') }}</dd>
          </template>
        </dl>
        <p class="source-hint">原证据提示：请回到下方原始行及退款原列核实。系统当前只展示来源线索，没有建立退款关系。</p>

        <section class="refund-candidates" aria-label="可能相关来源">
          <h4>{{ refundCandidates && refundCandidates.summary.candidate_count > 0 ? '尚未确认原支付' : '未定位原支付' }}</h4>
          <p v-if="refundCandidatesLoading" class="rn-subnote" role="status">正在查找同商家订单号的可能相关来源…</p>
          <p v-else-if="refundCandidatesError" class="form-error" role="alert">{{ refundCandidatesError }}</p>
          <template v-else-if="refundCandidates">
            <p class="rn-subnote">
              同商家订单号弱候选 <strong class="num">{{ refundCandidates.summary.candidate_count }}</strong> 条；它们只表示可能相关，尚未配对，也不表示净支出。
            </p>
            <p v-if="!refundCandidates.items.length" class="source-hint">
              {{
                refundCandidates.reason === 'no_merchant_order'
                  ? '没有可用于对照的商家订单号，因此暂未定位原支付。'
                  : refundCandidates.reason === 'no_match'
                    ? '已按同批次、同平台的商家订单号查找，未找到可能相关来源。'
                    : '暂未定位原支付。'
              }}
            </p>
            <div v-else class="candidate-list">
              <article v-for="candidate in refundCandidates.items" :key="candidate.group_id" class="candidate">
                <dl class="rn-dl">
                  <dt>时间</dt>
                  <dd class="num">{{ candidate.last_time || '未记载' }}</dd>
                  <dt>方向</dt>
                  <dd>{{ candidate.direction || '未标注' }}</dd>
                  <dt>金额</dt>
                  <dd class="num">{{ candidate.amounts.join(' / ') || '未记载' }}</dd>
                  <dt>状态</dt>
                  <dd>{{ candidate.statuses.join(' / ') || '未记载' }}</dd>
                  <dt>来源</dt>
                  <dd class="num">{{ candidate.observation_count }} 份观察</dd>
                </dl>
                <button type="button" class="secondary rn-action-btn" @click="emit('candidate', candidate)">查看可能相关来源 →</button>
              </article>
            </div>
            <p v-if="refundCandidates.summary.truncated" class="notice">候选过多，仅显示前 {{ refundCandidates.summary.shown }} 条。</p>
          </template>
        </section>
      </section>

      <p v-if="item && item.rule_version !== ruleVersion" class="notice">识别规则已更新，请重新核对；旧备注仍保留。</p>

      <form class="rn-form" @submit.prevent="save">
        <div class="rn-field">
          <span class="rn-label" id="rn-status-label">核对进度</span>
          <div class="rn-seg" role="radiogroup" aria-labelledby="rn-status-label">
            <button
              v-for="value in statusOrder"
              :key="value"
              type="button"
              role="radio"
              :aria-checked="status === value"
              :disabled="busy"
              :class="['rn-seg-btn', { active: status === value }]"
              @click="selectStatus(value)"
            >
              {{ labels[value] }}
            </button>
          </div>
        </div>

        <label class="rn-field">
          <span class="rn-label">核对依据或待办</span>
          <textarea
            v-model="notes"
            aria-label="核对依据或待办"
            maxlength="2000"
            rows="3"
            :required="status !== 'pending'"
            :disabled="busy"
            placeholder="例如：两份为不同时间导出的同一笔；仍需找到对应退款或另一侧转账。"
            @input="dirty = true"
          />
        </label>

        <Transition name="rn-fade">
          <p v-if="external" class="notice">其他数据有更新，你正在填写的内容已保留。若发生版本冲突，请重新读取后比较。</p>
        </Transition>
        <Transition name="rn-fade">
          <p v-if="error" role="alert" class="form-error">{{ error }}</p>
        </Transition>
        <Transition name="rn-fade">
          <p v-if="notice" role="status" class="rn-saved-banner">{{ notice }}</p>
        </Transition>

        <div class="rn-actions">
          <button class="primary rn-submit" :disabled="busy">{{ busy ? '保存中…' : '保存核对记录' }}</button>
          <button type="button" class="secondary rn-ghost" :disabled="busy" @click="load">重新读取</button>
          <button v-if="item" type="button" class="text-button" @click="showHistory">
            {{ history ? '收起修订历史' : '核对修订历史' }}
          </button>
        </div>
      </form>

      <Transition name="rn-collapse">
        <div v-if="history" class="rn-history-wrap">
          <div class="rn-history">
            <article v-for="h in history" :key="h.revision" class="rn-history-row">
              <div class="rn-history-meta">
                <strong class="num">v{{ h.revision }}</strong>
                <span class="rn-status-pill" :class="`tone-${h.snapshot.status}`">{{ labels[h.snapshot.status] || h.snapshot.status }}</span>
                <small class="num">{{ new Date(h.created_at).toLocaleString('zh-CN') }}</small>
              </div>
              <p class="preserve">{{ h.snapshot.notes || '未填写备注' }}</p>
            </article>
          </div>
        </div>
      </Transition>
    </template>
  </section>
</template>

<style scoped>
.review-note {
  margin: var(--space-5) var(--space-6);
  padding: var(--space-5);
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  background: var(--surface-2);
  display: grid;
  gap: var(--space-4);
}
.rn-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.rn-head h3 {
  margin: 0 0 var(--space-1);
  font-size: var(--text-lg);
  color: var(--ink);
}
.rn-lead,
.rn-subnote,
.rn-empty-reason,
.rn-loading {
  margin: 0;
  color: var(--ink-3);
  font-size: var(--text-xs);
  line-height: 1.65;
}
.rn-status-pill {
  display: inline-flex;
  align-items: center;
  padding: var(--space-1) var(--space-3);
  border-radius: var(--radius-pill);
  font-size: var(--text-xs);
  font-weight: 600;
  white-space: nowrap;
  background: var(--surface-3);
  color: var(--ink-2);
}
.rn-status-pill.tone-pending {
  background: var(--warning-bg);
  color: var(--warning);
}
.rn-status-pill.tone-reviewed {
  background: var(--success-bg);
  color: var(--success);
}
.rn-status-pill.tone-deferred {
  background: var(--surface-3);
  color: var(--ink-3);
}
.rn-reasons {
  display: grid;
  gap: var(--space-2);
}
.rn-reason {
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface);
  padding: var(--space-3) var(--space-4);
  font-size: var(--text-sm);
  transition: border-color var(--motion-fast) var(--motion-ease);
}
.rn-reason:hover {
  border-color: var(--line-strong);
}
.rn-reason summary {
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  font-weight: 600;
  color: var(--ink);
  list-style: none;
}
.rn-reason summary::-webkit-details-marker {
  display: none;
}
.rn-reason summary::after {
  content: '▾';
  color: var(--ink-3);
  transition: transform var(--motion-control) var(--motion-ease);
}
.rn-reason[open] summary::after {
  transform: rotate(180deg);
}
.rn-count {
  margin-left: auto;
  margin-right: var(--space-2);
  font-size: var(--text-xs);
  font-weight: 500;
  color: var(--ink-3);
  font-variant-numeric: tabular-nums;
}
.rn-reason ul {
  margin: var(--space-3) 0 0;
  padding-left: var(--space-5);
  color: var(--ink-2);
  font-size: var(--text-xs);
  line-height: 1.65;
  display: grid;
  gap: var(--space-1);
}
.refund-evidence {
  padding: var(--space-4);
  border: 1px solid var(--warning-line);
  border-radius: var(--radius-md);
  background: var(--warning-bg);
  display: grid;
  gap: var(--space-3);
}
.refund-evidence h4 {
  margin: 0;
  font-size: var(--text-md);
  color: var(--ink);
}
.rn-dl {
  display: grid;
  grid-template-columns: 140px minmax(0, 1fr);
  gap: var(--space-2) var(--space-3);
  margin: 0;
  font-size: var(--text-sm);
}
.rn-dl dt {
  color: var(--ink-3);
  font-size: var(--text-xs);
}
.rn-dl dd {
  margin: 0;
  color: var(--ink);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.num {
  font-variant-numeric: tabular-nums;
}
.source-hint {
  margin: 0;
  font-size: var(--text-xs);
  font-weight: 600;
  color: var(--warning);
  line-height: 1.6;
}
.refund-candidates {
  padding-top: var(--space-3);
  border-top: 1px solid var(--warning-line);
  display: grid;
  gap: var(--space-3);
}
.candidate-list {
  display: grid;
  gap: var(--space-2);
}
.candidate {
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--warning-line);
  border-radius: var(--radius-md);
  background: var(--surface);
  display: grid;
  gap: var(--space-3);
  transition: border-color var(--motion-fast) var(--motion-ease), box-shadow var(--motion-control) var(--motion-ease);
}
.candidate:hover {
  border-color: var(--warning);
  box-shadow: var(--shadow-xs);
}
.rn-action-btn {
  justify-self: start;
  transition: transform var(--motion-fast) var(--motion-ease-spring), border-color var(--motion-fast) var(--motion-ease);
}
.rn-action-btn:active {
  transform: scale(.97);
}
.rn-form {
  display: grid;
  gap: var(--space-3);
  padding: 0;
}
.rn-field {
  display: grid;
  gap: var(--space-2);
  margin: 0;
}
.rn-label {
  font-size: var(--text-xs);
  font-weight: 600;
  color: var(--ink-2);
}
.rn-seg {
  display: inline-flex;
  gap: 2px;
  padding: 3px;
  border-radius: var(--radius-md);
  background: var(--surface-3);
  justify-self: start;
}
.rn-seg-btn {
  min-height: 32px;
  padding: 0 var(--space-4);
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-3);
  font-size: var(--text-sm);
  font-weight: 550;
  cursor: pointer;
  transition: background var(--motion-fast) var(--motion-ease), color var(--motion-fast) var(--motion-ease), box-shadow var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease-spring);
}
.rn-seg-btn:hover:not(:disabled) {
  color: var(--ink);
}
.rn-seg-btn:active:not(:disabled) {
  transform: scale(.96);
}
.rn-seg-btn.active {
  background: var(--surface);
  color: var(--ink);
  box-shadow: var(--shadow-xs);
}
.rn-form textarea {
  min-height: 84px;
  width: 100%;
  box-sizing: border-box;
  padding: var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: var(--text-sm);
  line-height: 1.6;
  resize: vertical;
  transition: border-color var(--motion-fast) var(--motion-ease), box-shadow var(--motion-fast) var(--motion-ease);
}
.rn-form textarea:focus {
  outline: none;
  border-color: var(--accent);
  box-shadow: var(--ring);
}
.rn-saved-banner {
  margin: 0;
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--success-line);
  border-radius: var(--radius-sm);
  background: var(--success-bg);
  color: var(--success);
  font-size: var(--text-xs);
  font-weight: 550;
}
.rn-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-3);
}
.rn-submit,
.rn-ghost {
  transition: transform var(--motion-fast) var(--motion-ease-spring), background var(--motion-fast) var(--motion-ease), border-color var(--motion-fast) var(--motion-ease);
}
.rn-submit:active:not(:disabled),
.rn-ghost:active:not(:disabled) {
  transform: scale(.97);
}
.rn-history-wrap {
  display: grid;
  grid-template-rows: 1fr;
}
.rn-history {
  overflow: hidden;
  display: grid;
  gap: var(--space-2);
  padding-top: var(--space-3);
  border-top: 1px solid var(--line);
}
.rn-history-row {
  padding: var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-sm);
  background: var(--surface);
  font-size: var(--text-sm);
}
.rn-history-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
  margin-bottom: var(--space-2);
}
.rn-history-meta small {
  color: var(--ink-3);
  font-size: var(--text-xs);
  margin-left: auto;
}
.rn-history-row p {
  margin: 0;
  color: var(--ink-2);
  font-size: var(--text-xs);
  line-height: 1.6;
}
.rn-fade-enter-active,
.rn-fade-leave-active {
  transition: opacity var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease);
}
.rn-fade-enter-from,
.rn-fade-leave-to {
  opacity: 0;
  transform: translateY(-4px);
}
.rn-collapse-enter-active,
.rn-collapse-leave-active {
  transition: grid-template-rows var(--motion-control) var(--motion-ease), opacity var(--motion-control) var(--motion-ease);
}
.rn-collapse-enter-from,
.rn-collapse-leave-to {
  grid-template-rows: 0fr;
  opacity: 0;
}
@media (max-width: 650px) {
  .review-note {
    margin: var(--space-4);
    padding: var(--space-4);
  }
  .rn-dl {
    grid-template-columns: 1fr;
    gap: var(--space-1);
  }
}
@media (prefers-reduced-motion: reduce) {
  .review-note *,
  .review-note *::before,
  .review-note *::after {
    animation: none !important;
    transition: none !important;
  }
}
</style>
