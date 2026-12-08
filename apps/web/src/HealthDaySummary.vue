<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import Icon from './Icon.vue'
import { healthGet, duration, metric, type HealthDay } from './health'
import { hasHealthObservation } from './health-workspace'

const props = defineProps<{ date: string }>()
const emit = defineEmits<{ open: [date: string] }>()
const data = ref<HealthDay | null>(null)
const error = ref(false)
let generation = 0

const facts = computed(() => {
  const day = data.value
  if (!day) return []
  const rows: { label: string; value: string }[] = []
  if (day.sleep.total_asleep_minutes != null) rows.push({ label: '睡眠', value: duration(day.sleep.total_asleep_minutes) })
  if (day.activity?.steps != null) rows.push({ label: '步数', value: metric(day.activity.steps, '步') })
  if (day.heart_rate.avg_bpm != null) rows.push({ label: '平均心率', value: metric(day.heart_rate.avg_bpm, '次/分') })
  if (day.spo2?.avg_pct != null) rows.push({ label: '血氧', value: metric(day.spo2.avg_pct, '%') })
  if (day.stress?.avg_score != null) rows.push({ label: '压力', value: metric(day.stress.avg_score, '分') })
  if ((day.workouts?.session_count ?? 0) > 0) rows.push({ label: '运动', value: `${day.workouts!.session_count} 次 · ${duration(day.workouts!.total_duration_minutes)}` })
  return rows
})

watch(() => props.date, async date => {
  const n = ++generation
  data.value = null; error.value = false
  try {
    const result = await healthGet<HealthDay>('/day?date=' + encodeURIComponent(date))
    if (n === generation) data.value = result
  } catch {
    if (n === generation) error.value = true
  }
}, { immediate: true })
</script>

<template>
  <section class="health-glance" aria-label="当天健康摘要">
    <div class="health-title">
      <div class="health-label">
        <span class="health-icon"><Icon name="heart" :size="15" /></span>
        <strong>健康体征</strong>
        <small v-if="data && hasHealthObservation(data) && data.coverage.state === 'partial'" class="health-tag">同步不完整</small>
        <small v-else-if="data && hasHealthObservation(data) && data.coverage.state === 'stale'" class="health-tag">非最新</small>
      </div>
      <button type="button" class="health-open" @click="emit('open', date)">查看健康 <Icon name="chevron" :size="13" /></button>
    </div>

    <p v-if="error" class="health-state">健康摘要读取失败，可打开健康页面重试。</p>
    <p v-else-if="!data" class="health-state">正在读取健康摘要…</p>
    <p v-else-if="!hasHealthObservation(data)" class="health-state">这一天暂无已同步健康数据。</p>
    <ul v-else-if="facts.length" class="health-facts">
      <li v-for="fact in facts" :key="fact.label">
        <span>{{ fact.label }}</span>
        <strong>{{ fact.value }}</strong>
      </li>
    </ul>
    <p v-else class="health-state">已有设备记录，暂无可显示的日汇总。</p>
  </section>
</template>

<style scoped>
.health-glance {
  padding: var(--space-4) var(--space-5);
  margin-bottom: var(--space-5);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-xl);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
}
.health-title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
}
.health-label {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
}
.health-icon {
  display: grid;
  place-items: center;
  width: 28px;
  height: 28px;
  border-radius: var(--radius-sm);
  background: var(--signal-soft);
  color: var(--signal-ink);
}
.health-label strong { color: var(--ink); font-size: var(--text-sm); font-weight: 650; }
.health-tag {
  padding: 2px 8px;
  border-radius: var(--radius-pill);
  background: var(--warning-bg);
  color: var(--warning);
  font-size: var(--text-xs);
}
.health-open {
  gap: 3px;
  padding: 4px var(--space-2);
  border: 0;
  border-radius: var(--radius-pill);
  background: transparent;
  color: var(--accent-ink);
  font-size: var(--text-xs);
  font-weight: 620;
}
.health-open:hover { background: var(--accent-soft); }
.health-state { margin: var(--space-3) 0 0; color: var(--ink-3); font-size: var(--text-sm); }

.health-facts {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
  padding: 0;
  margin: var(--space-3) 0 0;
  list-style: none;
}
.health-facts li {
  display: inline-flex;
  align-items: baseline;
  gap: var(--space-2);
  padding: 6px var(--space-3);
  border-radius: var(--radius-pill);
  background: var(--bg);
  border: 1px solid var(--line-soft);
  font-size: var(--text-sm);
}
.health-facts span { color: var(--ink-3); font-size: var(--text-xs); }
.health-facts strong { color: var(--ink); font-weight: 650; font-variant-numeric: tabular-nums; }
</style>
