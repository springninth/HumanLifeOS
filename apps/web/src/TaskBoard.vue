<script setup lang="ts">
import { computed } from 'vue'
import type { Item } from './api'
import Icon from './Icon.vue'

const props=defineProps<{tasks:Item[];projects:Item[];busy:boolean;scope:'open'|'all'|'done'}>()
const emit=defineEmits<{open:[id:string];edit:[item:Item];status:[item:Item,status:string]}>()
const columns=[{id:'todo',label:'待开始'},{id:'doing',label:'进行中'},{id:'done',label:'已完成'}] as const
const visibleColumns=computed(()=>columns.filter(column=>props.scope==='all'||(props.scope==='done'?column.id==='done':column.id!=='done')))
const projectNames=computed(()=>new Map(props.projects.map(p=>[p.id,p.title||'未命名项目'] as const)))
const today=computed(()=>new Date().toLocaleDateString('sv-SE'))
const grouped=computed(()=>{
  const map:Record<string,Item[]>={todo:[],doing:[],done:[]}
  for(const task of props.tasks){
    const key=task.status
    if(key)(map[key]||(map[key]=[])).push(task)
  }
  return map
})
function urgency(task:Item){
  if(task.status==='done'||!task.planned_date)return ''
  return task.planned_date<today.value?'overdue':task.planned_date===today.value?'today':''
}
function dateLabel(date?:string|null){
  if(!date)return '未设日期'
  if(date===today.value)return '今天'
  if(!/^\d{4}-\d{2}-\d{2}$/.test(date))return date
  const [,m,d]=date.split('-')
  const label=`${Number(m)}月${Number(d)}日`
  return date<today.value?`已逾期 · ${label}`:label
}
</script>

<template>
  <div :class="['task-board','work-board',`work-board-n${visibleColumns.length}`,{'work-board-single':scope==='done'}]" aria-label="任务看板">
    <section v-for="column in visibleColumns" :key="column.id" :class="['board-column','work-board-column',`column-${column.id}`]" :aria-label="column.label">
      <h3><span :class="['board-dot',column.id]" aria-hidden="true"></span>{{column.label}}<span class="board-count">{{(grouped[column.id]||[]).length}}</span></h3>
      <TransitionGroup tag="div" name="board-card" class="board-cards">
        <article v-for="task in (grouped[column.id]||[])" :key="task.id" :class="['board-card','work-board-card',urgency(task)?`is-${urgency(task)}`:'']">
          <div class="work-board-card-heading">
            <button type="button" class="board-title" @click="emit('open',task.id)">{{task.title||'未命名任务'}}</button>
            <button type="button" class="work-board-edit" :aria-label="'编辑任务：'+task.title" @click="emit('edit',task)"><Icon name="edit" :size="15"/></button>
          </div>
          <p v-if="task.notes" class="board-notes">{{task.notes}}</p>
          <span class="board-project"><Icon name="folder" :size="13"/>{{task.project_id?(projectNames.get(task.project_id)||'关联项目'):'独立任务'}}</span>
          <footer><span :class="['board-date',{overdue:urgency(task)==='overdue',today:urgency(task)==='today'}]">{{dateLabel(task.planned_date)}}</span>
            <select :value="task.status" :disabled="busy" :aria-label="'更改任务状态：'+(task.title||'未命名任务')" @change="emit('status',task,($event.target as HTMLSelectElement).value)">
              <option v-for="s in columns" :key="s.id" :value="s.id">{{s.label}}</option>
            </select>
          </footer>
        </article>
      </TransitionGroup>
      <Transition name="board-fade">
        <div v-if="!(grouped[column.id]||[]).length" class="board-empty">这里暂时没有任务</div>
      </Transition>
    </section>
  </div>
</template>

<style scoped>
.work-board.work-board-n3 { grid-template-columns: repeat(3,minmax(0,1fr)); align-items: start; }
.work-board.work-board-n2 { grid-template-columns: repeat(2,minmax(0,1fr)); align-items: start; }
.work-board.work-board-n1 { grid-template-columns: minmax(0,1fr); align-items: start; }
@media (max-width:880px) { .work-board.work-board-n3,.work-board.work-board-n2 { grid-template-columns: minmax(0,1fr); } }
.work-board-column { position: relative; display: flex; flex-direction: column; min-width: 0; }
.work-board-column h3 { padding-bottom: var(--space-3); margin-bottom: var(--space-3); font-weight: 700; letter-spacing: -.01em; }
.board-dot.todo { background: var(--ink-4); }
.board-dot.doing { background: var(--warning-solid); }
.board-dot.done { background: var(--success); }
.work-board-column .board-count {
  min-width: 24px; padding: 1px var(--space-2); border-radius: var(--radius-pill); background: var(--surface);
  border: 1px solid var(--line); color: var(--ink-2); text-align: center; font-variant-numeric: tabular-nums;
}
.board-cards { position: relative; display: flex; flex-direction: column; min-height: 0; }
.work-board-card {
  position: relative; margin-bottom: var(--space-2); overflow: hidden;
  transition: border-color var(--motion-control) var(--motion-ease), box-shadow var(--motion-control) var(--motion-ease), transform var(--motion-control) var(--motion-ease-spring);
}
/* Urgency: a quiet edge marker, not an alarm. */
.work-board-card::before { content: ''; position: absolute; left: 0; top: var(--space-3); bottom: var(--space-3); width: 3px; border-radius: var(--radius-pill); background: transparent; transition: background-color var(--motion-control) var(--motion-ease); }
.work-board-card.is-overdue::before { background: var(--danger); }
.work-board-card.is-today::before { background: var(--signal-ink); }
.work-board-card .board-title { transition: color var(--motion-fast) var(--motion-ease); cursor: pointer; }
.work-board-edit { cursor: pointer; opacity: .55; transition: opacity var(--motion-control) var(--motion-ease), background-color var(--motion-control) var(--motion-ease), color var(--motion-control) var(--motion-ease), transform var(--motion-fast) var(--motion-ease); }
.work-board-card:hover .work-board-edit,.work-board-edit:focus-visible { opacity: 1; }
.work-board-edit:active { transform: scale(.92); }
.board-date { display: inline-flex; align-items: center; padding: 2px var(--space-2); border-radius: var(--radius-pill); font-variant-numeric: tabular-nums; }
.board-date.overdue { background: var(--danger-bg); color: var(--danger); font-weight: 700; }
.board-date.today { background: var(--signal-soft); color: var(--signal-ink); font-weight: 700; }
.work-board-card select { cursor: pointer; transition: border-color var(--motion-control) var(--motion-ease); }
.work-board-card .board-title:focus-visible,.work-board-edit:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; }
@media (hover:hover) and (pointer:fine) {
  .work-board-card:hover { transform: translateY(-2px); border-color: var(--signal-line); box-shadow: var(--shadow-card-lift); }
}
.work-board-card:has(.board-title:active) { transform: scale(.985); box-shadow: var(--shadow-xs); }

/* Status changes: the card leaves one column and settles into the next. */
.board-card-enter-active { transition: opacity var(--motion-control) var(--motion-ease), transform var(--motion-panel) var(--motion-ease-spring); }
.board-card-leave-active { position: absolute; left: 0; right: 0; z-index: 0; transition: opacity var(--motion-fast) var(--motion-ease), transform var(--motion-fast) var(--motion-ease); }
.board-card-move { transition: transform var(--motion-panel) var(--motion-ease); }
.board-card-enter-from { opacity: 0; transform: translateY(-10px) scale(.97); }
.board-card-leave-to { opacity: 0; transform: scale(.96); }
.board-fade-enter-active,.board-fade-leave-active { transition: opacity var(--motion-control) var(--motion-ease); }
.board-fade-enter-from,.board-fade-leave-to { opacity: 0; }
.board-empty { padding: var(--space-6) var(--space-3); border: 1px dashed var(--line-strong); border-radius: var(--radius-md); }
@media (prefers-reduced-motion:reduce) {
  .work-board-card,.work-board-card::before,.work-board-card .board-title,.work-board-edit,.work-board-card select { transition: none; }
  .board-card-enter-active,.board-card-leave-active,.board-card-move,.board-fade-enter-active,.board-fade-leave-active { transition: none; }
  .work-board-card:hover,.work-board-card:active,.work-board-edit:active { transform: none; }
}
</style>
