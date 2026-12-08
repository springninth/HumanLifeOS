<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { request } from './api'
import MarkdownReader from './MarkdownReader.vue'

type Counts = { source_diaries: number; manual_journals: number; captures: number; daily_events: number; planned_tasks: number; completed_tasks: number; collections: number; finance_groups: number; app_activity?: number }
type RangeDay = Counts & { date: string }
type Range = { days: RangeDay[] }
type Trend = { daily: { date: string; total_seconds: number }[] }
type LedgerItem = { id: string; kind: string; event_date: string; amount: number | string; title: string; category: string }
type Ledger = { mode: string; summary: { gross_expense: number; refund_income: number; net_expense: number; event_count: number; pending_group_count: number }; items: LedgerItem[] }
type Evidence = { id?: string; source_type: string; label: string; title?: string; text?: string; body?: string; reference?: string; status?: string }
type DayContext = { evidence: Evidence[]; finance?: { total: number; shown: number; truncated: boolean } | null }
type DayMoney = { gross: number; refund: number; net: number; items: LedgerItem[] }

const props = defineProps<{ appliedFrom: string; appliedTo: string; batch: string; cursor: number; selectedDay: string }>()
const emit = defineEmits<{ selectDay: [date: string]; day: [date: string, batch: string] }>()
const range = ref<Range | null>(null), trend = ref<Trend | null>(null), ledger = ref<Ledger | null>(null)
const rangeError = ref(''), trendError = ref(''), ledgerError = ref('')
const loading = ref(false), dayLoading = ref(false), dayError = ref('')
const dayContext = ref<DayContext | null>(null)
const page = ref(0), onlyRecorded = ref(false)
let generation = 0, dayGeneration = 0
const dayCount = computed(() => props.appliedFrom && props.appliedTo ? Math.round((Date.parse(props.appliedTo + 'T12:00:00Z') - Date.parse(props.appliedFrom + 'T12:00:00Z')) / 86400000) + 1 : 0)
const tooLong = computed(() => dayCount.value > 366)
const money = (cents: number) => '¥' + (cents / 100).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
const cents = (amount: number | string) => Math.round(Number(amount || 0) * 100)
const duration = (seconds: number) => {
  const minutes = Math.round(seconds / 60)
  return minutes >= 60 ? `${Math.floor(minutes / 60)} 小时${minutes % 60 ? ` ${minutes % 60} 分` : ''}` : `${minutes} 分`
}
const activity = computed(() => new Map((trend.value?.daily || []).map(item => [item.date, item.total_seconds])))
const financeByDay = computed(() => {
  const map = new Map<string, DayMoney>()
  for (const item of ledger.value?.items || []) {
    if (!['expense', 'refund'].includes(item.kind)) continue
    const row = map.get(item.event_date) || { gross: 0, refund: 0, net: 0, items: [] }
    const value = cents(item.amount)
    if (item.kind === 'expense') row.gross += value
    else row.refund += value
    row.net = row.gross - row.refund
    row.items.push(item)
    map.set(item.event_date, row)
  }
  return map
})
const rows = computed(() => range.value?.days || [])
const visibleRows = computed(() => onlyRecorded.value ? rows.value.filter(row => lifeCount(row) > 0 || row.planned_tasks > 0 || row.finance_groups > 0 || activity.value.has(row.date) || financeByDay.value.has(row.date)) : rows.value)
const pageCount = computed(() => Math.max(1, Math.ceil(visibleRows.value.length / 30)))
const pagedRows = computed(() => visibleRows.value.slice(page.value * 30, (page.value + 1) * 30))
const selectedFinance = computed(() => financeByDay.value.get(props.selectedDay))
const selectedRow = computed(() => rows.value.find(row => row.date === props.selectedDay))
const maxLife = computed(() => Math.max(1, ...rows.value.map(lifeCount)))
const maxActivity = computed(() => Math.max(1, ...[...activity.value.values()]))
const maxFinance = computed(() => Math.max(1, ...[...financeByDay.value.values()].map(row => row.gross)))
function lifeCount(row: RangeDay) { return row.source_diaries + row.manual_journals + row.captures + row.daily_events + row.completed_tasks + row.collections }
function label(item: Evidence) { return item.source_type === 'planned_task' ? '计划任务' : item.label || item.source_type }
function statusLabel(status: string) { return ({ occurred: '已发生', planned: '计划中', done: '已完成' } as Record<string, string>)[status] || status }
function entryKey(item: Evidence, index: number) { return `${item.source_type}:${item.id || item.reference || index}:${index}` }
async function load() {
  const current = ++generation
  ++dayGeneration
  range.value = null; trend.value = null; ledger.value = null; dayContext.value = null; dayLoading.value = false
  rangeError.value = ''; trendError.value = ''; ledgerError.value = ''; dayError.value = ''
  page.value = 0
  if (!props.appliedFrom || !props.appliedTo || tooLong.value) { loading.value = false; return }
  loading.value = true
  const from = props.appliedFrom, to = props.appliedTo, batch = props.batch
  const query = new URLSearchParams({ from, to })
  if (batch) query.set('finance_batch', batch)
  const requests: Promise<unknown>[] = [request<Range>('/context/range?' + query), request<Trend>('/manictime/trend?' + new URLSearchParams({ from, to }))]
  if (batch) requests.push(request<Ledger>('/finance/ledger?' + new URLSearchParams({ batch, from, to })))
  const results = await Promise.allSettled(requests)
  if (current !== generation) return
  const first = results[0]!
  if (first.status === 'fulfilled') range.value = first.value as Range
  else rangeError.value = (first.reason as Error).message
  const second = results[1]!
  if (second.status === 'fulfilled') trend.value = second.value as Trend
  else trendError.value = (second.reason as Error).message
  if (batch) {
    const third = results[2]!
    if (third.status === 'fulfilled') ledger.value = third.value as Ledger
    else ledgerError.value = (third.reason as Error).message
  }
  loading.value = false
  if (props.selectedDay && range.value?.days.some(row => row.date === props.selectedDay)) void loadDay(props.selectedDay)
}
async function loadDay(date: string) {
  const current = ++dayGeneration
  dayContext.value = null; dayError.value = ''; dayLoading.value = false
  if (!date || !range.value?.days.some(row => row.date === date)) return
  dayLoading.value = true
  try {
    const query = new URLSearchParams({ date })
    if (props.batch) query.set('finance_batch', props.batch)
    const result = await request<DayContext>('/context/day?' + query)
    if (current !== dayGeneration) return
    dayContext.value = result
  } catch (cause) { if (current === dayGeneration) dayError.value = (cause as Error).message }
  finally { if (current === dayGeneration) dayLoading.value = false }
}
function select(date: string) { emit('selectDay', date) }
watch(() => [props.appliedFrom, props.appliedTo, props.batch, props.cursor], load, { immediate: true })
watch(() => props.selectedDay, date => {
  if (date) void loadDay(date)
  else { ++dayGeneration; dayContext.value = null; dayLoading.value = false; dayError.value = '' }
})
watch(onlyRecorded, () => { page.value = 0 })
</script>

<template>
  <section class="panel daily-comparison" aria-labelledby="daily-comparison-title">
    <header><div><p class="analysis-kicker">逐日对照</p><h2 id="daily-comparison-title">每一天的记录、电脑使用与已整理流水</h2><p>三列共用日期，长度各自缩放。计划任务单列，不算已经发生；前台应用时长不等于游戏时长。</p></div><span v-if="rows.length">{{ rows.length }} 天</span></header>
    <p v-if="tooLong" class="daily-notice">逐日对照最多读取 366 天。当前选择 {{ dayCount }} 天；月度统计仍可查看。请缩短上方范围后再载入。</p>
    <p v-else-if="loading" class="daily-notice">正在读取逐日资料…</p>
    <template v-else>
      <p v-if="rangeError" class="daily-notice" role="alert">逐日生活资料未读取：{{ rangeError }}</p>
      <p v-if="trendError" class="daily-notice" role="alert">ManicTime 前台时长未读取：{{ trendError }}</p>
      <p v-if="ledgerError" class="daily-notice" role="alert">已整理流水未读取：{{ ledgerError }}</p>
      <p v-if="!batch" class="daily-note">未选择账单批次，金额暂不显示。</p>
      <p v-else-if="ledger" class="daily-note">所选批次已整理：支出 {{ money(cents(ledger.summary.gross_expense)) }} · 退款 {{ money(cents(ledger.summary.refund_income)) }} · 净额 {{ money(cents(ledger.summary.net_expense)) }}；该批次仍有 {{ ledger.summary.pending_group_count }} 组待整理，因此不代表完整账本。</p>
      <template v-if="range">
        <div class="daily-tools"><label><input v-model="onlyRecorded" type="checkbox" /> 只看有资料的日期</label><span>包括计划、账单候选来源与已整理流水；默认列出范围内每一天。</span></div>
        <div class="daily-scroll"><table><thead><tr><th>日期</th><th>生活记录 <small>日记 / 事项 / 随手记 / 完成任务 / 物品</small></th><th>计划</th><th>ManicTime 前台</th><th>已整理流水 <small>支出 / 退款 / 净额</small></th></tr></thead><tbody>
          <tr v-for="row in pagedRows" :key="row.date" :class="{ selected: selectedDay === row.date }"><th><button type="button" :aria-expanded="selectedDay === row.date" @click="select(row.date)">{{ row.date }}</button></th><td><div class="bar life"><i :style="{ width: lifeCount(row) / maxLife * 100 + '%' }" /></div><span>{{ lifeCount(row) ? `${lifeCount(row)} 条 · ${row.source_diaries + row.manual_journals} 日记 / ${row.daily_events} 事项 / ${row.captures} 随手记 / ${row.completed_tasks} 完成 / ${row.collections} 物品` : '—' }}</span></td><td>{{ row.planned_tasks || '—' }}</td><td><template v-if="activity.has(row.date)"><div class="bar activity"><i :style="{ width: activity.get(row.date)! / maxActivity * 100 + '%' }" /></div>{{ duration(activity.get(row.date)!) }}</template><template v-else>—</template></td><td><template v-if="financeByDay.has(row.date)"><div class="bar finance"><i :style="{ width: financeByDay.get(row.date)!.gross / maxFinance * 100 + '%' }" /></div>{{ money(financeByDay.get(row.date)!.gross) }} / {{ money(financeByDay.get(row.date)!.refund) }} / {{ money(financeByDay.get(row.date)!.net) }}</template><template v-else>{{ ledger ? '无已整理记录' : '—' }}</template></td></tr>
        </tbody></table></div>
        <p v-if="onlyRecorded && !visibleRows.length" class="daily-note">这一范围没有已读取的逐日记录；可取消筛选查看所有日期。</p>
        <nav v-if="pageCount > 1" class="daily-pager" aria-label="逐日对照分页"><button type="button" :disabled="page === 0" @click="page--">上一页</button><span>{{ page + 1 }} / {{ pageCount }} 页</span><button type="button" :disabled="page + 1 >= pageCount" @click="page++">下一页</button></nav>
      </template>
      <section v-if="selectedDay && selectedRow" class="daily-detail" :aria-label="selectedDay + ' 的生活内容'"><header><div><h3>{{ selectedDay }} · 这一天</h3><p>当天资料与已整理流水按来源展示。数量不表示事件已经完成。</p></div><button type="button" class="secondary" @click="emit('day', selectedDay, batch)">打开这一天</button></header>
        <p v-if="dayLoading" class="daily-note">正在读取当天内容…</p><p v-else-if="dayError" class="daily-notice" role="alert">当天内容未读取：{{ dayError }}</p>
        <template v-else-if="dayContext"><p v-if="dayContext.finance?.truncated" class="daily-note">当天账单来源仅返回 {{ dayContext.finance.shown }} / {{ dayContext.finance.total }} 条；下方已整理流水按所选范围账本展示。</p><div v-if="dayContext.evidence.filter(item => item.source_type !== 'finance_observation').length" class="daily-entries"><article v-for="(item, index) in dayContext.evidence.filter(item => item.source_type !== 'finance_observation')" :key="entryKey(item, index)"><p class="entry-label">{{ label(item) }}<span v-if="item.status"> · {{ statusLabel(item.status) }}</span></p><h4>{{ item.title || item.label }}</h4><MarkdownReader :source="item.text || item.body || ''" hide-technical-metadata :show-source="false" /></article></div><p v-else class="daily-note">当天没有读到生活正文资料。</p></template>
        <div class="daily-ledger"><h4>当天已整理流水</h4><p v-if="!batch" class="daily-note">未选择账单批次。</p><p v-else-if="ledgerError" class="daily-note">已整理流水未读取。</p><template v-else-if="selectedFinance"><p>支出 {{ money(selectedFinance.gross) }} · 退款 {{ money(selectedFinance.refund) }} · 净额 {{ money(selectedFinance.net) }}</p><div class="daily-scroll"><table><thead><tr><th>类型</th><th>名称</th><th>分类</th><th>金额</th></tr></thead><tbody><tr v-for="item in selectedFinance.items" :key="item.id"><td>{{ item.kind === 'refund' ? '退款' : '支出' }}</td><td>{{ item.title }}</td><td>{{ item.category || '未分类' }}</td><td>{{ money(cents(item.amount)) }}</td></tr></tbody></table></div></template><p v-else class="daily-note">当天无已整理流水记录；不代表没有消费。</p></div>
      </section>
    </template>
  </section>
</template>

<style scoped>
.daily-comparison{
  padding:var(--space-6);
  margin:var(--space-5) 0;
  border-radius:var(--radius-lg);
  color:var(--ink);
}
.daily-comparison>header,.daily-detail>header{
  display:flex;
  justify-content:space-between;
  gap:var(--space-4);
  align-items:flex-start;
}
.daily-comparison h2{
  margin:0 0 var(--space-2);
  font-family:var(--font-display);
  font-size:var(--text-2xl);
  font-weight:700;
  letter-spacing:-.025em;
}
.daily-comparison header p:not(.analysis-kicker),.daily-note,.daily-notice{
  margin:var(--space-2) 0 var(--space-3);
  font-size:var(--text-xs);
  line-height:1.65;
  color:var(--ink-3);
}
.daily-comparison>header>span{
  padding:4px var(--space-3);
  border-radius:var(--radius-pill);
  background:var(--surface-3);
  font-size:var(--text-xs);
  font-weight:600;
  color:var(--ink-2);
  white-space:nowrap;
  font-variant-numeric:tabular-nums;
}
.analysis-kicker{
  margin:0 0 var(--space-2);
  color:var(--ink-3);
  font-size:var(--text-xs);
  font-weight:650;
  letter-spacing:.1em;
}
.daily-notice{color:var(--danger)}
.daily-tools{
  display:flex;
  gap:var(--space-3);
  align-items:center;
  margin:var(--space-4) 0 var(--space-3);
  font-size:var(--text-xs);
  color:var(--ink-3);
}
.daily-tools label{
  display:inline-flex;
  align-items:center;
  gap:6px;
  color:var(--ink-2);
  font-weight:600;
  white-space:nowrap;
}
.daily-tools input{accent-color:var(--accent)}
.daily-scroll{overflow-x:auto}
.daily-scroll table{
  border-collapse:collapse;
  width:100%;
  min-width:900px;
  font-size:var(--text-xs);
  font-variant-numeric:tabular-nums;
}
.daily-scroll th,.daily-scroll td{
  text-align:left;
  padding:var(--space-2) var(--space-3);
  border-bottom:1px solid var(--line-soft);
  vertical-align:middle;
}
.daily-scroll thead th{
  color:var(--ink-3);
  font-weight:600;
  background:var(--surface-2);
}
.daily-scroll thead small{display:block;color:var(--ink-4);font-weight:400}
.daily-scroll tbody th{white-space:nowrap}
.daily-scroll tbody th button{
  border:0;
  background:transparent;
  color:var(--accent-ink);
  font-weight:600;
  cursor:pointer;
  text-decoration:underline;
  text-underline-offset:3px;
}
.daily-scroll tbody tr:hover{background:var(--surface-2)}
.daily-scroll tbody tr.selected{background:var(--accent-soft)}
.daily-scroll td{white-space:nowrap;color:var(--ink-2)}
.bar{
  height:6px;
  background:var(--surface-3);
  border-radius:var(--radius-pill);
  overflow:hidden;
  margin-bottom:4px;
  min-width:72px;
}
.bar i{display:block;height:100%;border-radius:var(--radius-pill)}
.bar.life i{background:var(--accent)}
.bar.activity i{background:var(--viz-2)}
.bar.finance i{background:var(--warning-solid)}
.daily-pager{
  display:flex;
  gap:var(--space-3);
  align-items:center;
  justify-content:flex-end;
  margin-top:var(--space-3);
  font-size:var(--text-xs);
}
.daily-pager button{padding:5px var(--space-3)}
.daily-detail{
  margin-top:var(--space-5);
  border-top:1px solid var(--line-soft);
  padding-top:var(--space-5);
}
.daily-detail h3{
  margin:0;
  font-size:var(--text-lg);
  font-weight:700;
  color:var(--ink);
  font-variant-numeric:tabular-nums;
}
.daily-detail>header button{white-space:nowrap}
.daily-entries{
  display:grid;
  grid-template-columns:repeat(2,minmax(0,1fr));
  gap:var(--space-4);
  margin-top:var(--space-3);
}
.daily-entries article{
  padding:var(--space-4);
  border:1px solid var(--line-soft);
  border-radius:var(--radius-md);
  background:var(--surface-2);
  min-width:0;
}
.entry-label{
  margin:0 0 var(--space-1);
  font-size:var(--text-xs);
  font-weight:600;
  color:var(--signal-ink);
}
.daily-entries h4,.daily-ledger h4{
  margin:0 0 var(--space-2);
  font-size:var(--text-md);
  font-weight:700;
  color:var(--ink);
}
.daily-entries :deep(.markdown-reader){
  font-size:var(--text-xs);
  line-height:1.75;
  overflow-wrap:anywhere;
}
.daily-ledger{
  margin-top:var(--space-4);
  padding-top:var(--space-4);
  border-top:1px solid var(--line-soft);
}
.daily-ledger>p{font-size:var(--text-xs);color:var(--ink-2)}
@media (max-width:760px){
  .daily-comparison{padding:var(--space-4)}
  .daily-comparison>header,.daily-detail>header{display:block}
  .daily-detail>header button{margin:var(--space-2) 0}
  .daily-entries{grid-template-columns:1fr}
  .daily-tools{display:block}
  .daily-tools span{display:block;margin-top:4px}
}
</style>
