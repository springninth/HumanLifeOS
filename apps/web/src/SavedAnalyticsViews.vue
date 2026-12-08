<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { ApiError, mutate, request } from './api'

type View = { id: string; name: string; from_date: string; to_date: string; finance_batch_id: string | null; selected_day: string | null; revision: number; created_at: string; updated_at: string; deleted_at: string | null }
const props = defineProps<{ fromDate: string; toDate: string; batchId: string; selectedDay: string; batches: { id: string }[] }>()
const emit = defineEmits<{ apply: [view: View] }>()
const items = ref<View[]>([]), busy = ref(false), error = ref(''), trash = ref(false), name = ref(''), selected = ref(''), confirmDelete = ref(''), notice = ref('')
const renameMode = ref(false)
const canSaveCurrent = () => /^\d{4}-\d{2}-\d{2}$/.test(props.fromDate) && /^\d{4}-\d{2}-\d{2}$/.test(props.toDate) && props.fromDate <= props.toDate && (!props.selectedDay || (props.selectedDay >= props.fromDate && props.selectedDay <= props.toDate))
async function refresh() {
  busy.value = true; error.value = ''
  try { items.value = (await request<{ items: View[] }>('/analytics/views?trash=' + trash.value)).items }
  catch (cause) { items.value = []; error.value = (cause as Error).message }
  finally { busy.value = false }
}
function body(viewName: string) { return { name: viewName.trim(), from_date: props.fromDate, to_date: props.toDate, finance_batch_id: props.batchId || null, selected_day: props.selectedDay || null } }
async function create() {
  if (!canSaveCurrent()) { error.value = '请先查看有效日期范围，并确保选中日期位于范围内。'; return }
  if (!name.value.trim()) { error.value = '请先填写视图名称。'; return }
  busy.value = true; error.value = ''; notice.value = ''
  try { await mutate('/analytics/views', 'POST', body(name.value)); name.value = ''; await refresh() }
  catch (cause) { error.value = (cause as Error).message }
  finally { busy.value = false }
}
async function update(view: View, renameOnly = false) {
  if (!renameOnly && !canSaveCurrent()) { error.value = '请先查看有效日期范围，并确保选中日期位于范围内。'; return }
  const nextName = name.value.trim() || view.name
  busy.value = true; error.value = ''; notice.value = ''
  try {
    await mutate('/analytics/views/' + view.id, 'PUT', renameOnly ? { name: nextName, from_date: view.from_date, to_date: view.to_date, finance_batch_id: view.finance_batch_id, selected_day: view.selected_day } : body(nextName), view.revision)
    name.value = ''; selected.value = ''; renameMode.value = false; await refresh()
  } catch (cause) {
    if (cause instanceof ApiError && cause.status === 412) { error.value = '该视图已在别处修改。你的名称输入仍保留；刷新列表后比较再操作。'; notice.value = '版本冲突' }
    else error.value = (cause as Error).message
  } finally { busy.value = false }
}
async function remove(view: View) {
  busy.value = true; error.value = ''
  try {
    await mutate('/analytics/views/' + view.id, 'DELETE', {}, view.revision)
    if (selected.value === view.id) { selected.value = ''; name.value = ''; renameMode.value = false }
    confirmDelete.value = ''; await refresh()
  }
  catch (cause) { error.value = cause instanceof ApiError && cause.status === 412 ? '视图版本已变化，请刷新后重试。' : (cause as Error).message }
  finally { busy.value = false }
}
async function restore(view: View) {
  busy.value = true; error.value = ''
  try { await mutate('/analytics/views/' + view.id + '/restore', 'POST', {}, view.revision); await refresh() }
  catch (cause) { error.value = cause instanceof ApiError && cause.status === 412 ? '视图版本已变化，请刷新后重试。' : (cause as Error).message }
  finally { busy.value = false }
}
function apply(view: View) {
  if (view.finance_batch_id && !props.batches.some(batch => batch.id === view.finance_batch_id)) { error.value = '视图关联的账单批次当前不可用。请选择其他视图。'; return }
  error.value = ''; emit('apply', view)
}
onMounted(refresh)
</script>

<template>
  <section class="saved-views" aria-label="我的分析视图">
    <header><h3>我的分析视图</h3><div><button type="button" :disabled="busy" @click="void refresh()">刷新列表</button> <button type="button" :disabled="busy" @click="trash = !trash; selected = ''; name = ''; renameMode = false; confirmDelete = ''; error = ''; void refresh()">{{ trash ? '返回当前列表' : '查看回收站' }}</button></div></header>
    <p class="saved-views-help">保存当前已查看的固定日期范围{{ batchId ? '、账单批次' : '' }}{{ selectedDay ? '和选中日期' : '' }}；最近 90 天等快捷范围会固定为当前日期，不会随时间滚动。</p>
    <p v-if="error" class="saved-views-error" role="alert">{{ error }} <button v-if="notice" type="button" :disabled="busy" @click="void refresh()">刷新列表</button></p>
    <p v-if="busy" class="saved-views-muted">正在处理…</p>
    <p v-else-if="!error && !items.length" class="saved-views-muted">{{ trash ? '回收站为空。' : '还没有保存的分析视图。' }}</p>
    <ul v-else><li v-for="view in items" :key="view.id">
      <button class="view-open" type="button" :disabled="busy || trash" @click="apply(view)"><strong>{{ view.name }}</strong><span>{{ view.from_date }} 至 {{ view.to_date }}</span><small>{{ view.finance_batch_id ? '含指定账单批次' : '不纳入账单' }}{{ view.selected_day ? ' · ' + view.selected_day : '' }}</small></button>
      <template v-if="!trash"><button type="button" :disabled="busy" @click="selected = view.id; name = view.name; renameMode = true">改名</button><button type="button" :disabled="busy || !canSaveCurrent()" @click="selected = view.id; name = view.name; renameMode = false; void update(view)">用已查看范围更新</button><button type="button" :disabled="busy" @click="confirmDelete = view.id">删除</button></template>
      <button v-else type="button" :disabled="busy" @click="void restore(view)">恢复</button>
      <span v-if="confirmDelete === view.id" class="delete-confirm">确定移入回收站？ <button type="button" :disabled="busy" @click="void remove(view)">确认删除</button><button type="button" @click="confirmDelete = ''">取消</button></span>
    </li></ul>
    <form v-if="!trash" class="saved-views-create" @submit.prevent="selected ? (items.find(v => v.id === selected) && update(items.find(v => v.id === selected)!, renameMode)) : create()">
      <input v-model="name" maxlength="80" aria-label="分析视图名称" placeholder="视图名称，例如：春季生活回顾" :disabled="busy" />
      <button type="submit" :disabled="busy || (!selected && !canSaveCurrent()) || (!!selected && !renameMode && !canSaveCurrent())">{{ selected ? (renameMode ? '保存名称' : '用已查看范围更新所选视图') : '保存当前视图' }}</button>
      <button v-if="selected" type="button" :disabled="busy" @click="selected = ''; name = ''; renameMode = false">取消选中</button>
    </form>
  </section>
</template>

<style scoped>
.saved-views{
  margin:0 0 var(--space-5);
  padding:var(--space-4) var(--space-5);
  border:1px solid var(--line);
  border-radius:var(--radius-lg);
  background:var(--surface);
  box-shadow:var(--shadow-xs);
  color:var(--ink-2);
  font-size:var(--text-xs);
}
.saved-views header{
  display:flex;
  align-items:center;
  justify-content:space-between;
  gap:var(--space-3);
  flex-wrap:wrap;
}
.saved-views header>div{
  display:flex;
  align-items:center;
  gap:var(--space-2);
}
.saved-views h3{
  margin:0;
  font-size:var(--text-md);
  font-weight:700;
  color:var(--ink);
}
.saved-views button{
  min-height:32px;
  padding:0 var(--space-3);
  border:1px solid var(--line);
  border-radius:var(--radius-sm);
  background:var(--surface);
  color:var(--ink-2);
  font-size:var(--text-xs);
  font-weight:550;
  cursor:pointer;
}
.saved-views button:hover:not(:disabled){
  border-color:var(--line-strong);
  background:var(--surface-2);
  color:var(--ink);
}
.saved-views button:disabled{opacity:.55;cursor:wait}
.saved-views-help,.saved-views-muted{
  margin:var(--space-2) 0;
  color:var(--ink-3);
  line-height:1.6;
}
.saved-views ul{list-style:none;padding:0;margin:var(--space-2) 0}
.saved-views li{
  display:flex;
  align-items:center;
  gap:var(--space-2);
  flex-wrap:wrap;
  padding:var(--space-2) 0;
  border-top:1px solid var(--line-soft);
}
.saved-views .view-open{
  display:grid;
  gap:2px;
  min-width:220px;
  margin-right:auto;
  padding:var(--space-2) var(--space-3);
  border-color:var(--line-soft);
  background:var(--surface-2);
  text-align:left;
  font-variant-numeric:tabular-nums;
}
.saved-views .view-open:hover:not(:disabled){
  border-color:var(--accent-line);
  background:var(--accent-soft);
}
.view-open strong{color:var(--ink);font-size:var(--text-sm)}
.view-open span,.view-open small{font-size:var(--text-xs);color:var(--ink-3)}
.saved-views-create{
  display:flex;
  gap:var(--space-2);
  flex-wrap:wrap;
  margin-top:var(--space-3);
  padding-top:var(--space-3);
  border-top:1px solid var(--line-soft);
}
.saved-views-create input{
  min-width:200px;
  flex:1;
  min-height:36px;
  padding:0 var(--space-3);
  border:1px solid var(--line);
  border-radius:var(--radius-sm);
  background:var(--surface-2);
  color:var(--ink);
  font-size:var(--text-sm);
}
.saved-views-create button[type=submit]{
  border-color:var(--accent-line);
  background:var(--accent-soft);
  color:var(--accent-ink);
  font-weight:650;
}
.saved-views-error{color:var(--danger);line-height:1.5}
.delete-confirm{color:var(--warning);display:inline-flex;align-items:center;gap:var(--space-1)}
.saved-views-error button{margin-left:var(--space-2)}
</style>
