<script setup lang="ts">
import {computed,defineAsyncComponent,nextTick,onMounted,onUnmounted,ref,watch} from 'vue'
import {request} from './api'
import {healthGet,localTime,type HealthDay} from './health'
import {analyticsHash,readAnalyticsRoute,validAnalyticsBatch,validAnalyticsDate} from './analytics-route'
import {objectHash} from './route'
import {addDays,bounds,domainFor,previousPeriod,span,type Granularity} from './time-range'
import {aggregateDaily,summarizeDaily,type AggregateMode} from './statistics-data'
import {rangeHistoryMode} from './statistics-history'
import {isStatisticsFinance,statisticsEvidenceDisplay,statisticsFinanceFacts,type StatisticsEvidence} from './statistics-evidence'
import TimeRangeBrush from './TimeRangeBrush.vue'
import StatisticsTrendChart from './StatisticsTrendChart.vue'
import {METRIC_ORDER,STATISTICS_PREFERENCE_KEY,clampInspectorWidth,inspectorWidthFromKey,readStatisticsPreference,type InspectorMode,type StatisticMetric} from './statistics-workspace-layout'

const LegacyAnalytics=defineAsyncComponent(()=>import('./AnalyticsPage.vue'))
const props=defineProps<{cursor:number}>()
const emit=defineEmits<{day:[date:string,batch:string];detail:[date:string,batch:string];read:[item:{date:string;source_type:string;id:string}]}>()

const today=()=>new Date().toLocaleDateString('sv-SE')
const seed=readAnalyticsRoute(location.hash)
const from=ref(seed?.from||today().slice(0,4)+'-01-01')
const to=ref(seed?.to||today())
const batch=ref(seed?.batch||'')
const selected=ref(seed?.selectedDay||seed?.to||today())
const seedQuery=new URLSearchParams(location.hash.split('?')[1]||'')
const seedCompare={from:seedQuery.get('compare_from')||'',to:seedQuery.get('compare_to')||''}

type ExpenseKey='ledger_expense'|'candidate_expense'|'manual_expense'
type Lens='available'|'all'|'health'|'spending'|'computer'|'records'|'custom'
function validExpense(value:string|null):value is ExpenseKey{return value==='ledger_expense'||value==='candidate_expense'||value==='manual_expense'}
function validLens(value:string|null):value is Lens{return value==='available'||value==='all'||value==='health'||value==='spending'||value==='computer'||value==='records'||value==='custom'}

const expense=ref<ExpenseKey>(validExpense(seedQuery.get('expense'))?seedQuery.get('expense') as ExpenseKey:'ledger_expense')
const expenseExplicit=ref(validExpense(seedQuery.get('expense')))
const lens=ref<Lens>(validLens(seedQuery.get('lens'))?seedQuery.get('lens') as Lens:'available')
const comparison=ref(seedQuery.get('compare')!=='0')
const compare=ref(bounds(seedCompare.from,seedCompare.to)?seedCompare:previousPeriod(from.value,to.value))
const comparisonCustom=ref(bounds(seedCompare.from,seedCompare.to))
const grain=ref<Granularity>(seedQuery.get('grain')==='week'?'week':seedQuery.get('grain')==='month'?'month':'day')
const tab=ref<'trends'|'details'>('trends')
const hover=ref('')
const loading=ref(false)
const error=ref('')

const domain=computed(()=>domainFor(from.value,to.value))
const draftFrom=ref(from.value)
const draftTo=ref(to.value)
const compareFrom=ref(compare.value.from)
const compareTo=ref(compare.value.to)
const batches=ref<{id:string;source_batch:string;observation_count:number}[]>([])
const batchError=ref('')
const customOpen=ref(false)
const compareOpen=ref(false)
const dayPanel=ref<HTMLElement|null>(null)
const inspectorButton=ref<HTMLButtonElement|null>(null)
const metricDetails=ref<HTMLDetailsElement|null>(null)

const preference=(()=>{try{return readStatisticsPreference(localStorage.getItem(STATISTICS_PREFERENCE_KEY))}catch{return readStatisticsPreference(null)}})()
const inspectorOpen=ref(preference.inspectorOpen)
const inspectorMode=ref<InspectorMode>(preference.inspectorMode)
const inspectorWidth=ref(preference.inspectorWidth)
const metricSelection=ref<StatisticMetric[]>(preference.metrics||[])
const selectedMetric=ref<MetricKey|null>(null)

function savePreference(){
  try{
    localStorage.setItem(STATISTICS_PREFERENCE_KEY,JSON.stringify({
      metrics:lens.value==='available'?null:metricSelection.value,
      inspectorOpen:inspectorOpen.value,
      inspectorMode:inspectorMode.value,
      inspectorWidth:inspectorWidth.value
    }))
  }catch{/* Keep controls usable if local storage is unavailable. */}
}

function openInspector(focus=false){
  inspectorOpen.value=true
  savePreference()
  if(focus)void nextTick(()=>dayPanel.value?.focus({preventScroll:true}))
}
function closeInspector(){
  inspectorOpen.value=false
  savePreference()
  void nextTick(()=>inspectorButton.value?.focus({preventScroll:true}))
}
function setInspectorMode(mode:InspectorMode){
  inspectorMode.value=mode
  savePreference()
}

let resizeStart:{x:number;width:number}|null=null
function startInspectorResize(event:PointerEvent){
  if(inspectorMode.value!=='floating')return
  resizeStart={x:event.clientX,width:inspectorWidth.value}
  ;(event.currentTarget as HTMLElement).setPointerCapture(event.pointerId)
  event.preventDefault()
}
function moveInspectorResize(event:PointerEvent){
  if(!resizeStart)return
  inspectorWidth.value=clampInspectorWidth(resizeStart.width+resizeStart.x-event.clientX,window.innerWidth)
}
function endInspectorResize(){
  if(!resizeStart)return
  resizeStart=null
  savePreference()
}
function keyInspectorResize(event:KeyboardEvent){
  if(!['ArrowLeft','ArrowRight','Home','End'].includes(event.key))return
  event.preventDefault()
  inspectorWidth.value=inspectorWidthFromKey(inspectorWidth.value,event.key,window.innerWidth,event.shiftKey)
  savePreference()
}

let generation=0,dayGeneration=0
function persist(mode:'replace'|'push'='replace'){
  let hash=analyticsHash({from:from.value,to:to.value,batch:batch.value,selectedDay:selected.value})
  const extra=new URLSearchParams({grain:grain.value,compare:comparison.value?'1':'0',lens:lens.value})
  if(expenseExplicit.value)extra.set('expense',expense.value)
  if(comparisonCustom.value){extra.set('compare_from',compare.value.from);extra.set('compare_to',compare.value.to)}
  hash+='&'+extra
  if(mode==='push')history.pushState(null,'',hash)
  else history.replaceState(null,'',hash)
}
function setRange(range:{from:string;to:string}){
  if(!bounds(range.from,range.to)){error.value='请选择连续 1 至 731 天。';return}
  const historyMode=rangeHistoryMode({from:from.value,to:to.value},range)
  from.value=range.from;to.value=range.to
  draftFrom.value=range.from;draftTo.value=range.to
  if(selected.value<from.value||selected.value>to.value)selected.value=to.value
  if(!comparisonCustom.value)compare.value=previousPeriod(from.value,to.value)
  compareFrom.value=compare.value.from;compareTo.value=compare.value.to
  persist(historyMode)
  void load()
  void loadDay()
}
function setCompare(){
  if(!bounds(compareFrom.value,compareTo.value)){error.value='对比期请选择连续 1 至 731 天。';return}
  compare.value={from:compareFrom.value,to:compareTo.value}
  comparisonCustom.value=true
  compareOpen.value=false
  persist()
  void load()
}
function resetCompare(){
  comparisonCustom.value=false
  compare.value=previousPeriod(from.value,to.value)
  compareFrom.value=compare.value.from;compareTo.value=compare.value.to
  persist()
  void load()
}
function changeCompare(){
  if(!comparison.value)compareOpen.value=false
  persist()
  void load()
}
function applyCustom(){
  if(bounds(draftFrom.value,draftTo.value))customOpen.value=false
  setRange({from:draftFrom.value,to:draftTo.value})
}
function showDayPanel(){openInspector(true)}
function isPreset(days:number|'year'){
  const end=today()
  return to.value===end&&from.value===(days==='year'?end.slice(0,4)+'-01-01':addDays(end,1-days))
}
const isCustomRange=computed(()=>!isPreset(7)&&!isPreset(30)&&!isPreset(90)&&!isPreset('year'))
function preset(days:number|'year'){
  const end=today()
  customOpen.value=false
  setRange({from:days==='year'?end.slice(0,4)+'-01-01':addDays(end,1-days),to:end})
}
function changeBatch(){persist();void load();void loadDay()}
function selectDay(date:string,metric?:MetricKey){
  if(!validAnalyticsDate(date)||date<from.value||date>to.value)return
  selected.value=date
  selectedMetric.value=metric||null
  hover.value=''
  persist()
  void loadDay()
  openInspector()
}
function onHash(){
  if(tab.value==='details')return
  const route=readAnalyticsRoute(location.hash)
  if(!route)return
  from.value=route.from;to.value=route.to
  draftFrom.value=route.from;draftTo.value=route.to
  batch.value=route.batch
  selected.value=route.selectedDay||route.to
  const q=new URLSearchParams(location.hash.split('?')[1]||'')
  const candidate={from:q.get('compare_from')||'',to:q.get('compare_to')||''}
  comparisonCustom.value=bounds(candidate.from,candidate.to)
  compare.value=comparisonCustom.value?candidate:previousPeriod(from.value,to.value)
  comparison.value=q.get('compare')!=='0'
  expenseExplicit.value=validExpense(q.get('expense'))
  expense.value=validExpense(q.get('expense'))?q.get('expense') as ExpenseKey:'ledger_expense'
  lens.value=validLens(q.get('lens'))?q.get('lens') as Lens:'available'
  if(lens.value!=='available'&&lens.value!=='custom')metricSelection.value=lensMetrics(lens.value)
  grain.value=q.get('grain')==='week'?'week':q.get('grain')==='month'?'month':'day'
  compareFrom.value=compare.value.from;compareTo.value=compare.value.to
  void load()
  void loadDay()
}
function setTab(next:'trends'|'details'){
  if(next==='details')persist()
  else{
    const route=readAnalyticsRoute(location.hash)
    if(route&&route.from===from.value&&route.to===to.value){
      batch.value=route.batch
      selected.value=route.selectedDay||route.to
      persist()
    }
  }
  tab.value=next
  if(next==='trends'){onHash();void loadBatches()}
}
async function loadBatches(){
  try{
    batches.value=(await request<{items?:typeof batches.value}>('/finance/batches')).items||[]
    batchError.value=''
  }catch(e){
    batchError.value=e instanceof Error?e.message:'无法读取账单批次'
  }
}

type DataKey='sleep_minutes'|'heart_rate_avg_bpm'|'candidate_expense'|'manual_expense'|'ledger_expense'|'manictime_seconds'|'steps'|'record_count'|'spo2_avg_pct'|'stress_avg_score'|'workout_minutes'
type MetricKey=StatisticMetric
const metricTones:Record<MetricKey,string>={
  sleep:'var(--viz-5)',
  heart:'var(--viz-4)',
  expense:'var(--viz-3)',
  computer:'var(--viz-1)',
  steps:'var(--viz-8)',
  records:'var(--signal-ink)',
  spo2:'var(--viz-6)',
  stress:'var(--viz-7)',
  workouts:'var(--viz-2)'
}

type ProjectionDay={
  date:string;record_count:number;manual_expense:number|null;candidate_expense:number|null;ledger_expense:number|null;
  manictime_seconds:number|null;sleep_minutes:number|null;heart_rate_avg_bpm:number|null;heart_rate_samples:number|null;
  steps:number|null;spo2_avg_pct?:number|null;spo2_samples?:number;stress_avg_score?:number|null;stress_samples?:number;
  workout_minutes?:number|null;workout_count?:number;covered:Record<string,boolean>;sample_counts?:Record<string,number>
}
type ProjectStatItem={
  id:string;title:string;status:string;start_date?:string|null;end_date?:string|null;
  completed_at?:string|null;tasks_total:number;tasks_done:number;
  tasks_done_in_range:number;linked_records_in_range:number
}
type ProjectsSummary={
  active_count:number;completed_in_range:number;started_in_range:number;items:ProjectStatItem[]
}
type Projection={from:string;to:string;batch_id:string|null;days:ProjectionDay[];coverage:Record<string,number>;definitions:Record<string,string>;projects?:ProjectsSummary}

const projection=ref<Projection|null>(null)
const lastProjection=ref<Projection|null>(null)
const comparisonData=ref<Projection|null>(null)
const compareError=ref('')
const projectStats=computed(()=>projection.value?.projects??null)
const projectStatItems=computed(()=>projectStats.value?.items??[])
function projectStatStatus(status:string){
  return ({active:'进行中',paused:'已暂停',completed:'已结束',archived:'已归档'} as Record<string,string>)[status]||status
}
function projectStatSpan(item:ProjectStatItem){
  if(item.start_date&&item.end_date)return `${item.start_date} → ${item.end_date}`
  if(item.start_date)return `${item.start_date} 开始`
  if(item.end_date)return `截至 ${item.end_date}`
  return '未设起止日期'
}
function projectStatHref(id:string){
  try{return objectHash('project',id,location.hash)}
  catch{return `#/objects/project/${encodeURIComponent(id)}`}
}
function projectTaskPct(item:ProjectStatItem){
  if(!item.tasks_total)return 0
  return Math.min(100,Math.round(item.tasks_done/item.tasks_total*100))
}

const expenseLabels:Record<ExpenseKey,string>={
  ledger_expense:'已整理毛支出',
  candidate_expense:'导入候选支出',
  manual_expense:'手填支出'
}
const expenseDescriptions:Record<ExpenseKey,string>={
  ledger_expense:'所选批次已整理毛支出；退款未抵扣。',
  candidate_expense:'所选批次规则筛选的候选支出，尚非确认消费。',
  manual_expense:'手填记录口径，与账单口径不相加。'
}

const metrics=computed(()=>[
  {id:'sleep' as const,title:'睡眠',unit:'小时 / 分钟',description:'有记录日的日均睡眠；按醒来日期归属。',format:minutes,lens:'health'},
  {id:'heart' as const,title:'心率',unit:'次 / 分',description:'每日心率均值按样本数加权；日均值有舍入。',format:bpm,lens:'health'},
  {id:'expense' as const,title:'花销',unit:'元',description:expenseDescriptions[expense.value]+' 各口径不相加。',format:money,lens:'spending'},
  {id:'computer' as const,title:'电脑前台',unit:'小时 / 分钟',description:'应用处于前台的观测累计时长，不代表专注。',format:seconds,lens:'computer'},
  {id:'steps' as const,title:'步数',unit:'步',description:'设备同步的每日步数，周月为累计。',format:count,lens:'health'},
  {id:'spo2' as const,title:'血氧',unit:'%',description:'设备样本的日均值；周月按样本数加权。',format:percent,lens:'health'},
  {id:'stress' as const,title:'压力',unit:'分',description:'设备原始分值的日均值；周月按样本数加权。',format:score,lens:'health'},
  {id:'workouts' as const,title:'专项运动',unit:'小时 / 分钟',description:'来源运动时长累计，按开始日期归属。',format:minutes,lens:'health'},
  {id:'records' as const,title:'记录分布',unit:'项',description:'已索引资料数；零不代表当天没有活动。',format:count,lens:'records'}
])
const visibleMetrics=computed(()=>metrics.value.filter(m=>metricSelection.value.includes(m.id)))
const brushPoints=computed(()=>(projection.value||lastProjection.value)?.days?.filter(d=>d.date>=domain.value.from&&d.date<=domain.value.to).map(d=>({date:d.date,value:d.record_count}))||[])
const selectedProjection=computed(()=>projection.value?.days?.find(d=>d.date===selected.value)||null)
const selectedHealthExtras=computed(()=>{
  const row=selectedProjection.value,health=healthDay.value
  const extras=[
    {key:'spo2' as const,title:'血氧',value:row?.spo2_avg_pct??health?.spo2?.avg_pct??null,count:row?.spo2_samples??health?.spo2?.sample_count??0,unit:'%'},
    {key:'stress' as const,title:'压力',value:row?.stress_avg_score??health?.stress?.avg_score??null,count:row?.stress_samples??health?.stress?.sample_count??0,unit:'分'},
    {key:'workouts' as const,title:'专项运动',value:row?.workout_minutes??health?.workouts?.total_duration_minutes??null,count:row?.workout_count??health?.workouts?.session_count??0,unit:'分钟'}
  ]
  return extras.filter(item=>item.value!=null||selectedMetric.value===item.key)
})
const currentDays=computed(()=>span(from.value,to.value))

function healthDetailLink(key:'spo2'|'stress'|'workouts'){return '#health?'+new URLSearchParams({date:selected.value,from:from.value,to:to.value,detail:key})}
function workoutName(value:string|null){return ({walking:'步行',outdoor_walking:'户外步行',core_training:'核心训练'} as Record<string,string>)[value||'']||value||'未提供类型'}
function keyFor(metric:MetricKey):DataKey{return ({sleep:'sleep_minutes',heart:'heart_rate_avg_bpm',expense:expense.value,computer:'manictime_seconds',steps:'steps',records:'record_count',spo2:'spo2_avg_pct',stress:'stress_avg_score',workouts:'workout_minutes'} as Record<MetricKey,DataKey>)[metric]}
function dataRows(source:Projection|null,metric:MetricKey,start:string,end:string){const key=keyFor(metric);return (source?.days||[]).filter(d=>d.date>=start&&d.date<=end).map(d=>({date:d.date,value:d[key]??null,weight:metric==='heart'?d.heart_rate_samples:metric==='spo2'?d.spo2_samples:metric==='stress'?d.stress_samples:undefined}))}
function aggregateMode(metric:MetricKey):AggregateMode{return metric==='sleep'?'mean':metric==='heart'||metric==='spo2'||metric==='stress'?'weighted':'sum'}
function series(source:Projection|null,metric:MetricKey,start:string,end:string){return aggregateDaily(start,end,dataRows(source,metric,start,end),grain.value,aggregateMode(metric))}
function periodSummary(source:Projection|null,metric:MetricKey,start:string,end:string){return source?summarizeDaily(start,end,dataRows(source,metric,start,end),aggregateMode(metric)):null}
function summaryLabel(metric:MetricKey){return metric==='sleep'?'有记录日日均':metric==='heart'||metric==='spo2'||metric==='stress'?'样本加权均值':'累计'}

const mainSeries=computed(()=>Object.fromEntries(metrics.value.map(m=>[m.id,series(projection.value,m.id,from.value,to.value)])) as Record<MetricKey,ReturnType<typeof aggregateDaily>>)
const mainSummaries=computed(()=>Object.fromEntries(metrics.value.map(m=>[m.id,periodSummary(projection.value,m.id,from.value,to.value)])) as Record<MetricKey,ReturnType<typeof periodSummary>>)
const comparisonSummaries=computed(()=>Object.fromEntries(metrics.value.map(m=>[m.id,periodSummary(comparisonData.value,m.id,compare.value.from,compare.value.to)])) as Record<MetricKey,ReturnType<typeof periodSummary>>)
const compareSeries=computed(()=>Object.fromEntries(metrics.value.map(m=>[m.id,series(comparisonData.value,m.id,compare.value.from,compare.value.to)])) as Record<MetricKey,ReturnType<typeof aggregateDaily>>)

function mainBuckets(key:MetricKey){return mainSeries.value[key]}
function comparisonBuckets(key:MetricKey){return compareSeries.value[key]}
function chooseExpense(key:ExpenseKey){expense.value=key;expenseExplicit.value=true;persist()}
function availableMetrics(result:Projection|null){
  const days=result?.days?.filter(d=>d.date>=from.value&&d.date<=to.value)||[]
  return METRIC_ORDER.filter(id=>days.some(d=>{const key=keyFor(id);return d[key]!=null&&(id!=='records'||d.record_count>0)}))
}
function lensMetrics(value:Lens){
  if(value==='available')return availableMetrics(projection.value)
  if(value==='all')return [...METRIC_ORDER]
  if(value==='health')return ['sleep','heart','steps','spo2','stress','workouts'] as StatisticMetric[]
  if(value==='spending')return ['expense'] as StatisticMetric[]
  if(value==='computer')return ['computer'] as StatisticMetric[]
  if(value==='records')return ['records'] as StatisticMetric[]
  return metricSelection.value
}
function chooseLens(value:Lens){lens.value=value;metricSelection.value=lensMetrics(value);persist();savePreference()}
function toggleMetric(value:StatisticMetric){
  const set=new Set(metricSelection.value)
  if(set.has(value))set.delete(value)
  else set.add(value)
  metricSelection.value=METRIC_ORDER.filter(id=>set.has(id))
  lens.value='custom'
  persist()
  savePreference()
}
function chooseDefaultExpense(result:Projection){
  if(expenseExplicit.value)return
  const days=result?.days?.filter(d=>d.date>=from.value&&d.date<=to.value)||[]
  expense.value=(['ledger_expense','candidate_expense','manual_expense'] as ExpenseKey[]).find(key=>days.some(d=>d[key]!=null))||'ledger_expense'
}
async function fetchProjection(start:string,end:string){
  const q=new URLSearchParams({from:start,to:end})
  if(batch.value&&validAnalyticsBatch(batch.value))q.set('batch',batch.value)
  return request<Projection>('/statistics-workspace?'+q,{timeoutMs:60000})
}
async function load(){
  if(!bounds(from.value,to.value)){
    generation++;projection.value=null;comparisonData.value=null;loading.value=false;error.value='请选择连续 1 至 731 天。';return
  }
  const n=++generation;loading.value=true;error.value='';compareError.value='';projection.value=null;comparisonData.value=null
  try{
    const [main,other]=await Promise.allSettled([
      fetchProjection(domain.value.from,domain.value.to),
      comparison.value?fetchProjection(compare.value.from,compare.value.to):Promise.resolve(null)
    ])
    if(n!==generation)return
    if(main.status==='fulfilled'){
      projection.value=main.value
      lastProjection.value=main.value
      chooseDefaultExpense(main.value)
      if(lens.value==='available')metricSelection.value=availableMetrics(main.value)
    }else error.value=main.reason instanceof Error?main.reason.message:'本期读取失败。'
    if(other.status==='fulfilled')comparisonData.value=other.value
    else compareError.value=other.reason instanceof Error?other.reason.message:'对比期读取失败。'
  }finally{if(n===generation)loading.value=false}
}

type Evidence=StatisticsEvidence
const evidence=ref<Evidence[]>([])
const dayError=ref('')
const dayLoading=ref(false)
const healthDay=ref<HealthDay|null>(null)
const healthError=ref('')
const textEvidence=computed(()=>evidence.value.filter(item=>!isStatisticsFinance(item)))
const financeEvidence=computed(()=>evidence.value.filter(isStatisticsFinance))

async function loadDay(){
  const n=++dayGeneration;dayLoading.value=true;dayError.value='';healthError.value='';evidence.value=[];healthDay.value=null
  const q=new URLSearchParams({date:selected.value})
  if(batch.value)q.set('finance_batch',batch.value)
  try{
    const [records,health]=await Promise.allSettled([
      request<{evidence:Evidence[]}>('/context/day?'+q,{timeoutMs:60000}),
      healthGet<HealthDay>('/day?date='+encodeURIComponent(selected.value))
    ])
    if(n!==dayGeneration)return
    if(records.status==='fulfilled')evidence.value=records.value?.evidence||[]
    else dayError.value=records.reason instanceof Error?records.reason.message:'读取失败'
    if(health.status==='fulfilled')healthDay.value=health.value
    else healthError.value=health.reason instanceof Error?health.reason.message:'读取失败'
  }finally{if(n===dayGeneration)dayLoading.value=false}
}

function title(item:Evidence){return statisticsEvidenceDisplay(item).title}
function excerpt(item:Evidence){return statisticsEvidenceDisplay(item).preview}
function read(item:Evidence){
  if(['source','capture','daily_event'].includes(item.source_type))emit('read',{date:selected.value,source_type:item.source_type,id:item.id})
  else emit('detail',selected.value,batch.value)
}
function evidenceKind(item:Evidence){
  return ({source:'日记原文',journal:'日记',capture:'随手记',daily_event:'事件',record_link:'经历关联',planned_task:'计划任务',task:'任务',collection:'物品与足迹',finance_manual_record:'手填流水',finance_observation:'账单线索 · 未确认'} as Record<string,string>)[item.source_type]||'生活资料'
}
function minutes(value:number){const n=Math.round(value);return `${Math.floor(n/60)}小时${n%60}分`}
function seconds(value:number){const n=Math.round(value/60);return `${Math.floor(n/60)}小时${n%60}分`}
function count(value:number){return Math.round(value).toLocaleString('zh-CN')}
function bpm(value:number){return `${Number(value.toFixed(1))} 次/分`}
function percent(value:number){return `${Number(value.toFixed(1))}%`}
function score(value:number){return `${Number(value.toFixed(1))} 分`}
function money(value:number){return '¥'+value.toLocaleString('zh-CN',{minimumFractionDigits:2,maximumFractionDigits:2})}
function coverageLabel(state:string){return ({none:'暂无同步记录',current:'已同步',partial:'部分同步',stale:'可能不是最新'} as Record<string,string>)[state]||state}

function onDocumentPointerDown(event:PointerEvent){
  const el=metricDetails.value
  if(el?.open&&event.target instanceof Node&&!el.contains(event.target)){
    el.open=false
  }
}

watch(grain,()=>{if(tab.value==='trends')persist()})
watch(selected,()=>{if(inspectorOpen.value)void nextTick(()=>dayPanel.value?.scrollTo({top:0,behavior:'auto'}))})
watch(()=>props.cursor,()=>{if(tab.value==='trends'){void load();void loadDay()}})
onMounted(()=>{
  if(lens.value!=='available'&&lens.value!=='custom')metricSelection.value=lensMetrics(lens.value)
  window.addEventListener('hashchange',onHash)
  document.addEventListener('pointerdown',onDocumentPointerDown)
  persist()
  void loadBatches()
  void load()
  void loadDay()
})
onUnmounted(()=>{
  generation++;dayGeneration++
  window.removeEventListener('hashchange',onHash)
  document.removeEventListener('pointerdown',onDocumentPointerDown)
})
</script>

<template>
  <div class="statistics">
    <!-- Editorial Header -->
    <header class="stats-heading">
      <div class="heading-copy">
        <span class="heading-eyebrow">LIFEOS · 时间分析</span>
        <div class="heading-title-row">
          <h1>生活分析</h1>
          <span v-if="tab==='trends'" class="span-chip">
            {{from}} — {{to}}
            <em>{{currentDays}} 天</em>
          </span>
          <span v-if="tab==='trends'&&loading" class="loading-chip" role="status">同步中…</span>
        </div>
      </div>

      <div class="heading-actions">
        <div class="view-switch mode-switch" role="group" aria-label="统计视图">
          <button type="button" :class="{active:tab==='trends'}" :aria-pressed="tab==='trends'" @click="setTab('trends')">趋势总览</button>
          <button type="button" :class="{active:tab==='details'}" :aria-pressed="tab==='details'" @click="setTab('details')">详细报表与 AI</button>
        </div>
      </div>
    </header>

    <LegacyAnalytics v-if="tab==='details'" :cursor="cursor" @day="(date,b)=>emit('day',date,b)"/>

    <template v-else>
      <!-- Unified Command Strip -->
      <section class="command-bar" aria-label="时间与分析选项">
        <div class="command-row">
          <div class="command-group">
            <div class="view-switch preset-switch" role="group" aria-label="快捷时段">
              <button type="button" :class="{active:isPreset(7)}" :aria-pressed="isPreset(7)" @click="preset(7)">近 7 天</button>
              <button type="button" :class="{active:isPreset(30)}" :aria-pressed="isPreset(30)" @click="preset(30)">近 30 天</button>
              <button type="button" :class="{active:isPreset(90)}" :aria-pressed="isPreset(90)" @click="preset(90)">近 90 天</button>
              <button type="button" :class="{active:isPreset('year')}" :aria-pressed="isPreset('year')" @click="preset('year')">今年</button>
            </div>
            <button
              type="button"
              class="pill-toggle"
              :class="{active:customOpen||isCustomRange}"
              :aria-expanded="customOpen"
              aria-controls="custom-range"
              @click="customOpen=!customOpen;if(customOpen)compareOpen=false"
            >自定义日期</button>
            <span class="strip-divider" aria-hidden="true"></span>
            <div class="view-switch grain-switch" role="group" aria-label="统计粒度">
              <button
                v-for="option in [{id:'day',label:'日'},{id:'week',label:'周'},{id:'month',label:'月'}]"
                :key="option.id"
                type="button"
                :class="{active:grain===option.id}"
                :aria-pressed="grain===option.id"
                @click="grain=option.id as Granularity"
              >{{option.label}}</button>
            </div>
          </div>

          <div class="command-group command-right">
            <div class="compare-pill" :class="{active:comparison}">
              <label class="compare-check">
                <input v-model="comparison" type="checkbox" @change="changeCompare()"/>
                <span>对比期</span>
              </label>
              <button
                v-if="comparison"
                type="button"
                class="compare-range-btn"
                :aria-expanded="compareOpen"
                aria-controls="compare-range"
                @click="compareOpen=!compareOpen;if(compareOpen)customOpen=false"
              >{{compare.from}} – {{compare.to}}</button>
            </div>

            <label v-if="batches.length||batch||batchError" class="batch-select">
              <span>账单</span>
              <select v-model="batch" aria-label="账单批次" @change="changeBatch">
                <option value="">不纳入账单</option>
                <option v-if="batch&&!batches.some(b=>b.id===batch)" :value="batch">当前批次（详情不可用）</option>
                <option v-for="b in batches" :key="b.id" :value="b.id">{{b.source_batch}}</option>
              </select>
            </label>
          </div>
        </div>

        <div v-if="customOpen" id="custom-range" class="tray-row">
          <span class="tray-label">自定义统计区间</span>
          <label class="tray-field">开始 <input v-model="draftFrom" type="date"/></label>
          <label class="tray-field">结束 <input v-model="draftTo" type="date"/></label>
          <button type="button" class="tray-primary" @click="applyCustom">应用日期</button>
          <button type="button" class="text-button" @click="customOpen=false">收起</button>
        </div>

        <div v-if="comparison&&compareOpen" id="compare-range" class="tray-row">
          <span class="tray-label">对比区间</span>
          <label class="tray-field">开始 <input v-model="compareFrom" type="date"/></label>
          <label class="tray-field">结束 <input v-model="compareTo" type="date"/></label>
          <button type="button" class="tray-primary" @click="setCompare">应用对比期</button>
          <button type="button" class="text-button" @click="resetCompare">使用前一期</button>
          <small class="tray-note">默认等长前期，可独立调整。</small>
        </div>

        <p v-if="batchError" class="inline-warning">批次列表读取失败：{{batchError}}</p>
      </section>

      <!-- Hero Interactive Timeline Scrubber -->
      <TimeRangeBrush
        v-if="bounds(from,to)"
        :domain-from="domain.from"
        :domain-to="domain.to"
        :from="from"
        :to="to"
        :points="brushPoints"
        :loading="loading"
        @change="setRange"
      />

      <p v-if="error" class="alert-banner" role="alert">{{error}} <button type="button" class="text-button" @click="load">重试</button></p>
      <p v-if="compareError" class="alert-banner" role="alert">对比期读取失败：{{compareError}}。本期仍可查看。</p>

      <!-- Lens Pills, Metric Selector Popover & Day Inspector Toggle -->
      <section class="metric-toolbar" aria-label="选择趋势指标">
        <nav class="lenses view-switch" aria-label="指标快捷组合">
          <button
            v-for="option in [{id:'available',label:'有数据'},{id:'all',label:'全部'},{id:'health',label:'健康'},{id:'spending',label:'花销'},{id:'computer',label:'电脑'},{id:'records',label:'记录'}]"
            :key="option.id"
            type="button"
            :class="{active:lens===option.id}"
            :aria-pressed="lens===option.id"
            @click="chooseLens(option.id as Lens)"
          >{{option.label}}</button>
        </nav>

        <div class="metric-toolbar-right">
          <details ref="metricDetails" class="metric-custom">
            <summary>
              <span class="summary-title">自选指标</span>
              <span class="summary-count">已选 {{metricSelection.length}} / {{metrics.length}}</span>
            </summary>
            <div class="metric-popover">
              <div class="metric-popover-head">
                <span>勾选要在下方展示的指标卡片</span>
              </div>
              <div class="metric-chips" role="group" aria-label="逐项选择指标">
                <button
                  v-for="metric in metrics"
                  :key="metric.id"
                  type="button"
                  :aria-pressed="metricSelection.includes(metric.id)"
                  :class="{active:metricSelection.includes(metric.id)}"
                  @click="toggleMetric(metric.id)"
                ><span class="metric-marker" :style="{background:metricTones[metric.id]}" aria-hidden="true"></span>{{metric.title}}</button>
              </div>
            </div>
          </details>

          <details class="stats-methods">
            <summary>口径说明</summary>
            <div class="methods-popover">
              <p>睡眠为有记录日的日均值，心率、血氧、压力按每日样本数加权；步数与专项运动时长按已观测值累计。实线为本期，虚线为对比期；缺失日不补零。记录数为已索引资料，不代表当天全部活动。</p>
              <p>花销提供已整理毛支出、导入候选与手填三种独立口径，彼此不相加；电脑前台仅记录应用前台观测时长，不代表专注。</p>
            </div>
          </details>

          <button
            ref="inspectorButton"
            type="button"
            class="inspector-toggle"
            :class="{open:inspectorOpen}"
            :aria-expanded="inspectorOpen"
            aria-controls="statistics-day-inspector"
            @click="inspectorOpen?closeInspector():showDayPanel()"
          >
            <span class="inspector-dot" aria-hidden="true"></span>
            <span>{{selected}} 当天资料</span>
            <small>{{inspectorOpen?'收起':'查看'}}</small>
          </button>
        </div>
      </section>

      <!-- Main Trend Grid + Slide-over / Docked Day Inspector -->
      <div class="stats-layout" :class="{docked:inspectorOpen&&inspectorMode==='docked'}" :style="{'--inspector-width':inspectorWidth+'px'}">
        <div class="chart-canvas">
          <div class="charts" :class="{single:visibleMetrics.length===1,pair:visibleMetrics.length===2}">
            <div v-if="!visibleMetrics.length" class="no-metrics">
              <p>当前组合没有可显示的指标</p>
              <span>可在上方切换「全部」或通过「自选指标」勾选卡片</span>
            </div>
            <div v-for="metric in visibleMetrics" :key="metric.id" class="chart-cell">
              <StatisticsTrendChart
                :tone="metricTones[metric.id]"
                :title="metric.title"
                :loading="loading"
                :load-error="!!error"
                :unit="metric.unit"
                :description="metric.description"
                :summary="mainSummaries[metric.id]"
                :compare-summary="comparison?comparisonSummaries[metric.id]:null"
                :summary-label="summaryLabel(metric.id)"
                :from="from"
                :to="to"
                :grain="grain"
                :points="mainBuckets(metric.id)"
                :comparison="comparison&&comparisonData?comparisonBuckets(metric.id):[]"
                :selected="selected"
                :hover="hover"
                :format="metric.format"
                @hover="hover=$event"
                @select="selectDay($event,metric.id)"
              >
                <template v-if="metric.id==='expense'" #extra>
                  <div class="expense-switch view-switch" role="group" aria-label="花销口径">
                    <button
                      v-for="option in [{id:'ledger_expense',label:'已整理'},{id:'candidate_expense',label:'导入候选'},{id:'manual_expense',label:'手填'}]"
                      :key="option.id"
                      type="button"
                      :class="{active:expense===option.id}"
                      :aria-pressed="expense===option.id"
                      @click="chooseExpense(option.id as ExpenseKey)"
                    >{{option.label}}</button>
                  </div>
                </template>
              </StatisticsTrendChart>
            </div>
          </div>

          <section v-if="projectStats&&projectStatItems.length" class="stats-projects-card" aria-label="项目投入与完成">
            <header class="stats-projects-head">
              <div>
                <span class="stats-projects-eyebrow">PROJECTS IN RANGE</span>
                <h2>项目投入与完成</h2>
              </div>
              <div class="stats-projects-summary" aria-label="项目状态汇总">
                <span>进行中 <strong>{{projectStats.active_count??0}}</strong></span>
                <span>期内完成 <strong>{{projectStats.completed_in_range??0}}</strong></span>
                <span>期内新开 <strong>{{projectStats.started_in_range??0}}</strong></span>
              </div>
            </header>
            <div class="stats-project-list">
              <article v-for="item in projectStatItems" :key="item.id" class="stats-project-row">
                <div class="stats-project-main">
                  <div class="stats-project-title-row">
                    <a class="stats-project-title" :href="projectStatHref(item.id)">{{item.title||'未命名项目'}}</a>
                    <span :class="['pill',item.status]">{{projectStatStatus(item.status)}}</span>
                  </div>
                  <span class="stats-project-span">{{projectStatSpan(item)}}</span>
                </div>
                <div class="stats-project-metrics">
                  <div class="stats-project-task-cell">
                    <span>{{item.tasks_done}} / {{item.tasks_total}} 任务</span>
                    <span v-if="item.tasks_total" class="stats-project-track" aria-hidden="true"><span :style="{width:projectTaskPct(item)+'%'}"></span></span>
                  </div>
                  <span class="stats-project-mentions">期内日记提及 <strong>{{item.linked_records_in_range}}</strong> 条</span>
                </div>
              </article>
            </div>
          </section>
        </div>

        <Transition name="archive-evidence">
          <aside
            v-if="inspectorOpen"
            id="statistics-day-inspector"
            ref="dayPanel"
            class="day-panel"
            :class="inspectorMode"
            tabindex="-1"
            aria-label="当天资料检查器"
            :aria-busy="dayLoading"
            @keydown.esc="closeInspector"
          >
            <div
              v-if="inspectorMode==='floating'"
              class="inspector-resize"
              role="separator"
              tabindex="0"
              aria-label="调整当天资料宽度"
              aria-orientation="vertical"
              :aria-valuenow="inspectorWidth"
              aria-valuemin="280"
              aria-valuemax="760"
              @pointerdown="startInspectorResize"
              @pointermove="moveInspectorResize"
              @pointerup="endInspectorResize"
              @pointercancel="endInspectorResize"
              @keydown="keyInspectorResize"
            ></div>

            <header class="inspector-heading">
              <div class="inspector-date-meta">
                <span class="inspector-eyebrow">当天资料</span>
                <h2>{{selected}}</h2>
                <small v-if="!dayLoading&&!dayError" class="inspector-source-count">{{textEvidence.length}} 条文字与事件 · {{financeEvidence.length}} 笔财务来源</small>
              </div>
              <div class="inspector-actions">
                <button type="button" class="open-day-btn" @click="emit('detail',selected,batch)">打开这一天</button>
                <button type="button" class="icon-action-btn" @click="setInspectorMode(inspectorMode==='floating'?'docked':'floating')">{{inspectorMode==='floating'?'停靠':'浮动'}}</button>
                <button type="button" class="icon-action-btn" aria-label="关闭当天资料" @click="closeInspector">关闭</button>
              </div>
            </header>

            <p v-if="dayLoading" role="status" class="inspector-loading">正在读取当天来源…</p>

            <div v-else class="inspector-body">
              <p v-if="!dayError" class="inspector-source-note">以下呈现当前已接入的观测与原始来源；未出现记录不代表当天未发生相关活动。</p>

              <!-- Extended health observations when present or clicked -->
              <section v-if="selectedHealthExtras.length" class="inspector-section extended-health" aria-label="血氧、压力与专项运动">
                <div class="section-head">
                  <h3>更多健康观测</h3>
                </div>
                <div class="extra-list">
                  <div v-for="item in selectedHealthExtras" :key="item.key" class="extended-health-row" :class="{chosen:selectedMetric===item.key}">
                    <div>
                      <strong>{{item.title}}</strong>
                      <p>{{item.value==null?'暂无已同步记录':item.key==='workouts'?minutes(item.value):item.key==='spo2'?percent(item.value):score(item.value)}}<span v-if="item.count"> · {{item.count}} {{item.key==='workouts'?'次运动':'个样本'}}</span></p>
                    </div>
                    <a :href="healthDetailLink(item.key)">详情 →</a>
                  </div>
                </div>
                <div v-if="healthDay?.workouts?.sessions.length" class="workout-lines">
                  <p v-for="session in healthDay.workouts.sessions" :key="session.id">
                    <strong>{{workoutName(session.activity_type)}}</strong>
                    <span>{{localTime(session.start_at)}} – {{localTime(session.end_at)}}</span>
                    <span>{{session.duration_minutes==null?'时长未提供':minutes(session.duration_minutes)}}</span>
                  </p>
                </div>
              </section>

              <!-- Vitals & Activity KPI tiles -->
              <section class="inspector-section">
                <div class="section-head">
                  <h3>健康与活动</h3>
                  <a v-if="healthDay" class="section-link" :href="'#health?date='+selected">健康详情 →</a>
                </div>

                <p v-if="healthError" class="error">健康资料读取失败：{{healthError}}</p>
                <div v-else-if="healthDay" class="kpi-tiles">
                  <div class="kpi-tile">
                    <span class="tile-label"><i class="tile-dot" :style="{background:metricTones.sleep}"></i>睡眠</span>
                    <strong class="tile-val">{{healthDay.sleep.total_asleep_minutes==null?'暂无':minutes(healthDay.sleep.total_asleep_minutes)}}</strong>
                    <small v-if="healthDay.sleep.sessions.length">{{healthDay.sleep.sessions.length}} 段睡眠记录</small>
                  </div>
                  <div class="kpi-tile">
                    <span class="tile-label"><i class="tile-dot" :style="{background:metricTones.heart}"></i>心率</span>
                    <strong class="tile-val">{{healthDay.heart_rate.avg_bpm==null?'暂无':bpm(healthDay.heart_rate.avg_bpm)}}</strong>
                    <small v-if="healthDay.heart_rate.sample_count">{{healthDay.heart_rate.min_bpm==null?'—':Math.round(healthDay.heart_rate.min_bpm)}}–{{healthDay.heart_rate.max_bpm==null?'—':Math.round(healthDay.heart_rate.max_bpm)}} · {{healthDay.heart_rate.sample_count}} 样本</small>
                  </div>
                  <div class="kpi-tile">
                    <span class="tile-label"><i class="tile-dot" :style="{background:metricTones.steps}"></i>步数</span>
                    <strong class="tile-val">{{healthDay.activity?.steps==null?'暂无':count(healthDay.activity.steps)+' 步'}}</strong>
                    <small>{{coverageLabel(healthDay.coverage.state)}}</small>
                  </div>
                  <div class="kpi-tile">
                    <span class="tile-label"><i class="tile-dot" :style="{background:metricTones.computer}"></i>电脑前台</span>
                    <strong class="tile-val">{{selectedProjection?.manictime_seconds==null?'暂无':seconds(selectedProjection.manictime_seconds)}}</strong>
                    <small>{{selectedProjection?(selectedProjection.covered.manictime?'有观测 · 非专注':'未覆盖'):(error?'读取失败':'读取中')}}</small>
                  </div>
                </div>
                <p v-else-if="selectedProjection" class="subtle">电脑前台：{{selectedProjection.manictime_seconds==null?'暂无记录':seconds(selectedProjection.manictime_seconds)}}（{{selectedProjection.covered.manictime?'有观测':'未覆盖'}}）</p>

                <div v-if="healthDay?.sleep.sessions.length" class="sleep-sessions">
                  <p v-for="session in healthDay.sleep.sessions.slice(0,3)" :key="session.id" class="detail-line">
                    <span>{{session.is_nap?'小睡':'主睡眠'}}</span>
                    <span>{{localTime(session.start_at)}} – {{localTime(session.end_at)}}</span>
                    <strong>{{session.time_asleep_minutes==null?'暂无':minutes(session.time_asleep_minutes)}}</strong>
                  </p>
                  <p v-if="healthDay.sleep.sessions.length>3" class="detail-line more">另有 {{healthDay.sleep.sessions.length-3}} 段，进入健康页查看。</p>
                </div>
              </section>

              <!-- Strict 3-layer Finance Breakdown (NEVER summed) -->
              <section v-if="selectedProjection" class="inspector-section">
                <div class="section-head">
                  <h3>花销来源</h3>
                  <span class="section-badge">三口径独立</span>
                </div>
                <div class="finance-layers">
                  <div v-for="key in (['ledger_expense','candidate_expense','manual_expense'] as ExpenseKey[])" :key="key" class="finance-layer-row" :class="{active:expense===key}">
                    <div class="layer-name">
                      <span>{{expenseLabels[key]}}</span>
                      <small :class="{covered:selectedProjection.covered[key]}">{{selectedProjection.covered[key]?'有记录':'未覆盖'}}</small>
                    </div>
                    <strong :class="{missing:selectedProjection[key]==null}">{{selectedProjection[key]==null?'暂无记录':money(selectedProjection[key]!)}}</strong>
                  </div>
                </div>
                <p class="layer-note">三种口径独立统计、不相加；导入候选尚非确认消费。</p>
              </section>

              <!-- Text & Event Evidence -->
              <section class="inspector-section">
                <div class="section-head">
                  <h3 class="source-heading">文字与事件来源 <span v-if="textEvidence.length">{{textEvidence.length}}</span></h3>
                </div>
                <p v-if="dayError" class="error">文字来源读取失败：{{dayError}}</p>
                <p v-else-if="!textEvidence.length" class="subtle">这一天暂无已接入的文字与事件来源。</p>
                <div v-else class="evidence-list">
                  <article v-for="(item,index) in textEvidence" :key="item.source_type+':'+item.id+':'+index" class="evidence">
                    <div class="evidence-top">
                      <span class="evidence-kind">{{evidenceKind(item)}}</span>
                      <button type="button" class="text-button" @click="read(item)">查看原文与详情</button>
                    </div>
                    <strong>{{title(item)}}</strong>
                    <p v-if="excerpt(item)">{{excerpt(item)}}</p>
                  </article>
                </div>

                <details v-if="financeEvidence.length" class="finance-source-group">
                  <summary>账单与手填来源 <span>{{financeEvidence.length}} 笔</span></summary>
                  <div class="finance-rows">
                    <article v-for="(item,index) in financeEvidence" :key="item.source_type+':'+item.id+':'+index" class="finance-row">
                      <div class="finance-row-main">
                        <strong>{{item.title||'交易对方未填'}}</strong>
                        <small>{{item.source_type==='finance_observation'?'账单线索 · 未确认':'手填流水'}}</small>
                      </div>
                      <button type="button" class="text-button" @click="read(item)">{{item.source_type==='finance_observation'?'查看账单来源':'打开记录'}}</button>
                      <p class="finance-facts">
                        <span v-for="(fact,factIndex) in statisticsFinanceFacts(item)" :key="factIndex">{{fact}}</span>
                      </p>
                    </article>
                  </div>
                </details>
              </section>
            </div>
          </aside>
        </Transition>
      </div>
    </template>
  </div>
</template>

<style scoped>
.statistics{
  display:grid;
  gap:var(--space-5);
  min-width:0;
}

/* ── Editorial Header ─────────────────────────────────────── */
.stats-heading{
  display:flex;
  justify-content:space-between;
  align-items:flex-end;
  gap:var(--space-4);
  flex-wrap:wrap;
  padding-bottom:var(--space-2);
}
.heading-copy{
  display:grid;
  gap:var(--space-1);
}
.heading-eyebrow{
  font-size:var(--text-xs);
  font-weight:650;
  letter-spacing:.08em;
  color:var(--ink-3);
}
.heading-title-row{
  display:flex;
  align-items:center;
  gap:var(--space-3);
  flex-wrap:wrap;
}
.stats-heading h1{
  margin:0;
  font-family:var(--font-display);
  font-size:var(--text-3xl);
  font-weight:700;
  letter-spacing:-.03em;
  line-height:1.15;
  color:var(--ink);
}
.span-chip{
  display:inline-flex;
  align-items:center;
  gap:var(--space-2);
  padding:4px var(--space-3);
  border:1px solid var(--line);
  border-radius:var(--radius-pill);
  background:var(--surface);
  color:var(--ink-2);
  font-size:var(--text-xs);
  font-weight:550;
  font-variant-numeric:tabular-nums;
  box-shadow:var(--shadow-xs);
}
.span-chip em{
  font-style:normal;
  color:var(--accent-ink);
  font-weight:650;
}
.loading-chip{
  padding:3px var(--space-2);
  border-radius:var(--radius-pill);
  background:var(--accent-soft);
  color:var(--accent-ink);
  font-size:var(--text-xs);
  font-weight:600;
}
.heading-actions{
  display:flex;
  align-items:center;
  gap:var(--space-3);
}
.mode-switch{
  margin-left:0;
}

/* ── Unified Command Bar ──────────────────────────────────── */
.command-bar{
  display:grid;
  gap:var(--space-3);
  padding:var(--space-3) var(--space-4);
  border:1px solid var(--line);
  border-radius:var(--radius-lg);
  background:var(--surface);
  box-shadow:var(--shadow-xs);
}
.command-row{
  display:flex;
  align-items:center;
  justify-content:space-between;
  gap:var(--space-3);
  flex-wrap:wrap;
}
.command-group{
  display:flex;
  align-items:center;
  gap:var(--space-2);
  flex-wrap:wrap;
  min-width:0;
}
.command-right{
  margin-left:auto;
}
.preset-switch,.grain-switch{
  margin-left:0;
}
.strip-divider{
  width:1px;
  height:22px;
  background:var(--line);
  margin:0 var(--space-1);
}
.pill-toggle{
  min-height:34px;
  padding:0 var(--space-3);
  border:1px solid var(--line);
  border-radius:var(--radius-sm);
  background:var(--surface);
  color:var(--ink-2);
  font:inherit;
  font-size:var(--text-sm);
  font-weight:550;
  cursor:pointer;
  transition:background-color var(--motion-fast) var(--motion-ease),border-color var(--motion-fast) var(--motion-ease),color var(--motion-fast) var(--motion-ease);
}
.pill-toggle:hover{
  border-color:var(--line-strong);
  background:var(--surface-2);
  color:var(--ink);
}
.pill-toggle.active{
  border-color:var(--accent-line);
  background:var(--accent-soft);
  color:var(--accent-ink);
}

.compare-pill{
  display:inline-flex;
  align-items:center;
  gap:var(--space-2);
  min-height:34px;
  padding:0 var(--space-3);
  border:1px solid var(--line);
  border-radius:var(--radius-sm);
  background:var(--surface-2);
  font-size:var(--text-sm);
  color:var(--ink-2);
  transition:border-color var(--motion-fast) var(--motion-ease),background-color var(--motion-fast) var(--motion-ease);
}
.compare-pill.active{
  border-color:var(--signal-line);
  background:var(--signal-soft);
  color:var(--signal-ink);
}
.compare-check{
  display:inline-flex;
  align-items:center;
  gap:6px;
  cursor:pointer;
  font-weight:550;
  white-space:nowrap;
}
.compare-check input{
  width:15px;
  height:15px;
  margin:0;
  accent-color:var(--accent);
}
.compare-range-btn{
  padding:2px var(--space-2);
  border:0;
  border-left:1px solid var(--signal-line);
  border-radius:0;
  background:transparent;
  color:var(--signal-ink);
  font:inherit;
  font-size:var(--text-xs);
  font-weight:600;
  font-variant-numeric:tabular-nums;
  cursor:pointer;
}
.compare-range-btn:hover{
  text-decoration:underline;
  text-underline-offset:3px;
}

.batch-select{
  display:inline-flex;
  align-items:center;
  gap:var(--space-2);
  min-height:34px;
  padding:0 var(--space-2) 0 var(--space-3);
  border:1px solid var(--line);
  border-radius:var(--radius-sm);
  background:var(--surface);
  font-size:var(--text-xs);
  color:var(--ink-3);
}
.batch-select select{
  width:auto;
  min-width:110px;
  max-width:210px;
  min-height:28px;
  padding:2px var(--space-2);
  border:0;
  background:transparent;
  color:var(--ink);
  font-size:var(--text-sm);
  font-weight:550;
}

.tray-row{
  display:flex;
  align-items:center;
  gap:var(--space-3);
  flex-wrap:wrap;
  padding-top:var(--space-3);
  border-top:1px solid var(--line-soft);
}
.tray-label{
  font-size:var(--text-xs);
  font-weight:650;
  color:var(--ink-2);
}
.tray-field{
  display:inline-flex;
  align-items:center;
  gap:var(--space-2);
  font-size:var(--text-xs);
  color:var(--ink-3);
}
.tray-field input[type=date]{
  width:auto;
  min-height:34px;
  padding:4px var(--space-2);
  border:1px solid var(--line);
  border-radius:var(--radius-sm);
  background:var(--surface-2);
  color:var(--ink);
  font-size:var(--text-sm);
  font-variant-numeric:tabular-nums;
}
.tray-primary{
  min-height:34px;
  padding:0 var(--space-3);
  border:1px solid var(--accent);
  border-radius:var(--radius-sm);
  background:var(--accent);
  color:var(--on-accent);
  font:inherit;
  font-size:var(--text-sm);
  font-weight:600;
  cursor:pointer;
}
.tray-primary:hover{background:var(--accent-hover)}
.tray-note{
  font-size:var(--text-xs);
  color:var(--ink-3);
}
.inline-warning{
  margin:0;
  font-size:var(--text-xs);
  color:var(--warning);
}

.alert-banner{
  margin:0;
  padding:var(--space-3) var(--space-4);
  border:1px solid var(--danger-line);
  border-radius:var(--radius-md);
  background:var(--danger-bg);
  color:var(--danger);
  font-size:var(--text-sm);
}

/* ── Metric Filter Bar ────────────────────────────────────── */
.metric-toolbar{
  display:flex;
  align-items:center;
  justify-content:space-between;
  flex-wrap:wrap;
  gap:var(--space-3);
}
.lenses{
  margin-left:0;
  flex-wrap:wrap;
}
.metric-toolbar-right{
  display:flex;
  align-items:center;
  flex-wrap:wrap;
  gap:var(--space-2);
  margin-left:auto;
}

.metric-custom,.stats-methods{
  position:relative;
}
.metric-custom summary,.stats-methods summary{
  list-style:none;
  display:inline-flex;
  align-items:center;
  gap:var(--space-2);
  min-height:36px;
  padding:0 var(--space-3);
  border:1px solid var(--line);
  border-radius:var(--radius-pill);
  background:var(--surface);
  color:var(--ink-2);
  font-size:var(--text-sm);
  font-weight:600;
  cursor:pointer;
  box-shadow:var(--shadow-xs);
  user-select:none;
  transition:border-color var(--motion-fast) var(--motion-ease),background-color var(--motion-fast) var(--motion-ease),color var(--motion-fast) var(--motion-ease);
}
.metric-custom summary::-webkit-details-marker,.stats-methods summary::-webkit-details-marker{display:none}
.metric-custom summary:hover,.stats-methods summary:hover{
  border-color:var(--line-strong);
  color:var(--ink);
}
.metric-custom[open] summary,.stats-methods[open] summary{
  border-color:var(--accent-line);
  background:var(--accent-soft);
  color:var(--accent-ink);
}
.metric-custom summary:focus-visible,.stats-methods summary:focus-visible{
  outline:none;
  box-shadow:var(--ring);
}
.summary-count{
  padding:1px 7px;
  border-radius:var(--radius-pill);
  background:var(--surface-3);
  color:var(--ink-2);
  font-size:var(--text-xs);
  font-weight:600;
  font-variant-numeric:tabular-nums;
}
.metric-custom[open] .summary-count{
  background:var(--surface);
  color:var(--accent-ink);
}

.metric-popover,.methods-popover{
  position:absolute;
  top:calc(100% + var(--space-2));
  right:0;
  z-index:var(--z-sticky);
  padding:var(--space-4);
  border:1px solid var(--line);
  border-radius:var(--radius-md);
  background:var(--surface);
  box-shadow:var(--shadow-md);
}
.metric-popover{
  width:min(420px,calc(100vw - var(--space-8)));
  display:grid;
  gap:var(--space-3);
}
.metric-popover-head{
  font-size:var(--text-xs);
  font-weight:600;
  color:var(--ink-3);
}
.metric-chips{
  display:flex;
  align-items:center;
  flex-wrap:wrap;
  gap:var(--space-2);
}
.metric-chips button{
  display:inline-flex;
  align-items:center;
  gap:var(--space-2);
  min-height:34px;
  padding:0 var(--space-3);
  border:1px solid var(--line);
  border-radius:var(--radius-pill);
  background:var(--surface);
  color:var(--ink-2);
  font:inherit;
  font-size:var(--text-sm);
  font-weight:550;
  cursor:pointer;
  transition:border-color var(--motion-fast) var(--motion-ease),background-color var(--motion-fast) var(--motion-ease),color var(--motion-fast) var(--motion-ease);
}
.metric-chips button:hover{
  border-color:var(--line-strong);
  color:var(--ink);
}
.metric-chips button.active{
  border-color:var(--accent-line);
  background:var(--accent-soft);
  color:var(--accent-ink);
}
.metric-chips button:focus-visible{
  outline:none;
  box-shadow:var(--ring);
}
.metric-marker{
  width:8px;
  height:8px;
  flex:none;
  border-radius:var(--radius-pill);
}

.stats-methods summary{
  color:var(--ink-3);
  font-weight:550;
}
.methods-popover{
  width:min(400px,calc(100vw - var(--space-8)));
  display:grid;
  gap:var(--space-2);
}
.methods-popover p{
  margin:0;
  font-size:var(--text-xs);
  color:var(--ink-2);
  line-height:var(--leading-ui);
}

.inspector-toggle{
  display:inline-flex;
  align-items:center;
  gap:var(--space-2);
  min-height:36px;
  padding:0 var(--space-3);
  border:1px solid var(--line);
  border-radius:var(--radius-pill);
  background:var(--surface);
  color:var(--ink);
  font:inherit;
  font-size:var(--text-sm);
  font-weight:600;
  font-variant-numeric:tabular-nums;
  white-space:nowrap;
  cursor:pointer;
  box-shadow:var(--shadow-xs);
  transition:border-color var(--motion-fast) var(--motion-ease),background-color var(--motion-fast) var(--motion-ease),color var(--motion-fast) var(--motion-ease);
}
.inspector-toggle:hover{
  border-color:var(--line-strong);
  background:var(--surface-2);
}
.inspector-toggle.open{
  border-color:var(--brand-ink);
  background:var(--brand-ink);
  color:var(--on-brand);
}
.inspector-toggle small{
  font-size:var(--text-xs);
  color:var(--ink-3);
  font-weight:500;
}
.inspector-toggle.open small{
  color:var(--on-brand-muted);
}
.inspector-dot{
  width:7px;
  height:7px;
  border-radius:var(--radius-pill);
  background:var(--signal);
  flex:none;
}
.inspector-toggle.open .inspector-dot{
  background:var(--accent);
}

/* ── Bento Charts Grid ────────────────────────────────────── */
.stats-layout{
  display:grid;
  grid-template-columns:minmax(0,1fr);
  gap:var(--space-5);
  align-items:start;
  min-width:0;
}
.stats-layout.docked{
  grid-template-columns:minmax(0,1fr) minmax(300px,var(--inspector-width));
}
.chart-canvas{
  min-width:0;
  container-type:inline-size;
}
.charts{
  display:grid;
  grid-template-columns:repeat(3,minmax(0,1fr));
  gap:var(--space-4);
  min-width:0;
}
.charts.single{grid-template-columns:minmax(0,1fr)}
.charts.pair{grid-template-columns:repeat(2,minmax(0,1fr))}
.chart-cell{min-width:0}

/* ── Projects Summary Card ────────────────────────────────── */
.stats-projects-card{
  margin-top:var(--space-5);
  padding:var(--space-5);
  border:1px solid var(--line);
  border-radius:var(--radius-lg);
  background:var(--surface);
  box-shadow:var(--shadow-xs);
  display:grid;
  gap:var(--space-4);
}
.stats-projects-head{
  display:flex;
  align-items:flex-end;
  justify-content:space-between;
  flex-wrap:wrap;
  gap:var(--space-3);
}
.stats-projects-eyebrow{
  display:block;
  font-size:var(--text-xs);
  font-weight:600;
  letter-spacing:.08em;
  color:var(--ink-3);
}
.stats-projects-head h2{
  margin:var(--space-1) 0 0;
  font-size:var(--text-xl);
  font-weight:700;
  color:var(--ink);
}
.stats-projects-summary{
  display:flex;
  align-items:center;
  flex-wrap:wrap;
  gap:var(--space-2);
}
.stats-projects-summary span{
  display:inline-flex;
  align-items:baseline;
  gap:6px;
  padding:4px var(--space-3);
  border:1px solid var(--line-soft);
  border-radius:var(--radius-pill);
  background:var(--surface-2);
  color:var(--ink-2);
  font-size:var(--text-xs);
  font-variant-numeric:tabular-nums;
}
.stats-projects-summary strong{
  color:var(--ink);
  font-size:var(--text-sm);
  font-weight:700;
}
.stats-project-list{
  display:grid;
  gap:var(--space-2);
}
.stats-project-row{
  display:flex;
  align-items:center;
  justify-content:space-between;
  flex-wrap:wrap;
  gap:var(--space-3);
  padding:var(--space-3) var(--space-4);
  border:1px solid var(--line-soft);
  border-radius:var(--radius-md);
  background:var(--surface-2);
  transition:border-color var(--motion-fast) var(--motion-ease),background-color var(--motion-fast) var(--motion-ease);
}
.stats-project-row:hover{
  border-color:var(--line);
  background:var(--surface);
}
.stats-project-main{
  display:grid;
  gap:4px;
  min-width:0;
}
.stats-project-title-row{
  display:flex;
  align-items:center;
  flex-wrap:wrap;
  gap:var(--space-2);
}
.stats-project-title{
  font-size:var(--text-md);
  font-weight:650;
  color:var(--ink);
  text-decoration:none;
  overflow-wrap:anywhere;
}
.stats-project-title:hover{
  color:var(--accent-ink);
  text-decoration:underline;
  text-underline-offset:3px;
}
.stats-project-row .pill.completed{
  background:var(--success-bg);
  color:var(--success);
}
.stats-project-span{
  font-size:var(--text-xs);
  color:var(--ink-3);
  font-variant-numeric:tabular-nums;
}
.stats-project-metrics{
  display:flex;
  align-items:center;
  flex-wrap:wrap;
  gap:var(--space-4);
  margin-left:auto;
  font-size:var(--text-xs);
  color:var(--ink-2);
  font-variant-numeric:tabular-nums;
}
.stats-project-task-cell{
  display:grid;
  gap:4px;
  min-width:96px;
}
.stats-project-track{
  display:block;
  width:100%;
  height:4px;
  border-radius:var(--radius-pill);
  background:var(--surface-3);
  overflow:hidden;
}
.stats-project-track>span{
  display:block;
  height:100%;
  border-radius:inherit;
  background:var(--signal-ink);
}
.stats-project-mentions{
  padding:3px var(--space-2);
  border-radius:var(--radius-pill);
  background:var(--signal-soft);
  color:var(--signal-ink);
  font-weight:550;
}
.stats-project-mentions strong{
  font-weight:700;
}

.no-metrics{
  grid-column:1/-1;
  min-height:160px;
  display:grid;
  place-content:center;
  gap:var(--space-2);
  text-align:center;
  padding:var(--space-6);
  border:1px dashed var(--line-strong);
  border-radius:var(--radius-lg);
  background:var(--surface);
}
.no-metrics p{
  margin:0;
  font-size:var(--text-md);
  font-weight:600;
  color:var(--ink-2);
}
.no-metrics span{
  font-size:var(--text-sm);
  color:var(--ink-3);
}

.expense-switch{
  margin-left:0;
  padding:2px;
}
.expense-switch button{
  min-height:26px;
  padding:2px var(--space-2);
  font-size:var(--text-xs);
}

/* ── Slide-over / Docked Day Inspector ────────────────────── */
.day-panel{
  box-sizing:border-box;
  min-width:0;
  display:flex;
  flex-direction:column;
  border:1px solid var(--line);
  border-radius:var(--radius-lg);
  background:var(--surface);
  box-shadow:var(--shadow-sm);
  overflow:auto;
}
.day-panel.docked{
  position:sticky;
  top:calc(var(--topbar-h) + var(--space-3));
  max-height:calc(100dvh - var(--topbar-h) - var(--space-6));
}
.day-panel.floating{
  position:fixed;
  z-index:var(--z-overlay);
  top:calc(var(--topbar-h) + var(--space-3));
  right:var(--space-4);
  bottom:var(--space-4);
  width:min(var(--inspector-width),calc(100vw - var(--space-8)));
  max-height:none;
  box-shadow:var(--shadow-pop);
}
.inspector-resize{
  position:absolute;
  inset:0 auto 0 0;
  z-index:3;
  width:12px;
  cursor:ew-resize;
  touch-action:none;
}
.inspector-resize::before{
  content:'';
  position:absolute;
  left:4px;
  top:44%;
  bottom:44%;
  width:3px;
  border-radius:var(--radius-pill);
  background:var(--line);
  transition:background-color var(--motion-fast) var(--motion-ease);
}
.inspector-resize:hover::before{
  background:var(--accent);
}
.inspector-resize:focus-visible{
  outline:none;
  box-shadow:var(--ring);
}

.inspector-heading{
  position:sticky;
  top:0;
  z-index:2;
  display:flex;
  justify-content:space-between;
  align-items:flex-start;
  gap:var(--space-3);
  flex-wrap:wrap;
  padding:var(--space-4) var(--space-5);
  border-bottom:1px solid var(--line-soft);
  background:color-mix(in srgb,var(--surface) 94%,transparent);
}
.inspector-date-meta{
  display:grid;
  gap:2px;
}
.inspector-eyebrow{
  font-size:var(--text-xs);
  font-weight:650;
  color:var(--ink-3);
}
.inspector-heading h2{
  margin:0;
  font-family:var(--font-display);
  font-size:var(--text-xl);
  font-weight:700;
  letter-spacing:-.025em;
  font-variant-numeric:tabular-nums;
  color:var(--ink);
}
.inspector-source-count{
  display:block;
  margin-top:2px;
  color:var(--signal-ink);
  font-size:var(--text-xs);
  font-weight:550;
}
.inspector-actions{
  display:flex;
  align-items:center;
  flex-wrap:wrap;
  gap:var(--space-2);
}
.open-day-btn{
  min-height:32px;
  padding:0 var(--space-3);
  border:1px solid var(--accent-line);
  border-radius:var(--radius-sm);
  background:var(--accent-soft);
  color:var(--accent-ink);
  font:inherit;
  font-size:var(--text-xs);
  font-weight:650;
  cursor:pointer;
}
.open-day-btn:hover{
  background:var(--accent-soft-2);
}
.icon-action-btn{
  min-height:32px;
  padding:0 var(--space-2);
  border:1px solid var(--line);
  border-radius:var(--radius-sm);
  background:var(--surface);
  color:var(--ink-2);
  font:inherit;
  font-size:var(--text-xs);
  font-weight:550;
  cursor:pointer;
}
.icon-action-btn:hover{
  border-color:var(--line-strong);
  background:var(--surface-2);
  color:var(--ink);
}
.open-day-btn:focus-visible,.icon-action-btn:focus-visible{
  outline:none;
  box-shadow:var(--ring);
}

.inspector-loading{
  padding:var(--space-6) var(--space-5);
  color:var(--ink-3);
  font-size:var(--text-sm);
}
.inspector-body{
  display:grid;
  gap:var(--space-4);
  padding:var(--space-4) var(--space-5) var(--space-6);
}
.inspector-source-note{
  margin:0;
  padding:var(--space-2) var(--space-3);
  border-radius:var(--radius-sm);
  background:var(--signal-soft);
  color:var(--signal-ink);
  font-size:var(--text-xs);
  line-height:1.65;
}

.inspector-section{
  display:grid;
  gap:var(--space-3);
  padding-top:var(--space-3);
  border-top:1px solid var(--line-soft);
}
.section-head{
  display:flex;
  align-items:center;
  justify-content:space-between;
  gap:var(--space-2);
}
.section-head h3{
  margin:0;
  font-size:var(--text-sm);
  font-weight:700;
  color:var(--ink);
}
.section-head h3 span{
  margin-left:var(--space-1);
  color:var(--ink-3);
  font-weight:500;
}
.section-link{
  color:var(--accent-ink);
  font-size:var(--text-xs);
  font-weight:600;
}
.section-badge{
  padding:2px var(--space-2);
  border-radius:var(--radius-pill);
  background:var(--surface-3);
  color:var(--ink-3);
  font-size:var(--text-xs);
  font-weight:550;
}

.kpi-tiles{
  display:grid;
  grid-template-columns:repeat(2,minmax(0,1fr));
  gap:var(--space-2);
}
.kpi-tile{
  display:grid;
  gap:3px;
  padding:var(--space-3);
  border:1px solid var(--line-soft);
  border-radius:var(--radius-md);
  background:var(--surface-2);
  min-width:0;
}
.tile-label{
  display:inline-flex;
  align-items:center;
  gap:6px;
  font-size:var(--text-xs);
  color:var(--ink-3);
  font-weight:550;
}
.tile-dot{
  width:6px;
  height:6px;
  border-radius:var(--radius-pill);
  flex:none;
}
.tile-val{
  font-size:var(--text-md);
  font-weight:700;
  color:var(--ink);
  font-variant-numeric:tabular-nums;
  letter-spacing:-.02em;
}
.kpi-tile small{
  font-size:var(--text-xs);
  color:var(--ink-3);
  font-variant-numeric:tabular-nums;
}

.sleep-sessions{
  display:grid;
  gap:var(--space-1);
  padding:var(--space-2) var(--space-3);
  border-radius:var(--radius-sm);
  background:var(--surface-2);
}
.detail-line{
  display:flex;
  align-items:center;
  justify-content:space-between;
  gap:var(--space-2);
  margin:0;
  font-size:var(--text-xs);
  color:var(--ink-2);
  font-variant-numeric:tabular-nums;
}
.detail-line strong{color:var(--ink)}
.detail-line.more{color:var(--ink-3)}

.extra-list{
  display:grid;
  gap:var(--space-2);
}
.extended-health-row{
  display:flex;
  align-items:center;
  justify-content:space-between;
  gap:var(--space-3);
  padding:var(--space-2) var(--space-3);
  border:1px solid var(--line-soft);
  border-radius:var(--radius-sm);
  background:var(--surface-2);
}
.extended-health-row.chosen{
  border-color:var(--accent-line);
  background:var(--accent-soft);
}
.extended-health-row strong{
  font-size:var(--text-xs);
  color:var(--ink);
}
.extended-health-row p{
  margin:2px 0 0;
  font-size:var(--text-xs);
  color:var(--ink-2);
  font-variant-numeric:tabular-nums;
}
.extended-health-row a{
  flex:none;
  color:var(--accent-ink);
  font-size:var(--text-xs);
  font-weight:600;
}
.workout-lines{
  display:grid;
  gap:var(--space-1);
}
.workout-lines p{
  display:flex;
  align-items:center;
  flex-wrap:wrap;
  gap:var(--space-2);
  margin:0;
  padding:var(--space-2) var(--space-3);
  border-radius:var(--radius-sm);
  background:var(--surface-2);
  font-size:var(--text-xs);
  color:var(--ink-2);
}

.finance-layers{
  display:grid;
  gap:var(--space-2);
}
.finance-layer-row{
  display:flex;
  align-items:center;
  justify-content:space-between;
  gap:var(--space-3);
  padding:var(--space-2) var(--space-3);
  border:1px solid var(--line-soft);
  border-radius:var(--radius-sm);
  background:var(--surface-2);
}
.finance-layer-row.active{
  border-color:var(--accent-line);
  background:var(--accent-soft);
}
.layer-name{
  display:flex;
  align-items:center;
  gap:var(--space-2);
  font-size:var(--text-xs);
  color:var(--ink-2);
  font-weight:550;
}
.layer-name small{
  padding:1px 6px;
  border-radius:var(--radius-pill);
  background:var(--surface-3);
  color:var(--ink-3);
  font-size:var(--text-xs);
}
.layer-name small.covered{
  background:var(--signal-soft);
  color:var(--signal-ink);
}
.finance-layer-row strong{
  font-size:var(--text-sm);
  font-weight:700;
  color:var(--ink);
  font-variant-numeric:tabular-nums;
}
.finance-layer-row strong.missing{
  font-size:var(--text-xs);
  font-weight:500;
  color:var(--ink-3);
}
.layer-note{
  margin:0;
  font-size:var(--text-xs);
  color:var(--ink-3);
}

.evidence-list{
  display:grid;
  gap:var(--space-2);
}
.evidence{
  display:grid;
  gap:var(--space-1);
  padding:var(--space-3);
  border:1px solid var(--line-soft);
  border-radius:var(--radius-md);
  background:var(--surface-2);
  transition:border-color var(--motion-fast) var(--motion-ease),background-color var(--motion-fast) var(--motion-ease);
}
.evidence:hover{
  border-color:var(--line);
  background:var(--surface);
}
.evidence-top{
  display:flex;
  align-items:center;
  justify-content:space-between;
  gap:var(--space-2);
}
.evidence-kind{
  padding:1px 7px;
  border-radius:var(--radius-pill);
  background:var(--signal-soft);
  color:var(--signal-ink);
  font-size:var(--text-xs);
  font-weight:600;
}
.evidence strong{
  font-size:var(--text-sm);
  color:var(--ink);
  line-height:1.45;
  overflow-wrap:anywhere;
}
.evidence p{
  margin:0;
  font-size:var(--text-xs);
  color:var(--ink-2);
  line-height:1.65;
  overflow-wrap:anywhere;
}

.finance-source-group{
  margin-top:var(--space-2);
  padding-top:var(--space-3);
  border-top:1px solid var(--line-soft);
}
.finance-source-group>summary{
  cursor:pointer;
  color:var(--ink-2);
  font-size:var(--text-sm);
  font-weight:650;
}
.finance-source-group>summary span{
  margin-left:var(--space-1);
  color:var(--ink-3);
  font-weight:500;
}
.finance-rows{
  display:grid;
  gap:var(--space-2);
  margin-top:var(--space-2);
}
.finance-row{
  display:grid;
  grid-template-columns:minmax(0,1fr) auto;
  gap:var(--space-1) var(--space-3);
  align-items:start;
  padding:var(--space-2) var(--space-3);
  border:1px solid var(--line-soft);
  border-radius:var(--radius-sm);
  background:var(--surface-2);
}
.finance-row-main{
  display:grid;
  gap:2px;
  min-width:0;
}
.finance-row-main strong{
  font-size:var(--text-xs);
  color:var(--ink);
  overflow-wrap:anywhere;
}
.finance-row-main small{
  font-size:var(--text-xs);
  color:var(--ink-3);
}
.finance-facts{
  display:flex;
  flex-wrap:wrap;
  gap:4px var(--space-2);
  grid-column:1/-1;
  margin:0;
  color:var(--ink-2);
  font-size:var(--text-xs);
  font-variant-numeric:tabular-nums;
}
.finance-row button{
  grid-column:2;
  grid-row:1;
  padding:0;
  white-space:nowrap;
}

.subtle{
  margin:0;
  font-size:var(--text-xs);
  color:var(--ink-3);
  line-height:1.6;
}
.error{
  margin:0;
  font-size:var(--text-xs);
  color:var(--danger);
}

.archive-evidence-enter-active,.archive-evidence-leave-active{
  transition:opacity var(--motion-panel) var(--motion-ease),transform var(--motion-panel) var(--motion-ease);
}
.archive-evidence-enter-from{opacity:0;transform:translateX(12px)}
.archive-evidence-leave-to{opacity:0;transform:translateX(8px)}

@container (max-width:1500px){
  .charts{grid-template-columns:repeat(2,minmax(0,1fr))}
  .charts.single{grid-template-columns:minmax(0,1fr)}
}
@container (max-width:820px){
  .charts,.charts.pair{grid-template-columns:1fr}
}
@media (max-width:1150px){
  .stats-layout.docked{grid-template-columns:1fr}
  .day-panel.docked{position:relative;top:auto;max-height:68dvh}
}
@media (max-width:680px){
  .command-bar{padding:var(--space-3)}
  .command-right{margin-left:0;width:100%}
  .strip-divider{display:none}
  .metric-toolbar{align-items:stretch}
  .metric-toolbar-right{margin-left:0;width:100%}
  .metric-popover,.methods-popover{position:static;margin-top:var(--space-2);width:100%}
  .kpi-tiles{grid-template-columns:1fr}
  .day-panel.floating{inset:calc(var(--topbar-h) + var(--space-2)) var(--space-2) calc(var(--tabbar-h) + var(--space-2)) var(--space-2);width:auto}
  .inspector-resize{display:none}
  .archive-evidence-enter-from{transform:translateY(10px)}
  .archive-evidence-leave-to{transform:translateY(7px)}
}
@media (prefers-reduced-motion:reduce){
  .pill-toggle,.compare-pill,.metric-custom summary,.stats-methods summary,.metric-chips button,.inspector-toggle,.evidence,.stats-project-row,.archive-evidence-enter-active,.archive-evidence-leave-active{transition:none}
}
</style>
