<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { mutate, request } from './api'
import { validRouteDate } from './route'
import RecordLinksPanel from './RecordLinksPanel.vue'
import SourceAssociationsPanel from './SourceAssociationsPanel.vue'

type Kind = 'expense' | 'income' | 'transfer' | 'refund'
type RecordItem = {
  id: string
  revision: number
  event_date: string
  title: string
  kind: Kind
  amount: number
  category: string | null
  note: string | null
  account_id: string | null
  collection_id: string | null
  deleted_at: string | null
}
type Summary = { expense: number; income: number; transfer: number; refund: number; net_expense: number; count: number }
type Account = { id: string; name: string; active: boolean }
type Collection = { id: string; title: string }

const props = defineProps<{ date: string; cursor: number; compact?: boolean; selectedId?: string }>()
const emit = defineEmits<{ changed: []; count: [value: number | null]; openEvent: [id: string]; openFinance: [date: string, id: string] }>()

const items = ref<RecordItem[]>([])
const summary = ref<Summary | null>(null)
const loading = ref(true)
const error = ref('')
const notice = ref('')
const busy = ref(false)
const showTrash = ref(false)
const accounts = ref<Account[]>([])
const collections = ref<Collection[]>([])
const optionsError = ref('')
const editing = ref<RecordItem | null>(null)
const editorOpen = ref(false)
const confirmDeleteId = ref('')
const expandedLinksId = ref('')
const eventDate = ref('')
const title = ref('')
const kind = ref<Kind>('expense')
const amount = ref('')
const category = ref('')
const note = ref('')
const accountId = ref('')
const collectionId = ref('')

let generation = 0
let appliedSelection = ''

const kindLabel: Record<Kind, string> = { expense: '支出', income: '收入', transfer: '转账', refund: '退款' }
const kindOrder: Kind[] = ['expense', 'income', 'transfer', 'refund']
const money = (value: number) => '¥' + Number(value).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
const validAmount = computed(() => /^(?:0|[1-9]\d{0,11})(?:\.\d{1,2})?$/.test(amount.value.trim()) && Number(amount.value) > 0)
const ready = computed(
  () =>
    validRouteDate(eventDate.value) &&
    !!title.value.trim() &&
    title.value.trim().length <= 200 &&
    validAmount.value &&
    category.value.length <= 80 &&
    note.value.length <= 4000
)
const visible = computed(() => items.value.filter(item => showTrash.value || !item.deleted_at))
const trashCount = computed(() => items.value.filter(item => !!item.deleted_at).length)

async function load() {
  const date = props.date
  const n = ++generation
  loading.value = true
  error.value = ''
  emit('count', null)
  try {
    const endpoint = `/finance/manual-records?from=${encodeURIComponent(date)}&to=${encodeURIComponent(date)}`
    const [result, trash] = await Promise.all([
      request<{ items: RecordItem[]; summary: Summary; scope: string }>(endpoint),
      request<{ items: RecordItem[] }>(endpoint + '&trash=true')
    ])
    if (n !== generation) return
    items.value = [...result.items, ...trash.items]
    summary.value = result.summary
    emit('count', result.summary.count)
    revealSelection()
  } catch (e) {
    if (n === generation) error.value = (e as Error).message
  } finally {
    if (n === generation) loading.value = false
  }
}

function revealSelection() {
  if (props.compact || !props.selectedId) return
  const selection = props.date + ':' + props.selectedId
  const item = items.value.find(entry => entry.id === props.selectedId)
  if (!item || appliedSelection === selection) return
  appliedSelection = selection
  expandedLinksId.value = item.id
  if (item.deleted_at) showTrash.value = true
  void nextTick(() => document.getElementById('manual-finance-' + item.id)?.scrollIntoView({ behavior: 'smooth', block: 'center' }))
}

async function loadOptions() {
  const results = await Promise.allSettled([request<{ items: Account[] }>('/finance/accounts'), request<{ items: Collection[] }>('/collections')])
  accounts.value = results[0].status === 'fulfilled' ? results[0].value.items : []
  collections.value = results[1].status === 'fulfilled' ? results[1].value.items : []
  optionsError.value = results.some(result => result.status === 'rejected') ? '部分关联选项暂不可读，仍可不关联保存。' : ''
}

function openNew() {
  editing.value = null
  eventDate.value = props.date
  title.value = ''
  kind.value = 'expense'
  amount.value = ''
  category.value = ''
  note.value = ''
  accountId.value = ''
  collectionId.value = ''
  confirmDeleteId.value = ''
  editorOpen.value = true
  notice.value = ''
  void loadOptions()
}

function openEdit(item: RecordItem) {
  editing.value = item
  eventDate.value = item.event_date
  title.value = item.title
  kind.value = item.kind
  amount.value = Number(item.amount).toFixed(2)
  category.value = item.category || ''
  note.value = item.note || ''
  accountId.value = item.account_id || ''
  collectionId.value = item.collection_id || ''
  confirmDeleteId.value = ''
  editorOpen.value = true
  notice.value = ''
  void loadOptions()
}

async function save() {
  if (busy.value || !ready.value) return
  busy.value = true
  error.value = ''
  notice.value = ''
  const current = editing.value
  const payload = {
    event_date: eventDate.value,
    title: title.value.trim(),
    kind: kind.value,
    amount: Number(amount.value.trim()),
    category: category.value.trim() || null,
    note: note.value.trim() || null,
    account_id: accountId.value || null,
    collection_id: collectionId.value || null
  }
  try {
    await mutate(
      current ? '/finance/manual-records/' + encodeURIComponent(current.id) : '/finance/manual-records',
      current ? 'PATCH' : 'POST',
      payload,
      current?.revision
    )
    editorOpen.value = false
    editing.value = null
    notice.value = '手填流水已保存。'
    await load()
    emit('changed')
  } catch (e) {
    error.value = '保存失败，输入仍保留：' + (e as Error).message
  } finally {
    busy.value = false
  }
}

async function remove(item: RecordItem) {
  if (busy.value || confirmDeleteId.value !== item.id) return
  busy.value = true
  error.value = ''
  try {
    await mutate('/finance/manual-records/' + encodeURIComponent(item.id), 'DELETE', {}, item.revision)
    confirmDeleteId.value = ''
    notice.value = '已移到回收状态，可展开查看并恢复。'
    await load()
    emit('changed')
  } catch (e) {
    error.value = '移除失败：' + (e as Error).message
  } finally {
    busy.value = false
  }
}

async function restore(item: RecordItem) {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    await mutate('/finance/manual-records/' + encodeURIComponent(item.id) + '/restore', 'POST', {}, item.revision)
    notice.value = '已恢复这笔手填流水。'
    await load()
    emit('changed')
  } catch (e) {
    error.value = '恢复失败：' + (e as Error).message
  } finally {
    busy.value = false
  }
}

watch(
  () => props.date,
  () => {
    editorOpen.value = false
    confirmDeleteId.value = ''
    expandedLinksId.value = ''
    appliedSelection = ''
    summary.value = null
    items.value = []
    void load()
  },
  { immediate: true }
)
watch(
  () => props.cursor,
  () => {
    void load()
  }
)
watch(
  () => props.selectedId,
  () => {
    appliedSelection = ''
    revealSelection()
  }
)
</script>

<template>
  <section class="manual-finance" :class="{ compact }" aria-label="手填流水">
    <header class="mf-head">
      <div>
        <span class="mf-eyebrow">人民币 CNY · 手动记录</span>
        <h3>手填流水</h3>
      </div>
      <button type="button" class="mf-add-btn" :disabled="busy" @click="openNew">＋ 记一笔</button>
    </header>

    <p class="scope-note">只汇总手填记录，与导入账单线索分开。同一交易可能两处都有，尚未做去重合并；转账不算消费，退款按发生日扣减净支出。</p>

    <p v-if="loading && !summary" class="state-note" role="status">正在读取这一天的手填流水…</p>
    <p v-else-if="error && !summary" class="state-error" role="alert">
      手填流水暂不可读：{{ error }}
      <button type="button" class="mf-inline-btn" @click="load">重试</button>
    </p>

    <template v-else-if="summary">
      <div v-if="summary.count" class="totals num">
        <div class="mf-metric primary">
          <span>净支出</span>
          <strong>{{ money(summary.net_expense) }}</strong>
        </div>
        <div class="mf-metric">
          <span>支出</span>
          <b>{{ money(summary.expense) }}</b>
        </div>
        <div class="mf-metric">
          <span>退款</span>
          <b>{{ money(summary.refund) }}</b>
        </div>
        <div class="mf-metric">
          <span>收入</span>
          <b>{{ money(summary.income) }}</b>
        </div>
        <div class="mf-metric">
          <span>转账</span>
          <b>{{ money(summary.transfer) }}</b>
        </div>
      </div>
      <p v-else class="state-note mf-empty-day">当天还没有手填流水。可用“记一笔”直接添加。</p>

      <template v-if="!compact">
        <div v-if="visible.length" class="mf-list">
          <article
            v-for="item in visible"
            :id="'manual-finance-' + item.id"
            :key="item.id"
            class="finance-row"
            :class="{ deleted: !!item.deleted_at, selected: item.id === selectedId }"
          >
            <div class="mf-row-main">
              <div class="mf-row-title">
                <span class="kind-pill" :class="`kind-${item.kind}`">{{ kindLabel[item.kind] }}</span>
                <strong>{{ item.title }}</strong>
                <span v-if="item.category" class="mf-cat-tag">{{ item.category }}</span>
                <span v-else class="mf-cat-tag muted">未分类</span>
                <span v-if="item.deleted_at" class="mf-deleted-tag">已移除</span>
              </div>
              <p v-if="item.note" class="mf-note">{{ item.note }}</p>
            </div>

            <div class="row-end">
              <b class="mf-amount num" :class="`kind-${item.kind}`">{{ money(item.amount) }}</b>
              <div class="mf-row-actions">
                <template v-if="!item.deleted_at">
                  <button type="button" class="mf-action" :disabled="busy" @click="openEdit(item)">编辑</button>
                  <button
                    type="button"
                    class="mf-action danger"
                    :disabled="busy"
                    @click="confirmDeleteId = confirmDeleteId === item.id ? '' : item.id"
                  >
                    移除
                  </button>
                </template>
                <button v-else type="button" class="mf-action accent" :disabled="busy" @click="restore(item)">恢复</button>
                <button
                  type="button"
                  class="mf-action"
                  :class="{ on: expandedLinksId === item.id }"
                  :aria-expanded="expandedLinksId === item.id"
                  @click="expandedLinksId = expandedLinksId === item.id ? '' : item.id"
                >
                  {{ expandedLinksId === item.id ? '收起关联事项' : '关联事项' }}
                </button>
              </div>
            </div>

            <Transition name="mf-collapse">
              <div v-if="confirmDeleteId === item.id" class="mf-collapse-box">
                <div class="confirm">
                  <span>移到回收状态？可随时展开恢复。</span>
                  <div class="confirm-btns">
                    <button type="button" class="mf-confirm-danger" :disabled="busy" @click="remove(item)">确认移除</button>
                    <button type="button" class="mf-confirm-cancel" :disabled="busy" @click="confirmDeleteId = ''">取消</button>
                  </div>
                </div>
              </div>
            </Transition>

            <Transition name="mf-collapse">
              <div v-if="expandedLinksId === item.id" class="mf-collapse-box">
                <div class="row-links-inner">
                  <SourceAssociationsPanel type="finance_manual_record" :id="item.id" :cursor="cursor" />
                  <RecordLinksPanel
                    type="finance_manual_record"
                    :id="item.id"
                    :cursor="cursor"
                    :allow-add="!item.deleted_at"
                    @changed="emit('changed')"
                    @open-event="id => emit('openEvent', id)"
                    @open-finance="(date, id) => emit('openFinance', date, id)"
                  />
                </div>
              </div>
            </Transition>
          </article>
        </div>

        <button v-if="trashCount" class="trash-toggle" type="button" @click="showTrash = !showTrash">
          {{ showTrash ? '收起已移除记录' : `查看已移除记录（${trashCount}）` }}
        </button>
      </template>
    </template>

    <Transition name="mf-fade">
      <p v-if="notice" role="status" class="mf-notice">{{ notice }}</p>
    </Transition>
    <Transition name="mf-fade">
      <p v-if="error && summary" role="alert" class="state-error">{{ error }}</p>
    </Transition>

    <Transition name="mf-sheet">
      <div v-if="editorOpen" class="mf-sheet-wrap">
        <form class="editor" @submit.prevent="save">
          <div class="mf-editor-head">
            <h4>{{ editing ? '编辑这笔流水' : '记一笔' }}</h4>
            <button type="button" class="mf-action" :disabled="busy" @click="editorOpen = false">收起</button>
          </div>

          <div class="mf-kind-bar" role="radiogroup" aria-label="类型">
            <button
              v-for="k in kindOrder"
              :key="k"
              type="button"
              role="radio"
              :aria-checked="kind === k"
              :disabled="busy"
              :class="['mf-kind-choice', `kind-${k}`, { active: kind === k }]"
              @click="kind = k"
            >
              {{ kindLabel[k] }}
            </button>
          </div>

          <div class="fields">
            <label>
              日期
              <input v-model="eventDate" type="date" required :disabled="busy" />
            </label>
            <label>
              金额（元）
              <input v-model="amount" class="num" type="text" inputmode="decimal" required :disabled="busy" placeholder="例如：35.60" />
            </label>
            <label>
              这笔是什么
              <input v-model="title" maxlength="200" required :disabled="busy" placeholder="例如：午饭、地铁通勤、买书" />
            </label>
            <label>
              类别（可选）
              <input v-model="category" maxlength="80" :disabled="busy" placeholder="例如：餐饮、交通、日用" />
            </label>
            <label class="field-wide">
              说明（可选）
              <textarea v-model="note" maxlength="4000" rows="2" :disabled="busy" />
            </label>
            <label>
              账户（可选）
              <select v-model="accountId" :disabled="busy">
                <option value="">不关联账户</option>
                <option v-if="accountId && !accounts.some(entry => entry.id === accountId)" :value="accountId">当前关联账户</option>
                <option v-for="account in accounts.filter(entry => entry.active || entry.id === accountId)" :key="account.id" :value="account.id">
                  {{ account.name }}
                </option>
              </select>
            </label>
            <label>
              物品或足迹（可选）
              <select v-model="collectionId" :disabled="busy">
                <option value="">不关联物品</option>
                <option v-if="collectionId && !collections.some(entry => entry.id === collectionId)" :value="collectionId">当前关联物品</option>
                <option v-for="entry in collections" :key="entry.id" :value="entry.id">{{ entry.title }}</option>
              </select>
            </label>
          </div>

          <p v-if="!validAmount && amount" class="state-error">金额需大于 0，最多 12 位整数和 2 位小数。</p>
          <p v-if="optionsError" class="state-note">{{ optionsError }}</p>

          <div class="form-actions">
            <button type="button" class="secondary mf-cancel-btn" :disabled="busy" @click="editorOpen = false">取消</button>
            <button type="submit" class="primary mf-save-btn" :disabled="busy || !ready">{{ busy ? '保存中…' : '保存流水' }}</button>
          </div>
        </form>
      </div>
    </Transition>
  </section>
</template>

<style scoped>
.manual-finance {
  margin: var(--space-4) 0 0;
  padding: var(--space-5);
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  background: var(--surface);
  color: var(--ink);
  min-width: 0;
  display: grid;
  gap: var(--space-3);
}
.mf-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--space-3);
}
.mf-eyebrow {
  display: block;
  font-size: var(--text-xs);
  font-weight: 700;
  letter-spacing: .12em;
  color: var(--ink-3);
}
.manual-finance h3 {
  font-size: var(--text-xl);
  margin: var(--space-1) 0 0;
  color: var(--ink);
}
.mf-add-btn {
  min-height: 36px;
  padding: 0 var(--space-4);
  border: 0;
  border-radius: var(--radius-pill);
  background: var(--accent);
  color: var(--on-accent);
  font-size: var(--text-sm);
  font-weight: 600;
  cursor: pointer;
  box-shadow: var(--shadow-xs);
  transition: background var(--motion-fast) var(--motion-ease), box-shadow var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease-spring);
}
.mf-add-btn:hover:not(:disabled) {
  background: var(--accent-hover);
  box-shadow: var(--shadow-sm);
}
.mf-add-btn:active:not(:disabled) {
  transform: scale(.96);
}
.manual-finance button:disabled {
  opacity: .55;
  cursor: not-allowed;
}
.num {
  font-variant-numeric: tabular-nums;
}
.scope-note,
.state-note {
  margin: 0;
  color: var(--ink-3);
  font-size: var(--text-xs);
  line-height: 1.65;
}
.mf-empty-day {
  padding: var(--space-3) var(--space-4);
  border-radius: var(--radius-md);
  background: var(--surface-2);
  border: 1px dashed var(--line);
}
.state-error {
  margin: 0;
  color: var(--danger);
  font-size: var(--text-xs);
  line-height: 1.6;
}
.mf-inline-btn {
  margin-left: var(--space-2);
  padding: 2px var(--space-2);
  border: 1px solid var(--danger-line);
  border-radius: var(--radius-xs);
  background: var(--danger-bg);
  color: var(--danger);
  font-size: var(--text-xs);
  cursor: pointer;
}
.mf-notice {
  margin: 0;
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--success-line);
  border-radius: var(--radius-sm);
  background: var(--success-bg);
  color: var(--success);
  font-size: var(--text-xs);
  font-weight: 550;
}
.totals {
  display: grid;
  grid-template-columns: 1.35fr repeat(4, minmax(0, 1fr));
  gap: var(--space-2);
}
.mf-metric {
  display: grid;
  align-content: center;
  gap: var(--space-1);
  padding: var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface-2);
  min-width: 0;
}
.mf-metric.primary {
  background: var(--surface);
  border-color: var(--accent-line);
  box-shadow: var(--shadow-xs);
}
.mf-metric span {
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.mf-metric strong {
  font-size: var(--text-2xl);
  font-weight: 700;
  color: var(--ink);
  line-height: 1.15;
  overflow-wrap: anywhere;
}
.mf-metric b {
  font-size: var(--text-md);
  font-weight: 600;
  color: var(--ink-2);
  overflow-wrap: anywhere;
}
.mf-list {
  display: grid;
  gap: var(--space-2);
}
.finance-row {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  flex-wrap: wrap;
  gap: var(--space-2) var(--space-4);
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface);
  transition: border-color var(--motion-fast) var(--motion-ease), background var(--motion-fast) var(--motion-ease), box-shadow var(--motion-control) var(--motion-ease);
}
.finance-row:hover {
  border-color: var(--line-strong);
  background: var(--surface-2);
}
.finance-row.deleted {
  opacity: .66;
}
.finance-row.selected {
  background: var(--accent-soft);
  border-color: var(--accent);
  box-shadow: var(--shadow-sm);
  scroll-margin-top: 90px;
}
.mf-row-main {
  display: grid;
  gap: var(--space-1);
  min-width: 0;
  flex: 1 1 240px;
}
.mf-row-title {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.mf-row-title strong {
  font-size: var(--text-md);
  color: var(--ink);
  overflow-wrap: anywhere;
}
.kind-pill {
  display: inline-flex;
  align-items: center;
  padding: 2px var(--space-2);
  border-radius: var(--radius-pill);
  font-size: var(--text-xs);
  font-weight: 650;
  white-space: nowrap;
}
.kind-pill.kind-expense {
  background: var(--tone-slate-soft);
  color: var(--tone-slate);
}
.kind-pill.kind-income {
  background: var(--success-bg);
  color: var(--success);
}
.kind-pill.kind-transfer {
  background: var(--accent-soft);
  color: var(--accent-ink);
}
.kind-pill.kind-refund {
  background: var(--warning-bg);
  color: var(--warning);
}
.mf-cat-tag {
  padding: 1px var(--space-2);
  border-radius: var(--radius-xs);
  background: var(--surface-3);
  color: var(--ink-2);
  font-size: var(--text-xs);
}
.mf-cat-tag.muted {
  color: var(--ink-3);
}
.mf-deleted-tag {
  padding: 1px var(--space-2);
  border-radius: var(--radius-pill);
  background: var(--danger-bg);
  color: var(--danger);
  font-size: var(--text-xs);
  font-weight: 600;
}
.mf-note {
  margin: 0;
  color: var(--ink-3);
  font-size: var(--text-xs);
  line-height: 1.6;
  overflow-wrap: anywhere;
}
.row-end {
  display: grid;
  justify-items: end;
  gap: var(--space-1);
  flex-shrink: 0;
}
.mf-amount {
  font-size: var(--text-lg);
  font-weight: 700;
  color: var(--ink);
  white-space: nowrap;
}
.mf-amount.kind-income {
  color: var(--success);
}
.mf-amount.kind-refund {
  color: var(--warning);
}
.mf-row-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-1);
}
.mf-action {
  padding: 3px var(--space-2);
  border: 0;
  border-radius: var(--radius-xs);
  background: transparent;
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 550;
  cursor: pointer;
  transition: background var(--motion-fast) var(--motion-ease), color var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease-spring);
}
.mf-action:hover:not(:disabled) {
  background: var(--surface-3);
  color: var(--ink);
}
.mf-action:active:not(:disabled) {
  transform: scale(.95);
}
.mf-action.danger:hover:not(:disabled) {
  background: var(--danger-bg);
  color: var(--danger);
}
.mf-action.accent,
.mf-action.on {
  color: var(--accent-ink);
  background: var(--accent-soft);
}
.mf-collapse-box {
  flex: 0 0 100%;
  width: 100%;
  display: grid;
  grid-template-rows: 1fr;
}
.confirm {
  overflow: hidden;
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-2);
  margin-top: var(--space-2);
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--danger-line);
  border-radius: var(--radius-sm);
  background: var(--danger-bg);
  color: var(--danger);
  font-size: var(--text-xs);
  font-weight: 550;
}
.confirm-btns {
  display: flex;
  gap: var(--space-2);
}
.mf-confirm-danger {
  padding: var(--space-1) var(--space-3);
  border: 0;
  border-radius: var(--radius-xs);
  background: var(--danger);
  color: var(--on-accent);
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
}
.mf-confirm-cancel {
  padding: var(--space-1) var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-xs);
  background: var(--surface);
  color: var(--ink-2);
  font-size: var(--text-xs);
  cursor: pointer;
}
.row-links-inner {
  overflow: hidden;
  padding-top: var(--space-3);
  margin-top: var(--space-2);
  border-top: 1px solid var(--line-soft);
  display: grid;
  gap: var(--space-3);
}
.trash-toggle {
  justify-self: start;
  padding: var(--space-1) var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-pill);
  background: var(--surface-2);
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 550;
  cursor: pointer;
  transition: background var(--motion-fast) var(--motion-ease), color var(--motion-fast) var(--motion-ease);
}
.trash-toggle:hover {
  background: var(--surface-3);
  color: var(--ink);
}
.mf-sheet-wrap {
  display: grid;
  grid-template-rows: 1fr;
}
.editor {
  overflow: hidden;
  padding: var(--space-4);
  border: 1px solid var(--accent-line);
  border-radius: var(--radius-md);
  background: var(--surface-2);
  display: grid;
  gap: var(--space-3);
}
.mf-editor-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
}
.editor h4 {
  margin: 0;
  font-size: var(--text-md);
  color: var(--ink);
}
.mf-kind-bar {
  display: inline-flex;
  gap: 2px;
  padding: 3px;
  border-radius: var(--radius-md);
  background: var(--surface-3);
  justify-self: start;
  max-width: 100%;
  overflow-x: auto;
}
.mf-kind-choice {
  min-height: 32px;
  padding: 0 var(--space-3);
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
  transition: background var(--motion-fast) var(--motion-ease), color var(--motion-fast) var(--motion-ease), box-shadow var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease-spring);
}
.mf-kind-choice:hover:not(:disabled) {
  color: var(--ink);
}
.mf-kind-choice:active:not(:disabled) {
  transform: scale(.96);
}
.mf-kind-choice.active {
  background: var(--surface);
  color: var(--ink);
  box-shadow: var(--shadow-xs);
}
.mf-kind-choice.active.kind-income {
  color: var(--success);
}
.mf-kind-choice.active.kind-transfer {
  color: var(--accent-ink);
}
.mf-kind-choice.active.kind-refund {
  color: var(--warning);
}
.fields {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-3);
}
.fields label {
  display: grid;
  gap: var(--space-1);
  font-size: var(--text-xs);
  font-weight: 600;
  color: var(--ink-2);
}
.field-wide {
  grid-column: 1 / -1;
}
.fields input,
.fields select,
.fields textarea {
  min-width: 0;
  width: 100%;
  box-sizing: border-box;
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  padding: var(--space-2) var(--space-3);
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: var(--text-sm);
  transition: border-color var(--motion-fast) var(--motion-ease), box-shadow var(--motion-fast) var(--motion-ease);
}
.fields input:focus,
.fields select:focus,
.fields textarea:focus {
  outline: none;
  border-color: var(--accent);
  box-shadow: var(--ring);
}
.form-actions {
  display: flex;
  justify-content: flex-end;
  gap: var(--space-2);
}
.mf-cancel-btn:active:not(:disabled),
.mf-save-btn:active:not(:disabled) {
  transform: scale(.97);
}
/* Compact mode embedded in LifeTimePage */
.compact {
  margin: 0;
  padding: var(--space-4);
  background: var(--surface-2);
  border-radius: var(--radius-md);
  gap: var(--space-2);
}
.compact h3 {
  font-size: var(--text-md);
}
.compact .totals {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2) var(--space-4);
  padding: var(--space-2) 0;
  border-block: 1px solid var(--line-soft);
}
.compact .mf-metric {
  padding: 0;
  border: 0;
  background: transparent;
  box-shadow: none;
}
.compact .mf-metric strong {
  font-size: var(--text-xl);
}
.compact .mf-metric b {
  font-size: var(--text-sm);
}
/* Transitions */
.mf-fade-enter-active,
.mf-fade-leave-active {
  transition: opacity var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease);
}
.mf-fade-enter-from,
.mf-fade-leave-to {
  opacity: 0;
  transform: translateY(-4px);
}
.mf-collapse-enter-active,
.mf-collapse-leave-active,
.mf-sheet-enter-active,
.mf-sheet-leave-active {
  transition: grid-template-rows var(--motion-control) var(--motion-ease), opacity var(--motion-control) var(--motion-ease), transform var(--motion-control) var(--motion-ease);
}
.mf-collapse-enter-from,
.mf-collapse-leave-to,
.mf-sheet-enter-from,
.mf-sheet-leave-to {
  grid-template-rows: 0fr;
  opacity: 0;
  transform: translateY(-4px);
}
@media (max-width: 820px) {
  .totals {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .mf-metric.primary {
    grid-column: 1 / -1;
  }
}
@media (max-width: 650px) {
  .fields {
    grid-template-columns: 1fr;
  }
  .manual-finance {
    padding: var(--space-4);
  }
  .finance-row {
    flex-direction: column;
  }
  .row-end {
    justify-items: start;
    width: 100%;
  }
}
@media (prefers-reduced-motion: reduce) {
  .manual-finance *,
  .manual-finance *::before,
  .manual-finance *::after {
    animation: none !important;
    transition: none !important;
  }
}
</style>
