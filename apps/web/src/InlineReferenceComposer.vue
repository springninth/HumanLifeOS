<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { request } from './api'
import { type ReferenceOperation, type ReferenceOption, type ReferenceType } from './inline-references'
import MaterialCalendar from './MaterialCalendar.vue'

const props = withDefaults(defineProps<{ date: string; operation?: ReferenceOperation; label?: string; editing?: boolean; initial?: 'finance' | 'collection'; initialKind?: string; embedded?: boolean }>(), { embedded: false })
const emit = defineEmits<{ close: []; confirm: [value: { operation: ReferenceOperation; label: string; sentence: string }] }>()
const dialog = ref<HTMLElement | null>(null)
const hasFinance = ref(props.operation ? !!props.operation.finance : props.initial !== 'collection')
const hasCollection = ref(props.operation ? !!props.operation.collection : props.initial === 'collection')
const financeMode = ref<'create' | 'existing'>(props.operation?.finance?.mode || 'create')
const collectionMode = ref<'create' | 'existing'>(props.operation?.collection?.mode || 'create')
const financeType = ref<'finance_manual_record' | 'finance_ledger_event'>(props.operation?.finance?.mode === 'existing' ? props.operation.finance.target_type : 'finance_manual_record')
const financeId = ref(props.operation?.finance?.mode === 'existing' ? props.operation.finance.target_id : '')
const collectionId = ref(props.operation?.collection?.mode === 'existing' ? props.operation.collection.target_id : '')
const finance = props.operation?.finance?.mode === 'create' ? props.operation.finance.input : null
const collection = props.operation?.collection?.mode === 'create' ? props.operation.collection.input : null
const financeTitle = ref(finance?.title || ''), financeDate = ref(finance?.event_date || props.date), financeKind = ref(finance?.kind || 'expense'), amount = ref(finance ? String(finance.amount) : ''), category = ref(finance?.category || ''), note = ref(finance?.note || ''), account = ref(finance?.account_id || '')
const collectionTitle = ref(collection?.title || ''), collectionKind = ref(collection?.kind || (!props.operation ? props.initialKind || '' : '')), collectionNotes = ref(collection?.notes || ''), collectionDate = ref(collection?.occurred_on || props.date)
const accounts = ref<{ id: string; name: string; active: boolean }[]>([]), categories = ref<{ code: string; label: string; archived_at: string | null }[]>([])
const financeOptions = ref<ReferenceOption[]>([]), collectionOptions = ref<ReferenceOption[]>([])
const financeSearch = ref(''), collectionSearch = ref(''), financeFilterDate = ref(props.date), collectionFilterDate = ref('')
const loadingFinance = ref(false), loadingCollection = ref(false), financeError = ref(''), collectionError = ref(''), error = ref(''), setupError = ref('')
let financeGeneration = 0, collectionGeneration = 0
let searchTimer: ReturnType<typeof setTimeout> | null = null
let alive = true
const selectedFinance = computed(() => financeOptions.value.find(item => item.id === financeId.value))
const selectedCollection = computed(() => collectionOptions.value.find(item => item.id === collectionId.value))
const validAmount = computed(() => /^(?:0|[1-9]\d{0,11})(?:\.\d{1,2})?$/.test(amount.value.trim()) && Number(amount.value) > 0)
const dateValid = (value: string) => /^\d{4}-\d{2}-\d{2}$/.test(value)
const quickCreate = computed(() => props.embedded && !props.editing && !props.operation)
const visibleCategories = computed(() => categories.value.filter(item => !item.archived_at || item.code === collectionKind.value))
function addOther(kind: 'finance' | 'collection') { if (kind === 'finance') hasFinance.value = true; else hasCollection.value = true }
function applyFinanceDate(value: { date: string }) { if (value.date) financeDate.value = value.date }
function applyCollectionDate(value: { date: string }) { if (value.date) collectionDate.value = value.date }
const labelPreview = computed(() => [hasFinance.value ? financeMode.value === 'create' ? `${financeKind.value === 'income' ? '收入' : financeKind.value === 'refund' ? '退款' : financeKind.value === 'transfer' ? '转账' : '支出'} ¥${validAmount.value ? Number(amount.value).toFixed(2) : '…'}` : `已有账单：${selectedFinance.value?.title || props.label || '已选记录'}` : '', hasCollection.value ? collectionMode.value === 'create' ? collectionTitle.value || '新物品' : selectedCollection.value?.title || props.label || '已选物品' : ''].filter(Boolean).join(' · ').slice(0, 160))
async function loadOptions(type: ReferenceType) {
  const isFinance = type !== 'collection'
  const generation = isFinance ? ++financeGeneration : ++collectionGeneration
  if (isFinance) { loadingFinance.value = true; financeError.value = '' } else { loadingCollection.value = true; collectionError.value = '' }
  try {
    const query = new URLSearchParams({ type, q: isFinance ? financeSearch.value : collectionSearch.value })
    const date = isFinance ? financeFilterDate.value : collectionFilterDate.value
    if (date) query.set('date', date)
    const result = await request<{ items: ReferenceOption[] }>('/editor-reference-options?' + query)
    if (!alive || generation !== (isFinance ? financeGeneration : collectionGeneration)) return
    if (isFinance) financeOptions.value = result.items; else collectionOptions.value = result.items
  } catch (cause) {
    if (!alive || generation !== (isFinance ? financeGeneration : collectionGeneration)) return
    if (isFinance) financeError.value = (cause as Error).message; else collectionError.value = (cause as Error).message
  } finally {
    if (alive && generation === (isFinance ? financeGeneration : collectionGeneration)) {
      if (isFinance) loadingFinance.value = false; else loadingCollection.value = false
    }
  }
}
function search() {
  if (searchTimer) clearTimeout(searchTimer)
  searchTimer = setTimeout(() => { if (financeMode.value === 'existing') void loadOptions(financeType.value); if (collectionMode.value === 'existing') void loadOptions('collection') }, 250)
}
watch([financeSearch, collectionSearch, financeFilterDate, collectionFilterDate], search)
watch([financeMode, financeType], () => { if (financeMode.value === 'existing') void loadOptions(financeType.value) })
watch(financeType, () => { financeId.value = ''; financeOptions.value = [] })
watch(collectionMode, () => { if (collectionMode.value === 'existing') void loadOptions('collection') })
function confirm() {
  error.value = ''
  if (!hasFinance.value && !hasCollection.value) { error.value = '请添加一笔账单或一个物品。'; return }
  if (hasFinance.value && financeMode.value === 'create' && (!financeTitle.value.trim() || !validAmount.value || !dateValid(financeDate.value))) { error.value = '请填写账单标题、发生日期和大于 0 的金额。'; return }
  if (hasFinance.value && financeMode.value === 'existing' && !financeId.value) { error.value = '请选择已有账单。'; return }
  if (hasCollection.value && collectionMode.value === 'create' && (!collectionTitle.value.trim() || !collectionKind.value || !dateValid(collectionDate.value))) { error.value = '请填写物品名称、类别和发生日期。'; return }
  if (hasCollection.value && collectionMode.value === 'existing' && !collectionId.value) { error.value = '请选择已有物品。'; return }
  const operation: ReferenceOperation = { ref_id: props.operation?.ref_id || crypto.randomUUID() }
  if (hasFinance.value) operation.finance = financeMode.value === 'existing' ? { mode: 'existing', target_type: financeType.value, target_id: financeId.value } : { mode: 'create', input: { event_date: financeDate.value, title: financeTitle.value.trim(), kind: financeKind.value, amount: Number(amount.value.trim()), category: category.value.trim() || null, note: note.value.trim() || null, account_id: account.value || null } }
  if (hasCollection.value) operation.collection = collectionMode.value === 'existing' ? { mode: 'existing', target_id: collectionId.value } : { mode: 'create', input: { title: collectionTitle.value.trim(), kind: collectionKind.value, notes: collectionNotes.value, occurred_on: collectionDate.value } }
  const sentences: string[] = []
  if (operation.finance?.mode === 'create') sentences.push(`${operation.finance.input.title}，${financeKind.value === 'income' ? '收入' : financeKind.value === 'refund' ? '退款' : financeKind.value === 'transfer' ? '转账' : '支出'} ${Number(amount.value).toFixed(2)} 元`)
  else if (operation.finance) sentences.push(`关联已有账单「${selectedFinance.value?.title || props.label || '所选账单'}」`)
  if (operation.collection) sentences.push(`${operation.collection.mode === 'create' ? collectionKind.value === 'game' ? '记录游戏' : '记录物品' : '关联已有物品'}「${operation.collection.mode === 'create' ? collectionTitle.value.trim() : selectedCollection.value?.title || props.label || '所选物品'}」`)
  emit('confirm', { operation, label: labelPreview.value, sentence: sentences.join('，') + '。' })
}
function keyboard(event: KeyboardEvent) {
  if (!dialog.value?.contains(event.target as Node)) return
  if (event.key === 'Escape') { event.preventDefault(); emit('close'); return }
  if (props.embedded) return
  if (event.key !== 'Tab') return
  const elements = [...(dialog.value?.querySelectorAll<HTMLElement>('button:not(:disabled),input:not(:disabled),select:not(:disabled),textarea:not(:disabled)') || [])]
  const first = elements[0], last = elements.at(-1)
  if (event.shiftKey && document.activeElement === first) { event.preventDefault(); last?.focus() }
  else if (!event.shiftKey && document.activeElement === last) { event.preventDefault(); first?.focus() }
}
onMounted(async () => {
  void nextTick(() => dialog.value?.querySelector<HTMLElement>(quickCreate.value ? '.quick-main-input' : 'button,input')?.focus())
  document.addEventListener('keydown', keyboard)
  const results = await Promise.allSettled([request<{ items: typeof accounts.value }>('/finance/accounts'), request<{ items: typeof categories.value }>('/collection-categories')])
  if (!alive) return
  if (results[0].status === 'fulfilled') accounts.value = results[0].value.items
  if (results[1].status === 'fulfilled') categories.value = results[1].value.items
  else setupError.value = '物品类别暂不可读，重试打开后可新建物品；仍可选择已有物品。'
  if (financeMode.value === 'existing') void loadOptions(financeType.value)
  if (collectionMode.value === 'existing') void loadOptions('collection')
})
onBeforeUnmount(() => { alive = false; if (searchTimer) clearTimeout(searchTimer); document.removeEventListener('keydown', keyboard) })
</script>

<template>
  <div class="reference-overlay" :class="{ embedded }" @click.self="!embedded&&emit('close')">
    <section ref="dialog" class="reference-dialog" :role="embedded?'region':'dialog'" :aria-modal="embedded?undefined:true" aria-labelledby="reference-dialog-title">
      <header><h2 id="reference-dialog-title">{{ editing ? '更换正文关联' : quickCreate ? hasFinance && hasCollection ? '一起登记' : hasFinance ? '新记一笔' : '新建物品' : '插入账单或物品' }}</h2><button type="button" aria-label="关闭关联表单" @click="emit('close')">×</button></header>
      <p class="reference-hint">{{ editing ? '更换关联会保留正文句子。已有账单和物品只被引用，不会修改。' : '填完回到正文继续写。新账单和物品在整篇保存时一起登记。' }}</p>
      <form @submit.prevent="confirm">
        <template v-if="quickCreate">
          <section v-if="hasFinance" class="quick-section">
            <header class="quick-section-heading"><h3>账单</h3><button v-if="initial==='collection'" type="button" @click="hasFinance=false">移除这笔</button></header>
            <div class="kind-pills" role="group" aria-label="收支类型"><button v-for="kind in [{id:'expense',label:'支出'},{id:'income',label:'收入'},{id:'refund',label:'退款'},{id:'transfer',label:'转账'}]" :key="kind.id" type="button" :aria-pressed="financeKind===kind.id" :class="{active:financeKind===kind.id}" @click="financeKind=kind.id">{{ kind.label }}</button></div>
            <label class="quick-amount">金额（元）<input v-model="amount" class="quick-main-input" inputmode="decimal" required placeholder="0.00" /></label>
            <label>商家或事项<input v-model="financeTitle" maxlength="200" required placeholder="例如：午餐、购买游戏" /></label>
            <details class="quick-details"><summary>交易日期：{{ financeDate }}</summary><MaterialCalendar :date="financeDate" :record-date="date" :clearable="false" @change="applyFinanceDate" /></details>
            <details class="quick-details"><summary>类别、账户与说明</summary><label>账单类别（可选）<input v-model="category" maxlength="80" placeholder="按自己的类别填写" /></label><label>账户（可选）<select v-model="account"><option value="">不关联账户</option><option v-for="item in accounts.filter(a=>a.active)" :key="item.id" :value="item.id">{{ item.name }}</option></select></label><label>说明（可选）<textarea v-model="note" maxlength="4000" rows="2" /></label><p class="reference-hint">来源：手动登记；整篇保存时才写入。</p></details>
          </section>
          <section v-if="hasCollection" class="quick-section">
            <header class="quick-section-heading"><h3>{{ collectionKind==='game'?'游戏藏品':'物品' }}</h3><button v-if="initial==='finance'" type="button" @click="hasCollection=false">移除物品</button></header>
            <label>名称<input v-model="collectionTitle" :class="{'quick-main-input':initial==='collection'}" maxlength="200" required placeholder="例如：新购买的游戏" /></label>
            <div class="quick-category" role="group" aria-label="物品类别"><span>类别</span><div class="category-grid"><button v-for="item in visibleCategories" :key="item.code" type="button" :aria-pressed="collectionKind===item.code" :class="{active:collectionKind===item.code}" @click="collectionKind=item.code">{{ item.label }}</button></div></div>
            <p v-if="!categories.length&&!setupError" class="reference-hint" role="status">正在读取已登记类别…</p><p v-if="setupError" class="reference-error" role="alert">{{ setupError }}</p>
            <details class="quick-details"><summary>发生 / 入藏日期：{{ collectionDate }}</summary><MaterialCalendar :date="collectionDate" :record-date="date" :clearable="false" @change="applyCollectionDate" /></details>
            <details class="quick-details"><summary>物品说明</summary><label>说明（可选）<textarea v-model="collectionNotes" maxlength="10000" rows="2" /></label></details>
          </section>
          <div class="quick-add"><button v-if="!hasCollection" type="button" @click="addOther('collection')">＋ 同时关联物品</button><button v-if="!hasFinance" type="button" @click="addOther('finance')">＋ 同时记一笔</button></div>
        </template>
        <template v-else>
        <label class="reference-check"><input v-model="hasFinance" type="checkbox" />账单 / 收支</label>
        <section v-if="hasFinance" class="reference-fields">
          <label>如何关联<select v-model="financeMode"><option value="create">新记一笔</option><option value="existing">选择已有账单</option></select></label>
          <template v-if="financeMode==='create'">
            <div class="reference-row"><label>类型<select v-model="financeKind"><option value="expense">支出</option><option value="income">收入</option><option value="refund">退款</option><option value="transfer">转账</option></select></label><label>金额（元）<input v-model="amount" inputmode="decimal" required placeholder="35.60" /></label></div>
            <label>账单标题<input v-model="financeTitle" maxlength="200" required placeholder="例如：购买游戏" /></label>
            <label>发生日期<input v-model="financeDate" type="date" required /></label>
            <details><summary>类别、账户与说明（可选）</summary><label>类别<input v-model="category" maxlength="80" /></label><label>账户<select v-model="account"><option value="">不关联账户</option><option v-for="item in accounts.filter(a=>a.active)" :key="item.id" :value="item.id">{{ item.name }}</option></select></label><label>说明<textarea v-model="note" maxlength="4000" rows="2" /></label></details>
          </template>
          <template v-else>
            <label>账单来源<select v-model="financeType"><option value="finance_manual_record">手动收支</option><option value="finance_ledger_event">已有账本记录</option></select></label>
            <div class="reference-row"><label>查找<input v-model="financeSearch" placeholder="标题或关键词" /></label><label>发生日期<input v-model="financeFilterDate" type="date" /></label></div>
            <p v-if="loadingFinance" role="status">正在查找…</p><p v-if="financeError" role="alert">{{ financeError }} <button type="button" @click="loadOptions(financeType)">重试</button></p>
            <label>已有账单<select v-model="financeId"><option value="">请选择</option><option v-if="financeId&&!selectedFinance" :value="financeId">当前已关联账单（可保留）</option><option v-for="item in financeOptions" :key="item.id" :value="item.id" :disabled="!item.available">{{ item.title }}{{ item.amount!=null?' · ¥'+Number(item.amount).toFixed(2):'' }}{{ item.date?' · '+item.date:'' }}</option></select></label>
            <p v-if="!loadingFinance&&!financeError&&!financeOptions.length" class="reference-hint">没有符合条件的账单。可清除日期或换关键词。</p>
          </template>
        </section>
        <label class="reference-check"><input v-model="hasCollection" type="checkbox" />藏品 / 物品 / 游戏</label>
        <section v-if="hasCollection" class="reference-fields">
          <label>如何关联<select v-model="collectionMode"><option value="create">新建物品</option><option value="existing">选择已有物品</option></select></label>
          <template v-if="collectionMode==='create'">
            <label>物品名称<input v-model="collectionTitle" maxlength="200" required placeholder="例如：新购买的游戏" /></label>
            <label>类别<select v-model="collectionKind" required><option value="">请选择</option><option v-for="item in categories.filter(c=>!c.archived_at||c.code===collectionKind)" :key="item.code" :value="item.code">{{ item.label }}</option></select></label>
            <p v-if="setupError" role="alert">{{ setupError }}</p><label>发生 / 入藏日期<input v-model="collectionDate" type="date" required /></label>
            <details><summary>物品说明（可选）</summary><label>说明<textarea v-model="collectionNotes" maxlength="10000" rows="2" /></label></details>
          </template>
          <template v-else>
            <div class="reference-row"><label>查找<input v-model="collectionSearch" placeholder="名称或关键词" /></label><label>日期（可选）<input v-model="collectionFilterDate" type="date" /></label></div>
            <p v-if="loadingCollection" role="status">正在查找…</p><p v-if="collectionError" role="alert">{{ collectionError }} <button type="button" @click="loadOptions('collection')">重试</button></p>
            <label>已有物品<select v-model="collectionId"><option value="">请选择</option><option v-if="collectionId&&!selectedCollection" :value="collectionId">当前已关联物品（可保留）</option><option v-for="item in collectionOptions" :key="item.id" :value="item.id" :disabled="!item.available">{{ item.title }}{{ item.date?' · '+item.date:'' }}</option></select></label>
            <p v-if="!loadingCollection&&!collectionError&&!collectionOptions.length" class="reference-hint">没有符合条件的物品。可换关键词，或新建一个。</p>
          </template>
        </section>
        </template>
        <p v-if="hasFinance&&hasCollection" class="reference-hint">同一标签中的新账单与物品会互相关联。游戏购买登记为物品，不生成游玩时长。</p>
        <p class="reference-preview">正文标签：{{ labelPreview || '请选择关联' }}</p>
        <p v-if="error" class="reference-error" role="alert">{{ error }}</p>
        <footer><button type="button" @click="emit('close')">取消</button><button type="submit" class="reference-confirm">{{ editing ? '更新正文关联' : '插入正文' }}</button></footer>
      </form>
    </section>
  </div>
</template>

<style scoped>
.reference-overlay{position:fixed;inset:0;z-index:1500;display:flex;align-items:center;justify-content:center;background:var(--overlay);padding:20px}.reference-dialog{background:var(--surface);color:var(--ink);border:1px solid var(--line);border-radius:var(--radius-md);max-width:540px;width:100%;max-height:88vh;overflow:auto;padding:22px;box-shadow:var(--shadow-md)}.reference-dialog header{display:flex;align-items:center;justify-content:space-between;gap:12px}.reference-dialog h2{font-size:var(--text-2xl);margin:0}.reference-dialog button{font:inherit;cursor:pointer;border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface);padding:7px 10px;color:var(--ink-2)}.reference-dialog header button{border:0;font-size:var(--text-3xl);padding:0 5px}.reference-hint{font-size:var(--text-xs);line-height:1.65;color:var(--ink-2)}.reference-check{display:flex!important;align-items:center;gap:8px;font-weight:650;margin:14px 0 8px}.reference-check input{width:auto!important}.reference-fields{padding:12px 14px;border-left:2px solid var(--line-strong);background:var(--surface-2);display:grid;gap:10px}.reference-fields label{display:grid;gap:5px;font-size:var(--text-xs)}.reference-fields input,.reference-fields select,.reference-fields textarea{box-sizing:border-box;width:100%;font:inherit;font-size:var(--text-md);border:1px solid var(--line);border-radius:var(--radius-xs);padding:8px;color:var(--ink);background:var(--surface)}.reference-row{display:grid;grid-template-columns:1fr 1fr;gap:10px}.reference-fields details{font-size:var(--text-xs)}.reference-fields details label{margin-top:8px}.reference-fields summary{cursor:pointer}.reference-preview{font-size:var(--text-xs);line-height:1.6;padding:10px 0;border-bottom:1px solid var(--line);overflow-wrap:anywhere}.reference-error{color:var(--danger);font-size:var(--text-sm)}.reference-dialog footer{display:flex;justify-content:flex-end;gap:10px;margin-top:16px}.reference-dialog .reference-confirm{background:var(--accent);color:var(--on-accent);border-color:var(--line-strong)}.reference-dialog :focus-visible{outline:2px solid var(--line-strong);outline-offset:2px}@media(max-width:560px){.reference-overlay{padding:12px}.reference-dialog{padding:16px;max-height:90vh}.reference-row{grid-template-columns:1fr}}
.reference-overlay.embedded{position:relative;inset:auto;z-index:auto;display:block;background:transparent;padding:0}.reference-overlay.embedded .reference-dialog{max-width:none;max-height:none;padding:0;border:0;box-shadow:none;background:transparent}.reference-overlay.embedded .reference-fields{padding:var(--space-3)}
.quick-section{display:grid;gap:var(--space-3);padding:var(--space-3) 0;border-top:1px solid var(--line-soft)}.quick-section-heading h3{margin:0;font-size:var(--text-sm)}.reference-dialog .quick-section-heading button{padding:2px 4px;border:0;background:transparent;color:var(--accent);font-size:var(--text-xs)}.quick-section label{display:grid;gap:var(--space-1);color:var(--ink-3);font-size:var(--text-xs)}.quick-section input,.quick-section select,.quick-section textarea{box-sizing:border-box;width:100%;min-width:0;padding:var(--space-2);border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface);color:var(--ink);font:inherit;font-size:var(--text-sm)}.quick-section .quick-main-input{font-size:var(--text-xl);font-weight:650;font-variant-numeric:tabular-nums}.kind-pills{display:flex;flex-wrap:wrap;gap:var(--space-1)}.reference-dialog .kind-pills button,.reference-dialog .category-grid button{min-height:32px;padding:4px 8px;color:var(--ink-2);font-size:var(--text-xs)}.reference-dialog .kind-pills button.active,.reference-dialog .category-grid button.active{border-color:var(--accent);background:var(--accent-soft);color:var(--accent)}.quick-category{display:grid;gap:var(--space-1);color:var(--ink-3);font-size:var(--text-xs)}.category-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(min(100%,70px),1fr));gap:var(--space-1)}.quick-details{padding:var(--space-2) 0;border-top:1px solid var(--line-soft);font-size:var(--text-xs)}.quick-details summary{cursor:pointer;color:var(--ink-2)}.quick-details label{margin-top:var(--space-2)}.quick-details .calendar{margin-top:var(--space-2)}.quick-add{display:flex;flex-wrap:wrap;gap:var(--space-2)}.reference-dialog .quick-add button{border-style:dashed;color:var(--accent);font-size:var(--text-xs)}
</style>
