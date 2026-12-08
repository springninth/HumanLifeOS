<script setup lang="ts">
import { computed, ref, watch } from 'vue'

const props = withDefaults(defineProps<{ date: string; from?: string; to?: string; recordDate: string; range?: boolean; clearable?: boolean }>(), { clearable: true })
const emit = defineEmits<{ change: [value: { date: string; from: string; to: string }] }>()
const today = () => new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date())
const month = ref((props.from || props.date || props.recordDate || today()).slice(0, 7))
const monthPickerOpen = ref(false)
const yearEntry = ref(month.value.slice(0, 4))
function utcDate(year: number, monthIndex: number, day: number) { const value = new Date(0); value.setUTCFullYear(year, monthIndex, day); return value }
watch(() => [props.from, props.date], ([from, date]) => { const value = from || date; if (value) month.value = value.slice(0, 7) })
watch(month, value => { yearEntry.value = value.slice(0, 4) })
const days = computed(() => {
  const [year, number] = month.value.split('-').map(Number)
  const first = utcDate(year, number - 1, 1).getUTCDay()
  const count = utcDate(year, number, 0).getUTCDate()
  return [...Array<null>(first).fill(null), ...Array.from({ length: count }, (_, index) => `${month.value}-${String(index + 1).padStart(2, '0')}`)]
})
const monthLabel = computed(() => { const [year, number] = month.value.split('-'); return `${year} 年 ${Number(number)} 月` })
function moveMonth(delta: number) { const [year, number] = month.value.split('-').map(Number); const next = utcDate(year, number - 1 + delta, 1); if (next.getUTCFullYear() < 1 || next.getUTCFullYear() > 9999) return; month.value = `${String(next.getUTCFullYear()).padStart(4, '0')}-${String(next.getUTCMonth() + 1).padStart(2, '0')}` }
function toggleMonthPicker() { yearEntry.value = month.value.slice(0, 4); monthPickerOpen.value = !monthPickerOpen.value }
function validYear() { const value = Number(yearEntry.value); return Number.isInteger(value) && value >= 1 && value <= 9999 ? value : null }
function applyYear() { const year = validYear(); if (year == null) { yearEntry.value = month.value.slice(0, 4); return } month.value = `${String(year).padStart(4, '0')}-${month.value.slice(5)}` }
function selectMonth(number: number) { const year = validYear(); if (year == null) { yearEntry.value = month.value.slice(0, 4); return } month.value = `${String(year).padStart(4, '0')}-${String(number).padStart(2, '0')}`; monthPickerOpen.value = false }
function choose(day: string) {
  if (!props.range) { emit('change', { date: day, from: '', to: '' }); return }
  if (!props.from || props.to || day < props.from) emit('change', { date: '', from: day, to: '' })
  else emit('change', { date: '', from: props.from, to: day })
}
function shortcut(day: string, wholeMonth = false) {
  month.value = day.slice(0, 7)
  if (props.range) emit('change', wholeMonth ? { date: '', from: `${month.value}-01`, to: `${month.value}-${String(utcDate(Number(month.value.slice(0, 4)), Number(month.value.slice(5)), 0).getUTCDate()).padStart(2, '0')}` } : { date: '', from: day, to: day })
  else if (!wholeMonth) emit('change', { date: day, from: '', to: '' })
}
</script>

<template>
  <div class="calendar" aria-label="日期月历">
    <div class="quick"><button type="button" @click="shortcut(today())">今天</button><button type="button" @click="shortcut(recordDate)">记录当天</button><button type="button" @click="shortcut(range?`${month}-01`:`${today().slice(0,7)}-01`, true)">{{ range?'当月':'查看本月' }}</button><button v-if="clearable" type="button" @click="emit('change',{date:'',from:'',to:''})">不限日期</button></div>
    <div class="month"><button type="button" aria-label="上个月" @click="moveMonth(-1)">‹</button><button type="button" class="month-title" :aria-expanded="monthPickerOpen" aria-controls="material-month-picker" @click="toggleMonthPicker">{{ monthLabel }} ▾</button><button type="button" aria-label="下个月" @click="moveMonth(1)">›</button></div>
    <div v-if="monthPickerOpen" id="material-month-picker" class="month-picker"><label>年份<input v-model="yearEntry" type="number" min="1" max="9999" inputmode="numeric" @change="applyYear" @keydown.enter="applyYear" /></label><div class="month-grid" aria-label="选择月份"><button v-for="number in 12" :key="number" type="button" :aria-label="`${yearEntry}年${number}月`" :aria-pressed="month===`${String(Number(yearEntry)).padStart(4,'0')}-${String(number).padStart(2,'0')}`" :class="{active:month===`${String(Number(yearEntry)).padStart(4,'0')}-${String(number).padStart(2,'0')}`}" @click="selectMonth(number)">{{ number }} 月</button></div></div>
    <div class="days"><span v-for="label in ['日','一','二','三','四','五','六']" :key="label" class="weekday">{{ label }}</span><template v-for="(day, index) in days" :key="day || `blank-${index}`"><span v-if="!day"></span><button v-else type="button" :aria-label="day" :aria-pressed="range ? !!from && day >= from && day <= (to || from) : date === day" :class="{active:range ? !!from && day >= from && day <= (to || from) : date === day}" @click="choose(day)">{{ Number(day.slice(-2)) }}</button></template></div>
    <p v-if="range" class="hint">{{ from ? to ? `${from} 至 ${to}` : `起点 ${from}，再选终点` : '选择起点和终点' }}</p>
  </div>
</template>

<style scoped>
.calendar{display:grid;gap:var(--space-2);padding:var(--space-2);border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface)}.quick{display:flex;flex-wrap:wrap;gap:var(--space-1)}button{min-height:28px;border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface);color:var(--ink-2);font:inherit;font-size:var(--text-xs);cursor:pointer}.quick button{padding:2px 6px}.month{display:flex;align-items:center;justify-content:space-between}.month>button:first-child,.month>button:last-child{width:30px;font-size:var(--text-lg)}.month-title{flex:1;margin-inline:var(--space-2);font-size:var(--text-sm);font-weight:600}.month-picker{display:grid;gap:var(--space-2);padding:var(--space-2);border:1px solid var(--line-soft);border-radius:var(--radius-sm);background:var(--surface-2)}.month-picker label{display:flex;align-items:center;gap:var(--space-2);font-size:var(--text-xs);color:var(--ink-3)}.month-picker input{width:90px;min-height:30px;padding:4px 6px;border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface);color:var(--ink);font:inherit;font-size:var(--text-sm)}.month-grid{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:var(--space-1)}.month-grid button.active,.days button.active{border-color:var(--accent);background:var(--accent-soft);color:var(--accent)}.days{display:grid;grid-template-columns:repeat(7,minmax(0,1fr));gap:2px;text-align:center}.weekday{font-size:var(--text-xs);color:var(--ink-3)}.days button{padding:0}.hint{margin:0;color:var(--ink-3);font-size:var(--text-xs)}button:focus-visible,input:focus-visible{outline:2px solid var(--accent);outline-offset:2px}
</style>
