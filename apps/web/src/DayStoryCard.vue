<script setup lang="ts">
import { computed, ref } from 'vue'
import Icon from './Icon.vue'
import { cleanTechnicalPreview, evidenceDisplay } from './evidence-display'

type Evidence = { date: string; source_type: string; id: string; title?: string; text?: string; body?: string; label?: string; reference?: string; revision?: number; status?: string }
type DayRail = {
  record_count: number
  counts: Record<string, number>
  summary: { text: string } | null
  cover: { url: string } | null
  health: { sleep_minutes: number | null; steps: number | null; coverage: string }
  computer: { total_seconds: number | null; available: boolean }
}

const props = defineProps<{ date: string; info: DayRail | null; items: Evidence[]; compact: boolean; hideDateHeading?: boolean }>()
const emit = defineEmits<{ detail: [date: string]; read: [item: Evidence]; compose: [date: string]; health: [date: string]; finance: [date: string] }>()

const coverDialog = ref<HTMLDialogElement | null>(null)
function openCover() { if (props.info?.cover?.url) coverDialog.value?.showModal() }
function closeCover() { coverDialog.value?.close() }

const dayLabel = computed(() => new Date(props.date + 'T12:00:00').toLocaleDateString('zh-CN', { month: 'long', day: 'numeric', weekday: 'long' }))
const hasHealth = computed(() => props.info?.health.sleep_minutes != null || props.info?.health.steps != null)
const hasFinance = computed(() => Boolean((props.info?.counts.finance_manual_records || 0) + (props.info?.counts.finance_groups || 0)))

const categories = computed(() => {
  const c = props.info?.counts || {}
  const all: [string, number][] = [
    ['文字', (c.source_diaries || 0) + (c.manual_journals || 0) + (c.captures || 0)],
    ['事项', c.daily_events || 0],
    ['任务', (c.planned_tasks || 0) + (c.completed_tasks || 0)],
    ['物品', c.collections || 0],
    ['账单', (c.finance_manual_records || 0) + (c.finance_groups || 0)],
  ]
  return all.filter(([, n]) => n > 0).map(([label, count]) => ({ label, count }))
})

const summary = computed(() => {
  const raw = cleanTechnicalPreview(props.info?.summary?.text || '')
  return raw ? evidenceDisplay(null, raw, '').plain.replace(/\s+/g, ' ').trim().slice(0, 210) : ''
})

const metrics = computed(() => {
  const h = props.info?.health, pc = props.info?.computer
  const result: { icon: string; label: string; value: string; tone: string }[] = []
  function duration(seconds: number) {
    const hrs = Math.floor(seconds / 3600), mins = Math.round((seconds % 3600) / 60)
    return hrs ? hrs + 'h ' + (mins ? mins + 'm' : '') : mins + 'm'
  }
  if (h?.sleep_minutes != null) result.push({ icon: 'moon', label: '睡眠', value: duration(h.sleep_minutes * 60), tone: 'health' })
  if (h?.steps != null) result.push({ icon: 'activity', label: '步数', value: h.steps.toLocaleString('zh-CN'), tone: 'health' })
  if (pc?.available && pc.total_seconds != null) result.push({ icon: 'monitor', label: '电脑前台', value: duration(pc.total_seconds), tone: 'pc' })
  return result
})

const kinds: Record<string, string> = {
  source: '日记原文', journal: '日记', capture: '随手记', daily_event: '事项',
  record_link: '经历关联', planned_task: '计划任务', task: '任务', collection: '藏品与足迹',
  finance_manual_record: '手填流水', finance_observation: '账单线索', finance: '账单线索',
}
function toneFor(type: string) {
  if (type === 'source' || type === 'journal' || type === 'capture') return 'prose'
  if (type === 'daily_event') return 'event'
  if (type.startsWith('finance')) return 'money'
  return 'neutral'
}
function projection(item: Evidence) {
  return evidenceDisplay(null, cleanTechnicalPreview(item.body || item.text || ''), kinds[item.source_type] || '生活记录')
}
function entryTitle(item: Evidence) {
  if (item.source_type === 'source') return '当天的日记原文'
  if (item.source_type === 'journal') return '这一天写的日记'
  const explicit = cleanTechnicalPreview(item.title || '')
  return explicit && !['随手记', 'direct', 'imported'].includes(explicit)
    ? evidenceDisplay(null, explicit, kinds[item.source_type] || '生活记录').title
    : projection(item).title
}
function excerpt(item: Evidence) {
  const p = projection(item)
  return p.preview || (p.title !== entryTitle(item) ? p.title : '')
}
</script>

<template>
  <section class="story" :class="{ compact }" :aria-label="dayLabel + '的生活概览'">
    <header class="story-head" :class="{ 'no-title': hideDateHeading }">
      <div class="story-date-block">
        <h3 v-if="!hideDateHeading">{{ dayLabel }}</h3>
        <div v-if="categories.length" class="category-chips">
          <span v-for="c in categories" :key="c.label">{{ c.label }} <b>{{ c.count }}</b></span>
        </div>
      </div>
      <button class="open-day" type="button" @click="emit('detail', date)">
        <span>打开这一天</span>
        <Icon name="arrow" :size="15" />
      </button>
    </header>

    <!-- Open Typographic Vital Signs Strip -->
    <div v-if="metrics.length" class="vital-strip" aria-label="当天节律指标">
      <div v-for="m in metrics" :key="m.label" class="vital-item" :class="m.tone">
        <span class="vital-icon"><Icon :name="m.icon" :size="15" /></span>
        <div class="vital-copy">
          <span>{{ m.label }}</span>
          <strong>{{ m.value }}</strong>
        </div>
      </div>
    </div>

    <!-- Cover Photo & Editorial Quote Lead -->
    <div v-if="info?.cover?.url || summary" class="feature" :class="{ 'has-cover': !!info?.cover?.url, 'cover-only': !!info?.cover?.url && !summary }">
      <button v-if="info?.cover?.url" class="cover-trigger" type="button" :aria-label="`查看${date}的封面图片大图`" @click="openCover">
        <img :src="info.cover.url" alt="" loading="lazy" />
        <span class="cover-hint"><Icon name="search" :size="14" /> 查看大图</span>
      </button>
      <div v-if="summary" class="summary">
        <p>{{ summary }}</p>
      </div>
    </div>

    <!-- Moments Gallery -->
    <div v-if="items.length" class="moments">
      <div class="moments-grid">
        <button
          v-for="(item, index) in items"
          :key="item.source_type + ':' + item.id + ':' + index"
          type="button"
          class="moment"
          @click="emit('read', item)"
        >
          <span class="kind" :class="toneFor(item.source_type)">{{ kinds[item.source_type] || '生活记录' }}</span>
          <strong>{{ entryTitle(item) }}</strong>
          <span v-if="excerpt(item)" class="excerpt">{{ excerpt(item) }}</span>
          <span class="read-more">
            {{ item.source_type === 'source' || item.source_type === 'journal' || item.source_type === 'capture' ? '阅读原文' : '查看详情' }}
            <Icon name="chevron" :size="14" />
          </span>
        </button>
      </div>
    </div>

    <div v-else-if="!summary && !metrics.length && !info?.cover?.url" class="story-empty">
      <span>这一天还没有留下的记录</span>
      <button type="button" class="text-button" @click="emit('compose', date)">补记一条 →</button>
    </div>

    <nav v-if="compact || hasHealth || hasFinance" class="day-actions" aria-label="这一天的相关入口">
      <button v-if="compact" class="action-write" type="button" @click="emit('compose', date)">
        <Icon name="edit" :size="14" /> 写这一天
      </button>
      <button v-if="hasHealth" type="button" @click="emit('health', date)">
        <Icon name="heart" :size="14" /> 健康详情
      </button>
      <button v-if="hasFinance" type="button" @click="emit('finance', date)">
        <Icon name="wallet" :size="14" /> 当天账单
      </button>
    </nav>

    <dialog ref="coverDialog" class="cover-lightbox" :aria-label="`${dayLabel}的封面图片`" @click.self="closeCover">
      <div class="lightbox-head">
        <strong>{{ dayLabel }}</strong>
        <button type="button" @click="closeCover">关闭</button>
      </div>
      <img v-if="info?.cover?.url" :src="info.cover.url" :alt="`${dayLabel}的生活封面`" />
    </dialog>
  </section>
</template>

<style scoped>
.story {
  padding: var(--space-6) 0;
  min-width: 0;
}
.story + .story {
  border-top: 1px solid var(--line-soft);
}

.story-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-4);
  flex-wrap: wrap;
}
.story-head.no-title { align-items: center; }
.story-date-block { display: grid; gap: var(--space-2); min-width: 0; }
.story-head h3 {
  margin: 0;
  color: var(--ink);
  font-size: var(--text-story-heading);
  font-weight: 700;
  letter-spacing: -.035em;
}

.category-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.category-chips span {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 9px;
  border-radius: var(--radius-pill);
  background: var(--bg);
  border: 1px solid var(--line-soft);
  color: var(--ink-3);
  font-size: var(--text-xs);
}
.category-chips b { color: var(--ink); font-weight: 650; font-variant-numeric: tabular-nums; }

.open-day {
  height: 36px;
  padding: 0 var(--space-4);
  border: 1px solid var(--accent-line);
  border-radius: var(--radius-pill);
  background: var(--accent-soft);
  color: var(--accent-ink);
  font-size: var(--text-sm);
  font-weight: 620;
}
.open-day:hover {
  background: var(--accent);
  border-color: var(--accent);
  color: var(--on-accent);
}
.open-day svg { transition: transform var(--dur-fast) var(--ease); }
.open-day:hover svg { transform: translateX(3px); }

/* ── Vital Signs Strip (Open Typographic Layout) ─────────── */
.vital-strip {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-5);
  margin-top: var(--space-5);
  padding: var(--space-3) var(--space-4);
  border-radius: var(--radius-md);
  background: var(--bg);
  border: 1px solid var(--line-soft);
}
.vital-item {
  display: inline-flex;
  align-items: center;
  gap: var(--space-3);
}
.vital-icon {
  display: grid;
  place-items: center;
  width: 32px;
  height: 32px;
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--signal-ink);
  border: 1px solid var(--line-soft);
}
.vital-item.pc .vital-icon { color: var(--accent-ink); }
.vital-copy { display: grid; gap: 1px; }
.vital-copy span { color: var(--ink-4); font-size: var(--text-xs); }
.vital-copy strong { color: var(--ink); font-size: var(--text-md); font-weight: 700; font-variant-numeric: tabular-nums; }

/* ── Feature Cover / Editorial Quote ─────────────────────── */
.feature {
  display: grid;
  gap: var(--space-5);
  margin-top: var(--space-5);
  overflow: hidden;
  border-radius: var(--radius-lg);
  background: var(--bg);
  border: 1px solid var(--line-soft);
}
.feature.has-cover { grid-template-columns: minmax(160px, .9fr) minmax(0, 1.35fr); }
.feature:not(.has-cover) {
  padding: var(--space-5) var(--space-6);
  border-left: 3px solid var(--accent);
}
.summary { align-self: center; min-width: 0; }
.feature.has-cover .summary { padding: var(--space-5) var(--space-6) var(--space-5) 0; }
.summary p {
  margin: 0;
  color: var(--ink);
  font-size: var(--text-read);
  line-height: var(--leading-read);
  overflow-wrap: anywhere;
}

.cover-trigger {
  position: relative;
  display: block;
  width: 100%;
  min-height: 170px;
  padding: 0;
  overflow: hidden;
  border: 0;
  background: var(--brand-ink);
  cursor: zoom-in;
}
.cover-trigger img {
  display: block;
  width: 100%;
  height: 100%;
  min-height: 170px;
  max-height: 250px;
  object-fit: cover;
  transition: transform var(--dur-hero) var(--ease-out-expo);
}
.cover-trigger:hover img { transform: scale(1.03); }
.cover-hint {
  position: absolute;
  right: var(--space-3);
  bottom: var(--space-3);
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 5px 10px;
  border-radius: var(--radius-pill);
  background: color-mix(in srgb, var(--brand-ink-deep) 74%, transparent);
  color: var(--on-brand);
  backdrop-filter: blur(8px);
  font-size: var(--text-xs);
  font-weight: 600;
}
.feature.cover-only { grid-template-columns: 1fr; }
.feature.cover-only .cover-trigger img { max-height: 320px; }

/* ── Moments Gallery ─────────────────────────────────────── */
.moments { margin-top: var(--space-5); }
.moments-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-3);
}
.moment {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: var(--space-2);
  min-width: 0;
  min-height: 136px;
  padding: var(--space-4) var(--space-5);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-lg);
  background: var(--bg);
  text-align: left;
  transition: transform var(--dur-fast) var(--ease-out-expo), border-color var(--dur-fast) var(--ease), background-color var(--dur-fast) var(--ease), box-shadow var(--dur-fast) var(--ease);
}
.moment:hover {
  transform: translateY(-2px);
  border-color: var(--accent-line);
  background: var(--surface);
  box-shadow: var(--shadow-card-lift);
}

.kind {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 650;
}
.kind::before {
  content: '';
  width: 6px;
  height: 6px;
  border-radius: var(--radius-pill);
  background: var(--ink-4);
}
.kind.prose { color: var(--accent-ink); }
.kind.prose::before { background: var(--accent); }
.kind.event { color: var(--signal-ink); }
.kind.event::before { background: var(--signal-ink); }
.kind.money { color: var(--warning); }
.kind.money::before { background: var(--warning-solid); }

.moment strong {
  color: var(--ink);
  font-size: var(--text-md);
  font-weight: 650;
  line-height: 1.45;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.excerpt {
  color: var(--ink-3);
  font-size: var(--text-sm);
  line-height: 1.65;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  overflow-wrap: anywhere;
}
.read-more {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  margin-top: auto;
  padding-top: 4px;
  color: var(--accent-ink);
  font-size: var(--text-xs);
  font-weight: 600;
}
.moment:hover .read-more svg { transform: translateX(3px); }
.read-more svg { transition: transform var(--dur-fast) var(--ease); }

.story-empty {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  margin-top: var(--space-5);
  color: var(--ink-3);
  font-size: var(--text-sm);
}

.day-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
  margin-top: var(--space-5);
}
.day-actions button {
  height: 34px;
  padding: 0 var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-pill);
  background: var(--surface);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 600;
}
.day-actions button:hover {
  border-color: var(--accent-line);
  background: var(--accent-soft);
  color: var(--accent-ink);
}
.day-actions button.action-write {
  border-color: var(--brand-ink);
  background: var(--brand-ink);
  color: var(--on-brand);
}
.day-actions button.action-write:hover { background: var(--brand-ink-soft); color: var(--on-brand); }

.compact { padding: var(--space-5) 0; }
.compact .story-head h3 { font-size: var(--text-xl); }
.compact .moment { min-height: 112px; padding: var(--space-3) var(--space-4); }

/* ── Lightbox ────────────────────────────────────────────── */
.cover-lightbox {
  width: min(94vw, 1040px);
  max-height: 92dvh;
  padding: 0;
  overflow: auto;
  border: 1px solid color-mix(in srgb, var(--on-brand) 16%, transparent);
  border-radius: var(--radius-lg);
  background: var(--brand-ink-deep);
  color: var(--on-brand);
  box-shadow: var(--shadow-ink);
}
.cover-lightbox::backdrop {
  background: color-mix(in srgb, var(--brand-ink-deep) 82%, transparent);
  backdrop-filter: blur(10px);
}
.lightbox-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: var(--space-3) var(--space-5);
  border-bottom: 1px solid color-mix(in srgb, var(--on-brand) 14%, transparent);
}
.lightbox-head button {
  height: 34px;
  padding: 0 var(--space-3);
  border: 1px solid color-mix(in srgb, var(--on-brand) 24%, transparent);
  border-radius: var(--radius-pill);
  background: transparent;
  color: var(--on-brand);
  font-size: var(--text-xs);
}
.cover-lightbox > img {
  display: block;
  max-width: 100%;
  max-height: calc(92dvh - 80px);
  margin: 0 auto;
  object-fit: contain;
}

@media (max-width: 640px) {
  .feature.has-cover { grid-template-columns: 1fr; }
  .feature.has-cover .summary { padding: 0 var(--space-4) var(--space-4); }
  .moments-grid { grid-template-columns: 1fr; }
  .moment { min-height: 100px; }
}
@media (prefers-reduced-motion: reduce) {
  .moment:hover, .cover-trigger:hover img, .open-day:hover svg, .moment:hover .read-more svg { transform: none; }
}
</style>
