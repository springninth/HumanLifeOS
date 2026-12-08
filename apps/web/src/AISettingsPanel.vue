<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ApiError } from './api'
import { aiControl } from './ai-control'
import {
  accountRemaining,
  aiTaskCanOpen,
  configurationModelLabel,
  pauseConfiguration,
  taskReasonLabel,
  type AIConfiguration,
  type AIControlPending,
  type AIProvider,
  type AIQueuePage,
  type AIQueuedTask,
  type AIRuntime,
} from './ai-control-state'

const props = defineProps<{ active: boolean }>()
const emit = defineEmits<{ task: [value: AIQueuedTask] }>()

const settings = ref<AIConfiguration | null>(null)
const runtime = ref<AIRuntime | null>(null)
const agyRuntime = ref<AIRuntime | null>(null)
const queue = ref<AIQueuePage | null>(null)
const model = ref('')
const effort = ref<string | null>(null)
const loading = ref(false)
const refreshing = ref(false)
const agyRefreshing = ref(false)
const queueLoading = ref(false)
const saving = ref(false)
const error = ref('')
const notice = ref('')
const offset = ref(0)
const pending = ref<AIControlPending | null>(null)
const apiBaseSaved = ref('')
const provider = ref<AIProvider>('codex_chatgpt')
const baseUrl = ref('')
const apiKey = ref('')
const hasKey = ref(false)
const apiModels = ref<string[]>([])
const modelLoading = ref(false)
const configLoaded = ref(false)
const view = ref<'model' | 'automatic' | 'tasks'>('model')
const storageKey = 'djlife:ai-control-save'

let alive = true
let generation = 0
let queueGeneration = 0
let poll: ReturnType<typeof setTimeout> | null = null
let initialized = false

const selectedModel = computed(() => runtime.value?.catalog.models.find(item => item.slug === model.value))
const dirty = computed(
  () =>
    !!settings.value &&
    (settings.value.model !== model.value ||
      settings.value.effort !== effort.value ||
      (settings.value.provider || 'codex_chatgpt') !== provider.value),
)
const apiDirty = computed(() => provider.value === 'openai_compatible' && (!!apiKey.value || baseUrl.value !== apiBaseSaved.value))
const canSaveConfig = computed(() => dirty.value || !!pending.value || apiDirty.value)
const validSelection = computed(() =>
  provider.value === 'openai_compatible'
    ? !!model.value.trim() && !!baseUrl.value.trim() && (hasKey.value || !!apiKey.value)
    : provider.value === 'antigravity_cli'
      ? !!model.value.trim()
      : !dirty.value ||
        (!!selectedModel.value && (effort.value === null || selectedModel.value.supported_efforts.includes(effort.value))),
)

const providerCards = computed(() => {
  const agyState = agyRuntime.value?.connection.state
  const codexState = runtime.value?.connection.state
  const apiReady = hasKey.value && !!apiBaseSaved.value
  return [
    {
      id: 'antigravity_cli' as AIProvider,
      name: 'Antigravity CLI',
      subtitle: '本机 Gemini 与 Claude 额度',
      state: agyState === 'connected' ? 'connected' : agyState === 'disconnected' ? 'disconnected' : 'unknown',
      statusText: agyState === 'connected' ? '已连接' : agyState === 'disconnected' ? '未连接' : '待检测',
    },
    {
      id: 'codex_chatgpt' as AIProvider,
      name: 'Codex ChatGPT',
      subtitle: '本机 Codex 订阅额度',
      state: codexState === 'connected' ? 'connected' : codexState === 'disconnected' ? 'disconnected' : 'unknown',
      statusText: codexState === 'connected' ? '已连接' : codexState === 'disconnected' ? '未连接' : '待检测',
    },
    {
      id: 'openai_compatible' as AIProvider,
      name: 'OpenAI 兼容接口',
      subtitle: '自定义 Base URL 与密钥',
      state: apiReady ? 'connected' : 'disconnected',
      statusText: apiReady ? '已连接' : '未连接',
    },
  ]
})

const safeError = (cause: unknown) => {
  const message = (cause as Error).message || '请求失败'
  return apiKey.value ? message.split(apiKey.value).join('••••') : message
}

watch([baseUrl, apiKey], () => {
  apiModels.value = []
})

watch(provider, next => {
  if (next === 'antigravity_cli') {
    effort.value = null
    if (!agyRuntime.value) {
      void refreshAgyRuntime(false)
    } else if (!agyRuntime.value.catalog.models.some(item => item.slug === model.value) && agyRuntime.value.catalog.models.length) {
      const preferred = agyRuntime.value.catalog.models.find(item => item.is_default) || agyRuntime.value.catalog.models[0]
      if (preferred) model.value = preferred.slug
    }
  } else if (next === 'codex_chatgpt') {
    if (runtime.value?.catalog.models.length && !runtime.value.catalog.models.some(item => item.slug === model.value)) {
      const preferred = runtime.value.catalog.models.find(item => item.is_default) || runtime.value.catalog.models[0]
      if (preferred) model.value = preferred.slug
    }
  }
})

const time = (value: string | number | null | undefined) => {
  if (value == null) return '未提供'
  const date = new Date(typeof value === 'number' && value < 1e12 ? value * 1000 : value)
  return Number.isNaN(date.getTime()) ? '未提供' : date.toLocaleString('zh-CN')
}

function selectProvider(next: AIProvider) {
  if (saving.value || !!pending.value || !settings.value) return
  provider.value = next
}

function stopPoll() {
  if (poll) clearTimeout(poll)
  poll = null
}

function schedule() {
  stopPoll()
  if (alive && props.active && !document.hidden && offset.value === 0 && (queue.value?.counts.queued || 0) + (queue.value?.counts.running || 0) > 0) {
    poll = setTimeout(() => void loadQueue(true), 10000)
  }
}

async function loadSettings() {
  const current = ++generation
  loading.value = true
  error.value = ''
  try {
    const result = await aiControl.settings()
    if (!alive || current !== generation) return
    settings.value = result.item
    runtime.value = result.runtime
    provider.value = pending.value?.body.provider || result.item.provider || 'codex_chatgpt'
    model.value = pending.value?.body.model || result.item.model
    effort.value = pending.value ? pending.value.body.effort : result.item.effort
    if (provider.value === 'antigravity_cli') void refreshAgyRuntime(false)
  } catch (cause) {
    if (alive && current === generation) error.value = (cause as Error).message
  } finally {
    if (alive && current === generation) loading.value = false
  }
}

async function refreshAgyRuntime(refresh = true) {
  if (agyRefreshing.value) return
  const current = generation
  agyRefreshing.value = true
  error.value = ''
  try {
    const result = await aiControl.antigravityRuntime(refresh)
    if (!alive || current !== generation) return
    agyRuntime.value = result
    if (provider.value === 'antigravity_cli' && result.catalog.models.length && !result.catalog.models.some(item => item.slug === model.value)) {
      const preferred = result.catalog.models.find(item => item.is_default) || result.catalog.models[0]
      if (preferred) model.value = preferred.slug
    }
  } catch (cause) {
    if (alive && current === generation) error.value = (cause as Error).message
  } finally {
    if (alive && current === generation) agyRefreshing.value = false
  }
}

async function loadApiConfig() {
  try {
    const config = await aiControl.apiConfig()
    if (!alive) return
    baseUrl.value = config.base_url || ''
    apiBaseSaved.value = baseUrl.value
    hasKey.value = config.api_key_configured
    configLoaded.value = true
  } catch (cause) {
    if (alive) error.value = (cause as Error).message
  }
}

async function readModels() {
  if (modelLoading.value || !baseUrl.value.trim()) return
  modelLoading.value = true
  error.value = ''
  try {
    const result = await aiControl.models(baseUrl.value.trim(), apiKey.value)
    if (!alive) return
    apiModels.value = result.models.map(item => item.id)
    notice.value = `已读取 ${apiModels.value.length} 个模型；实际调用权限将在使用时验证。`
  } catch (cause) {
    if (alive) error.value = safeError(cause)
  } finally {
    if (alive) modelLoading.value = false
  }
}

async function refreshRuntime() {
  if (refreshing.value) return
  const current = generation
  refreshing.value = true
  error.value = ''
  try {
    const result = await aiControl.runtime(true)
    if (alive && current === generation) runtime.value = result
  } catch (cause) {
    if (alive && current === generation) error.value = (cause as Error).message
  } finally {
    if (alive && current === generation) refreshing.value = false
  }
}

function refreshActiveProvider() {
  if (provider.value === 'antigravity_cli') void refreshAgyRuntime(true)
  else if (provider.value === 'codex_chatgpt') void refreshRuntime()
  else void loadSettings()
}

async function loadQueue(quiet = false) {
  if (queueLoading.value) return
  const current = ++queueGeneration
  stopPoll()
  if (!quiet) queueLoading.value = true
  try {
    const value = await aiControl.queue(offset.value)
    if (!alive || current !== queueGeneration) return
    queue.value = value
  } catch (cause) {
    if (alive && current === queueGeneration) {
      queue.value = null
      error.value = (cause as Error).message
    }
  } finally {
    if (alive && current === queueGeneration) {
      queueLoading.value = false
      schedule()
    }
  }
}

function turnPage(next: boolean) {
  offset.value = next ? queue.value?.next_offset ?? offset.value : Math.max(0, offset.value - 20)
  void loadQueue()
}

async function save(action: AIControlPending['action']) {
  if (!settings.value || saving.value || loading.value || (action === 'configuration' && !pending.value && !validSelection.value)) return
  const current = generation
  saving.value = true
  error.value = ''
  notice.value = ''
  try {
    if (!pending.value && action === 'configuration' && provider.value === 'openai_compatible') {
      const config = await aiControl.saveApiConfig(baseUrl.value.trim(), apiKey.value)
      hasKey.value = config.api_key_configured
      apiBaseSaved.value = config.base_url
      apiKey.value = ''
      configLoaded.value = true
      const fresh = await aiControl.settings()
      if (!alive || current !== generation) return
      settings.value = fresh.item
      runtime.value = fresh.runtime
    }
    if (!pending.value) {
      const body =
        action === 'configuration'
          ? {
              provider: provider.value,
              model: model.value.trim(),
              effort: provider.value === 'codex_chatgpt' ? effort.value : null,
              paused: settings.value.paused,
            }
          : pauseConfiguration(settings.value, action === 'pause')
      const frozen: AIControlPending = {
        key: crypto.randomUUID(),
        revision: settings.value.revision,
        body,
        action,
      }
      localStorage.setItem(storageKey, JSON.stringify(frozen))
      pending.value = frozen
    }
    const result = await aiControl.save(pending.value)
    if (!alive || current !== generation) return
    settings.value = result.item
    runtime.value = result.runtime
    provider.value = result.item.provider || 'codex_chatgpt'
    model.value = result.item.model
    effort.value = result.item.effort
    pending.value = null
    localStorage.removeItem(storageKey)
    notice.value = result.item.paused ? '已暂停新的 AI 调用。' : '设置已保存。'
    void loadQueue()
  } catch (cause) {
    if (alive && current === generation) {
      error.value = safeError(cause)
      if (cause instanceof ApiError && cause.status >= 400 && cause.status < 500 && cause.status !== 429) {
        pending.value = null
        localStorage.removeItem(storageKey)
      }
    }
  } finally {
    if (alive && current === generation) saving.value = false
  }
}

function togglePause(event: Event) {
  const checked = (event.target as HTMLInputElement).checked
  if (!settings.value || saving.value || loading.value || !!pending.value) return
  void save(checked ? 'pause' : 'resume')
}

function visibility() {
  stopPoll()
  if (props.active && !document.hidden && offset.value === 0) void loadQueue(true)
}

watch(
  () => props.active,
  active => {
    generation++
    queueGeneration++
    stopPoll()
    loading.value = false
    refreshing.value = false
    queueLoading.value = false
    saving.value = false
    if (!active) {
      apiKey.value = ''
      return
    }
    if (!initialized) {
      initialized = true
      try {
        const raw = localStorage.getItem(storageKey)
        if (raw) pending.value = JSON.parse(raw)
      } catch {
        pending.value = null
      }
    }
    if (!settings.value) void loadSettings()
    if (!configLoaded.value) void loadApiConfig()
    void loadQueue()
  },
  { immediate: true },
)

document.addEventListener('visibilitychange', visibility)
onBeforeUnmount(() => {
  apiKey.value = ''
  alive = false
  generation++
  queueGeneration++
  stopPoll()
  document.removeEventListener('visibilitychange', visibility)
})
</script>

<template>
  <section class="ai-settings" aria-label="AI设置">
    <nav class="ai-subviews" role="tablist" aria-label="AI 设置分区">
      <button type="button" role="tab" :aria-selected="view === 'model'" :class="{ active: view === 'model' }" @click="view = 'model'">模型</button>
      <button type="button" role="tab" :aria-selected="view === 'automatic'" :class="{ active: view === 'automatic' }" @click="view = 'automatic'">自动整理</button>
      <button type="button" role="tab" :aria-selected="view === 'tasks'" :class="{ active: view === 'tasks' }" @click="view = 'tasks'">
        任务
        <span v-if="queue && queue.counts.queued + queue.counts.running" class="task-count">{{ queue.counts.queued + queue.counts.running }}</span>
      </button>
    </nav>

    <p v-if="error" class="ai-banner ai-banner-danger" role="alert">{{ error }}</p>
    <p v-else-if="notice" class="ai-banner ai-banner-info" role="status">{{ notice }}</p>
    <p v-if="pending" class="ai-banner ai-banner-warn" role="status">上次设置尚待核对，可点击“重试原设置”。</p>

    <section v-show="view === 'model'" class="ai-view" aria-label="模型设置">
      <div class="provider-grid" role="radiogroup" aria-label="连接方式">
        <button
          v-for="card in providerCards"
          :key="card.id"
          type="button"
          role="radio"
          class="provider-card"
          :class="{ active: provider === card.id }"
          :aria-checked="provider === card.id"
          :disabled="saving || !!pending || !settings"
          @click="selectProvider(card.id)"
        >
          <div class="provider-card-top">
            <strong class="provider-name">{{ card.name }}</strong>
            <span class="status-pill" :class="'status-' + card.state">
              <span class="status-dot" aria-hidden="true"></span>
              {{ card.statusText }}
            </span>
          </div>
          <span class="provider-sub">{{ card.subtitle }}</span>
        </button>
      </div>

      <template v-if="provider === 'antigravity_cli'">
        <div class="model-effort-bar">
          <label class="ai-field">
            <span>模型</span>
            <select v-if="agyRuntime?.catalog.models.length" v-model="model" :disabled="saving || !!pending || !settings">
              <option v-if="!agyRuntime.catalog.models.some(item => item.slug === model)" :value="model">{{ model || '选择模型' }}</option>
              <option v-for="entry in agyRuntime.catalog.models" :key="entry.slug" :value="entry.slug">{{ entry.display_name || entry.slug }}</option>
            </select>
            <input v-else v-model="model" placeholder="例如：gemini-4-neon-high" :disabled="saving || !!pending || !settings" />
          </label>
          <div class="ai-field">
            <span>推理深度</span>
            <div class="effort-readonly">由模型自动管理</div>
          </div>
        </div>
      </template>

      <template v-else-if="provider === 'codex_chatgpt'">
        <div class="model-effort-bar">
          <label class="ai-field">
            <span>模型</span>
            <select v-model="model" :disabled="saving || !!pending || !settings || runtime?.catalog.state !== 'available'">
              <option v-if="!runtime?.catalog.models.some(item => item.slug === model)" :value="model">{{ model || '等待目录' }}</option>
              <option v-for="entry in runtime?.catalog.models || []" :key="entry.slug" :value="entry.slug">{{ entry.display_name || entry.slug }}</option>
            </select>
          </label>
          <div class="ai-field">
            <span>推理深度</span>
            <div v-if="selectedModel?.supported_efforts?.length" class="effort-pills" role="group" aria-label="推理深度">
              <button
                type="button"
                class="effort-pill"
                :class="{ active: effort === null }"
                :aria-pressed="effort === null"
                :disabled="saving || !!pending || !settings"
                @click="effort = null"
              >默认</button>
              <button
                v-for="val in selectedModel.supported_efforts"
                :key="val"
                type="button"
                class="effort-pill"
                :class="{ active: effort === val }"
                :aria-pressed="effort === val"
                :disabled="saving || !!pending || !settings"
                @click="effort = val"
              >{{ val }}</button>
            </div>
            <div v-else class="effort-readonly">{{ effort || '按模型默认' }}</div>
          </div>
        </div>
      </template>

      <template v-else>
        <div class="compat-grid">
          <label class="ai-field">
            <span>接口地址 Base URL</span>
            <input v-model="baseUrl" type="url" autocomplete="url" placeholder="https://api.example.com/v1" :disabled="saving || !!pending" />
          </label>
          <label class="ai-field">
            <span>模型名称</span>
            <div class="inline-input-action">
              <input v-model="model" list="api-model-options" placeholder="选择或输入模型 ID" :disabled="saving || !!pending" />
              <button
                type="button"
                class="btn-ghost"
                :disabled="modelLoading || saving || !!pending || !baseUrl.trim() || (!hasKey && !apiKey)"
                @click="readModels"
              >{{ modelLoading ? '读取中…' : '获取列表' }}</button>
            </div>
            <datalist id="api-model-options"><option v-for="id in apiModels" :key="id" :value="id" /></datalist>
          </label>
        </div>
        <div class="compat-key-row">
          <label class="ai-field">
            <span>API 密钥</span>
            <input
              v-model="apiKey"
              type="password"
              autocomplete="new-password"
              :placeholder="hasKey ? '已保存，留空保持不变' : '输入 API 密钥'"
              :disabled="saving || !!pending"
            />
          </label>
          <span class="key-badge" :class="{ configured: hasKey }">
            <span class="status-dot" aria-hidden="true"></span>
            {{ hasKey ? 'API Key 已保存' : '尚未配置 API Key' }}
          </span>
        </div>
      </template>

      <p v-if="!validSelection" class="ai-banner ai-banner-warn" role="alert">请确认模型与推理深度或接口信息填写完整。</p>

      <div class="action-bar">
        <button
          v-if="provider !== 'openai_compatible'"
          type="button"
          class="btn-ghost"
          :disabled="refreshing || agyRefreshing || loading"
          @click="refreshActiveProvider"
        >{{ refreshing || agyRefreshing ? '刷新中…' : '刷新' }}</button>
        <span v-else class="action-spacer"></span>
        <button
          type="button"
          class="btn-primary"
          :disabled="!settings || saving || loading || (!pending && (!canSaveConfig || !validSelection))"
          @click="save(pending?.action || 'configuration')"
        >{{ saving ? '保存中…' : pending ? '重试原设置' : canSaveConfig ? '保存设置' : '已保存' }}</button>
      </div>

      <details class="ai-advanced">
        <summary>运行控制</summary>
        <div class="advanced-body">
          <label class="pause-switch">
            <div>
              <strong>暂停 AI 调用</strong>
              <span>开启后不再发起新调用，运行中任务会自然结束</span>
            </div>
            <input
              type="checkbox"
              role="switch"
              :checked="settings?.paused || false"
              :aria-checked="settings?.paused || false"
              :disabled="!settings || saving || loading || !!pending"
              @change="togglePause"
            />
          </label>

          <div v-if="provider === 'codex_chatgpt' && runtime?.limits.state === 'available'" class="quota-grid">
            <template v-for="bucket in runtime.limits.buckets" :key="bucket.id">
              <div v-for="(win, index) in [bucket.primary, bucket.secondary]" :key="index" class="quota-card">
                <span class="quota-label">窗口 {{ index + 1 }}<template v-if="win?.window_minutes != null"> · {{ win.window_minutes }}m</template></span>
                <strong class="quota-value">{{ accountRemaining(win) !== null ? `剩余 ${accountRemaining(win)!.toFixed(1)}%` : '未知' }}</strong>
                <span class="quota-reset">重置 {{ time(win?.resets_at) }}</span>
              </div>
            </template>
          </div>

          <div class="advanced-footer">
            <span class="meta-text">
              <template v-if="provider === 'codex_chatgpt'">检测于 {{ time(runtime?.connection.as_of) }}</template>
              <template v-else-if="provider === 'antigravity_cli'">检测于 {{ time(agyRuntime?.connection.as_of) }}</template>
              <template v-else>{{ settings?.paused ? '当前已暂停' : '当前运行中' }}</template>
            </span>
            <button type="button" class="btn-ghost" :disabled="loading || saving" @click="loadSettings">重新读取配置</button>
          </div>
        </div>
      </details>
    </section>

    <section v-show="view === 'automatic'" class="ai-view" aria-label="自动整理设置"><slot /></section>

    <section v-show="view === 'tasks'" class="ai-view ai-queue" aria-label="后台任务">
      <div class="task-overview">
        <span>{{ queue?.counts.queued ?? '…' }} 排队 · {{ queue?.counts.running ?? '…' }} 运行 · {{ queue?.counts.waiting ?? '…' }} 等待</span>
        <button type="button" class="btn-ghost" :disabled="queueLoading" @click="offset = 0; loadQueue()">{{ queueLoading ? '读取中…' : '刷新任务' }}</button>
      </div>
      <p v-if="queueLoading && !queue" class="ai-empty" role="status">正在读取已有任务…</p>
      <p v-else-if="queue && !queue.items.length" class="ai-empty">当前没有可显示的任务。</p>
      <article v-for="task in queue?.items || []" :key="task.kind + ':' + task.id" class="ai-task">
        <div class="task-heading">
          <strong>{{ task.title }}</strong>
          <span class="task-kind-chip">{{ task.kind === 'history_answer' ? '生活问答' : task.kind === 'day_writing_polish' ? '日记整理' : '记录理解' }}</span>
        </div>
        <p class="task-reason">{{ taskReasonLabel(task) }}</p>
        <p v-if="task.message || task.error_code" class="task-message">{{ task.message || task.error_code }}</p>
        <p v-if="task.next_attempt_at" class="meta-text">下次尝试：{{ time(task.next_attempt_at) }}</p>
        <div class="task-actions">
          <button type="button" class="btn-secondary" :disabled="!aiTaskCanOpen(task)" @click="emit('task', task)">
            {{ task.kind === 'history_answer' ? '打开已存问答' : task.kind === 'day_writing_polish' ? '打开当天日记' : '回原记录处理' }}
          </button>
          <details class="task-meta-details">
            <summary>调用详情</summary>
            <small>{{ configurationModelLabel(task) }}（配置：{{ task.configured_runtime.model }}{{ task.configured_runtime.effort ? ' · ' + task.configured_runtime.effort : '' }}）</small>
          </details>
        </div>
      </article>
      <nav v-if="queue && (offset > 0 || queue.has_more)" class="task-pagination" aria-label="后台任务分页">
        <button type="button" class="btn-secondary" :disabled="queueLoading || offset === 0" @click="turnPage(false)">上一页</button>
        <span>{{ offset + 1 }}–{{ Math.min(offset + 20, queue.total) }} / {{ queue.total }}</span>
        <button type="button" class="btn-secondary" :disabled="queueLoading || !queue.has_more" @click="turnPage(true)">下一页</button>
      </nav>
    </section>
  </section>
</template>

<style scoped>
.ai-settings {
  min-width: 0;
  color: var(--ink);
  display: grid;
  gap: var(--space-3);
}

.ai-subviews {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--space-1);
  padding: var(--space-1);
  border-radius: var(--radius-sm);
  background: var(--surface-3);
}
.ai-subviews button {
  min-width: 0;
  border: 0;
  border-radius: var(--radius-xs);
  padding: var(--space-2) var(--space-2);
  background: transparent;
  color: var(--ink-2);
  font: inherit;
  font-size: var(--text-sm);
  font-weight: 600;
  cursor: pointer;
  transition: background var(--motion-control) var(--motion-ease), color var(--motion-control) var(--motion-ease), box-shadow var(--motion-control) var(--motion-ease);
}
.ai-subviews button.active {
  background: var(--surface);
  color: var(--accent);
  box-shadow: var(--shadow-xs);
}
.task-count {
  margin-left: var(--space-1);
  padding: 0 var(--space-1);
  border-radius: var(--radius-pill);
  background: var(--accent-soft);
  color: var(--accent-ink);
  font-size: var(--text-xs);
}

.ai-banner {
  margin: 0;
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  font-size: var(--text-xs);
  line-height: var(--leading-ui);
}
.ai-banner-danger { background: var(--danger-bg); color: var(--danger); border: 1px solid var(--danger-line); }
.ai-banner-warn { background: var(--warning-bg); color: var(--warning); border: 1px solid var(--warning-line); }
.ai-banner-info { background: var(--accent-soft); color: var(--accent-ink); border: 1px solid var(--accent-line); }

.ai-view {
  display: grid;
  align-content: start;
  gap: var(--space-4);
  min-width: 0;
}

.provider-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--space-2);
}
.provider-card {
  display: grid;
  gap: var(--space-1);
  text-align: left;
  padding: var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  cursor: pointer;
  transition: border-color var(--motion-control) var(--motion-ease), background var(--motion-control) var(--motion-ease), box-shadow var(--motion-control) var(--motion-ease);
}
.provider-card:hover:not(:disabled) {
  border-color: var(--line-strong);
  background: var(--surface-2);
}
.provider-card.active {
  border-color: var(--accent);
  background: var(--accent-soft);
  box-shadow: var(--shadow-xs);
}
.provider-card:disabled {
  opacity: 0.6;
  cursor: default;
}
.provider-card-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
}
.provider-name {
  font-size: var(--text-sm);
  font-weight: 650;
  color: var(--ink);
}
.provider-sub {
  font-size: var(--text-xs);
  color: var(--ink-3);
  line-height: var(--leading-tight);
}

.status-pill,
.key-badge {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
  padding: 2px var(--space-2);
  border-radius: var(--radius-pill);
  font-size: var(--text-xs);
  font-weight: 500;
  white-space: nowrap;
  background: var(--surface-3);
  color: var(--ink-3);
}
.status-dot {
  width: 6px;
  height: 6px;
  border-radius: var(--radius-pill);
  background: var(--ink-4);
  flex: none;
}
.status-connected,
.key-badge.configured {
  background: var(--success-bg);
  color: var(--success);
}
.status-connected .status-dot,
.key-badge.configured .status-dot {
  background: var(--success);
}
.status-disconnected {
  background: var(--surface-3);
  color: var(--ink-3);
}

.model-effort-bar,
.compat-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-3);
  align-items: end;
}
.compat-key-row {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.compat-key-row .ai-field {
  flex: 1 1 220px;
}

.ai-field {
  display: grid;
  gap: var(--space-1);
  min-width: 0;
  font-size: var(--text-xs);
  font-weight: 600;
  color: var(--ink-2);
}
.ai-field select,
.ai-field input {
  box-sizing: border-box;
  width: 100%;
  min-width: 0;
  min-height: 36px;
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: var(--text-sm);
  font-weight: 400;
}
.inline-input-action {
  display: flex;
  gap: var(--space-2);
}
.inline-input-action input {
  flex: 1;
}

.effort-pills {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-1);
  padding: 2px;
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface-2);
  min-height: 36px;
  align-items: center;
}
.effort-pill {
  flex: 1 0 auto;
  border: 0;
  border-radius: var(--radius-xs);
  padding: var(--space-1) var(--space-2);
  background: transparent;
  color: var(--ink-2);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
  transition: background var(--motion-control) var(--motion-ease), color var(--motion-control) var(--motion-ease);
}
.effort-pill.active {
  background: var(--surface);
  color: var(--accent);
  box-shadow: var(--shadow-xs);
}
.effort-readonly {
  display: flex;
  align-items: center;
  min-height: 36px;
  padding: 0 var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-sm);
  background: var(--surface-2);
  color: var(--ink-3);
  font-size: var(--text-sm);
  font-weight: 400;
}

.action-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
}
.action-spacer { flex: 1; }

.btn-primary,
.btn-secondary,
.btn-ghost {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 36px;
  padding: 0 var(--space-4);
  border-radius: var(--radius-sm);
  font: inherit;
  font-size: var(--text-sm);
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  transition: background var(--motion-control) var(--motion-ease), border-color var(--motion-control) var(--motion-ease), opacity var(--motion-control) var(--motion-ease);
}
.btn-primary {
  border: 1px solid var(--accent);
  background: var(--accent);
  color: var(--on-accent);
}
.btn-primary:hover:not(:disabled) {
  background: var(--accent-hover);
  border-color: var(--accent-hover);
}
.btn-secondary {
  border: 1px solid var(--line);
  background: var(--surface);
  color: var(--ink);
}
.btn-secondary:hover:not(:disabled) {
  background: var(--surface-2);
  border-color: var(--line-strong);
}
.btn-ghost {
  border: 1px solid var(--line-soft);
  background: var(--surface-2);
  color: var(--ink-2);
  padding: 0 var(--space-3);
}
.btn-ghost:hover:not(:disabled) {
  background: var(--surface-3);
  color: var(--ink);
}
.btn-primary:disabled,
.btn-secondary:disabled,
.btn-ghost:disabled {
  opacity: 0.5;
  cursor: default;
}

.ai-advanced {
  border-top: 1px solid var(--line-soft);
  padding-top: var(--space-3);
}
.ai-advanced > summary {
  cursor: pointer;
  font-size: var(--text-sm);
  font-weight: 600;
  color: var(--ink-2);
}
.advanced-body {
  display: grid;
  gap: var(--space-3);
  margin-top: var(--space-3);
}
.pause-switch {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  padding: var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface-2);
  cursor: pointer;
}
.pause-switch strong {
  display: block;
  font-size: var(--text-sm);
  color: var(--ink);
}
.pause-switch span {
  display: block;
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.pause-switch input {
  appearance: none;
  position: relative;
  flex: none;
  width: 42px;
  height: 24px;
  margin: 0;
  border: 1px solid var(--line-strong);
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  cursor: pointer;
  transition: background var(--motion-control) var(--motion-ease), border-color var(--motion-control) var(--motion-ease);
}
.pause-switch input::before {
  content: '';
  position: absolute;
  left: 2px;
  top: 2px;
  width: 18px;
  height: 18px;
  border-radius: var(--radius-pill);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
  transition: transform var(--motion-control) var(--motion-ease);
}
.pause-switch input:checked {
  background: var(--warning);
  border-color: var(--warning);
}
.pause-switch input:checked::before {
  transform: translateX(18px);
}

.quota-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-2);
}
.quota-card {
  display: grid;
  gap: 2px;
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-sm);
  background: var(--surface);
}
.quota-label,
.quota-reset,
.meta-text {
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.quota-value {
  font-size: var(--text-sm);
  color: var(--ink);
}
.advanced-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  flex-wrap: wrap;
}

.task-overview {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--space-2);
  padding-bottom: var(--space-2);
  border-bottom: 1px solid var(--line-soft);
  font-size: var(--text-sm);
  color: var(--ink-2);
}
.ai-empty {
  margin: 0;
  padding: var(--space-4) 0;
  font-size: var(--text-sm);
  color: var(--ink-3);
  text-align: center;
}
.ai-task {
  display: grid;
  gap: var(--space-2);
  padding: var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface);
}
.task-heading {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--space-2);
}
.task-heading strong {
  min-width: 0;
  font-size: var(--text-sm);
  color: var(--ink);
  overflow-wrap: anywhere;
}
.task-kind-chip {
  flex: none;
  padding: 2px var(--space-2);
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-3);
  font-size: var(--text-xs);
}
.task-reason {
  margin: 0;
  font-size: var(--text-xs);
  color: var(--ink-2);
}
.task-message {
  margin: 0;
  font-size: var(--text-xs);
  color: var(--warning);
}
.task-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.task-meta-details {
  min-width: 0;
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.task-meta-details summary { cursor: pointer; }
.task-meta-details small {
  display: block;
  margin-top: var(--space-1);
  overflow-wrap: anywhere;
}
.task-pagination {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  font-size: var(--text-xs);
  color: var(--ink-3);
}

.ai-settings :focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}

@media (max-width: 680px) {
  .provider-grid,
  .model-effort-bar,
  .compat-grid,
  .quota-grid {
    grid-template-columns: 1fr;
  }
}
</style>
