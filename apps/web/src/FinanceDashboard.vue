<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { request } from './api'

type Bucket = { key: string; amount: number; group_count: number; group_ids: string[] }
type Exclusion = { reason: string; label: string; amount: number; group_count: number; observation_count?: number; group_ids: string[] }
type Analysis = {
  batch_id: string
  mode: string
  scope: { from: string; to: string }
  summary: {
    candidate_expense: number
    candidate_expense_group_count: number
    source_count: number
    dedup_group_count: number
    duplicate_observation_count: number
    outside_range_group_count: number
  }
  monthly: Bucket[]
  categories: Bucket[]
  daily: Bucket[]
  exclusions: Exclusion[]
}

const props = defineProps<{ batch: string; cursor: number }>()
const emit = defineEmits<{ day: [date: string]; group: [id: string] }>()

const from = ref('')
const to = ref('')
const analysis = ref<Analysis | null>(null)
const busy = ref(false)
const error = ref('')
const shownMonth = ref('')
const calendarDir = ref<'prev' | 'next'>('next')
const hoveredCategory = ref<string | null>(null)
const monthChart = ref<HTMLElement | null>(null)
let generation = 0

const localIso = (date: Date) =>
  `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`
const todayIso = () => localIso(new Date())

function presetBounds(preset: '3m' | '1y') {
  const end = new Date()
  const start = new Date(end.getFullYear(), end.getMonth(), end.getDate())
  if (preset === '3m') start.setMonth(start.getMonth() - 3)
  else start.setFullYear(start.getFullYear() - 1)
  return { from: localIso(start), to: localIso(end) }
}

const activePreset = computed<'3m' | '1y' | 'all' | 'custom'>(() => {
  if (!from.value && !to.value) return 'all'
  const b3 = presetBounds('3m')
  if (from.value === b3.from && to.value === b3.to) return '3m'
  const b1 = presetBounds('1y')
  if (from.value === b1.from && to.value === b1.to) return '1y'
  return 'custom'
})

function choosePreset(preset: '3m' | '1y' | 'all') {
  if (preset === 'all') {
    from.value = ''
    to.value = ''
  } else {
    const bounds = presetBounds(preset)
    from.value = bounds.from
    to.value = bounds.to
  }
  error.value = ''
  void load()
}

const money = (value: number | string | null | undefined) =>
  '¥' + Number(value || 0).toLocaleString('zh-CN', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
const count = (value: number | null | undefined) => Number(value || 0).toLocaleString('zh-CN')
const positive = (value: number) => Math.max(0, Number(value) || 0)

const monthRows = computed(() => analysis.value?.monthly || [])
const categoryRows = computed(() => [...(analysis.value?.categories || [])].sort((a, b) => b.amount - a.amount))
const maxMonthly = computed(() => Math.max(1, ...monthRows.value.map(item => positive(item.amount))))
const maxCategory = computed(() => Math.max(1, ...categoryRows.value.map(item => positive(item.amount))))
const categoryTotal = computed(() => categoryRows.value.reduce((sum, item) => sum + positive(item.amount), 0))
const palette = ['var(--viz-1)', 'var(--viz-2)', 'var(--viz-3)', 'var(--viz-4)', 'var(--viz-5)', 'var(--viz-6)', 'var(--viz-7)']

const categoryColors = computed(() => {
  let offset = 0
  return categoryRows.value.map((row, index) => {
    const share = categoryTotal.value ? (positive(row.amount) / categoryTotal.value) * 100 : 0
    const segment = { ...row, color: palette[index % palette.length]!, share, start: offset, end: offset + share }
    offset += share
    return segment
  })
})

const focusedCategory = computed(() => (hoveredCategory.value ? categoryColors.value.find(row => row.key === hoveredCategory.value) || null : null))

const donutStyle = computed(() => ({
  background: categoryColors.value.length
    ? `conic-gradient(${categoryColors.value.map(row => `${row.color} ${row.start}% ${row.end}%`).join(', ')})`
    : 'var(--surface-3)'
}))

const monthLabel = computed(() => (shownMonth.value ? `${shownMonth.value.slice(0, 4)} 年 ${Number(shownMonth.value.slice(5))} 月` : '每日分布'))
const dailyIndex = computed(() => new Map((analysis.value?.daily || []).map(item => [item.key, item])))
const monthDays = computed(() => {
  if (!shownMonth.value) return []
  const [year, month] = shownMonth.value.split('-').map(Number)
  if (!year || !month || month < 1 || month > 12) return []
  const firstWeekday = (new Date(year, month - 1, 1).getDay() + 6) % 7
  const days = new Date(year, month, 0).getDate()
  return [
    ...Array.from({ length: firstWeekday }, () => null),
    ...Array.from({ length: days }, (_, n) => {
      const date = `${shownMonth.value}-${String(n + 1).padStart(2, '0')}`
      return { date, number: n + 1, isToday: date === todayIso(), bucket: dailyIndex.value.get(date) }
    })
  ]
})
const maxDay = computed(() => Math.max(1, ...monthDays.value.map(item => (item ? positive(item.bucket?.amount || 0) : 0))))
const selectedMonthHasData = computed(() => monthDays.value.some(item => item?.bucket))
const informativeExclusions = computed(() => (analysis.value?.exclusions || []).filter(item => item.group_count > 0 || (item.observation_count || 0) > 0))

function shiftMonth(step: number) {
  if (!shownMonth.value) return
  calendarDir.value = step < 0 ? 'prev' : 'next'
  const [year, month] = shownMonth.value.split('-').map(Number)
  const date = new Date(year, month - 1 + step, 1)
  shownMonth.value = `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}`
}
function chooseMonth(key: string) {
  if (key === shownMonth.value) return
  calendarDir.value = shownMonth.value && key < shownMonth.value ? 'prev' : 'next'
  shownMonth.value = key
}
function applyRange() {
  if (from.value && to.value && from.value > to.value) {
    error.value = '开始日期不能晚于结束日期。'
    return
  }
  void load()
}
function clearRange() {
  from.value = ''
  to.value = ''
  void load()
}

async function load() {
  const serial = ++generation
  if (!props.batch) {
    analysis.value = null
    busy.value = false
    error.value = ''
    return
  }
  busy.value = true
  error.value = ''
  hoveredCategory.value = null
  try {
    const query = new URLSearchParams({ batch: props.batch })
    if (from.value) query.set('from', from.value)
    if (to.value) query.set('to', to.value)
    const result = await request<Analysis>(`/finance/analysis?${query}`)
    if (serial !== generation) return
    analysis.value = result
    if (!shownMonth.value || !result.daily.some(item => item.key.startsWith(shownMonth.value))) {
      shownMonth.value = result.daily.at(-1)?.key.slice(0, 7) || result.monthly.at(-1)?.key || ''
    }
    await nextTick()
    if (serial === generation && monthChart.value) monthChart.value.scrollLeft = monthChart.value.scrollWidth
  } catch (cause) {
    if (serial === generation) {
      analysis.value = null
      error.value = (cause as Error).message
    }
  } finally {
    if (serial === generation) busy.value = false
  }
}

watch(
  () => [props.batch, props.cursor],
  () => {
    void load()
  },
  { immediate: true }
)
</script>

<template>
  <section class="finance-dashboard" aria-labelledby="finance-dashboard-title">
    <header class="dashboard-head">
      <div>
        <p class="eyebrow">账单图览 · 原始线索口径</p>
        <h2 id="finance-dashboard-title">钱花在哪里，哪天发生</h2>
        <p>从已接收的账单自动汇总候选支出，与已整理流水和手填记录分开计算。点日期回到那一天，点类别查看原始账单。</p>
      </div>
      <div v-if="analysis" class="scope-tag num">当前批次 · {{ count(analysis.summary.source_count) }} 条来源</div>
    </header>

    <div v-if="!batch" class="dashboard-empty">还没有可分析的账单。载入“数据整理”中的账单来源后，这里会显示月度、分类和每天的图表。</div>
    <template v-else>
      <form class="range-bar" @submit.prevent="applyRange">
        <div class="range-presets" role="group" aria-label="快捷时间范围">
          <button type="button" :class="['preset-btn', { active: activePreset === '3m' }]" @click="choosePreset('3m')">近 3 个月</button>
          <button type="button" :class="['preset-btn', { active: activePreset === '1y' }]" @click="choosePreset('1y')">近 1 年</button>
          <button type="button" :class="['preset-btn', { active: activePreset === 'all' }]" @click="choosePreset('all')">全部日期</button>
        </div>
        <div class="range-inputs">
          <label>
            <span>从</span>
            <input v-model="from" aria-label="财务分析开始日期" type="date" />
          </label>
          <label>
            <span>到</span>
            <input v-model="to" aria-label="财务分析结束日期" type="date" />
          </label>
          <button class="range-apply" type="submit">查看</button>
          <button v-if="from || to" class="range-clear" type="button" @click="clearRange">重置</button>
        </div>
      </form>

      <p v-if="error" class="dashboard-error" role="alert">{{ error }}</p>
      <p v-if="busy" class="dashboard-loading" role="status">正在汇总账单…</p>

      <template v-if="analysis">
        <div class="dashboard-metrics num">
          <article class="metric-primary">
            <span>候选支出</span>
            <strong>{{ money(analysis.summary.candidate_expense) }}</strong>
            <small>{{ count(analysis.summary.candidate_expense_group_count) }} 组交易线索，尚未作为正式消费入账</small>
          </article>
          <article class="metric-card">
            <span>原始账单行</span>
            <strong>{{ count(analysis.summary.source_count) }}</strong>
            <small>保留导入时的原始来源</small>
          </article>
          <article class="metric-card">
            <span>归并后交易组</span>
            <strong>{{ count(analysis.summary.dedup_group_count) }}</strong>
            <small>同平台、同编号和方向归组</small>
          </article>
          <article class="metric-card">
            <span>重复导出行</span>
            <strong>{{ count(analysis.summary.duplicate_observation_count) }}</strong>
            <small>未重复计入候选金额</small>
          </article>
        </div>

        <div class="chart-layout">
          <section class="chart-panel month-panel" aria-labelledby="finance-month-title">
            <div class="chart-head">
              <div>
                <h3 id="finance-month-title">每月候选支出</h3>
                <p>默认定位最近月份，横向滚动可看更早年份；点击月份切换下方每日热力日历</p>
              </div>
              <span class="chart-badge num">{{ monthRows.length }} 个月</span>
            </div>

            <div v-if="monthRows.length" ref="monthChart" class="month-chart" role="list">
              <button
                v-for="row in monthRows"
                :key="row.key"
                type="button"
                class="month-bar-item"
                :class="{ active: shownMonth === row.key }"
                :aria-pressed="shownMonth === row.key"
                :aria-label="`${row.key} 候选支出 ${money(row.amount)}，${row.group_count} 组；查看每天`"
                @click="chooseMonth(row.key)"
              >
                <strong class="month-val num">{{ money(row.amount) }}</strong>
                <span class="month-bar-track">
                  <span class="month-bar-fill" :style="{ height: `${Math.max(4, (positive(row.amount) / maxMonthly) * 100)}%` }" />
                </span>
                <span class="month-key num">{{ row.key }}</span>
              </button>
            </div>
            <p v-else class="no-data">当前范围没有可计入候选支出的来源。</p>
          </section>

          <section class="chart-panel category-panel" aria-labelledby="finance-category-title">
            <div class="chart-head">
              <div>
                <h3 id="finance-category-title">消费类别线索</h3>
                <p>悬停查看占比，点击任一类别查看对应原始来源</p>
              </div>
              <span v-if="categoryRows.length" class="chart-badge num">{{ categoryRows.length }} 类</span>
            </div>

            <div v-if="categoryRows.length" class="category-body" @mouseleave="hoveredCategory = null">
              <div
                class="donut"
                :style="donutStyle"
                role="img"
                :aria-label="categoryRows.map(row => `${row.key} ${money(row.amount)}`).join('，')"
              >
                <div class="donut-hole">
                  <Transition name="fd-center" mode="out-in">
                    <div v-if="focusedCategory" :key="focusedCategory.key" class="donut-focus">
                      <span class="donut-focus-name">
                        <i :style="{ background: focusedCategory.color }" />
                        {{ focusedCategory.key }}
                      </span>
                      <strong class="donut-focus-val num">{{ money(focusedCategory.amount) }}</strong>
                      <small class="num">{{ focusedCategory.share.toFixed(1) }}%</small>
                    </div>
                    <div v-else key="summary" class="donut-summary">
                      <strong class="num">{{ categoryRows.length }}</strong>
                      <small>类线索</small>
                    </div>
                  </Transition>
                </div>
              </div>

              <div class="category-list" :class="{ dimming: !!hoveredCategory }">
                <button
                  v-for="row in categoryColors"
                  :key="row.key"
                  type="button"
                  :class="['category-row', { focused: hoveredCategory === row.key }]"
                  :disabled="!row.group_ids.length"
                  :aria-label="`${row.key} ${money(row.amount)}，占比 ${row.share.toFixed(1)}%，${row.group_count} 组，打开一条来源`"
                  @mouseenter="hoveredCategory = row.key"
                  @focus="hoveredCategory = row.key"
                  @blur="hoveredCategory = null"
                  @click="emit('group', row.group_ids[0]!)"
                >
                  <span class="category-name"><i :style="{ background: row.color }" />{{ row.key }}</span>
                  <strong class="num">{{ money(row.amount) }}</strong>
                  <span class="category-track">
                    <span :style="{ width: `${(positive(row.amount) / maxCategory) * 100}%`, background: row.color }" />
                  </span>
                  <small class="num">{{ row.share.toFixed(1) }}% · {{ count(row.group_count) }} 组 →</small>
                </button>
              </div>
            </div>
            <p v-else class="no-data">目前没有可分类的候选支出。被排除的来源见下方说明。</p>
          </section>
        </div>

        <section class="chart-panel day-panel" aria-labelledby="finance-day-title">
          <div class="chart-head">
            <div>
              <h3 id="finance-day-title">每天的花销线索</h3>
              <p>点任意一天，回到“生活时间”查看当天的所有生活记录与账单</p>
            </div>
            <div class="day-head-right">
              <div class="intensity-legend" aria-hidden="true">
                <span>少</span>
                <i class="swatch s1" />
                <i class="swatch s2" />
                <i class="swatch s3" />
                <i class="swatch s4" />
                <span>多</span>
              </div>
              <div class="month-nav" role="group" aria-label="切换月份">
                <button type="button" aria-label="上个月" @click="shiftMonth(-1)">‹</button>
                <strong class="num">{{ monthLabel }}</strong>
                <button type="button" aria-label="下个月" @click="shiftMonth(1)">›</button>
              </div>
            </div>
          </div>

          <Transition :name="calendarDir === 'prev' ? 'cal-prev' : 'cal-next'" mode="out-in">
            <div v-if="monthDays.length" :key="shownMonth" class="day-grid">
              <span v-for="name in ['一', '二', '三', '四', '五', '六', '日']" :key="name" class="weekday">{{ name }}</span>
              <template v-for="(day, index) in monthDays" :key="day?.date || `blank-${index}`">
                <span v-if="!day" class="day-blank" aria-hidden="true" />
                <button
                  v-else
                  type="button"
                  class="day-cell"
                  :class="{ hasData: !!day.bucket, isToday: day.isToday }"
                  :style="day.bucket ? { '--intensity': Math.max(0.14, positive(day.bucket.amount) / maxDay) } : {}"
                  :aria-label="`${day.date}，${day.bucket ? `候选支出 ${money(day.bucket.amount)}，${day.bucket.group_count} 组` : '暂无候选支出'}；查看这一天`"
                  @click="emit('day', day.date)"
                >
                  <span class="day-num num">{{ day.number }}</span>
                  <strong v-if="day.bucket" class="day-amt num">{{ money(day.bucket.amount) }}</strong>
                </button>
              </template>
            </div>
            <p v-else key="empty-month" class="no-data">目前没有有效日期的候选支出。</p>
          </Transition>

          <p v-if="monthDays.length && !selectedMonthHasData" class="calendar-note">这个月没有可计入的候选支出。仍可点击日期查看其他生活记录。</p>
        </section>

        <details class="analysis-method">
          <summary class="num">这笔分析怎样得来 · {{ informativeExclusions.length }} 类未计入来源</summary>
          <div class="method-body">
            <p>
              这里对当前批次的同平台、同交易编号与收支方向归组。候选支出排除了已识别的转账、充值、退款、失败或字段冲突的记录。它尚未跨微信、支付宝和银行卡确认同一笔消费，也不是最终净支出；“其他/待判”表示账单文字不足以确认类别。
            </p>
            <ul v-if="informativeExclusions.length">
              <li v-for="item in informativeExclusions" :key="item.reason">
                <span>{{ item.label }}</span>
                <strong class="num">
                  {{ item.reason === 'duplicate_observations' ? `${count(item.observation_count)} 行` : `${count(item.group_count)} 组` }}
                </strong>
                <button v-if="item.group_ids.length" type="button" class="method-link" @click="emit('group', item.group_ids[0]!)">
                  看一条来源 →
                </button>
              </li>
            </ul>
            <p v-if="analysis.summary.outside_range_group_count" class="num">
              另有 {{ count(analysis.summary.outside_range_group_count) }} 组来源位于当前时间范围外。
            </p>
          </div>
        </details>
      </template>
    </template>
  </section>
</template>

<style scoped>
.finance-dashboard {
  margin: 0 0 var(--space-6);
  padding: var(--space-6);
  border: 1px solid var(--line);
  border-radius: var(--radius-xl);
  background: var(--surface-2);
  color: var(--ink);
  box-shadow: var(--shadow-xs);
  display: grid;
  gap: var(--space-4);
}
.num {
  font-variant-numeric: tabular-nums;
}
.dashboard-head,
.chart-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-4);
  flex-wrap: wrap;
}
.eyebrow {
  margin: 0 0 var(--space-1);
  font-size: var(--text-xs);
  letter-spacing: .16em;
  text-transform: uppercase;
  color: var(--ink-3);
  font-weight: 700;
}
.dashboard-head h2 {
  margin: 0 0 var(--space-2);
  font-size: clamp(var(--text-2xl), 2.3vw, var(--text-3xl));
  letter-spacing: -.025em;
  color: var(--ink);
}
.dashboard-head p,
.chart-head p {
  margin: 0;
  color: var(--ink-3);
  font-size: var(--text-xs);
  line-height: 1.65;
}
.scope-tag,
.chart-badge {
  white-space: nowrap;
  border-radius: var(--radius-pill);
  background: var(--surface);
  border: 1px solid var(--line);
  padding: var(--space-1) var(--space-3);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 600;
}
.dashboard-empty,
.no-data {
  padding: var(--space-8) var(--space-4);
  text-align: center;
  color: var(--ink-3);
  font-size: var(--text-sm);
}
.range-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  background: var(--surface);
}
.range-presets {
  display: inline-flex;
  gap: 2px;
  padding: 3px;
  border-radius: var(--radius-md);
  background: var(--surface-3);
}
.preset-btn {
  min-height: 32px;
  padding: 0 var(--space-3);
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  transition: background var(--motion-fast) var(--motion-ease), color var(--motion-fast) var(--motion-ease), box-shadow var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease-spring);
}
.preset-btn:hover {
  color: var(--ink);
}
.preset-btn:active {
  transform: scale(.96);
}
.preset-btn.active {
  background: var(--surface);
  color: var(--ink);
  box-shadow: var(--shadow-xs);
}
.range-inputs {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  flex-wrap: wrap;
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.range-inputs label {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.range-inputs input {
  min-height: 34px;
  padding: var(--space-1) var(--space-2);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface-2);
  color: var(--ink);
  font: inherit;
  font-size: var(--text-xs);
}
.range-apply,
.range-clear {
  min-height: 34px;
  padding: 0 var(--space-3);
  border-radius: var(--radius-sm);
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
  transition: background var(--motion-fast) var(--motion-ease), border-color var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease-spring);
}
.range-apply {
  border: 1px solid var(--accent);
  background: var(--accent);
  color: var(--on-accent);
}
.range-apply:hover {
  background: var(--accent-hover);
}
.range-clear {
  border: 1px solid var(--line);
  background: var(--surface);
  color: var(--ink-2);
}
.range-clear:hover {
  background: var(--surface-3);
}
.range-apply:active,
.range-clear:active {
  transform: scale(.96);
}
.dashboard-error {
  margin: 0;
  color: var(--danger);
  font-size: var(--text-xs);
}
.dashboard-loading {
  margin: 0;
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.dashboard-metrics {
  display: grid;
  grid-template-columns: 1.45fr repeat(3, minmax(0, 1fr));
  gap: var(--space-3);
}
.metric-primary,
.metric-card {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  min-width: 0;
  padding: var(--space-5);
  border-radius: var(--radius-lg);
  transition: transform var(--motion-control) var(--motion-ease-spring), border-color var(--motion-fast) var(--motion-ease), box-shadow var(--motion-control) var(--motion-ease);
}
.metric-primary {
  background: var(--brand-ink);
  border: 1px solid var(--brand-ink-soft);
  color: var(--on-brand);
  box-shadow: var(--shadow-ink);
}
.metric-primary span,
.metric-primary small {
  color: color-mix(in srgb, var(--on-brand) 78%, transparent);
}
.metric-primary strong {
  color: var(--on-brand);
}
.metric-card {
  background: var(--surface);
  border: 1px solid var(--line);
  box-shadow: var(--shadow-xs);
}
.metric-card:hover {
  transform: translateY(-2px);
  border-color: var(--line-strong);
  box-shadow: var(--shadow-sm);
}
.metric-primary span,
.metric-card span {
  font-size: var(--text-xs);
  font-weight: 600;
}
.metric-card span {
  color: var(--ink-3);
}
.metric-primary strong,
.metric-card strong {
  font-size: clamp(var(--text-xl), 2vw, var(--text-3xl));
  font-weight: 700;
  line-height: 1.1;
  letter-spacing: -.02em;
  overflow-wrap: anywhere;
}
.metric-primary small,
.metric-card small {
  font-size: var(--text-xs);
  line-height: 1.5;
}
.metric-card small {
  color: var(--ink-3);
}
.chart-layout {
  display: grid;
  grid-template-columns: 1.15fr 1fr;
  gap: var(--space-4);
}
.chart-panel {
  min-width: 0;
  padding: var(--space-5);
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-lg);
  box-shadow: var(--shadow-xs);
  display: grid;
  gap: var(--space-4);
  align-content: start;
}
.chart-head h3 {
  margin: 0 0 var(--space-1);
  font-size: var(--text-lg);
  color: var(--ink);
}
.month-chart {
  display: flex;
  align-items: stretch;
  gap: var(--space-2);
  overflow-x: auto;
  min-height: 236px;
  padding: var(--space-1) 2px var(--space-2);
}
.month-bar-item {
  min-width: 64px;
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: flex-end;
  gap: var(--space-2);
  border: 1px solid transparent;
  background: transparent;
  color: var(--ink-3);
  cursor: pointer;
  padding: var(--space-2) var(--space-1);
  border-radius: var(--radius-md);
  transition: background var(--motion-fast) var(--motion-ease), border-color var(--motion-fast) var(--motion-ease), color var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease-spring);
}
.month-bar-item:hover {
  background: var(--surface-2);
  border-color: var(--line-soft);
  color: var(--ink);
}
.month-bar-item:active {
  transform: scale(.97);
}
.month-bar-item.active {
  background: var(--accent-soft);
  border-color: var(--accent-line);
  color: var(--ink);
}
.month-val {
  font-size: var(--text-xs);
  font-weight: 600;
  white-space: nowrap;
  transition: transform var(--motion-control) var(--motion-ease-spring), color var(--motion-fast) var(--motion-ease);
}
.month-bar-item:hover .month-val,
.month-bar-item.active .month-val {
  transform: translateY(-2px);
  color: var(--accent-ink);
}
.month-bar-track {
  height: 156px;
  width: min(100%, 34px);
  display: flex;
  align-items: flex-end;
  justify-content: center;
  background: var(--surface-3);
  border-radius: var(--radius-sm) var(--radius-sm) var(--radius-xs) var(--radius-xs);
  overflow: hidden;
}
.month-bar-fill {
  display: block;
  width: 100%;
  min-height: 4px;
  background: color-mix(in srgb, var(--accent) 28%, var(--surface-4));
  border-radius: var(--radius-sm) var(--radius-sm) var(--radius-xs) var(--radius-xs);
  transform-origin: bottom;
  animation: bar-grow var(--dur-hero) var(--ease-out-expo) backwards;
  transition: height var(--motion-panel) var(--ease-out-expo), background var(--motion-fast) var(--motion-ease);
}
.month-bar-item:hover .month-bar-fill {
  background: color-mix(in srgb, var(--accent) 64%, var(--surface-4));
}
.month-bar-item.active .month-bar-fill {
  background: var(--accent);
}
.month-key {
  font-size: var(--text-xs);
  white-space: nowrap;
}
@keyframes bar-grow {
  from {
    transform: scaleY(.08);
    opacity: .5;
  }
  to {
    transform: scaleY(1);
    opacity: 1;
  }
}
.category-body {
  display: flex;
  align-items: center;
  gap: var(--space-5);
}
.donut {
  width: 168px;
  height: 168px;
  flex: 0 0 168px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  box-shadow: var(--shadow-xs);
  transition: transform var(--motion-control) var(--motion-ease-spring);
}
.donut-hole {
  width: 118px;
  height: 118px;
  border-radius: 50%;
  background: var(--surface);
  display: grid;
  place-items: center;
  padding: var(--space-2);
  text-align: center;
  box-sizing: border-box;
}
.donut-summary,
.donut-focus {
  display: grid;
  gap: 2px;
  justify-items: center;
  min-width: 0;
  max-width: 100%;
}
.donut-summary strong {
  font-size: var(--text-27);
  line-height: 1.1;
  color: var(--ink);
}
.donut-summary small,
.donut-focus small {
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.donut-focus-name {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  max-width: 100%;
  font-size: var(--text-xs);
  font-weight: 600;
  color: var(--ink-2);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.donut-focus-name i {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex: none;
}
.donut-focus-val {
  font-size: var(--text-sm);
  font-weight: 700;
  color: var(--ink);
  overflow-wrap: anywhere;
}
.fd-center-enter-active,
.fd-center-leave-active {
  transition: opacity var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease);
}
.fd-center-enter-from,
.fd-center-leave-to {
  opacity: 0;
  transform: scale(.94);
}
.category-list {
  flex: 1;
  min-width: 0;
  max-height: 252px;
  overflow-y: auto;
  display: grid;
  gap: 2px;
}
.category-row {
  width: 100%;
  display: grid;
  grid-template-columns: minmax(64px, 1fr) auto;
  gap: 4px var(--space-3);
  padding: var(--space-2) var(--space-3);
  border: 1px solid transparent;
  border-radius: var(--radius-sm);
  background: transparent;
  text-align: left;
  color: var(--ink);
  cursor: pointer;
  transition: opacity var(--motion-fast) var(--motion-ease), background var(--motion-fast) var(--motion-ease), border-color var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease-spring);
}
.category-list.dimming .category-row:not(.focused) {
  opacity: .56;
}
.category-row:hover,
.category-row.focused {
  background: var(--surface-2);
  border-color: var(--line);
}
.category-row:active:not(:disabled) {
  transform: scale(.985);
}
.category-name {
  font-size: var(--text-xs);
  font-weight: 550;
  display: flex;
  gap: 7px;
  align-items: center;
  min-width: 0;
}
.category-name i {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex: none;
}
.category-row strong {
  font-size: var(--text-xs);
  font-weight: 650;
}
.category-row small {
  font-size: var(--text-xs);
  color: var(--ink-3);
  text-align: right;
  white-space: nowrap;
}
.category-track {
  height: 5px;
  background: var(--surface-3);
  align-self: center;
  border-radius: var(--radius-pill);
  overflow: hidden;
}
.category-track span {
  display: block;
  height: 100%;
  border-radius: var(--radius-pill);
  transition: width var(--motion-panel) var(--ease-out-expo), transform var(--motion-fast) var(--motion-ease);
}
.category-row.focused .category-track span {
  transform: scaleY(1.25);
}
.day-head-right {
  display: flex;
  align-items: center;
  gap: var(--space-4);
  flex-wrap: wrap;
}
.intensity-legend {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.intensity-legend .swatch {
  width: 12px;
  height: 12px;
  border-radius: var(--radius-xs);
  border: 1px solid var(--line);
}
.swatch.s1 {
  background: color-mix(in srgb, var(--accent) 8%, var(--surface));
}
.swatch.s2 {
  background: color-mix(in srgb, var(--accent) 16%, var(--surface));
}
.swatch.s3 {
  background: color-mix(in srgb, var(--accent) 24%, var(--surface));
}
.swatch.s4 {
  background: color-mix(in srgb, var(--accent) 34%, var(--surface));
}
.month-nav {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  padding: 3px;
  border: 1px solid var(--line);
  border-radius: var(--radius-pill);
  background: var(--surface-2);
  font-size: var(--text-sm);
}
.month-nav strong {
  min-width: 108px;
  text-align: center;
  font-size: var(--text-sm);
  color: var(--ink);
}
.month-nav button {
  width: 30px;
  height: 30px;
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
.month-nav button:hover {
  background: var(--accent-soft);
  color: var(--accent-ink);
}
.month-nav button:active {
  transform: scale(.92);
}
.day-grid {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
  gap: var(--space-2);
}
.weekday {
  padding: 0 0 var(--space-1);
  text-align: center;
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 600;
}
.day-cell {
  min-height: 74px;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  justify-content: space-between;
  text-align: left;
  gap: 4px;
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface-2);
  color: var(--ink-3);
  cursor: pointer;
  min-width: 0;
  transition: transform var(--motion-control) var(--motion-ease-spring), border-color var(--motion-fast) var(--motion-ease), background var(--motion-fast) var(--motion-ease), box-shadow var(--motion-control) var(--motion-ease);
}
.day-cell:hover {
  transform: translateY(-2px);
  border-color: var(--accent);
  box-shadow: var(--shadow-sm);
  color: var(--ink);
}
.day-cell:active {
  transform: scale(.97);
}
.day-cell.isToday {
  box-shadow: var(--shadow-action-ring);
}
.day-cell.hasData {
  background: color-mix(in srgb, var(--accent) calc(var(--intensity) * 24% + 5%), var(--surface));
  border-color: color-mix(in srgb, var(--accent) calc(var(--intensity) * 42% + 12%), var(--line));
  color: var(--ink);
}
.day-num {
  font-size: var(--text-xs);
  font-weight: 600;
}
.day-amt {
  font-size: var(--text-xs);
  font-weight: 650;
  color: var(--ink);
  overflow-wrap: anywhere;
}
.cal-next-enter-active,
.cal-next-leave-active,
.cal-prev-enter-active,
.cal-prev-leave-active {
  transition: opacity var(--motion-control) var(--motion-ease), transform var(--motion-control) var(--motion-ease);
}
.cal-next-enter-from {
  opacity: 0;
  transform: translateX(14px);
}
.cal-next-leave-to {
  opacity: 0;
  transform: translateX(-14px);
}
.cal-prev-enter-from {
  opacity: 0;
  transform: translateX(-14px);
}
.cal-prev-leave-to {
  opacity: 0;
  transform: translateX(14px);
}
.calendar-note {
  margin: 0;
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.analysis-method {
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  padding: var(--space-3) var(--space-4);
  background: var(--surface);
  font-size: var(--text-xs);
  color: var(--ink-2);
}
.analysis-method summary {
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: space-between;
  color: var(--ink-2);
  font-weight: 650;
  list-style: none;
}
.analysis-method summary::-webkit-details-marker {
  display: none;
}
.analysis-method summary::after {
  content: '▾';
  color: var(--ink-3);
  transition: transform var(--motion-control) var(--motion-ease);
}
.analysis-method[open] summary::after {
  transform: rotate(180deg);
}
.method-body {
  margin-top: var(--space-3);
  padding-top: var(--space-3);
  border-top: 1px solid var(--line-soft);
}
.analysis-method p {
  margin: 0 0 var(--space-2);
  line-height: 1.7;
}
.analysis-method ul {
  list-style: none;
  padding: 0;
  margin: var(--space-2) 0;
}
.analysis-method li {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  padding: var(--space-2) 0;
  border-bottom: 1px solid var(--line-soft);
}
.analysis-method li:last-child {
  border-bottom: 0;
}
.analysis-method li strong {
  margin-left: auto;
  color: var(--ink);
}
.method-link {
  padding: 3px var(--space-2);
  border: 1px solid var(--line);
  border-radius: var(--radius-pill);
  background: var(--surface-2);
  color: var(--accent-ink);
  font-size: var(--text-xs);
  font-weight: 550;
  cursor: pointer;
  transition: background var(--motion-fast) var(--motion-ease), border-color var(--motion-fast) var(--motion-ease);
}
.method-link:hover {
  border-color: var(--accent-line);
  background: var(--accent-soft);
}
@media (max-width: 1020px) {
  .dashboard-metrics {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .chart-layout {
    grid-template-columns: 1fr;
  }
}
@media (max-width: 650px) {
  .finance-dashboard {
    padding: var(--space-4);
    border-radius: var(--radius-lg);
  }
  .metric-primary,
  .metric-card {
    padding: var(--space-4);
  }
  .metric-primary {
    grid-column: 1 / -1;
  }
  .category-body {
    flex-direction: column;
    align-items: stretch;
  }
  .donut {
    align-self: center;
    width: 148px;
    height: 148px;
    flex-basis: 148px;
  }
  .donut-hole {
    width: 102px;
    height: 102px;
  }
  .day-grid {
    gap: 4px;
  }
  .day-cell {
    min-height: 56px;
    padding: var(--space-1);
    border-radius: var(--radius-sm);
  }
  .chart-panel {
    padding: var(--space-4);
  }
  .intensity-legend {
    display: none;
  }
}
@media (prefers-reduced-motion: reduce) {
  .finance-dashboard *,
  .finance-dashboard *::before,
  .finance-dashboard *::after {
    animation: none !important;
    transition: none !important;
  }
}
</style>
