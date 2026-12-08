<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import HistoryMemoryCoverage from './HistoryMemoryCoverage.vue'
import type { HistoryMemoryLocator } from './history-memory'
import { ApiError } from './api'
import { autoMemoryPolicy } from './automatic-memory'
import { policyDraft, policyProblem, type AutomaticMemoryPolicy, type AutomaticMemorySettings } from './automatic-memory-policy'

const emit = defineEmits<{ changed: []; state: [enabled: boolean]; history: [target: HistoryMemoryLocator] }>()

const settings = ref<AutomaticMemorySettings | null>(null)
const draft = ref(policyDraft({ auto_enabled: false, provider: '', model: '' }))
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const notice = ref('')
const frozen = ref<{ key: string; body: AutomaticMemoryPolicy } | null>(null)
const storageKey = 'djlife:auto-memory-policy-save'
const coverage = ref<InstanceType<typeof HistoryMemoryCoverage> | null>(null)

const historyTypes = [
  { type: 'capture' as const, label: '随手记录' },
  { type: 'journal' as const, label: '人工日记' },
  { type: 'source' as const, label: 'Vault 原文' },
]

let alive = true
let generation = 0

const supported = computed(() => typeof settings.value?.auto_memory_enabled === 'boolean')
const problem = computed(() => policyProblem(draft.value))
const dirty = computed(() => !!settings.value && JSON.stringify(draft.value) !== JSON.stringify(policyDraft(settings.value)))
const dailyLimit = computed(() => settings.value?.memory_daily_attempt_limit ?? 8)
const usedToday = computed(() => settings.value?.memory_usage?.attempts ?? 0)
const remainingToday = computed(() => settings.value?.memory_usage?.remaining ?? Math.max(0, dailyLimit.value - usedToday.value))

async function load() {
  const current = ++generation
  loading.value = true
  error.value = ''
  try {
    const value = await autoMemoryPolicy.read()
    if (!alive || current !== generation) return
    settings.value = value
    emit('state', value.auto_memory_enabled === true)
    draft.value = frozen.value ? { ...frozen.value.body } : policyDraft(value)
  } catch (cause) {
    if (alive && current === generation) error.value = (cause as Error).message
  } finally {
    if (alive && current === generation) loading.value = false
  }
}

async function save() {
  if (saving.value || !supported.value || (!frozen.value && (!dirty.value || problem.value))) return
  const current = generation
  saving.value = true
  error.value = ''
  notice.value = ''
  try {
    if (!frozen.value) {
      const pending = { key: crypto.randomUUID(), body: { ...draft.value } }
      localStorage.setItem(storageKey, JSON.stringify(pending))
      frozen.value = pending
    }
    const result = await autoMemoryPolicy.save(frozen.value.body, frozen.value.key)
    if (!alive || current !== generation) return
    settings.value = result
    emit('state', result.auto_memory_enabled === true)
    draft.value = policyDraft(result)
    localStorage.removeItem(storageKey)
    frozen.value = null
    notice.value = result.auto_memory_enabled ? '已开启自动积累长期认识。' : '已关闭自动积累，已有认识保留。'
    void coverage.value?.refresh()
    emit('changed')
  } catch (cause) {
    if (alive && current === generation) {
      error.value = (cause as Error).message
      if (cause instanceof ApiError && cause.status >= 400 && cause.status < 500 && cause.status !== 429) {
        localStorage.removeItem(storageKey)
        frozen.value = null
      }
    }
  } finally {
    if (alive && current === generation) saving.value = false
  }
}

onMounted(() => {
  try {
    const raw = localStorage.getItem(storageKey)
    if (raw) frozen.value = JSON.parse(raw)
  } catch {
    frozen.value = null
  }
  void load()
})

onBeforeUnmount(() => {
  alive = false
  generation++
})
</script>

<template>
  <section class="automatic-memory-policy" aria-label="自动整理设置">
    <form class="policy-form" @submit.prevent="save">
      <div class="policy-header-card">
        <label class="policy-switch">
          <div class="policy-switch-copy">
            <strong>自动积累长期认识</strong>
            <span>保存记录后自动整理认识与语境关联，重大变更仍需确认</span>
          </div>
          <input
            v-model="draft.auto_memory_enabled"
            type="checkbox"
            role="switch"
            :aria-checked="draft.auto_memory_enabled"
            :disabled="!supported || saving || loading || !!frozen"
          />
        </label>

        <div class="policy-stats-bar">
          <span class="stat-pill" :class="{ active: settings?.auto_memory_enabled }">
            <span class="stat-dot" aria-hidden="true"></span>
            {{ settings ? (supported ? (settings.auto_memory_enabled ? '已开启' : '未开启') : '暂不支持') : '读取中…' }}
          </span>
          <span v-if="settings" class="stat-pill">今日已用 {{ usedToday }} / {{ dailyLimit }}</span>
          <span v-if="settings?.memory_usage" class="stat-pill">剩余 {{ remainingToday }}</span>
          <span v-if="settings?.model" class="stat-pill stat-pill-muted">{{ settings.model }}</span>
          <button type="button" class="stat-refresh" :disabled="loading || saving" @click="load">刷新</button>
        </div>

        <div v-if="dirty || frozen" class="policy-save-bar">
          <span class="unsaved-text">{{ frozen ? '上次保存待核对，可重试原请求' : '配置已修改，保存后生效' }}</span>
          <button
            type="submit"
            class="btn-primary"
            :disabled="!supported || loading || saving || (!frozen && !!problem)"
          >{{ saving ? '保存中…' : frozen ? '重试原设置' : draft.auto_memory_enabled ? '保存并开启' : '保存更改' }}</button>
        </div>
      </div>

      <p v-if="problem && !frozen" class="policy-banner policy-banner-warn" role="alert">{{ problem }}</p>
      <p v-if="error" class="policy-banner policy-banner-danger" role="alert">{{ error }}</p>
      <p v-if="notice" class="policy-banner policy-banner-info" role="status">{{ notice }}</p>

      <details class="policy-advanced">
        <summary>高级策略（预算与历史范围）</summary>
        <div class="advanced-content">
          <div class="policy-limits-3col">
            <label class="policy-field">
              <span>每日总上限</span>
              <input v-model.number="draft.memory_daily_attempt_limit" type="number" min="1" max="100" :disabled="!supported || saving || !!frozen" />
            </label>
            <label class="policy-field">
              <span>单条日上限</span>
              <input v-model.number="draft.memory_record_daily_attempt_limit" type="number" min="1" max="20" :disabled="!supported || saving || !!frozen" />
            </label>
            <label class="policy-field">
              <span>重试冷却（秒）</span>
              <input v-model.number="draft.memory_retry_cooldown_seconds" type="number" min="60" max="86400" :disabled="!supported || saving || !!frozen" />
            </label>
          </div>

          <section v-if="settings?.history_memory && draft.history_memory" class="policy-history">
            <label class="history-toggle">
              <input v-model="draft.history_memory.enabled" type="checkbox" :disabled="saving || loading || !!frozen" />
              <span>纳入历史文字资料按预算渐进整理</span>
            </label>

            <div class="history-types" role="group" aria-label="历史资料来源类型">
              <label
                v-for="entry in historyTypes"
                :key="entry.type"
                class="type-chip"
                :class="{ checked: draft.history_memory.types.includes(entry.type) }"
              >
                <input v-model="draft.history_memory.types" type="checkbox" :value="entry.type" :disabled="saving || !!frozen" />
                <span>{{ entry.label }}</span>
              </label>
            </div>

            <div class="history-dates">
              <label class="policy-field">
                <span>起始日期</span>
                <input v-model="draft.history_memory.from" type="date" :disabled="saving || !!frozen" />
              </label>
              <label class="policy-field">
                <span>结束日期</span>
                <input v-model="draft.history_memory.to" type="date" :disabled="saving || !!frozen" />
              </label>
            </div>

            <label class="history-toggle">
              <input v-model="draft.history_memory.include_undated" type="checkbox" :disabled="saving || !!frozen" />
              <span>包含未指定日期的资料</span>
            </label>
          </section>
        </div>
      </details>
    </form>

    <HistoryMemoryCoverage v-if="settings?.history_memory" ref="coverage" @open="emit('history', $event)" />
  </section>
</template>

<style scoped>
.automatic-memory-policy {
  display: grid;
  gap: var(--space-3);
  min-width: 0;
  color: var(--ink);
}

.policy-form {
  display: grid;
  gap: var(--space-3);
}

.policy-header-card {
  display: grid;
  gap: var(--space-3);
  padding: var(--space-4);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface);
}

.policy-switch {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  cursor: pointer;
}
.policy-switch-copy {
  display: grid;
  gap: 2px;
}
.policy-switch-copy strong {
  font-size: var(--text-md);
  font-weight: 650;
  color: var(--ink);
}
.policy-switch-copy span {
  font-size: var(--text-xs);
  color: var(--ink-3);
  line-height: var(--leading-ui);
}

.policy-switch input {
  appearance: none;
  position: relative;
  flex: none;
  width: 44px;
  height: 26px;
  margin: 0;
  border: 1px solid var(--line-strong);
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  cursor: pointer;
  transition: background var(--motion-control) var(--motion-ease), border-color var(--motion-control) var(--motion-ease);
}
.policy-switch input::before {
  content: '';
  position: absolute;
  left: 3px;
  top: 3px;
  width: 18px;
  height: 18px;
  border-radius: var(--radius-pill);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
  transition: transform var(--motion-control) var(--motion-ease);
}
.policy-switch input:checked {
  background: var(--accent);
  border-color: var(--accent);
}
.policy-switch input:checked::before {
  transform: translateX(18px);
}
.policy-switch input:disabled {
  opacity: 0.55;
  cursor: default;
}

.policy-stats-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
  padding-top: var(--space-2);
  border-top: 1px solid var(--line-soft);
}
.stat-pill {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
  padding: 2px var(--space-2);
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 500;
}
.stat-pill.active {
  background: var(--success-bg);
  color: var(--success);
}
.stat-pill-muted {
  color: var(--ink-3);
}
.stat-dot {
  width: 6px;
  height: 6px;
  border-radius: var(--radius-pill);
  background: var(--ink-4);
}
.stat-pill.active .stat-dot {
  background: var(--success);
}
.stat-refresh {
  margin-left: auto;
  border: 0;
  background: transparent;
  color: var(--accent-ink);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
  padding: 2px var(--space-2);
  border-radius: var(--radius-xs);
}
.stat-refresh:hover:not(:disabled) {
  background: var(--accent-soft);
}

.policy-save-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  padding-top: var(--space-2);
  border-top: 1px solid var(--line-soft);
}
.unsaved-text {
  font-size: var(--text-xs);
  color: var(--warning);
  font-weight: 500;
}
.btn-primary {
  min-height: 34px;
  padding: 0 var(--space-4);
  border: 1px solid var(--accent);
  border-radius: var(--radius-sm);
  background: var(--accent);
  color: var(--on-accent);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 650;
  cursor: pointer;
}
.btn-primary:hover:not(:disabled) {
  background: var(--accent-hover);
  border-color: var(--accent-hover);
}
.btn-primary:disabled {
  opacity: 0.5;
  cursor: default;
}

.policy-banner {
  margin: 0;
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  font-size: var(--text-xs);
  line-height: var(--leading-ui);
}
.policy-banner-warn { background: var(--warning-bg); color: var(--warning); border: 1px solid var(--warning-line); }
.policy-banner-danger { background: var(--danger-bg); color: var(--danger); border: 1px solid var(--danger-line); }
.policy-banner-info { background: var(--accent-soft); color: var(--accent-ink); border: 1px solid var(--accent-line); }

.policy-advanced {
  padding: var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface-2);
}
.policy-advanced > summary {
  cursor: pointer;
  font-size: var(--text-sm);
  font-weight: 600;
  color: var(--ink-2);
}
.advanced-content {
  display: grid;
  gap: var(--space-3);
  margin-top: var(--space-3);
}

.policy-limits-3col {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--space-2);
}
.history-dates {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-2);
}
.policy-field {
  display: grid;
  gap: var(--space-1);
  min-width: 0;
  font-size: var(--text-xs);
  color: var(--ink-2);
}
.policy-field input {
  box-sizing: border-box;
  width: 100%;
  min-width: 0;
  min-height: 34px;
  padding: var(--space-1) var(--space-2);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: var(--text-sm);
}

.policy-history {
  display: grid;
  gap: var(--space-3);
  padding-top: var(--space-3);
  border-top: 1px solid var(--line-soft);
}
.history-toggle {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  font-size: var(--text-xs);
  color: var(--ink-2);
  cursor: pointer;
}
.history-types {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.type-chip {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
  padding: var(--space-1) var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-pill);
  background: var(--surface);
  color: var(--ink-2);
  font-size: var(--text-xs);
  cursor: pointer;
  transition: border-color var(--motion-control) var(--motion-ease), background var(--motion-control) var(--motion-ease), color var(--motion-control) var(--motion-ease);
}
.type-chip.checked {
  border-color: var(--accent);
  background: var(--accent-soft);
  color: var(--accent-ink);
  font-weight: 600;
}
.type-chip input {
  margin: 0;
}

.automatic-memory-policy :focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}

@media (max-width: 680px) {
  .policy-limits-3col,
  .history-dates {
    grid-template-columns: 1fr;
  }
}
</style>
