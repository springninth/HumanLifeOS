<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { ApiError, mutate } from './api'
import { groupDayExperienceLinks, type DayExperienceLink } from './dayExperienceLinks'

const props = withDefaults(defineProps<{
  items: readonly unknown[]
  date: string
  loading?: boolean
  error?: string
}>(), { loading: false, error: '' })
const emit = defineEmits<{ changed: []; event: [id: string]; finance: [date: string, id: string] }>()

const groups = computed(() => groupDayExperienceLinks(props.items, props.date))
const confirmId = ref('')
const busyId = ref('')
const actionError = ref('')
const notice = ref('')
const completed = ref(new Set<string>())
let mutationToken = 0

const kindNames: Record<string, string> = { expense: '支出', income: '收入', transfer: '转账', refund: '退款' }
const statusNames: Record<string, string> = { occurred: '已发生', planned: '计划中', changed: '有变更', cancelled: '已取消', unknown: '待核实' }
const kindName = (kind: string | null) => kind ? kindNames[kind] || '其他' : '类型暂不可读'
const statusName = (status: string | null) => status ? statusNames[status] || status : '状态暂不可读'
const money = (value: number | null) => value === null ? '金额暂不可读' : `¥${value.toFixed(2)}`

function current(link: DayExperienceLink): boolean {
  return groups.value.some(group => group.links.some(item => item.id === link.id && item.revision === link.revision))
}

watch(() => props.items, () => {
  confirmId.value = ''; actionError.value = ''; notice.value = ''; completed.value = new Set()
})
watch(() => props.date, () => {
  mutationToken++; busyId.value = ''; confirmId.value = ''; actionError.value = ''; notice.value = ''; completed.value = new Set()
})
onUnmounted(() => { mutationToken++ })

async function unlink(link: DayExperienceLink) {
  if (props.loading || props.error || busyId.value || confirmId.value !== link.id || !current(link) || completed.value.has(link.id)) return
  const startedDate = props.date, token = ++mutationToken
  busyId.value = link.id; actionError.value = ''; notice.value = ''
  try {
    await mutate('/record-links/' + encodeURIComponent(link.id), 'DELETE', {}, link.revision)
    if (props.date !== startedDate || token !== mutationToken) return
    completed.value = new Set([...completed.value, link.id])
    confirmId.value = ''
    notice.value = '关联已解除。事项和账目仍保留，金额没有改变。'
    emit('changed')
  } catch (error) {
    if (props.date !== startedDate || token !== mutationToken) return
    actionError.value = error instanceof ApiError && error.status === 412
      ? '这条关联已有变化。请刷新这一天并核对后再解除。'
      : '解除关联未完成：' + (error as Error).message
  } finally {
    if (token === mutationToken) busyId.value = ''
  }
}
</script>

<template>
  <section class="day-experience-links" aria-label="同一经历关联">
    <div class="heading">
      <h2>同一经历</h2>
      <p>事项与手填流水的关联视图，不改变账目金额。</p>
    </div>
    <p v-if="loading" class="state" role="status">正在读取关联…</p>
    <p v-if="error" class="error" role="alert">当天关联暂不可读：{{ error }}</p>
    <p v-else-if="!loading && !groups.length" class="state">这一天还没有关联的事项和手填流水。</p>

    <div v-for="group in groups" :key="group.eventId" class="event-group">
      <div class="event-heading">
        <div class="event-info">
          <strong>{{ group.eventTitle }}</strong>
          <span>{{ group.eventDate }} · {{ statusName(group.eventStatus) }}<template v-if="!group.eventAvailable"> · 事项已移除</template></span>
        </div>
        <button v-if="group.eventAvailable" type="button" :disabled="!!busyId || loading || !!error" @click="emit('event', group.eventId)">打开事项</button>
      </div>
      <ul class="finance-list">
        <li v-for="link in group.links" :key="link.id">
          <div class="finance-info">
            <strong>{{ link.financeTitle }}</strong>
            <span>{{ link.financeDate }}<template v-if="link.financeAvailable"> · {{ kindName(link.financeKind) }} · {{ money(link.financeAmount) }}</template><template v-else> · 账目已移除，金额不再有效</template></span>
          </div>
          <div class="actions">
            <button v-if="link.financeAvailable" type="button" :disabled="!!busyId || loading || !!error" @click="emit('finance', link.financeDate, link.financeId)">打开账目</button>
            <button type="button" :disabled="!!busyId || loading || !!error || completed.has(link.id)" :aria-expanded="confirmId === link.id" @click="confirmId = confirmId === link.id ? '' : link.id">解除关联</button>
          </div>
          <div v-if="confirmId === link.id" class="confirm">
            <p>解除这条关联？事项和账目仍保留，金额不会改变。</p>
            <button type="button" :disabled="!!busyId || loading || !!error" @click="unlink(link)">确认解除</button>
            <button type="button" :disabled="!!busyId || loading || !!error" @click="confirmId = ''">取消</button>
          </div>
        </li>
      </ul>
    </div>
    <p v-if="notice" class="state" role="status">{{ notice }}</p>
    <p v-if="actionError" class="error" role="alert">{{ actionError }} <button type="button" :disabled="!!busyId" @click="emit('changed')">刷新这一天</button></p>
  </section>
</template>

<style scoped>
.day-experience-links {
  margin-top: var(--space-5);
  padding: var(--space-5) var(--space-6);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-xl);
  background: var(--surface);
  color: var(--ink);
  min-width: 0;
}
.heading { display: flex; align-items: baseline; justify-content: space-between; gap: var(--space-3); flex-wrap: wrap; }
.heading h2 { margin: 0; font-size: var(--text-lg); font-weight: 700; color: var(--ink); }
.heading p, .state, .error { margin: var(--space-2) 0 0; font-size: var(--text-sm); line-height: 1.6; color: var(--ink-3); }
.error { color: var(--danger); }

.event-group {
  margin-top: var(--space-4);
  padding-top: var(--space-4);
  border-top: 1px solid var(--line-soft);
}
.event-heading, .finance-list li { display: flex; justify-content: space-between; align-items: flex-start; gap: var(--space-4); }
.event-info, .finance-info { display: grid; gap: 3px; min-width: 0; }
.event-info strong, .finance-info strong { font-size: var(--text-md); color: var(--ink); overflow-wrap: anywhere; }
.event-info span, .finance-info span { font-size: var(--text-xs); color: var(--ink-3); }

.finance-list {
  list-style: none;
  margin: var(--space-3) 0 0 var(--space-3);
  padding: 0 0 0 var(--space-4);
  border-left: 2px solid var(--accent-line);
}
.finance-list li { padding: var(--space-2) 0; flex-wrap: wrap; }
.actions { display: flex; gap: 6px; flex-wrap: wrap; }

.day-experience-links button {
  height: 30px;
  padding: 0 var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-pill);
  background: var(--bg);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 600;
  white-space: nowrap;
}
.day-experience-links button:hover:not(:disabled) {
  border-color: var(--accent-line);
  background: var(--accent-soft);
  color: var(--accent-ink);
}
.confirm {
  flex-basis: 100%;
  margin-top: var(--space-2);
  padding: var(--space-3);
  border-radius: var(--radius-md);
  background: var(--warning-bg);
  border: 1px solid var(--warning-line);
}
.confirm p { margin: 0 0 var(--space-2); font-size: var(--text-xs); color: var(--warning); }
.confirm button + button { margin-left: 6px; }

@media (max-width: 600px) {
  .day-experience-links { padding: var(--space-4); border-radius: var(--radius-lg); }
  .event-heading, .finance-list li { display: block; }
  .event-heading > button, .actions { margin-top: var(--space-2); }
}
</style>
