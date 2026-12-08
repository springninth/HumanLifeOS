<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { request } from './api'
import { applicationRanking, change, previousPeriod, spending, type ActivityTrend, type Ledger } from './period-metrics'

const props = defineProps<{
  appliedFrom: string
  appliedTo: string
  batch: string
  currentTrend: ActivityTrend | null
  currentTrendError: string
}>()
const emit = defineEmits<{ day: [date: string, batch: string] }>()
type Tab = 'change' | 'spending' | 'applications'
const tab = ref<Tab>('change')
const currentLedger = ref<Ledger | null>(null)
const previousLedger = ref<Ledger | null>(null)
const previousTrend = ref<ActivityTrend | null>(null)
const currentLedgerError = ref('')
const previousLedgerError = ref('')
const previousTrendError = ref('')
const loading = ref(false)
const selectedCategory = ref('')
const detailPage = ref(0)
const showAllApps = ref(false)
let generation = 0

const previous = computed(() => previousPeriod(props.appliedFrom, props.appliedTo))
const currentDays = computed(() => {
  const from = Date.parse(props.appliedFrom + 'T00:00:00Z')
  const to = Date.parse(props.appliedTo + 'T00:00:00Z')
  return Number.isFinite(from) && Number.isFinite(to) && to >= from ? Math.round((to - from) / 86_400_000) + 1 : null
})
const currentSpend = computed(() => currentLedger.value ? spending(currentLedger.value.items) : null)
const previousSpend = computed(() => previousLedger.value ? spending(previousLedger.value.items) : null)
const currentApps = computed(() => props.currentTrend ? applicationRanking(props.currentTrend) : [])
const visibleApps = computed(() => showAllApps.value ? currentApps.value : currentApps.value.slice(0, 10))
const previousApps = computed(() => previousTrend.value ? applicationRanking(previousTrend.value) : [])
const previousAppMap = computed(() => new Map(previousApps.value.map(app => [String(app.common_id), app])))
const category = computed(() => currentSpend.value?.categories.find(row => row.category === selectedCategory.value))
const visibleItems = computed(() => category.value?.items.slice(detailPage.value * 20, (detailPage.value + 1) * 20) || [])
const detailPages = computed(() => Math.max(1, Math.ceil((category.value?.items.length || 0) / 20)))
const currentFinanceCovered = computed(() => !!currentSpend.value?.recordCount)
const previousFinanceCovered = computed(() => !!previousSpend.value?.recordCount)
const currentActivityCovered = computed(() => !!props.currentTrend?.recorded_days)
const previousActivityCovered = computed(() => !!previousTrend.value?.recorded_days)
const money = (cents: number) => '¥' + (cents / 100).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
function duration(seconds: number) {
  const minutes = Math.round(seconds / 60)
  return minutes >= 60 ? `${Math.floor(minutes / 60)} 小时${minutes % 60 ? ` ${minutes % 60} 分` : ''}` : `${minutes} 分`
}
function difference(cur: number | undefined, prev: number | undefined, hasCur: boolean, hasPrev: boolean, unit: 'money' | 'time') {
  const result = change(cur || 0, prev || 0, hasCur, hasPrev)
  if (result.delta === null) return '缺记录，暂不能比较'
  const amount = unit === 'money' ? money(Math.abs(result.delta)) : duration(Math.abs(result.delta))
  const direction = result.delta > 0 ? '增加' : result.delta < 0 ? '减少' : '持平'
  return result.delta === 0 ? direction : `${direction} ${amount}${result.percent === null ? '' : `（${Math.abs(result.percent).toFixed(1)}%）`}`
}
function chooseCategory(name: string) { selectedCategory.value = selectedCategory.value === name ? '' : name; detailPage.value = 0 }
function ledgerQuery(from: string, to: string) { return '/finance/ledger?' + new URLSearchParams({ batch: props.batch, from, to }) }
async function load() {
  const current = ++generation
  currentLedger.value = null; previousLedger.value = null; previousTrend.value = null
  currentLedgerError.value = ''; previousLedgerError.value = ''; previousTrendError.value = ''
  selectedCategory.value = ''; detailPage.value = 0; showAllApps.value = false; loading.value = false
  if (!props.appliedFrom || !props.appliedTo) return
  loading.value = true
  const prior = previous.value
  const requests: Promise<unknown>[] = []
  const keys: ('currentLedger' | 'previousLedger' | 'previousTrend')[] = []
  if (props.batch) {
    keys.push('currentLedger'); requests.push(request<Ledger>(ledgerQuery(props.appliedFrom, props.appliedTo)))
    if (prior) { keys.push('previousLedger'); requests.push(request<Ledger>(ledgerQuery(prior.from, prior.to))) }
  }
  if (prior) {
    keys.push('previousTrend')
    requests.push(request<ActivityTrend>('/manictime/trend?' + new URLSearchParams({ from: prior.from, to: prior.to })))
  }
  const results = await Promise.allSettled(requests)
  if (current !== generation) return
  results.forEach((result, index) => {
    const key = keys[index]
    if (key === 'currentLedger') {
      if (result.status === 'fulfilled') currentLedger.value = result.value as Ledger
      else currentLedgerError.value = (result.reason as Error).message
    } else if (key === 'previousLedger') {
      if (result.status === 'fulfilled') previousLedger.value = result.value as Ledger
      else previousLedgerError.value = (result.reason as Error).message
    } else if (key === 'previousTrend') {
      if (result.status === 'fulfilled') previousTrend.value = result.value as ActivityTrend
      else previousTrendError.value = (result.reason as Error).message
    }
  })
  loading.value = false
}
watch(() => [props.appliedFrom, props.appliedTo, props.batch], load, { immediate: true })
</script>

<template>
  <section class="panel period-insights" aria-labelledby="period-insights-title">
    <header><div><p class="kicker">时段分析 · 已有记录</p><h2 id="period-insights-title">这段时间的花销与电脑使用</h2><p>本段 {{ appliedFrom }} 至 {{ appliedTo }}<template v-if="previous"> · 紧邻上段 {{ previous.from }} 至 {{ previous.to }}（各 {{ previous.days }} 天）</template>。账单只取所选的一个批次；金额和前台时长各按自身来源比较。</p></div></header>
    <nav class="tabs" aria-label="时段分析子视图"><button v-for="entry in [{ id: 'change', label: '阶段变化' }, { id: 'spending', label: '花销结构' }, { id: 'applications', label: '电脑应用' }]" :key="entry.id" type="button" :aria-current="tab === entry.id ? 'page' : undefined" @click="tab = entry.id as Tab">{{ entry.label }}</button></nav>
    <p v-if="loading" class="note">正在读取时段资料…</p>
    <template v-else>
      <div v-if="tab === 'change'" class="period-body">
        <p v-if="!previous" class="note">当前日期范围无法计算紧邻的等长上段。</p>
        <div class="comparison-grid">
          <article><h3>已整理流水 · {{ batch ? '所选批次' : '未选批次' }}</h3><p v-if="!batch" class="note">选择账单批次后查看支出、退款与净额。</p><template v-else><p v-if="currentLedgerError || previousLedgerError" class="error" role="alert">{{ currentLedgerError ? '本段流水读取失败：' + currentLedgerError : '' }} {{ previousLedgerError ? '上段流水读取失败：' + previousLedgerError : '' }}</p><p class="coverage">本段 {{ currentSpend?.recordCount ?? '—' }} 条已整理记录、{{ currentSpend?.recordedDays ?? '—' }} 天有流水；上段 {{ previousSpend?.recordCount ?? '—' }} 条、{{ previousSpend?.recordedDays ?? '—' }} 天。<span v-if="currentSpend?.invalidAmountCount || previousSpend?.invalidAmountCount">金额无效 {{ (currentSpend?.invalidAmountCount || 0) + (previousSpend?.invalidAmountCount || 0) }} 条未计入金额。</span></p><p v-if="currentLedger" class="coverage">所选批次仍有 {{ currentLedger.summary.pending_group_count }} 组待整理（全批次口径）。</p><table><thead><tr><th>项目</th><th>本段</th><th>上段</th><th>变化</th></tr></thead><tbody><tr v-for="metric in [{ key: 'gross', label: '支出' }, { key: 'refund', label: '退款' }, { key: 'net', label: '净额' }]" :key="metric.key"><th>{{ metric.label }}</th><td>{{ currentFinanceCovered ? money(currentSpend![metric.key as 'gross' | 'refund' | 'net']) : '缺记录' }}</td><td>{{ previousFinanceCovered ? money(previousSpend![metric.key as 'gross' | 'refund' | 'net']) : '缺记录' }}</td><td>{{ difference(currentSpend?.[metric.key as 'gross' | 'refund' | 'net'], previousSpend?.[metric.key as 'gross' | 'refund' | 'net'], currentFinanceCovered, previousFinanceCovered, 'money') }}</td></tr></tbody></table></template></article>
          <article><h3>ManicTime 前台应用</h3><p v-if="currentTrendError || previousTrendError" class="error" role="alert">{{ currentTrendError ? '本段读取失败：' + currentTrendError : '' }} {{ previousTrendError ? '上段读取失败：' + previousTrendError : '' }}</p><p class="coverage">本段同步 {{ currentTrend?.recorded_days ?? '—' }} / {{ currentDays ?? '—' }} 天；上段同步 {{ previousTrend?.recorded_days ?? '—' }} / {{ previous?.days ?? '—' }} 天。</p><table><thead><tr><th>项目</th><th>本段</th><th>上段</th><th>变化</th></tr></thead><tbody><tr><th>前台时长</th><td>{{ currentActivityCovered ? duration(currentTrend!.total_seconds) : '缺记录' }}</td><td>{{ previousActivityCovered ? duration(previousTrend!.total_seconds) : '缺记录' }}</td><td>{{ difference(currentTrend?.total_seconds, previousTrend?.total_seconds, currentActivityCovered, previousActivityCovered, 'time') }}</td></tr></tbody></table></article>
        </div><p class="note">变化只描述已整理流水和已同步应用时长；记录覆盖不同，不推断变化原因。</p>
      </div>
      <div v-else-if="tab === 'spending'" class="period-body">
        <p v-if="!batch" class="note">先在上方选择账单批次，才能查看本段花销结构。</p>
        <p v-else-if="currentLedgerError" class="error" role="alert">本段流水读取失败：{{ currentLedgerError }}</p>
        <template v-else-if="currentSpend"><p class="coverage">本段 {{ currentSpend.recordCount }} 条已整理记录，分布于 {{ currentSpend.recordedDays }} 天；支出 {{ money(currentSpend.gross) }} · 退款 {{ money(currentSpend.refund) }} · 净额 {{ money(currentSpend.net) }}。全批次仍有 {{ currentLedger?.summary.pending_group_count }} 组待整理。</p><p v-if="currentSpend.invalidAmountCount" class="note">另有 {{ currentSpend.invalidAmountCount }} 条金额无效，未计入金额。</p><p v-if="!currentSpend.recordCount" class="note">本段缺已整理流水记录；不代表没有消费。</p><template v-else><div class="table-wrap"><table><thead><tr><th>分类</th><th>支出及占比</th><th>退款</th><th>净额</th><th>条数</th></tr></thead><tbody><tr v-for="row in currentSpend.categories" :key="row.category"><th><button type="button" :aria-expanded="selectedCategory === row.category" @click="chooseCategory(row.category)">{{ row.category || '未分类' }}</button></th><td>{{ money(row.gross) }}<template v-if="currentSpend.gross > 0"><div class="bar"><i :style="{ width: row.gross / currentSpend.gross * 100 + '%' }" /></div><small>{{ (row.gross / currentSpend.gross * 100).toFixed(1) }}% · 本段支出</small></template><small v-else class="no-share">无支出占比</small></td><td>{{ money(row.refund) }}</td><td>{{ money(row.net) }}</td><td>{{ row.count }}</td></tr></tbody></table></div><div v-if="category" class="category-detail"><h3>{{ category.category || '未分类' }} · 本段真实流水</h3><div class="table-wrap"><table><thead><tr><th>日期</th><th>类型</th><th>标题</th><th>金额</th></tr></thead><tbody><tr v-for="item in visibleItems" :key="item.id"><td><button type="button" @click="emit('day', item.event_date, batch)">{{ item.event_date }}</button></td><td>{{ item.kind === 'refund' ? '退款' : '支出' }}</td><td>{{ item.title }}</td><td>{{ money(Math.round(Number(item.amount) * 100)) }}</td></tr></tbody></table></div><nav v-if="detailPages > 1" class="pager" aria-label="分类流水分页"><button type="button" :disabled="detailPage === 0" @click="detailPage--">上一页</button><span>{{ detailPage + 1 }} / {{ detailPages }} 页</span><button type="button" :disabled="detailPage + 1 >= detailPages" @click="detailPage++">下一页</button></nav></div></template></template>
      </div>
      <div v-else class="period-body"><p v-if="currentTrendError" class="error" role="alert">本段 ManicTime 读取失败：{{ currentTrendError }}</p><p v-if="previousTrendError" class="error" role="alert">上段 ManicTime 读取失败：{{ previousTrendError }}</p><p class="coverage">本段同步 {{ currentTrend?.recorded_days ?? '—' }} / {{ currentDays ?? '—' }} 天；前台合计 {{ currentActivityCovered ? duration(currentTrend!.total_seconds) : '缺记录' }}；{{ currentApps.length }} 个有名称的应用。</p><p v-if="!currentApps.length" class="note">本段缺可显示的应用前台记录。</p><template v-else><div class="table-wrap"><table><thead><tr><th>应用</th><th>本段前台时长</th><th>本段占比</th><th>上段前台时长</th></tr></thead><tbody><tr v-for="app in visibleApps" :key="app.common_id"><th>{{ app.name }}</th><td>{{ duration(app.seconds) }}</td><td><div class="bar"><i :style="{ width: app.share * 100 + '%' }" /></div>{{ (app.share * 100).toFixed(1) }}%</td><td>{{ previousAppMap.has(String(app.common_id)) ? duration(previousAppMap.get(String(app.common_id))!.seconds) : '缺记录' }}</td></tr></tbody></table></div><button v-if="currentApps.length > 10" class="show-all" type="button" :aria-expanded="showAllApps" @click="showAllApps = !showAllApps">{{ showAllApps ? '收起到前 10 个应用' : `展开全部 ${currentApps.length} 个应用` }}</button></template><p class="note">只统计 ManicTime 记录的应用前台时长，不代表 Steam 实际游玩时长，也不判断应用用途。</p></div>
    </template>
  </section>
</template>

<style scoped>
.period-insights{
  padding:var(--space-6);
  margin:var(--space-5) 0;
  border-radius:var(--radius-lg);
  color:var(--ink);
}
.period-insights h2{
  margin:0 0 var(--space-2);
  font-family:var(--font-display);
  font-size:var(--text-2xl);
  font-weight:700;
  letter-spacing:-.025em;
}
.period-insights header p:last-child,.note,.coverage,.error{
  margin:var(--space-2) 0 var(--space-3);
  font-size:var(--text-xs);
  line-height:1.7;
  color:var(--ink-3);
}
.kicker{
  margin:0 0 var(--space-2);
  color:var(--ink-3);
  font-size:var(--text-xs);
  font-weight:650;
  letter-spacing:.1em;
}
.tabs{
  display:inline-flex;
  gap:2px;
  flex-wrap:wrap;
  padding:3px;
  border-radius:var(--radius-sm);
  background:var(--surface-3);
  margin:var(--space-4) 0;
}
.tabs button{
  min-height:34px;
  padding:0 var(--space-4);
  border:0;
  border-radius:var(--radius-xs);
  background:transparent;
  color:var(--ink-3);
  font-size:var(--text-sm);
  font-weight:550;
  cursor:pointer;
}
.tabs button:hover{color:var(--ink)}
.tabs button[aria-current=page]{
  background:var(--surface);
  color:var(--ink);
  font-weight:650;
  box-shadow:var(--shadow-xs);
}
.comparison-grid{
  display:grid;
  grid-template-columns:1fr 1fr;
  gap:var(--space-4);
}
.comparison-grid article{
  min-width:0;
  padding:var(--space-4);
  border:1px solid var(--line-soft);
  border-radius:var(--radius-md);
  background:var(--surface-2);
}
.period-body h3{
  margin:0 0 var(--space-3);
  font-size:var(--text-md);
  font-weight:700;
  color:var(--ink);
}
.period-body table{
  border-collapse:collapse;
  width:100%;
  font-size:var(--text-xs);
  font-variant-numeric:tabular-nums;
}
.period-body th,.period-body td{
  padding:var(--space-2) var(--space-2);
  border-bottom:1px solid var(--line-soft);
  text-align:left;
  vertical-align:middle;
}
.period-body thead th{
  color:var(--ink-3);
  font-weight:600;
  background:var(--surface-2);
}
.period-body tbody th{font-weight:600;color:var(--ink)}
.period-body button:not(.tabs button){
  border:0;
  background:transparent;
  color:var(--accent-ink);
  font-weight:600;
  text-decoration:underline;
  text-underline-offset:3px;
  cursor:pointer;
}
.period-body button:disabled{opacity:.45;cursor:default}
.error{color:var(--danger)}
.table-wrap{overflow-x:auto}
.table-wrap table{min-width:520px}
.category-detail{
  margin-top:var(--space-5);
  padding-top:var(--space-4);
  border-top:1px solid var(--line-soft);
}
.pager{
  display:flex;
  justify-content:flex-end;
  align-items:center;
  gap:var(--space-3);
  margin-top:var(--space-3);
  font-size:var(--text-xs);
}
.bar{
  display:block;
  width:110px;
  max-width:100%;
  height:6px;
  background:var(--surface-3);
  border-radius:var(--radius-pill);
  margin-bottom:4px;
  overflow:hidden;
}
.bar i{
  display:block;
  height:100%;
  background:var(--accent);
  border-radius:var(--radius-pill);
}
.period-body td small{display:block;color:var(--ink-3);font-size:var(--text-xs)}
.period-body td .no-share{margin-top:3px}
.period-body .show-all{display:block;margin:var(--space-3) auto 0;padding:var(--space-2) var(--space-3);font-size:var(--text-xs)}
@media (max-width:760px){
  .period-insights{padding:var(--space-4)}
  .comparison-grid{grid-template-columns:1fr}
}
</style>
