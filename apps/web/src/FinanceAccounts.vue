<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { mutate, request } from './api'

type Platform = 'wechat' | 'alipay'
type Owner = 'self' | 'other' | 'unknown'
type Account = { id: string; platform: Platform; name: string; owner: Owner; notes: string; active: boolean; revision: number }
type Binding = { id: string; batch_id: string; source_key: string; account_id: string | null; revision: number }
type Source = {
  source_key: string
  platform: Platform
  file: string
  sheet: string
  observation_count: number
  group_count: number
  binding: Binding | null
  account: Account | null
  eligible: boolean
}
type HistoryItem = { revision: number; created_at: string; snapshot: Record<string, unknown> }

const props = defineProps<{ batch: string; cursor: number }>()
const emit = defineEmits<{ changed: [] }>()

const platforms: Record<Platform, string> = { wechat: '微信', alipay: '支付宝' }
const owners: Record<Owner, string> = { self: '本人', other: '其他人', unknown: '尚未确认' }

const accounts = ref<Account[]>([])
const sources = ref<Source[]>([])
const summary = ref({ total: 0, assigned: 0, eligible: 0, unassigned: 0, ineligible: 0 })
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const notice = ref('')
const search = ref('')
const edit = ref<Partial<Account> | null>(null)
const choice = ref<Record<string, string>>({})
const dirty = ref<Record<string, boolean>>({})
const baseRevision = ref<Record<string, number>>({})
const history = ref<{ kind: 'finance_account' | 'finance_source_account'; title: string; items: HistoryItem[] } | null>(null)
const bulkTargetId = ref('')
const bulkSelected = ref<Record<string, number>>({})
const bulkPreview = ref(false)

let generation = 0

const shownSources = computed(() => {
  const q = search.value.trim().toLowerCase()
  return !q ? sources.value : sources.value.filter(s => `${s.file} ${s.sheet} ${s.source_key}`.toLowerCase().includes(q))
})
const activeAccounts = computed(() => accounts.value.filter(account => account.active))
const bulkTarget = computed(() => activeAccounts.value.find(account => account.id === bulkTargetId.value) || null)

function bulkEligible(source: Source) {
  return !!bulkTarget.value && source.platform === bulkTarget.value.platform && !source.binding?.account_id && !dirty.value[source.source_key]
}
function sourceRevision(source: Source) {
  return source.binding?.revision ?? 0
}
function bulkSelectionMatches(source: Source) {
  return bulkSelected.value[source.source_key] === sourceRevision(source)
}
const selectedBulkSources = computed(() => shownSources.value.filter(source => bulkSelectionMatches(source) && bulkEligible(source)))
function accountLabel(account: Account | null) {
  return account ? `${account.name} · ${owners[account.owner]}${account.active ? '' : '（已停用）'}` : '尚未归属'
}
function accountOptions(source: Source) {
  return accounts.value.filter(a => a.platform === source.platform)
}
function sourceChoice(source: Source) {
  return dirty.value[source.source_key] ? choice.value[source.source_key] ?? '' : source.binding?.account_id || ''
}
function sourceState(source: Source) {
  if (!source.binding?.account_id) return '未归属'
  if (!source.account?.active) return '已绑定账户已停用，请重新选择'
  if (source.account.owner === 'unknown') return '已归属，但账户所有人尚未确认'
  return source.eligible ? '可用于后续个人统计' : '已归属，但不属于本人账户'
}
function sourceTone(source: Source) {
  if (!source.binding?.account_id) return 'muted'
  if (!source.account?.active || source.account.owner === 'unknown') return 'warning'
  return source.eligible ? 'ok' : 'muted'
}
function resetChoices() {
  choice.value = {}
  dirty.value = {}
  baseRevision.value = {}
}
function clearBulkSelection() {
  bulkSelected.value = {}
  bulkPreview.value = false
}
function clearBatch() {
  sources.value = []
  summary.value = { total: 0, assigned: 0, eligible: 0, unassigned: 0, ineligible: 0 }
  resetChoices()
  clearBulkSelection()
  bulkTargetId.value = ''
}

async function load() {
  const n = ++generation
  loading.value = true
  error.value = ''
  try {
    const accountResult = await request<{ items: Account[] }>('/finance/accounts')
    if (n !== generation) return
    accounts.value = accountResult.items
    if (!props.batch) return
    const sourceResult = await request<{ items: Source[]; summary: typeof summary.value }>(
      '/finance/source-accounts?batch=' + encodeURIComponent(props.batch)
    )
    if (n !== generation) return
    sources.value = sourceResult.items
    summary.value = sourceResult.summary
    if (sourceResult.items.some(source => dirty.value[source.source_key] && baseRevision.value[source.source_key] !== (source.binding?.revision ?? 0))) {
      notice.value = '其他位置已更新部分来源归属；你的选择已保留，保存时会进行版本核对。'
    }
  } catch (e) {
    if (n === generation) error.value = (e as Error).message
  } finally {
    if (n === generation) loading.value = false
  }
}

function reload() {
  void load()
}
function addAccount() {
  edit.value = { platform: 'wechat', name: '', owner: 'unknown', notes: '', active: true }
  error.value = ''
}
function editAccount(account: Account) {
  edit.value = { ...account }
  error.value = ''
}

async function saveAccount() {
  if (!edit.value) return
  const value = edit.value
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    await mutate(
      '/finance/accounts' + (value.id ? '/' + value.id : ''),
      value.id ? 'PATCH' : 'POST',
      { platform: value.platform, name: value.name, owner: value.owner, notes: value.notes || '', active: !!value.active },
      value.id ? value.revision : undefined
    )
    edit.value = null
    notice.value = '账户目录已保存。来源归属保持原样，需在下方逐流确认。'
    await load()
    emit('changed')
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}

function choose(source: Source, value: string) {
  if (!dirty.value[source.source_key]) baseRevision.value = { ...baseRevision.value, [source.source_key]: source.binding?.revision ?? 0 }
  choice.value = { ...choice.value, [source.source_key]: value }
  dirty.value = { ...dirty.value, [source.source_key]: true }
  error.value = ''
}

function toggleBulkSource(source: Source, checked: boolean) {
  if (!bulkEligible(source)) return
  const next = { ...bulkSelected.value }
  if (checked) next[source.source_key] = sourceRevision(source)
  else delete next[source.source_key]
  bulkSelected.value = next
  error.value = ''
}

function selectVisibleUnassigned() {
  const candidates = shownSources.value.filter(bulkEligible)
  const selected = candidates.slice(0, 100).reduce<Record<string, number>>((all, source) => {
    all[source.source_key] = sourceRevision(source)
    return all
  }, {})
  bulkSelected.value = selected
  if (candidates.length > 100) {
    notice.value = `当前可见且匹配平台的未归属来源有 ${candidates.length} 个；一次最多选择前 100 个，请缩小搜索范围后继续。`
  } else {
    notice.value = selectedBulkSources.value.length
      ? `已选择当前搜索结果中 ${selectedBulkSources.value.length} 个未归属来源。`
      : '当前搜索结果没有可选择的同平台未归属来源。'
  }
}

function openBulkPreview() {
  if (!bulkTarget.value || !selectedBulkSources.value.length) return
  bulkPreview.value = true
  error.value = ''
}

async function saveBulk() {
  const target = bulkTarget.value
  const items = selectedBulkSources.value
  if (!target || !items.length) return
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    const result = (await mutate('/finance/source-accounts/bulk', 'POST', {
      batch_id: props.batch,
      account_id: target.id,
      items: items.map(source => ({ source_key: source.source_key, revision: sourceRevision(source) }))
    })) as unknown as { count?: number; items?: Binding[] }
    clearBulkSelection()
    bulkTargetId.value = ''
    await load()
    notice.value = `已原子确认 ${result.count ?? items.length} 个来源归属至“${target.name}”。`
    emit('changed')
  } catch (e) {
    bulkPreview.value = false
    const message = (e as Error).message
    error.value =
      (e as { status?: number }).status === 412
        ? `${message} 目标账户和仍符合条件的勾选已保留；请重新读取，查看最新归属后重新确认。`
        : message
  } finally {
    busy.value = false
  }
}

async function saveSource(source: Source, clear = false) {
  const accountId = clear ? null : sourceChoice(source) || null
  const revision = dirty.value[source.source_key] ? baseRevision.value[source.source_key] ?? 0 : source.binding?.revision || 0
  busy.value = true
  error.value = ''
  notice.value = ''
  try {
    await mutate('/finance/source-accounts', 'PUT', { batch_id: props.batch, source_key: source.source_key, account_id: accountId }, revision)
    const nextChoice = { ...choice.value }
    const nextDirty = { ...dirty.value }
    const nextBase = { ...baseRevision.value }
    delete nextChoice[source.source_key]
    delete nextDirty[source.source_key]
    delete nextBase[source.source_key]
    choice.value = nextChoice
    dirty.value = nextDirty
    baseRevision.value = nextBase
    notice.value = accountId ? '来源归属已保存。' : '已解除当前归属，历史仍可查询。'
    await load()
    emit('changed')
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}

function text(value: unknown) {
  return typeof value === 'string' && value.trim() ? value : '—'
}
function localTime(value: string) {
  const time = new Date(value)
  return Number.isNaN(time.getTime()) ? value : time.toLocaleString('zh-CN')
}
function historicalAccount(snapshot: Record<string, unknown>) {
  const id = typeof snapshot.account_id === 'string' ? snapshot.account_id : ''
  if (!id) return '未归属'
  const account = accounts.value.find(item => item.id === id)
  return account ? `${account.name}（当前名称）` : '账户当前不可用'
}
function closeEdit() {
  if (!busy.value) edit.value = null
}
async function showHistory(kind: 'finance_account' | 'finance_source_account', id: string, title: string) {
  error.value = ''
  try {
    history.value = { kind, title, items: (await request<{ items: HistoryItem[] }>(`/history/${kind}/${id}`)).items }
  } catch (e) {
    error.value = (e as Error).message
  }
}

function onKeydown(event: KeyboardEvent) {
  if (event.key !== 'Escape') return
  if (history.value) history.value = null
  else if (edit.value && !busy.value) edit.value = null
  else if (bulkPreview.value && !busy.value) bulkPreview.value = false
}

watch(
  () => props.batch,
  () => {
    clearBatch()
    void load()
  },
  { immediate: true }
)
watch(
  () => props.cursor,
  () => {
    if (!busy.value && !edit.value && !Object.keys(dirty.value).length) void load()
  }
)
watch(search, (value, previous) => {
  if (previous !== undefined && value !== previous && Object.keys(bulkSelected.value).length) {
    clearBulkSelection()
    notice.value = '搜索范围已改变，已清空批量勾选，避免把当前不可见的来源一并提交。'
  }
})
watch(bulkTarget, (target, previous) => {
  if (target?.id !== previous?.id && Object.keys(bulkSelected.value).length) {
    clearBulkSelection()
    notice.value = '目标账户已改变，已清空批量勾选；请只按新目标账户的平台重新选择。'
  }
})
watch(shownSources, () => {
  const previous = bulkSelected.value
  const kept = Object.fromEntries(
    shownSources.value.filter(source => bulkEligible(source) && bulkSelectionMatches(source)).map(source => [source.source_key, previous[source.source_key]])
  ) as Record<string, number>
  const removed = Object.keys(previous).length - Object.keys(kept).length
  if (removed) {
    bulkSelected.value = kept
    bulkPreview.value = false
    notice.value = `重新读取后有 ${removed} 项因已归属、平台/账户状态或版本变化移出批量候选；请查看来源当前状态后重新确认。`
  }
})

onMounted(() => window.addEventListener('keydown', onKeydown))
onUnmounted(() => window.removeEventListener('keydown', onKeydown))
</script>

<template>
  <div class="finance-accounts-wrap">
    <p class="fa-scope-note">归属是后续去重的基础，当前尚未生成正式账本。这里只说明资料来自哪个账户，不计算金额，也不会合并交易。</p>
    <p v-if="error && !edit" class="error-banner" role="alert">{{ error }}</p>
    <Transition name="fa-fade">
      <p v-if="notice" class="notice" role="status">{{ notice }}</p>
    </Transition>

    <section class="panel account-directory">
      <div class="section-heading">
        <div>
          <p class="fa-eyebrow">账户身份</p>
          <h2>账户目录</h2>
          <p class="fa-sub">账户可先标记为“尚未确认”；来源不会因修改或停用被删除。</p>
        </div>
        <button type="button" class="primary fa-btn" :disabled="busy" @click="addAccount">＋ 添加账户</button>
      </div>

      <div v-if="!accounts.length && !loading" class="empty">
        <p>先建立一个可辨认的平台账户，再为来源资料确认归属。</p>
      </div>

      <div v-else class="fa-card-grid">
        <article v-for="account in accounts" :key="account.id" class="fa-account-card" :class="{ inactive: !account.active }">
          <div class="fa-card-top">
            <h3>{{ account.name }}</h3>
            <span class="fa-status">
              <i :class="['fa-dot', { active: account.active }]" aria-hidden="true"></i>
              {{ account.active ? '已启用' : '已停用' }}
            </span>
          </div>
          <div class="fa-badges">
            <span class="fa-pill platform">{{ platforms[account.platform] }}</span>
            <span class="fa-pill" :class="{ self: account.owner === 'self' }">{{ owners[account.owner] }}</span>
          </div>
          <p v-if="account.notes" class="fa-notes">{{ account.notes }}</p>
          <footer class="fa-card-actions">
            <button type="button" class="secondary fa-btn" :disabled="busy" @click="editAccount(account)">编辑</button>
            <button type="button" class="text-button" @click="showHistory('finance_account', account.id, account.name + ' 的修订历史')">修订历史</button>
          </footer>
        </article>
      </div>
    </section>

    <section class="panel source-accounts">
      <div class="section-heading">
        <div>
          <p class="fa-eyebrow">来源绑定</p>
          <h2>本批来源归属</h2>
          <p v-if="!batch" class="fa-sub">先在“账单预览”选择已保存批次，再确认来源归属。</p>
        </div>
        <div class="fa-head-actions">
          <span v-if="loading" class="pill">读取中…</span>
          <button type="button" class="secondary fa-btn" :disabled="loading || busy" @click="reload">重新读取</button>
        </div>
      </div>

      <div v-if="batch" class="fa-summary-strip num">
        <span class="fa-metric-pill">总计 <b>{{ summary.total }}</b> 个来源流</span>
        <span class="fa-metric-pill">已归属 <b>{{ summary.assigned }}</b></span>
        <span class="fa-metric-pill ok">可用于本人统计 <b>{{ summary.eligible }}</b></span>
        <span class="fa-metric-pill">未归属 <b>{{ summary.unassigned }}</b></span>
        <span class="fa-metric-pill">非本人或停用 <b>{{ summary.ineligible }}</b></span>
      </div>

      <div v-if="batch" class="fa-search-bar">
        <input v-model="search" maxlength="300" aria-label="搜索来源文件" placeholder="搜索文件名、工作表或来源标识" />
        <span class="num">{{ shownSources.length }} / {{ sources.length }} 个来源流</span>
      </div>

      <section v-if="batch" class="bulk-assignment" aria-label="批量确认来源归属">
        <div class="bulk-copy">
          <h3>批量确认未归属来源</h3>
          <p v-if="!activeAccounts.length" class="fa-sub">当前没有已启用账户。请先在上方添加并启用账户，再回来选择同平台的未归属来源；不会自动创建账户或推断所有人。</p>
          <p v-else class="fa-sub">先选择目标账户，再在当前搜索结果中勾选同平台、未归属的来源。逐条已有未保存选择的行会被排除，避免覆盖你的输入；更换搜索条件会清空批量勾选，避免提交隐藏来源。</p>
        </div>
        <div v-if="activeAccounts.length" class="bulk-controls">
          <label class="fa-select-field">
            <span>目标账户</span>
            <select v-model="bulkTargetId" :disabled="busy || loading" aria-label="批量归属目标账户">
              <option value="">请选择已启用账户</option>
              <option v-for="account in activeAccounts" :key="account.id" :value="account.id">{{ accountLabel(account) }}</option>
            </select>
          </label>
          <div class="bulk-btns">
            <button type="button" class="secondary fa-btn" :disabled="busy || loading || !bulkTarget" @click="selectVisibleUnassigned">选择可见未归属</button>
            <button type="button" class="secondary fa-btn" :disabled="busy || loading || !Object.keys(bulkSelected).length" @click="clearBulkSelection">清空选择</button>
            <button type="button" class="primary fa-btn num" :disabled="busy || loading || !bulkTarget || !selectedBulkSources.length" @click="openBulkPreview">
              预览并确认（{{ selectedBulkSources.length }}）
            </button>
          </div>
        </div>
        <p v-if="bulkTarget" class="fa-sub num">
          当前目标：{{ bulkTarget.name }} · {{ platforms[bulkTarget.platform] }} · {{ owners[bulkTarget.owner] }}。只会提交页面当前搜索结果中明确勾选的 {{ selectedBulkSources.length }} 个来源。
        </p>
      </section>

      <div v-if="batch && !shownSources.length && !loading" class="empty">
        <p>没有匹配的来源流。</p>
      </div>

      <div v-if="shownSources.length" class="fa-source-list">
        <article v-for="source in shownSources" :key="source.source_key" class="source-row">
          <div class="source-main">
            <div class="source-title-row">
              <span class="fa-pill platform">{{ platforms[source.platform] }}</span>
              <h3>{{ source.file }}</h3>
            </div>
            <p class="fa-sub num">{{ source.sheet || 'CSV' }} · {{ source.observation_count }} 份观察 · {{ source.group_count }} 个编号方向组</p>
            <span class="source-state-pill" :class="sourceTone(source)">{{ sourceState(source) }}</span>
          </div>
          <div class="source-actions">
            <label v-if="bulkTarget" class="bulk-check">
              <input
                type="checkbox"
                :checked="bulkSelectionMatches(source)"
                :disabled="busy || loading || !bulkEligible(source)"
                :aria-label="'选择 ' + source.file + ' 用于批量归属'"
                @change="toggleBulkSource(source, ($event.target as HTMLInputElement).checked)"
              />
              <span>批量归属</span>
            </label>
            <label class="fa-select-field">
              <span>归属账户</span>
              <select
                :value="sourceChoice(source)"
                :disabled="busy || loading"
                :aria-label="source.file + ' 的归属账户'"
                @change="choose(source, ($event.target as HTMLSelectElement).value)"
              >
                <option value="">尚未归属</option>
                <option v-for="account in accountOptions(source)" :key="account.id" :value="account.id" :disabled="!account.active">
                  {{ accountLabel(account) }}
                </option>
              </select>
            </label>
            <div class="source-btns">
              <button type="button" class="primary fa-btn" :disabled="busy || loading || !dirty[source.source_key]" @click="saveSource(source)">
                {{ busy ? '保存中…' : '保存归属' }}
              </button>
              <button type="button" class="secondary fa-btn" :disabled="busy || loading || !source.binding?.account_id" @click="saveSource(source, true)">解除</button>
              <button v-if="source.binding" type="button" class="text-button" :disabled="loading" @click="showHistory('finance_source_account', source.binding.id, source.file + ' 的归属历史')">
                历史
              </button>
            </div>
          </div>
        </article>
      </div>
    </section>

    <Transition name="modal-pop">
      <div v-if="bulkPreview" class="modal-backdrop bulk-preview" @click.self="!busy && (bulkPreview = false)">
        <section class="modal account-modal" role="dialog" aria-modal="true" aria-labelledby="bulk-preview-title">
          <header class="fa-modal-head">
            <h2 id="bulk-preview-title">确认批量来源归属</h2>
            <button type="button" class="text-button" :disabled="busy" @click="bulkPreview = false">关闭</button>
          </header>
          <div class="bulk-preview-body">
            <p class="num">
              将把以下 {{ selectedBulkSources.length }} 个来源归属到 <strong>{{ bulkTarget?.name }}</strong>（{{ platforms[bulkTarget?.platform as Platform] }} · {{ owners[bulkTarget?.owner as Owner] }}）。
            </p>
            <p class="fa-sub">这次只写来源归属，不会创建正式账户、推断“本人”，或改动原始账单。</p>
            <ul>
              <li v-for="source in selectedBulkSources" :key="source.source_key" class="num">
                <strong>{{ source.file }}</strong> · {{ source.sheet || 'CSV' }}（{{ platforms[source.platform] }}，{{ source.observation_count }} 份观察）
              </li>
            </ul>
            <p v-if="!selectedBulkSources.length" class="form-error">当前搜索或目标账户已改变，没有可提交的来源；请关闭预览后重新选择。</p>
            <footer>
              <button type="button" class="primary fa-btn num" :disabled="busy || !selectedBulkSources.length" @click="saveBulk">
                {{ busy ? '保存中…' : '最终保存这 ' + selectedBulkSources.length + ' 个归属' }}
              </button>
            </footer>
          </div>
        </section>
      </div>
    </Transition>

    <Transition name="modal-pop">
      <div v-if="edit" class="modal-backdrop account-edit" @click.self="closeEdit">
        <section class="modal account-modal" role="dialog" aria-modal="true" aria-labelledby="account-title">
          <header class="fa-modal-head">
            <h2 id="account-title">{{ edit.id ? '编辑账户' : '添加账户' }}</h2>
            <button type="button" class="text-button" :disabled="busy" @click="closeEdit">关闭</button>
          </header>
          <form class="fa-modal-form" @submit.prevent="saveAccount">
            <label>
              平台
              <select v-model="edit.platform" :disabled="busy" aria-label="账户平台">
                <option value="wechat">微信</option>
                <option value="alipay">支付宝</option>
              </select>
            </label>
            <p v-if="edit.id" class="fa-sub">若已有来源绑定，服务会拒绝平台修改并保留当前表单。</p>
            <label>
              账户名称
              <input v-model="edit.name" required maxlength="120" :disabled="busy" aria-label="账户名称" />
            </label>
            <label>
              所有人
              <select v-model="edit.owner" :disabled="busy" aria-label="账户所有人">
                <option v-for="(label, key) in owners" :key="key" :value="key">{{ label }}</option>
              </select>
            </label>
            <label>
              说明
              <textarea v-model="edit.notes" maxlength="1000" rows="3" :disabled="busy" aria-label="账户说明" />
            </label>
            <label class="finance-check">
              <input v-model="edit.active" type="checkbox" :disabled="busy" />
              <span>启用此账户</span>
            </label>
            <p class="fa-sub">并发更新不会覆盖未保存内容；重新读取后可与最新版本比较。</p>
            <p v-if="error" class="form-error" role="alert">{{ error }}</p>
            <footer>
              <button type="submit" class="primary fa-btn" :disabled="busy">{{ busy ? '保存中…' : '保存账户' }}</button>
            </footer>
          </form>
        </section>
      </div>
    </Transition>

    <Transition name="modal-pop">
      <div v-if="history" class="modal-backdrop account-history" @click.self="history = null">
        <section class="modal account-modal" role="dialog" aria-modal="true" aria-labelledby="account-history-title">
          <header class="fa-modal-head">
            <h2 id="account-history-title">{{ history.title }}</h2>
            <button type="button" class="text-button" @click="history = null">关闭</button>
          </header>
          <div v-if="!history.items.length" class="empty">
            <p>暂时没有可显示的修订。</p>
          </div>
          <div v-else class="fa-history-list">
            <article v-for="item in history.items" :key="item.revision" class="history-row">
              <div class="fa-history-top">
                <h3 class="num">版本 {{ item.revision }}</h3>
                <span class="fa-sub num">{{ localTime(item.created_at) }}</span>
              </div>
              <dl v-if="history.kind === 'finance_account'" class="fa-dl">
                <dt>平台</dt>
                <dd>{{ platforms[text(item.snapshot.platform) as Platform] || text(item.snapshot.platform) }}</dd>
                <dt>账户名称</dt>
                <dd>{{ text(item.snapshot.name) }}</dd>
                <dt>所有人</dt>
                <dd>{{ owners[text(item.snapshot.owner) as Owner] || text(item.snapshot.owner) }}</dd>
                <dt>状态</dt>
                <dd>{{ item.snapshot.active === false ? '已停用' : '已启用' }}</dd>
                <dt>说明</dt>
                <dd>{{ text(item.snapshot.notes) }}</dd>
              </dl>
              <dl v-else class="fa-dl">
                <dt>来源归属</dt>
                <dd>{{ historicalAccount(item.snapshot) }}</dd>
              </dl>
            </article>
          </div>
        </section>
      </div>
    </Transition>
  </div>
</template>

<style scoped>
.finance-accounts-wrap {
  display: grid;
  gap: var(--space-4);
}
.fa-scope-note {
  margin: 0;
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface-2);
  color: var(--ink-2);
  font-size: var(--text-xs);
  line-height: 1.65;
}
.fa-eyebrow {
  margin: 0 0 var(--space-1);
  font-size: var(--text-xs);
  font-weight: 700;
  letter-spacing: .16em;
  color: var(--ink-3);
}
.fa-sub {
  margin: 0;
  color: var(--ink-3);
  font-size: var(--text-xs);
  line-height: 1.6;
}
.num {
  font-variant-numeric: tabular-nums;
}
.account-directory,
.source-accounts {
  padding: var(--space-5);
  display: grid;
  gap: var(--space-4);
}
.account-directory .section-heading,
.source-accounts .section-heading {
  margin-bottom: 0;
}
.account-directory h2,
.source-accounts h2 {
  margin: 0 0 var(--space-1);
  font-size: var(--text-xl);
}
.fa-head-actions {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}
.fa-btn {
  transition: transform var(--motion-fast) var(--motion-ease-spring), border-color var(--motion-fast) var(--motion-ease), background var(--motion-fast) var(--motion-ease);
}
.fa-btn:active:not(:disabled) {
  transform: scale(.97);
}
.fa-card-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(min(100%, 270px), 1fr));
  gap: var(--space-3);
}
.fa-account-card {
  display: grid;
  align-content: start;
  gap: var(--space-3);
  padding: var(--space-4);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface-2);
  transition: transform var(--motion-control) var(--motion-ease-spring), border-color var(--motion-fast) var(--motion-ease), box-shadow var(--motion-control) var(--motion-ease);
}
.fa-account-card:hover {
  transform: translateY(-2px);
  border-color: var(--line-strong);
  box-shadow: var(--shadow-sm);
}
.fa-account-card.inactive {
  opacity: .72;
}
.fa-card-top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-2);
}
.fa-card-top h3 {
  margin: 0;
  font-size: var(--text-md);
  color: var(--ink);
  overflow-wrap: anywhere;
}
.fa-status {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: var(--text-xs);
  color: var(--ink-3);
  white-space: nowrap;
}
.fa-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--ink-4);
}
.fa-dot.active {
  background: var(--success);
}
.fa-badges {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.fa-pill {
  display: inline-flex;
  align-items: center;
  padding: 2px var(--space-2);
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 600;
}
.fa-pill.platform {
  background: var(--accent-soft);
  color: var(--accent-ink);
}
.fa-pill.self {
  background: var(--signal-soft);
  color: var(--signal-ink);
}
.fa-notes {
  margin: 0;
  color: var(--ink-2);
  font-size: var(--text-xs);
  line-height: 1.6;
  overflow-wrap: anywhere;
}
.fa-card-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-2);
  padding-top: var(--space-2);
  border-top: 1px solid var(--line-soft);
}
.fa-summary-strip {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.fa-metric-pill {
  display: inline-flex;
  align-items: baseline;
  gap: 6px;
  padding: var(--space-1) var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-pill);
  background: var(--surface-2);
  color: var(--ink-2);
  font-size: var(--text-xs);
}
.fa-metric-pill b {
  color: var(--ink);
  font-weight: 650;
}
.fa-metric-pill.ok {
  border-color: var(--success-line);
  background: var(--success-bg);
  color: var(--success);
}
.fa-metric-pill.ok b {
  color: var(--success);
}
.fa-search-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--space-3);
}
.fa-search-bar input {
  flex: 1 1 240px;
  min-width: 0;
  min-height: 36px;
  padding: var(--space-1) var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: var(--text-sm);
}
.fa-search-bar span {
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.bulk-assignment {
  padding: var(--space-4);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface-2);
  display: grid;
  gap: var(--space-3);
}
.bulk-copy h3 {
  margin: 0 0 var(--space-1);
  font-size: var(--text-md);
}
.bulk-controls {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.fa-select-field {
  display: grid;
  gap: var(--space-1);
  min-width: 230px;
}
.fa-select-field span {
  font-size: var(--text-xs);
  font-weight: 600;
  color: var(--ink-2);
}
.fa-select-field select {
  width: 100%;
  min-height: 36px;
  padding: var(--space-1) var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: var(--text-sm);
}
.bulk-btns,
.source-btns {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.fa-source-list {
  display: grid;
  gap: var(--space-2);
}
.source-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--space-4);
  padding: var(--space-4);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface);
  transition: border-color var(--motion-fast) var(--motion-ease), background var(--motion-fast) var(--motion-ease);
}
.source-row:hover {
  border-color: var(--line-strong);
  background: var(--surface-2);
}
.source-main {
  display: grid;
  gap: var(--space-1);
  min-width: 0;
  overflow-wrap: anywhere;
}
.source-title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.source-title-row h3 {
  margin: 0;
  font-size: var(--text-sm);
  color: var(--ink);
}
.source-state-pill {
  justify-self: start;
  padding: 2px var(--space-2);
  border-radius: var(--radius-pill);
  font-size: var(--text-xs);
  font-weight: 600;
  background: var(--surface-3);
  color: var(--ink-3);
}
.source-state-pill.ok {
  background: var(--success-bg);
  color: var(--success);
}
.source-state-pill.warning {
  background: var(--warning-bg);
  color: var(--warning);
}
.source-actions {
  display: flex;
  align-items: flex-end;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.bulk-check {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: var(--text-xs);
  font-weight: 600;
  color: var(--ink-2);
  padding-bottom: var(--space-2);
}
.bulk-check input {
  width: auto;
}
.modal-backdrop {
  position: fixed;
  inset: 0;
  background: var(--overlay);
  -webkit-backdrop-filter: blur(6px);
  backdrop-filter: blur(6px);
  z-index: 120;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: var(--space-5);
}
.account-modal {
  max-height: 90vh;
  overflow-y: auto;
  width: min(680px, 100%);
  padding: 0 0 var(--space-5);
  border-radius: var(--radius-xl);
  background: var(--surface);
  box-shadow: var(--shadow-pop);
}
.fa-modal-head {
  position: sticky;
  top: 0;
  z-index: 2;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-4);
  padding: var(--space-5) var(--space-6);
  background: var(--surface);
  border-bottom: 1px solid var(--line-soft);
}
.fa-modal-head h2 {
  margin: 0;
  font-size: var(--text-xl);
}
.bulk-preview-body,
.fa-modal-form,
.fa-history-list {
  padding: var(--space-4) var(--space-6) 0;
  display: grid;
  gap: var(--space-3);
}
.bulk-preview-body p {
  margin: 0;
  font-size: var(--text-sm);
}
.bulk-preview-body ul {
  margin: 0;
  padding-left: var(--space-5);
  max-height: 42vh;
  overflow-y: auto;
  font-size: var(--text-xs);
  color: var(--ink-2);
}
.bulk-preview-body li {
  margin: var(--space-2) 0;
  overflow-wrap: anywhere;
}
.fa-modal-form label {
  margin: 0;
}
.finance-check {
  display: inline-flex;
  flex-direction: row !important;
  align-items: center;
  gap: var(--space-2);
}
.finance-check input {
  width: auto;
}
.history-row {
  padding: var(--space-4);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface-2);
  display: grid;
  gap: var(--space-2);
}
.fa-history-top {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--space-3);
}
.fa-history-top h3 {
  margin: 0;
  font-size: var(--text-md);
}
.fa-dl {
  display: grid;
  grid-template-columns: 100px minmax(0, 1fr);
  gap: var(--space-1) var(--space-3);
  margin: 0;
  font-size: var(--text-sm);
}
.fa-dl dt {
  color: var(--ink-3);
  font-size: var(--text-xs);
}
.fa-dl dd {
  margin: 0;
  color: var(--ink);
  overflow-wrap: anywhere;
}
.fa-fade-enter-active,
.fa-fade-leave-active {
  transition: opacity var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease);
}
.fa-fade-enter-from,
.fa-fade-leave-to {
  opacity: 0;
  transform: translateY(-4px);
}
.modal-pop-enter-active,
.modal-pop-leave-active {
  transition: opacity var(--motion-control) var(--motion-ease);
}
.modal-pop-enter-active .modal,
.modal-pop-leave-active .modal {
  transition: transform var(--motion-control) var(--motion-ease-spring), opacity var(--motion-control) var(--motion-ease);
}
.modal-pop-enter-from,
.modal-pop-leave-to {
  opacity: 0;
}
.modal-pop-enter-from .modal,
.modal-pop-leave-to .modal {
  opacity: 0;
  transform: translateY(10px) scale(.97);
}
@media (max-width: 750px) {
  .source-row {
    flex-direction: column;
    align-items: stretch;
  }
  .source-actions {
    align-items: stretch;
  }
  .fa-select-field {
    min-width: 0;
    flex: 1 1 100%;
  }
}
@media (max-width: 650px) {
  .account-directory,
  .source-accounts {
    padding: var(--space-4);
  }
  .modal-backdrop {
    padding: var(--space-3);
    align-items: flex-end;
  }
  .fa-modal-head,
  .bulk-preview-body,
  .fa-modal-form,
  .fa-history-list {
    padding-left: var(--space-4);
    padding-right: var(--space-4);
  }
}
@media (prefers-reduced-motion: reduce) {
  .finance-accounts-wrap *,
  .finance-accounts-wrap *::before,
  .finance-accounts-wrap *::after {
    animation: none !important;
    transition: none !important;
  }
}
</style>
