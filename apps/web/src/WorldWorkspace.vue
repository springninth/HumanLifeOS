<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import Icon from './Icon.vue'
import type { Item } from './api'

const props = defineProps<{ projects: Item[]; tasks: Item[] }>()
const emit = defineEmits<{
  (event: 'navigate', page: 'projects' | 'collections' | 'steam'): void
  (event: 'project', id: string): void
  (event: 'task', id: string): void
}>()

type TaskFilter = 'all' | 'due' | 'doing'
const today = new Date().toLocaleDateString('sv-SE')
const taskFilter = ref<TaskFilter>('all')
// Progress bars grow from zero once mounted, so the page "settles" instead of popping in.
const settled = ref(false)
onMounted(() => requestAnimationFrame(() => { settled.value = true }))

const activeProjects = computed(() => props.projects
  .filter(project => !project.deleted_at && project.status === 'active')
  .sort((a, b) => (b.updated_at || '').localeCompare(a.updated_at || '')))
const liveTasks = computed(() => props.tasks.filter(task =>
  !task.deleted_at && task.status !== 'cancelled' && task.status !== 'archived'))
const unfinishedTasks = computed(() => liveTasks.value.filter(task => task.status !== 'done'))
const completedTasks = computed(() => liveTasks.value.filter(task => task.status === 'done'))
const overdueCount = computed(() => unfinishedTasks.value.filter(task => task.planned_date && task.planned_date < today).length)
const highlights = computed(() => activeProjects.value.slice(0, 4))
const sortedTasks = computed(() => [...unfinishedTasks.value].sort((a, b) => {
  const aDate = a.planned_date || '9999-12-31'
  const bDate = b.planned_date || '9999-12-31'
  if (aDate !== bDate) return aDate.localeCompare(bDate)
  if (a.status !== b.status) return a.status === 'doing' ? -1 : b.status === 'doing' ? 1 : 0
  return (a.created_at || '').localeCompare(b.created_at || '')
}))
const dueTasks = computed(() => sortedTasks.value.filter(task => task.planned_date && task.planned_date <= today))
const doingTasks = computed(() => sortedTasks.value.filter(task => task.status === 'doing'))
const filterOptions = computed(() => [
  { id: 'all' as const, label: '全部', count: sortedTasks.value.length },
  { id: 'due' as const, label: '今天与逾期', count: dueTasks.value.length },
  { id: 'doing' as const, label: '进行中', count: doingTasks.value.length },
])
const nextTasks = computed(() => {
  const source = taskFilter.value === 'due' ? dueTasks.value : taskFilter.value === 'doing' ? doingTasks.value : sortedTasks.value
  return source.slice(0, 6)
})
const projectNames = computed(() => new Map(props.projects
  .filter(project => !project.deleted_at)
  .map(project => [project.id, project.title || '未命名项目'] as const)))
function projectProgress(id: string) {
  const list = liveTasks.value.filter(task => task.project_id === id)
  const done = list.filter(task => task.status === 'done').length
  return { total: list.length, done, percent: list.length ? Math.round(done / list.length * 100) : 0 }
}
function taskUrgency(task: Item) {
  if (!task.planned_date) return 'undated'
  return task.planned_date < today ? 'overdue' : task.planned_date === today ? 'today' : 'upcoming'
}
function taskDateLabel(task: Item) {
  const date = task.planned_date
  if (!date) return '未设日期'
  if (date === today) return '今天'
  if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) return date
  const [, month, day] = date.split('-')
  const humanDate = (date.slice(0, 4) === today.slice(0, 4) ? '' : date.slice(0, 4) + '年') +
    Number(month) + '月' + Number(day) + '日'
  return date < today ? '已逾期 · ' + humanDate : humanDate
}
const rooms = [
  { id: 'collections', icon: 'box', title: '物品与足迹', description: '收藏、购买、去过的地方，以及与它们有关的记录。', detail: '走进我的收藏' },
  { id: 'steam', icon: 'game', title: '游戏与 Steam', description: '整理游戏资料、游玩经历，以及来自本机的 Steam 快照。', detail: '查看游戏经历' },
] as const
</script>

<template>
  <section class="world-space">
    <header class="world-hero">
      <div class="world-intro">
        <p class="world-eyebrow">THE THINGS THAT MAKE A LIFE</p>
        <h1>我的世界<span class="world-period" aria-hidden="true">.</span></h1>
        <p class="world-lead">在意的事、推进的计划、收藏与经历，在这里找到各自的位置。</p>
        <button class="world-entry-link" type="button" @click="emit('navigate', 'projects')">
          浏览项目与任务 <Icon name="arrow" :size="16" />
        </button>
      </div>
      <div class="world-summary" aria-label="当前项目与任务概况">
        <div><strong>{{ activeProjects.length }}</strong><span>进行中项目</span></div>
        <div><strong>{{ unfinishedTasks.length }}</strong><span>未完成任务</span></div>
        <div v-if="overdueCount" class="is-alert"><strong>{{ overdueCount }}</strong><span>已过计划日期</span></div>
      </div>
    </header>

    <div class="world-bento">
      <section class="world-section world-section-projects" aria-labelledby="world-projects-heading">
        <div class="world-section-head">
          <div>
            <p class="world-eyebrow">ONGOING / 01</p>
            <h2 id="world-projects-heading">正在推进</h2>
            <p class="world-section-description">每个项目都有自己的过程，不只是一张任务清单。</p>
          </div>
          <button class="world-more" type="button" @click="emit('navigate','projects')">全部项目 <Icon name="arrow" :size="16" /></button>
        </div>
        <div v-if="highlights.length" class="world-projects">
          <button v-for="(project, index) in highlights" :key="project.id" class="world-project" type="button"
            :style="{ '--enter-index': index }"
            :aria-label="'打开项目：'+(project.title||'未命名项目')" @click="emit('project', project.id)">
            <span class="world-project-top">
              <span class="world-project-icon"><Icon name="folder" :size="20" /></span>
              <span class="world-project-status"><span aria-hidden="true"></span>进行中</span>
            </span>
            <span class="world-project-copy">
              <strong>{{ project.title || '未命名项目' }}</strong>
              <small>{{ project.description || '打开项目，整理下一步要做的事。' }}</small>
            </span>
            <span v-if="projectProgress(project.id).total" class="world-progress">
              <span class="world-progress-label">
                <span>任务进度 · {{ projectProgress(project.id).done }} / {{ projectProgress(project.id).total }}</span>
                <span class="world-progress-percent">{{ projectProgress(project.id).percent }}%</span>
              </span>
              <span class="world-progress-track" role="progressbar" :aria-label="(project.title||'项目')+'任务完成比例'"
                :aria-valuenow="projectProgress(project.id).percent" aria-valuemin="0" aria-valuemax="100">
                <span :style="{ width: (settled ? projectProgress(project.id).percent : 0) + '%' }"></span>
              </span>
            </span>
            <span v-else class="world-project-unplanned">尚未安排具体任务</span>
            <span class="world-card-arrow">打开项目 <Icon name="arrow" :size="15" /></span>
          </button>
        </div>
        <div v-else class="world-empty">
          <span class="world-empty-symbol"><Icon name="folder" :size="19" /></span>
          <div><strong>还没有进行中的项目</strong><p>从一件真正想推进的事开始，这里会逐渐记录它的过程。</p></div>
          <button class="world-more" type="button" @click="emit('navigate','projects')">打开项目空间 <Icon name="arrow" :size="16" /></button>
        </div>
      </section>

      <section class="world-section world-section-tasks" aria-labelledby="world-tasks-heading">
        <div class="world-section-head">
          <div>
            <p class="world-eyebrow">NEXT / 02</p>
            <h2 id="world-tasks-heading">接下来</h2>
            <p class="world-section-description">从已经安排的行动里，找到下一件要做的事。</p>
          </div>
          <button class="world-more" type="button" @click="emit('navigate','projects')">全部任务 <Icon name="arrow" :size="16" /></button>
        </div>
        <div v-if="sortedTasks.length" class="world-task-panel">
          <div class="world-filter" role="group" aria-label="筛选接下来的任务">
            <button v-for="option in filterOptions" :key="option.id" type="button"
              :class="{ selected: taskFilter === option.id }" :aria-pressed="taskFilter === option.id"
              @click="taskFilter = option.id">
              {{ option.label }}<small>{{ option.count }}</small>
            </button>
          </div>
          <TransitionGroup tag="div" name="world-task" class="world-task-list">
            <button v-for="task in nextTasks" :key="task.id" class="world-task" type="button"
              :aria-label="'打开任务：'+(task.title||'未命名任务')" @click="emit('task',task.id)">
              <span :class="['world-task-mark', taskUrgency(task)]" aria-hidden="true"></span>
              <span class="world-task-main">
                <strong>{{ task.title || '未命名任务' }}</strong>
                <small>{{ task.project_id ? (projectNames.get(task.project_id) || '关联项目') : '独立任务' }}</small>
              </span>
              <span v-if="task.status === 'doing'" class="world-task-doing">进行中</span>
              <span :class="['world-task-date',taskUrgency(task)]">{{ taskDateLabel(task) }}</span>
              <Icon name="chevron" :size="16" />
            </button>
          </TransitionGroup>
          <Transition name="world-fade">
            <div v-if="!nextTasks.length" class="world-filter-empty" role="status">这个筛选下没有待办，换一个看看。</div>
          </Transition>
          <div class="world-task-footer"><span>显示最需要关注的 {{ nextTasks.length }} 项 · 已完成 {{ completedTasks.length }} 项任务</span></div>
        </div>
        <div v-else class="world-empty">
          <span class="world-empty-symbol"><Icon name="check" :size="19" /></span>
          <div><strong>暂时没有待推进的任务</strong><p>需要时可以在项目空间里安排下一步。</p></div>
          <button class="world-more" type="button" @click="emit('navigate','projects')">查看任务 <Icon name="arrow" :size="16" /></button>
        </div>
      </section>
    </div>

    <section class="world-section" aria-labelledby="world-objects-heading">
      <div class="world-section-head">
        <div>
          <p class="world-eyebrow">COLLECTION / 03</p>
          <h2 id="world-objects-heading">收藏与经历</h2>
          <p class="world-section-description">这些生活对象不一定是任务，但同样值得保留。</p>
        </div>
      </div>
      <div class="world-rooms">
        <button v-for="(room, index) in rooms" :key="room.id" class="world-room" type="button"
          :style="{ '--enter-index': index + highlights.length }"
          @click="emit('navigate', room.id)">
          <span class="world-room-badge"><Icon :name="room.icon" :size="22" /></span>
          <span class="world-room-text"><strong>{{ room.title }}</strong><small>{{ room.description }}</small></span>
          <span class="world-room-foot">{{ room.detail }} <Icon name="arrow" :size="17" /></span>
        </button>
      </div>
    </section>
  </section>
</template>

<style scoped>
.world-space { max-width: 1450px; margin: 0 auto; padding: var(--space-4) 0 var(--space-12); color: var(--ink); }
.world-hero {
  display: flex; justify-content: space-between; align-items: flex-end; gap: var(--space-8);
  padding: 0 0 var(--space-6); border-bottom: 1px solid var(--line);
}
.world-intro { min-width: 0; }
.world-eyebrow {
  display: inline-flex; align-items: center; gap: var(--space-2); margin: 0 0 var(--space-3);
  color: var(--signal-ink); font-family: var(--font-mono); font-size: var(--text-xs);
  font-weight: 650; letter-spacing: .1em;
}
.world-eyebrow::before { content: ''; width: 6px; height: 6px; background: var(--signal); border-radius: var(--radius-pill); }
.world-hero h1 { margin: 0; font-family: var(--font-display); font-size: var(--text-world-hero); line-height: 1.15; font-weight: 720; letter-spacing: -.06em; }
.world-period { color: var(--signal-ink); }
.world-lead { max-width: 48ch; margin: var(--space-3) 0 0; color: var(--ink-2); font-size: var(--text-lg); line-height: 1.8; }
.world-entry-link { display: inline-flex; align-items: center; gap: var(--space-2); margin-top: var(--space-4); padding: var(--space-1) 0; border: 0; background: none; color: var(--accent-ink); font: inherit; font-size: var(--text-sm); font-weight: 700; }
.world-entry-link svg,.world-more svg,.world-card-arrow svg,.world-room-foot svg,.world-task > svg { transition: transform var(--motion-control) var(--motion-ease); }
.world-entry-link:hover svg,.world-more:hover svg,.world-project:hover .world-card-arrow svg,.world-room:hover .world-room-foot svg { transform: translateX(4px); }
.world-summary { display: flex; flex: none; padding: var(--space-4) var(--space-5); border: 1px solid var(--line); border-radius: var(--radius-lg); background: var(--surface); box-shadow: var(--shadow-xs); }
.world-summary div { min-width: 105px; padding-inline: var(--space-4); display: grid; gap: 6px; }
.world-summary div:first-child { padding-left: 0; }
.world-summary div:last-child { padding-right: 0; }
.world-summary div + div { border-left: 1px solid var(--line); }
.world-summary strong { font-size: var(--text-world-summary); font-weight: 700; letter-spacing: -.04em; line-height: 1.1; font-variant-numeric: tabular-nums; }
.world-summary .is-alert strong { color: var(--danger); }
.world-summary span { color: var(--ink-3); font-size: var(--text-xs); white-space: nowrap; }

.world-bento { display: grid; grid-template-columns: minmax(0,1fr); gap: 0 var(--space-8); align-items: start; }
.world-section { margin-top: clamp(24px,3.5vw,40px); min-width: 0; }
.world-section-head { display: flex; align-items: flex-end; justify-content: space-between; gap: var(--space-4); margin-bottom: var(--space-4); }
.world-section-head h2 { margin: 0; font-size: var(--text-2xl); letter-spacing: -.04em; font-weight: 700; }
.world-section-head .world-eyebrow { margin-bottom: var(--space-2); }
.world-section-description { margin: var(--space-2) 0 0; font-size: var(--text-sm); color: var(--ink-3); line-height: 1.7; }
.world-more { flex: none; display: inline-flex; gap: var(--space-2); align-items: center; padding: var(--space-2) 1px; border: 0; background: none; color: var(--accent-ink); font: inherit; font-size: var(--text-sm); font-weight: 650; }
.world-more:hover { text-decoration: underline; text-underline-offset: 4px; }

/* Projects: a showcase grid. */
.world-projects { display: grid; grid-template-columns: repeat(auto-fill,minmax(min(100%,260px),1fr)); gap: var(--space-4); }
.world-project {
  position: relative; display: flex; flex-direction: column; align-items: stretch; min-width: 0; min-height: 232px; gap: var(--space-4);
  padding: var(--space-5); border: 1px solid var(--line); border-radius: var(--radius-lg);
  background: var(--surface); color: var(--ink); text-align: left; box-shadow: var(--shadow-xs);
  transition: border-color var(--motion-control) var(--motion-ease),transform var(--motion-control) var(--motion-ease-spring),box-shadow var(--motion-control) var(--motion-ease);
}
.world-project-top,.world-progress-label { display: flex; align-items: center; justify-content: space-between; gap: var(--space-3); }
.world-project-icon { display: grid; place-items: center; width: 39px; height: 39px; border-radius: var(--radius-md); background: var(--signal-soft); color: var(--signal-ink); transition: transform var(--motion-control) var(--motion-ease-spring); }
.world-project:hover .world-project-icon { transform: scale(1.06) rotate(-3deg); }
.world-project-status { display: inline-flex; align-items: center; gap: var(--space-2); color: var(--ink-3); font-size: var(--text-xs); }
.world-project-status span { position: relative; width: 7px; height: 7px; border-radius: 50%; background: var(--signal-ink); }
.world-project-status span::after { content: ''; position: absolute; inset: -4px; border-radius: 50%; background: var(--signal-ink); opacity: 0; animation: world-pulse 2.6s var(--motion-ease) infinite; }
.world-project-copy { display: grid; gap: var(--space-2); min-width: 0; }
.world-project-copy strong { font-size: var(--text-lg); font-weight: 700; letter-spacing: -.025em; overflow-wrap: anywhere; }
.world-project-copy small { display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; color: var(--ink-3); font-size: var(--text-sm); line-height: 1.65; }
.world-progress { display: grid; gap: var(--space-2); margin-top: auto; }
.world-progress-label { color: var(--ink-3); font-size: var(--text-xs); font-variant-numeric: tabular-nums; }
.world-progress-percent { color: var(--ink); font-weight: 700; }
.world-progress-track { display: block; height: 6px; border-radius: var(--radius-pill); background: var(--surface-3); overflow: hidden; }
.world-progress-track > span { display: block; height: 100%; border-radius: inherit; background: var(--signal-ink); transition: width 700ms var(--motion-ease); }
.world-project-unplanned { margin-top: auto; color: var(--ink-3); font-size: var(--text-xs); }
.world-card-arrow { display: inline-flex; align-items: center; gap: var(--space-2); color: var(--accent-ink); font-size: var(--text-xs); font-weight: 700; }

/* Tasks: a queue panel that sits beside the showcase on wide screens. */
.world-task-panel { border: 1px solid var(--line); border-radius: var(--radius-lg); background: var(--surface); overflow: hidden; box-shadow: var(--shadow-xs); }
.world-filter { display: flex; gap: var(--space-2); padding: var(--space-3) var(--space-4); border-bottom: 1px solid var(--line-soft); overflow-x: auto; scrollbar-width: none; }
.world-filter::-webkit-scrollbar { display: none; }
.world-filter button {
  flex: none; display: inline-flex; align-items: center; gap: var(--space-2); min-height: 34px; padding: 0 var(--space-3);
  border: 1px solid var(--line); border-radius: var(--radius-pill); background: var(--surface); color: var(--ink-2);
  font: inherit; font-size: var(--text-xs); font-weight: 650; cursor: pointer;
  transition: background-color var(--motion-control) var(--motion-ease),border-color var(--motion-control) var(--motion-ease),color var(--motion-control) var(--motion-ease),transform var(--motion-fast) var(--motion-ease);
}
.world-filter button small { min-width: 18px; padding: 1px 6px; border-radius: var(--radius-pill); background: var(--surface-3); color: var(--ink-3); font-size: var(--text-xs); font-variant-numeric: tabular-nums; text-align: center; transition: background-color var(--motion-control) var(--motion-ease),color var(--motion-control) var(--motion-ease); }
.world-filter button:hover { border-color: var(--signal-line); background: var(--brand-paper); }
.world-filter button.selected { border-color: var(--signal-line); background: var(--signal-soft); color: var(--signal-ink); }
.world-filter button.selected small { background: var(--surface); color: var(--signal-ink); }
.world-filter button:active { transform: scale(.96); }
.world-task-list { position: relative; }
.world-task {
  display: flex; align-items: center; width: 100%; min-height: 68px; gap: var(--space-3);
  padding: var(--space-3) var(--space-5); border: 0; border-bottom: 1px solid var(--line-soft);
  background: transparent; text-align: left; color: var(--ink); font: inherit;
  transition: background-color var(--motion-control) var(--motion-ease);
}
.world-task:hover { background: var(--brand-paper); }
.world-task:hover > svg { transform: translateX(3px); color: var(--ink-2); }
.world-task-mark { flex: none; position: relative; width: 10px; height: 10px; border-radius: 50%; background: var(--line-strong); }
.world-task-mark.today { background: var(--signal-ink); }
.world-task-mark.overdue { background: var(--danger); }
.world-task-mark.upcoming { background: var(--signal); }
.world-task-main { display: grid; gap: 3px; flex: 1; min-width: 0; }
.world-task-main strong { font-size: var(--text-sm); font-weight: 650; overflow-wrap: anywhere; }
.world-task-main small { color: var(--ink-3); font-size: var(--text-xs); }
.world-task-doing { flex: none; padding: 2px var(--space-2); border: 1px solid var(--signal-line); border-radius: var(--radius-pill); background: var(--signal-soft); color: var(--signal-ink); font-size: var(--text-xs); font-weight: 650; }
.world-task-date { flex: none; color: var(--ink-3); font-size: var(--text-xs); font-variant-numeric: tabular-nums; }
.world-task-date.overdue { color: var(--danger); font-weight: 700; }
.world-task-date.today { color: var(--signal-ink); font-weight: 700; }
.world-task > svg { flex: none; color: var(--ink-3); }
.world-task-footer { padding: var(--space-3) var(--space-5); background: var(--brand-paper); color: var(--ink-3); font-size: var(--text-xs); }
.world-filter-empty { padding: var(--space-6) var(--space-5); color: var(--ink-3); font-size: var(--text-sm); text-align: center; }

/* TransitionGroup choreography: rows slide in with a stagger, leave in place, neighbours glide. */
.world-task-enter-active { transition: opacity var(--motion-control) var(--motion-ease),transform var(--motion-panel) var(--motion-ease-spring); }
.world-task-leave-active { position: absolute; left: 0; right: 0; transition: opacity var(--motion-fast) var(--motion-ease),transform var(--motion-fast) var(--motion-ease); }
.world-task-move { transition: transform var(--motion-panel) var(--motion-ease); }
.world-task-enter-from { opacity: 0; transform: translateX(14px); }
.world-task-leave-to { opacity: 0; transform: translateX(-10px); }
.world-fade-enter-active,.world-fade-leave-active { transition: opacity var(--motion-control) var(--motion-ease); }
.world-fade-enter-from,.world-fade-leave-to { opacity: 0; }

.world-empty { display: flex; align-items: center; flex-wrap: wrap; gap: var(--space-4); min-height: 120px; padding: var(--space-5); border: 1px dashed var(--line-strong); border-radius: var(--radius-lg); background: var(--brand-paper); }
.world-empty-symbol { display: grid; flex: none; place-items: center; width: 42px; height: 42px; border-radius: var(--radius-md); background: var(--signal-soft); color: var(--signal-ink); }
.world-empty > div { flex: 1; min-width: 200px; }
.world-empty strong { font-size: var(--text-sm); }
.world-empty p { margin: var(--space-1) 0 0; color: var(--ink-3); font-size: var(--text-sm); line-height: 1.7; }

/* Rooms: portals to the other spaces. */
.world-rooms { display: grid; grid-template-columns: repeat(2,minmax(0,1fr)); gap: var(--space-4); }
.world-room {
  display: grid; grid-template-columns: auto minmax(0,1fr); grid-template-areas: 'badge text' 'badge foot'; align-items: start;
  min-width: 0; column-gap: var(--space-5); row-gap: var(--space-4); padding: var(--space-6);
  border: 1px solid var(--line); border-radius: var(--radius-lg); background: var(--surface); text-align: left; color: var(--ink);
  box-shadow: var(--shadow-xs);
  transition: border-color var(--motion-control) var(--motion-ease),transform var(--motion-control) var(--motion-ease-spring),box-shadow var(--motion-control) var(--motion-ease);
}
.world-room-badge { grid-area: badge; display: grid; place-items: center; width: 52px; height: 52px; border-radius: var(--radius-md); background: var(--signal-soft); color: var(--signal-ink); border: 1px solid var(--signal-line); transition: transform var(--motion-control) var(--motion-ease-spring); }
.world-room:hover .world-room-badge { transform: scale(1.06); }
.world-room-text { grid-area: text; display: grid; gap: var(--space-2); min-width: 0; }
.world-room-text strong { font-size: var(--text-xl); font-weight: 700; letter-spacing: -.035em; }
.world-room-text small { max-width: 48ch; color: var(--ink-3); font-size: var(--text-sm); line-height: 1.75; }
.world-room-foot { grid-area: foot; display: inline-flex; align-items: center; gap: var(--space-2); color: var(--accent-ink); font-size: var(--text-sm); font-weight: 650; }

@media (hover:hover) and (pointer:fine) {
  .world-project:hover,.world-room:hover { transform: translateY(-2px); border-color: var(--signal-line); box-shadow: var(--shadow-card-lift); }
}
.world-project:active,.world-room:active { transform: scale(.985); box-shadow: var(--shadow-xs); }
.world-task:active { background: var(--signal-soft); }
.world-project,.world-room { animation: world-enter var(--motion-panel) var(--motion-ease) backwards; animation-delay: calc(var(--motion-stagger) * var(--enter-index,0)); }
@keyframes world-enter { from { opacity: 0; transform: translateY(9px); } to { opacity: 1; transform: translateY(0); } }
@keyframes world-pulse { 0% { opacity: .35; transform: scale(.6); } 70%,100% { opacity: 0; transform: scale(1.5); } }

/* Asymmetric two-column hub on desktop: projects showcase left, task queue right. */
@media (min-width:1080px) {
  .world-bento { grid-template-columns: minmax(0,1.55fr) minmax(340px,1fr); }
  .world-section-tasks { position: sticky; top: var(--space-4); }
}
@media (max-width:920px) {
  .world-hero { flex-direction: column; align-items: stretch; gap: var(--space-5); }
  .world-summary { align-self: flex-start; }
}
@media (max-width:640px) {
  .world-space { padding-top: 0; }
  .world-summary { width: 100%; padding: var(--space-3); }
  .world-summary div { flex: 1; min-width: 0; padding-inline: var(--space-2); }
  .world-summary span { white-space: normal; line-height: 1.4; }
  .world-section-head { align-items: flex-start; }
  .world-section-head h2 { font-size: var(--text-xl); }
  .world-section-description { max-width: 42ch; }
  .world-projects,.world-rooms { grid-template-columns: 1fr; }
  .world-project { min-height: 205px; }
  .world-task { gap: var(--space-2); padding: var(--space-3); min-height: 68px; }
  .world-task-date { max-width: 88px; text-align: right; overflow-wrap: anywhere; }
  .world-room { padding: var(--space-5); column-gap: var(--space-4); }
  .world-room-badge { width: 44px; height: 44px; }
}
@media (prefers-reduced-motion:reduce) {
  .world-project,.world-room { animation: none; transition: none; }
  .world-project-status span::after { animation: none; }
  .world-progress-track > span,.world-entry-link svg,.world-more svg,.world-card-arrow svg,.world-room-foot svg,.world-task,.world-task > svg,
  .world-filter button,.world-filter button small,.world-project-icon,.world-room-badge { transition: none; }
  .world-task-enter-active,.world-task-leave-active,.world-task-move,.world-fade-enter-active,.world-fade-leave-active { transition: none; }
  .world-project:hover,.world-room:hover,.world-project:active,.world-room:active,.world-filter button:active { transform: none; }
  .world-project:hover .world-project-icon,.world-room:hover .world-room-badge { transform: none; }
}

/* Affordance and keyboard focus remain clear even without hover. */
.world-entry-link,.world-more,.world-project,.world-task,.world-room { cursor: pointer; }
.world-project:focus-visible,.world-room:focus-visible,.world-task:focus-visible,
.world-entry-link:focus-visible,.world-more:focus-visible,.world-filter button:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 3px;
}
</style>
