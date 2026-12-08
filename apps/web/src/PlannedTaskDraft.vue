<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { associationOptions, type AssociationOptions } from './record-associations'
import { objectHash } from './route'
import { plannedTaskValid } from './record-understanding-rules'
import type { AssociationUnderstandingTarget, PlannedTaskInput, UnderstandingCandidate } from './record-understanding'

const props = defineProps<{
  candidate: UnderstandingCandidate
  modelValue?: PlannedTaskInput
  selected: boolean
  disabled: boolean
  canAdd: boolean
  conflict: boolean
  pendingReference: boolean
}>()
const emit = defineEmits<{ 'update:modelValue': [value: PlannedTaskInput]; select: [value: boolean] }>()

const query = ref('')
const projects = ref<AssociationUnderstandingTarget[]>([])
const projectPage = ref<AssociationOptions | null>(null)
const loading = ref(false)
const error = ref('')
const showNotes = ref(false)

let generation = 0
let alive = true

const isEditable = computed(() => props.candidate.status === 'pending' && !!props.candidate.task_conversion?.available)

const defaultDraft = (): PlannedTaskInput => ({
  title: props.candidate.task_conversion?.suggested_title || props.candidate.quote.slice(0, 200),
  notes: props.candidate.task_conversion?.suggested_notes || props.candidate.quote,
  planned_date: null,
  project_id: null,
})

const value = computed<PlannedTaskInput>(() => props.modelValue || defaultDraft())
const taskHref = (id: string) => objectHash('task', id, location.hash)

const filteredProjects = computed(() => {
  const term = query.value.trim().toLowerCase()
  return projects.value.filter(project => {
    if (!project.available || project.status === 'archived') return false
    if (!term) return true
    return project.title.toLowerCase().includes(term)
  })
})

function ensureDraft() {
  if (!props.modelValue && isEditable.value) {
    emit('update:modelValue', defaultDraft())
  }
}

function update(patch: Partial<PlannedTaskInput>) {
  emit('update:modelValue', { ...value.value, ...patch })
}

async function onSelectChange(event: Event) {
  const checked = (event.target as HTMLInputElement).checked
  if (!props.modelValue) {
    emit('update:modelValue', defaultDraft())
    await nextTick()
  }
  emit('select', checked)
}

async function loadProjects(more = false) {
  if (!isEditable.value) return
  const current = ++generation
  loading.value = true
  error.value = ''
  try {
    const result = await associationOptions(query.value.trim(), more ? projectPage.value?.next_cursor || undefined : undefined, ['project'])
    if (!alive || current !== generation) return
    const items = result.items.filter(item => item.type === 'project')
    projects.value = more ? [...projects.value, ...items] : items
    projectPage.value = result
  } catch (cause) {
    if (alive && current === generation) {
      error.value = (cause as Error).message
      if (!more) {
        projectPage.value = null
        projects.value = []
      }
    }
  } finally {
    if (alive && current === generation) loading.value = false
  }
}

onMounted(() => {
  ensureDraft()
  if (isEditable.value) void loadProjects(false)
})

watch(
  () => props.candidate.id,
  () => {
    generation++
    query.value = ''
    error.value = ''
    showNotes.value = false
    ensureDraft()
    if (isEditable.value) void loadProjects(false)
  },
)

onBeforeUnmount(() => {
  alive = false
  generation++
})
</script>

<template>
  <section class="planned-task-draft" aria-label="计划记为待办">
    <div v-if="candidate.task_conversion?.existing_tasks.length" class="task-links">
      <div v-for="task in candidate.task_conversion.existing_tasks" :key="task.id" class="task-link-pill">
        <a v-if="task.available" :href="taskHref(task.id)">已有任务：{{ task.title }}</a>
        <span v-else>已有任务不可用：{{ task.title }}</span>
      </div>
    </div>

    <div v-if="candidate.task_conversion?.related_tasks?.length" class="task-links">
      <div v-for="task in candidate.task_conversion.related_tasks" :key="'related:' + task.id" class="task-link-pill">
        <a v-if="task.available" :href="taskHref(task.id)">关联任务：{{ task.title }}</a>
        <span v-else>关联任务不可用：{{ task.title }}</span>
      </div>
    </div>

    <p v-if="candidate.task_conversion?.reason && !candidate.task_conversion.available" class="task-alert">
      {{ candidate.task_conversion.reason }}
    </p>

    <div v-if="isEditable" class="task-draft-card" :class="{ selected }">
      <label class="task-select-header">
        <input
          type="checkbox"
          :checked="selected"
          :disabled="disabled || (!selected && (!canAdd || conflict || !plannedTaskValid(value)))"
          @change="onSelectChange"
        />
        <span class="task-select-label">选为待办</span>
        <span v-if="selected" class="task-selected-badge">已加入本次确认</span>
      </label>

      <div class="task-fields-grid">
        <label class="task-field task-field-wide">
          <span>待办名称</span>
          <input
            :value="value.title"
            maxlength="200"
            placeholder="输入待办标题"
            :disabled="disabled"
            @input="update({ title: ($event.target as HTMLInputElement).value })"
          />
        </label>

        <label class="task-field">
          <span>计划日期</span>
          <div class="date-input-row">
            <input
              type="date"
              :value="value.planned_date || ''"
              :disabled="disabled"
              @input="update({ planned_date: ($event.target as HTMLInputElement).value || null })"
            />
            <button
              v-if="candidate.task_conversion?.suggested_date && value.planned_date !== candidate.task_conversion.suggested_date"
              type="button"
              class="date-chip"
              :disabled="disabled"
              @click="update({ planned_date: candidate.task_conversion!.suggested_date })"
            >用 {{ candidate.task_conversion.suggested_date }}</button>
          </div>
        </label>

        <label class="task-field">
          <span>所属项目</span>
          <select
            :value="value.project_id || ''"
            :disabled="disabled || loading"
            @change="update({ project_id: ($event.target as HTMLSelectElement).value || null })"
          >
            <option value="">{{ loading ? '读取项目中…' : '不关联项目' }}</option>
            <option
              v-if="value.project_id && !filteredProjects.some(item => item.id === value.project_id)"
              :value="value.project_id"
            >已选项目</option>
            <option v-for="project in filteredProjects" :key="project.id" :value="project.id">
              {{ project.title }}
            </option>
          </select>
        </label>
      </div>

      <div v-if="projects.length > 6 || projectPage?.has_more || query" class="project-filter-row">
        <input
          v-model="query"
          type="search"
          placeholder="筛选项目…"
          aria-label="搜索已有项目"
          :disabled="disabled"
          @keydown.enter.prevent="loadProjects(false)"
        />
        <button v-if="projectPage?.has_more" type="button" class="link-btn" :disabled="disabled || loading" @click="loadProjects(true)">
          更多项目
        </button>
      </div>

      <div class="task-draft-footer">
        <button type="button" class="link-btn" @click="showNotes = !showNotes">
          {{ showNotes ? '收起说明' : '补充说明' }}
        </button>
        <span v-if="conflict" class="task-alert-inline">与已有任务引用冲突，请取消引用或取消新建</span>
        <span v-else-if="pendingReference" class="task-hint-inline">本段另有已有任务关联建议</span>
        <span v-else-if="!plannedTaskValid(value)" class="task-alert-inline">请补全待办名称</span>
        <span v-if="error" class="task-alert-inline" role="alert">{{ error }}</span>
      </div>

      <label v-if="showNotes" class="task-field task-field-wide">
        <span>补充说明</span>
        <textarea
          :value="value.notes"
          maxlength="10000"
          rows="2"
          :disabled="disabled"
          @input="update({ notes: ($event.target as HTMLTextAreaElement).value })"
        />
      </label>
    </div>
  </section>
</template>

<style scoped>
.planned-task-draft {
  display: grid;
  gap: var(--space-2);
}

.task-links {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.task-link-pill {
  display: inline-flex;
  align-items: center;
  padding: var(--space-1) var(--space-2);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-pill);
  background: var(--surface-2);
  font-size: var(--text-xs);
  color: var(--ink-2);
}
.task-link-pill a {
  color: var(--accent-ink);
  text-decoration: none;
  font-weight: 500;
}
.task-link-pill a:hover {
  text-decoration: underline;
}

.task-alert {
  margin: 0;
  font-size: var(--text-xs);
  color: var(--warning);
}

.task-draft-card {
  display: grid;
  gap: var(--space-3);
  padding: var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface-2);
  transition: border-color var(--motion-control) var(--motion-ease), background var(--motion-control) var(--motion-ease);
}
.task-draft-card.selected {
  border-color: var(--accent-line);
  background: var(--accent-soft);
}

.task-select-header {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  cursor: pointer;
  font-size: var(--text-sm);
  font-weight: 650;
  color: var(--ink);
}
.task-select-header input {
  width: 16px;
  height: 16px;
  margin: 0;
  accent-color: var(--accent);
}
.task-selected-badge {
  margin-left: auto;
  padding: 2px var(--space-2);
  border-radius: var(--radius-pill);
  background: var(--surface);
  color: var(--accent-ink);
  font-size: var(--text-xs);
  font-weight: 600;
}

.task-fields-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-2);
}
.task-field {
  display: grid;
  gap: var(--space-1);
  min-width: 0;
  font-size: var(--text-xs);
  color: var(--ink-2);
}
.task-field-wide {
  grid-column: 1 / -1;
}
.task-field input,
.task-field select,
.task-field textarea {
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

.date-input-row {
  display: flex;
  align-items: center;
  gap: var(--space-1);
}
.date-input-row input {
  flex: 1;
}
.date-chip {
  flex: none;
  min-height: 34px;
  padding: 0 var(--space-2);
  border: 1px solid var(--accent-line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--accent-ink);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}
.date-chip:hover:not(:disabled) {
  background: var(--accent-soft);
}

.project-filter-row {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}
.project-filter-row input {
  flex: 1;
  min-width: 0;
  min-height: 30px;
  padding: 0 var(--space-2);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: var(--text-xs);
}

.task-draft-footer {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.link-btn {
  padding: 2px var(--space-2);
  border: 0;
  border-radius: var(--radius-xs);
  background: transparent;
  color: var(--accent-ink);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
}
.link-btn:hover:not(:disabled) {
  background: var(--surface);
}
.task-alert-inline {
  font-size: var(--text-xs);
  color: var(--warning);
}
.task-hint-inline {
  font-size: var(--text-xs);
  color: var(--ink-3);
}

.planned-task-draft :focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}

@media (max-width: 680px) {
  .task-fields-grid {
    grid-template-columns: 1fr;
  }
}
</style>
