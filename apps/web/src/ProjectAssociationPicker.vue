<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { associationOptions } from './record-associations'
import type { AssociationUnderstandingTarget } from './record-understanding'

type ProjectChoice = { mode: 'existing' | 'new'; title: string; project_id?: string; project_version?: string }
const props = defineProps<{
  suggestedTitle?: string
  disabled: boolean
  busy: boolean
  pending?: { title: string; mode?: string } | null
  notice?: string
}>()
const emit = defineEmits<{ attach: [choice?: ProjectChoice] }>()

const mode = ref<'existing' | 'new'>('existing')
const query = ref(props.suggestedTitle || '')
const title = ref(props.suggestedTitle || '')
const selected = ref<AssociationUnderstandingTarget | null>(null)
const results = ref<AssociationUnderstandingTarget[]>([])
const loading = ref(false)
const error = ref('')
const hasMore = ref(false)
const searched = ref(false)

let generation = 0
let alive = true

watch(query, () => {
  selected.value = null
})

function statusLabel(status: string) {
  return (
    {
      active: '进行中',
      paused: '已暂停',
      completed: '已结束',
      archived: '已归档',
    } as Record<string, string>
  )[status] || status
}

function switchMode(value: 'existing' | 'new') {
  if (props.disabled || props.busy || props.pending) return
  mode.value = value
  error.value = ''
}

async function search(clearQuery = false) {
  if (props.disabled || props.busy || props.pending || loading.value) return
  if (clearQuery) query.value = ''
  const id = ++generation
  loading.value = true
  error.value = ''
  selected.value = null
  try {
    const page = await associationOptions(query.value.trim(), undefined, ['project'])
    if (!alive || id !== generation) return
    results.value = page.items.filter(item => item.type === 'project')
    searched.value = true
    hasMore.value = page.has_more
  } catch (cause) {
    if (alive && id === generation) {
      error.value = (cause as Error).message
      results.value = []
      hasMore.value = false
    }
  } finally {
    if (alive && id === generation) loading.value = false
  }
}

function available(target: AssociationUnderstandingTarget) {
  return target.available && target.status !== 'archived' && target.version_current !== false
}

function apply() {
  if (props.disabled || props.busy) return
  error.value = ''
  if (props.pending) {
    emit('attach')
    return
  }
  if (mode.value === 'existing' && selected.value && available(selected.value)) {
    emit('attach', {
      mode: 'existing',
      title: selected.value.title,
      project_id: selected.value.id,
      project_version: selected.value.version,
    })
  } else if (mode.value === 'new' && title.value.trim()) {
    emit('attach', { mode: 'new', title: title.value.trim() })
  }
}

onMounted(() => {
  if (!props.pending) void search()
})

onBeforeUnmount(() => {
  alive = false
  generation++
})
</script>

<template>
  <section class="project-association-picker" aria-label="核对项目归属">
    <div class="project-choice-tabs" role="group" aria-label="项目处理方式">
      <button
        type="button"
        :aria-pressed="mode === 'existing'"
        :class="{ active: mode === 'existing' }"
        :disabled="disabled || busy || !!pending"
        @click="switchMode('existing')"
      >选择已有项目</button>
      <button
        type="button"
        :aria-pressed="mode === 'new'"
        :class="{ active: mode === 'new' }"
        :disabled="disabled || busy || !!pending"
        @click="switchMode('new')"
      >创建新项目</button>
    </div>

    <template v-if="mode === 'existing'">
      <form class="project-choice-search" @submit.prevent="search()">
        <label>
          <span>搜索已有项目</span>
          <input
            v-model="query"
            maxlength="200"
            placeholder="输入名称或关键词筛选"
            :disabled="disabled || busy || !!pending || loading"
          />
        </label>
        <button type="submit" class="btn-secondary" :disabled="disabled || busy || !!pending || loading">
          {{ loading ? '查询中…' : '查找' }}
        </button>
      </form>

      <div v-if="results.length" class="project-choice-results" role="group" aria-label="已有项目搜索结果">
        <button
          v-for="target in results"
          :key="target.id"
          type="button"
          class="project-option"
          :disabled="disabled || busy || !!pending || !available(target)"
          :class="{ active: selected?.id === target.id }"
          :aria-pressed="selected?.id === target.id"
          @click="selected = target"
        >
          <strong>{{ target.title }}</strong>
          <span class="project-status-pill" :class="'status-' + target.status">{{ statusLabel(target.status) }}</span>
        </button>
      </div>

      <div v-else-if="searched && !loading && !error" class="project-empty">
        <span>未找到匹配项目</span>
        <button v-if="query.trim()" type="button" class="link-btn" @click="search(true)">显示全部项目</button>
      </div>

      <p v-if="hasMore" class="picker-hint">仅展示前 {{ results.length }} 项，可输入关键词进一步筛选。</p>
    </template>

    <template v-else>
      <label class="picker-field">
        <span>新项目名称</span>
        <input
          v-model="title"
          maxlength="200"
          placeholder="输入新项目名称"
          :disabled="disabled || busy || !!pending"
        />
      </label>
    </template>

    <p v-if="pending" class="picker-hint">待核对请求：{{ pending.title }}</p>
    <p v-if="error" class="project-choice-error" role="alert">{{ error }}</p>

    <div class="picker-footer">
      <button
        type="button"
        class="project-choice-submit"
        :disabled="disabled || busy || (!pending && (mode === 'existing' ? !selected || !available(selected) : !title.trim()))"
        @click="apply"
      >{{ busy ? '处理中…' : pending ? '按原请求重试' : mode === 'existing' ? '关联所选项目' : '新建并关联项目' }}</button>
      <span v-if="notice" class="picker-notice" role="status">{{ notice }}</span>
    </div>
  </section>
</template>

<style scoped>
.project-association-picker {
  display: grid;
  gap: var(--space-3);
  padding: var(--space-3);
  background: var(--surface-2);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
}

.project-choice-tabs {
  display: inline-grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-1);
  padding: 2px;
  border-radius: var(--radius-sm);
  background: var(--surface-3);
}
.project-choice-tabs button {
  padding: var(--space-1) var(--space-3);
  border: 0;
  border-radius: var(--radius-xs);
  background: transparent;
  color: var(--ink-2);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
  transition: background var(--motion-control) var(--motion-ease), color var(--motion-control) var(--motion-ease);
}
.project-choice-tabs button.active {
  background: var(--surface);
  color: var(--accent);
  box-shadow: var(--shadow-xs);
}

.project-choice-search {
  display: flex;
  align-items: flex-end;
  gap: var(--space-2);
}
.project-choice-search label,
.picker-field {
  display: grid;
  gap: var(--space-1);
  flex: 1;
  min-width: 0;
  font-size: var(--text-xs);
  color: var(--ink-2);
}
.project-choice-search input,
.picker-field input {
  box-sizing: border-box;
  width: 100%;
  min-width: 0;
  min-height: 34px;
  padding: var(--space-1) var(--space-2);
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  color: var(--ink);
  font: inherit;
  font-size: var(--text-sm);
}

.btn-secondary {
  min-height: 34px;
  padding: 0 var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
}
.btn-secondary:hover:not(:disabled) {
  background: var(--surface-3);
}

.project-choice-results {
  display: grid;
  gap: var(--space-1);
  max-height: 210px;
  overflow: auto;
}
.project-option {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  width: 100%;
  text-align: left;
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  cursor: pointer;
  transition: border-color var(--motion-control) var(--motion-ease), background var(--motion-control) var(--motion-ease);
}
.project-option:hover:not(:disabled) {
  border-color: var(--line-strong);
  background: var(--surface-2);
}
.project-option.active {
  background: var(--accent-soft);
  color: var(--accent-ink);
  border-color: var(--accent);
}
.project-option strong {
  font-size: var(--text-sm);
  font-weight: 600;
  overflow-wrap: anywhere;
}
.project-status-pill {
  flex: none;
  padding: 2px var(--space-2);
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-3);
  font-size: var(--text-xs);
}
.project-status-pill.status-active {
  background: var(--success-bg);
  color: var(--success);
}
.project-status-pill.status-completed {
  background: var(--signal-soft);
  color: var(--signal-ink);
}

.project-empty {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.link-btn {
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--accent-ink);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
}

.picker-hint {
  margin: 0;
  color: var(--ink-3);
  font-size: var(--text-xs);
}
.project-choice-error {
  margin: 0;
  color: var(--danger);
  font-size: var(--text-xs);
}

.picker-footer {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.project-choice-submit {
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
.project-choice-submit:hover:not(:disabled) {
  background: var(--accent-hover);
  border-color: var(--accent-hover);
}
.project-choice-submit:disabled {
  opacity: 0.5;
  cursor: default;
}
.picker-notice {
  font-size: var(--text-xs);
  color: var(--ink-2);
}

.project-association-picker :focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}

@media (max-width: 680px) {
  .project-choice-search {
    flex-wrap: wrap;
  }
  .project-choice-search label {
    flex-basis: 100%;
  }
}
</style>
