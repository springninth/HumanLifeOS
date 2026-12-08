<script setup lang="ts">
import {computed,nextTick,onMounted,onUnmounted,ref,watch} from 'vue'
import {healthGet,healthPost,saveHealthKnowledgePolicy,duration,metric,localTime,type HealthDay,type HealthRange,type HealthKnowledgePolicy,type HealthMetric,type HealthStatus,type QrSession} from './health'
import {ApiError,request} from './api'
import {addDays,domainFor,isDate} from './time-range'
import {aggregateSleepStages,aggregateSourceStages} from './health-format'
import {healthChunks,healthRangeValid,healthViewHash,readHealthView} from './health-range'
import {aggregateDaily,summarizeDaily,type AggregateMode} from './statistics-data'
import TimeRangeBrush from './TimeRangeBrush.vue'
import StatisticsTrendChart from './StatisticsTrendChart.vue'
import HealthDayPicker from './HealthDayPicker.vue'
import HealthSamplePlot from './HealthSamplePlot.vue'
import {hasHealthObservation,hasHealthSection,healthDetailViewFromHash,healthLinkedPages,healthSampleView,type HealthDetailView} from './health-workspace'
const today=()=>new Date().toLocaleDateString('sv-SE')
const props=defineProps<{returnTo?:string}>()
const emit=defineEmits<{openKnowledge:[date:string];back:[]}>()
const initial=readHealthView(location.hash,today())||{date:today(),from:addDays(today(),-6),to:today()}
const sampleLimit=ref(50),selectedDayPanel=ref<HTMLElement|null>(null),aiScopeOpen=ref(false),healthKnowledgeOpen=ref(false),calendarOpen=ref(false),detailView=ref<HealthDetailView>(healthDetailViewFromHash(location.hash))
const datePickerButton=ref<HTMLButtonElement|null>(null),rangeStartButton=ref<HTMLButtonElement|null>(null),rangeEndButton=ref<HTMLButtonElement|null>(null),rangeCalendarOpen=ref(false),rangePickSide=ref<'from'|'to'>('from')
const dayCalendar=ref<InstanceType<typeof HealthDayPicker>|null>(null),rangeCalendar=ref<InstanceType<typeof HealthDayPicker>|null>(null)
const date=ref(initial.date),from=ref(initial.from),to=ref(initial.to),draftFrom=ref(initial.from),draftTo=ref(initial.to),customOpen=ref(false),connectionOpen=ref(false)
const status=ref<HealthStatus|null>(null),day=ref<HealthDay|null>(null),range=ref<HealthRange|null>(null),lastRange=ref<HealthRange|null>(null),qr=ref<QrSession|null>(null)
const healthPolicy=ref<HealthKnowledgePolicy|null>(null),policyEnabled=ref(false),policyMetrics=ref<HealthMetric[]>([]),policyLoading=ref(false),policySaving=ref(false),policyError=ref('')
const busy=ref(false),generatingQr=ref(false),polling=ref(false),pollError=ref(''),connectionError=ref(''),notice=ref(''),rangeError=ref(''),dayError=ref(''),rangeLoading=ref(false),dayLoading=ref(false),hover=ref('')
const tabsEl=ref<HTMLElement|null>(null),tabSlider=ref({x:0,w:0,ready:false})
let timer:ReturnType<typeof setTimeout>|undefined,rangeGeneration=0,dayGeneration=0,stopped=false,tabObserver:ResizeObserver|undefined
watch(date,()=>{sampleLimit.value=50})
const heartSamples=computed(()=>(day.value?.heart_rate.samples||[]).map(sample=>({id:sample.id,at:sample.at,value:sample.bpm})))
const heartPlotCount=computed(()=>healthSampleView(heartSamples.value).length)
function stageTotal(stages:{minutes:number}[]){return stages.reduce((sum,stage)=>sum+Math.max(0,stage.minutes),0)}
function chooseDayInput(value:string){if(!isDate(value))return;if(value>=from.value&&value<=to.value)selectDate(value);else{date.value=value;setRange({from:addDays(value,-6),to:value})}}
const domain=computed(()=>domainFor(from.value,to.value,366))
const authorized=computed(()=>status.value?.connection?.state==='authorized')
const policyCoverage=computed(()=>healthPolicy.value?.coverage)
const policyDirty=computed(()=>{const saved=healthPolicy.value;if(!saved)return false;return saved.enabled!==policyEnabled.value||[...saved.allowed_metrics].sort().join('|')!==[...policyMetrics.value].sort().join('|')})
const dayPreview=computed(()=>{
  if(!day.value)return []
  const rows:{key:HealthMetric;label:string;value:string}[]=[]
  if(policyMetrics.value.includes('sleep'))rows.push({key:'sleep',label:'睡眠',value:day.value.sleep.total_asleep_minutes==null?'当天无记录':duration(day.value.sleep.total_asleep_minutes)+'（按醒来日期）'})
  if(policyMetrics.value.includes('heart_rate'))rows.push({key:'heart_rate',label:'心率',value:day.value.heart_rate.avg_bpm==null?'当天无样本':`${metric(day.value.heart_rate.avg_bpm,'次/分')} · ${day.value.heart_rate.sample_count} 个样本`})
  if(policyMetrics.value.includes('activity'))rows.push({key:'activity',label:'活动',value:day.value.activity?.steps==null?'当天无记录':`${metric(day.value.activity.steps,'步')}${day.value.activity.distance_m==null?'':' · '+metric(day.value.activity.distance_m,'米')}`})
  if(policyMetrics.value.includes('spo2'))rows.push({key:'spo2',label:'血氧',value:day.value.spo2?.avg_pct==null?'当天无样本':`${metric(day.value.spo2.avg_pct,'%')} · ${day.value.spo2.sample_count} 个样本`})
  if(policyMetrics.value.includes('stress'))rows.push({key:'stress',label:'压力',value:day.value.stress?.avg_score==null?'当天无样本':`${metric(day.value.stress.avg_score,'分')} · ${day.value.stress.sample_count} 个样本`})
  if(policyMetrics.value.includes('workouts'))rows.push({key:'workouts',label:'专项运动',value:(day.value.workouts?.session_count??0)>0?`${day.value.workouts!.session_count} 次 · ${duration(day.value.workouts!.total_duration_minutes)}`:'当天无记录'})
  return rows
})
const syncLabel=computed(()=>({idle:'尚未同步',queued:'等待同步',running:'正在同步',succeeded:'同步完成',partial:'部分同步完成',failed:'同步失败'}[status.value?.sync.state||'idle']))
const syncBadge=computed(()=>{const s=status.value;if(!s)return {tone:'idle',text:'读取连接状态…'};if(authorized.value){const st=s.sync.state;return {tone:st==='failed'?'danger':st==='partial'?'warn':st==='running'||st==='queued'?'busy':'ok',text:'小米运动健康 · '+syncLabel.value}}if(s.connection?.state==='reauth_required')return {tone:'warn',text:'授权已失效 · 重新扫码'};return {tone:'idle',text:'未连接小米运动健康'}})
const message=(e:unknown)=>e instanceof Error?e.message:'操作未完成，请检查本机服务后重试。'
const weekdayLabel=computed(()=>isDate(date.value)?['周日','周一','周二','周三','周四','周五','周六'][new Date(date.value+'T00:00:00').getDay()]:'')
const isToday=computed(()=>date.value===today())
type MetricKey='sleep'|'heart'|'steps'|'spo2'|'stress'|'workouts'
type RangeDay=HealthRange['days'][number]
const metrics:{id:MetricKey;title:string;unit:string;description:string;tone:string;label:string;format:(value:number)=>string}[]=[
{id:'sleep',title:'睡眠',unit:'小时 / 分钟',description:'醒来日期归属；有记录日的日均实际睡眠。',tone:'var(--viz-5)',label:'有记录日日均',format:duration},
{id:'heart',title:'心率',unit:'次 / 分',description:'样本均值按样本数加权；每日均值有舍入。',tone:'var(--viz-5)',label:'样本加权均值',format:value=>metric(value,'次/分')},
{id:'steps',title:'步数',unit:'步',description:'设备记录的每日步数；本期为已记录日累计。',tone:'var(--viz-8)',label:'累计',format:value=>metric(value,'步')},
{id:'spo2',title:'血氧',unit:'%',description:'按实际样本计算的每日均值。',tone:'var(--viz-3)',label:'样本加权均值',format:value=>metric(value,'%')},
{id:'stress',title:'压力',unit:'分',description:'按实际样本计算的每日均值；仅保留设备分值。',tone:'var(--viz-6)',label:'样本加权均值',format:value=>metric(value,'分')},
{id:'workouts',title:'专项运动',unit:'小时 / 分钟',description:'按开始日期归属；本期为已记录运动时长累计。',tone:'var(--viz-7)',label:'累计',format:duration}
]
function metricValue(day:RangeDay,id:MetricKey){switch(id){case 'sleep':return day.sleep_minutes;case 'heart':return day.heart_rate_avg_bpm;case 'steps':return day.steps;case 'spo2':return day.spo2_avg_pct??null;case 'stress':return day.stress_avg_score??null;case 'workouts':return (day.workout_count??0)>0?day.workout_minutes??null:null}}
function values(source:HealthRange|null,id:MetricKey,start:string,end:string){return (source?.days||[]).filter(d=>d.date>=start&&d.date<=end).map(d=>({date:d.date,value:metricValue(d,id),weight:id==='heart'?d.heart_rate_samples:id==='spo2'?d.spo2_samples:id==='stress'?d.stress_samples:undefined}))}
function aggregateMode(id:MetricKey):AggregateMode{return id==='sleep'?'mean':id==='heart'||id==='spo2'||id==='stress'?'weighted':'sum'}
const visibleMetrics=computed(()=>metrics.filter(item=>!['spo2','stress','workouts'].includes(item.id)||(range.value?.days||[]).some(day=>day.date>=from.value&&day.date<=to.value&&metricValue(day,item.id)!=null)))
const chartBuckets=computed(()=>Object.fromEntries(metrics.map(m=>[m.id,aggregateDaily(from.value,to.value,values(range.value,m.id,from.value,to.value),'day',aggregateMode(m.id))])) as Record<MetricKey,ReturnType<typeof aggregateDaily>>)
const chartSummaries=computed(()=>Object.fromEntries(metrics.map(m=>[m.id,range.value?summarizeDaily(from.value,to.value,values(range.value,m.id,from.value,to.value),aggregateMode(m.id)):null])) as Record<MetricKey,ReturnType<typeof summarizeDaily>|null>)
const coverageNotes=computed(()=>{const days=(range.value?.days||[]).filter(d=>d.date>=from.value&&d.date<=to.value);return {partial:days.filter(d=>d.coverage==='partial').length,stale:days.filter(d=>d.coverage==='stale').length}})
const observedDates=computed(()=>(range.value?.days||[]).filter(d=>d.sleep_minutes!=null||d.heart_rate_avg_bpm!=null||d.steps!=null||d.spo2_avg_pct!=null||d.stress_avg_score!=null||(d.workout_count??0)>0).map(d=>d.date))
const linkedPages=computed(()=>healthLinkedPages(date.value,from.value,to.value))
function sampleTime(value:string){return Number.isNaN(new Date(value).getTime())?'时间不可用':localTime(value)}
function clock(value:string){const d=new Date(value);return Number.isNaN(d.getTime())?'时间不可用':d.toLocaleTimeString('zh-CN',{timeZone:'Asia/Shanghai',hour:'2-digit',minute:'2-digit',hour12:false})}
const brushPoints=computed(()=>(range.value||lastRange.value)?.days.filter(d=>d.date>=domain.value.from&&d.date<=domain.value.to).map(d=>({date:d.date,value:Number(d.sleep_minutes!=null)+Number(d.heart_rate_avg_bpm!=null)+Number(d.steps!=null)+Number(d.spo2_avg_pct!=null)+Number(d.stress_avg_score!=null)+Number((d.workout_count??0)>0)}))||[])
/* ── 当天指标卡：缺失值一律显示“暂无记录 / 暂无样本”，不补 0 ── */
type VitalPart={n:string;u:string}
type Vital={id:HealthDetailView;title:string;tone:string;parts:VitalPart[];text:string;sub:string;state:'ok'|'empty'|'loading'}
const fmtNum=(value:number)=>Number(value.toFixed(1)).toLocaleString('zh-CN')
function minutesParts(value:number):VitalPart[]{const total=Math.round(value);return [{n:String(Math.floor(total/60)),u:'小时'},{n:String(total%60),u:'分'}]}
const vitals=computed<Vital[]>(()=>{
  const d=day.value
  function build(id:HealthDetailView,title:string,tone:string,emptyText:string,parts:VitalPart[]|null,sub=''):Vital{
    if(!d)return {id,title,tone,parts:[],text:'—',sub:'',state:'loading'}
    return parts?{id,title,tone,parts,text:'',sub,state:'ok'}:{id,title,tone,parts:[],text:emptyText,sub:'',state:'empty'}
  }
  const list:Vital[]=[
    build('sleep','睡眠','var(--viz-1)','暂无记录',d&&d.sleep.total_asleep_minutes!=null?minutesParts(d.sleep.total_asleep_minutes):null,d?(d.sleep.sessions.length?`${d.sleep.sessions.length} 段 · 按醒来日期`:'按醒来日期'):''),
    build('heart','心率','var(--viz-4)','暂无样本',d&&d.heart_rate.avg_bpm!=null?[{n:fmtNum(d.heart_rate.avg_bpm),u:'次/分'}]:null,d?`${d.heart_rate.sample_count} 个样本${d.heart_rate.resting_bpm!=null?' · 静息 '+fmtNum(d.heart_rate.resting_bpm):''}`:''),
    build('activity','步数','var(--viz-8)','暂无记录',d&&d.activity?.steps!=null?[{n:fmtNum(d.activity.steps),u:'步'}]:null,d&&d.activity?.distance_m!=null?`距离 ${metric(d.activity.distance_m,'米')}`:'')
  ]
  if((d&&hasHealthSection(d,'spo2'))||detailView.value==='spo2')list.push(build('spo2','血氧','var(--viz-3)','暂无样本',d&&d.spo2?.avg_pct!=null?[{n:fmtNum(d.spo2.avg_pct),u:'%'}]:null,d?`${d.spo2?.sample_count??0} 个样本`:''))
  if((d&&hasHealthSection(d,'stress'))||detailView.value==='stress')list.push(build('stress','压力','var(--viz-6)','暂无样本',d&&d.stress?.avg_score!=null?[{n:fmtNum(d.stress.avg_score),u:'分'}]:null,d?`${d.stress?.sample_count??0} 个样本`:''))
  if((d&&hasHealthSection(d,'workouts'))||detailView.value==='workouts'){const w=d?.workouts,has=!!w&&w.session_count>0;list.push(build('workouts','专项运动','var(--viz-7)','暂无记录',has?(w!.total_duration_minutes!=null?minutesParts(w!.total_duration_minutes):[{n:String(w!.session_count),u:'次'}]):null,has?`${w!.session_count} 次运动`:''))}
  return list
})
const coverageTag=computed(()=>day.value?.coverage.state==='partial'?'部分同步':day.value?.coverage.state==='stale'?'可能非最新':'')
const detailTabs:{id:HealthDetailView;label:string}[]=[{id:'sleep',label:'睡眠'},{id:'heart',label:'心率'},{id:'activity',label:'活动'},{id:'spo2',label:'血氧'},{id:'stress',label:'压力'},{id:'workouts',label:'专项运动'}]
function measureTab(){const el=tabsEl.value?.querySelector<HTMLElement>('[aria-selected="true"]');if(el)tabSlider.value={x:el.offsetLeft,w:el.offsetWidth,ready:true}}
function onTabKey(event:KeyboardEvent){const index=detailTabs.findIndex(tab=>tab.id===detailView.value);let next=-1;if(event.key==='ArrowRight')next=(index+1)%detailTabs.length;else if(event.key==='ArrowLeft')next=(index-1+detailTabs.length)%detailTabs.length;else if(event.key==='Home')next=0;else if(event.key==='End')next=detailTabs.length-1;if(next<0)return;event.preventDefault();setDetailView(detailTabs[next]!.id);void nextTick(()=>{const el=tabsEl.value?.querySelector<HTMLElement>('[aria-selected="true"]');el?.focus();el?.scrollIntoView({block:'nearest',inline:'nearest'})})}
watch(tabsEl,el=>{tabObserver?.disconnect();if(el){tabObserver?.observe(el);void nextTick(measureTab)}})
watch(detailView,()=>void nextTick(measureTab))
const presetIndex=computed(()=>[7,30,90].findIndex(n=>isPreset(n)))
/* ── 睡眠阶段比例条 ── */
type SleepSession=HealthDay['sleep']['sessions'][number]
const stageMeta:Record<string,{label:string;tone:string}>={deep:{label:'深睡',tone:'var(--viz-1)'},deep_sleep:{label:'深睡',tone:'var(--viz-1)'},light:{label:'浅睡',tone:'var(--viz-6)'},light_sleep:{label:'浅睡',tone:'var(--viz-6)'},rem:{label:'快速眼动',tone:'var(--viz-5)'},rem_sleep:{label:'快速眼动',tone:'var(--viz-5)'},awake:{label:'清醒',tone:'var(--viz-3)'},wake:{label:'清醒',tone:'var(--viz-3)'}}
function stageBars(session:SleepSession){const rows=aggregateSleepStages(session.stages||[]).filter(row=>row.minutes>0),total=rows.reduce((sum,row)=>sum+row.minutes,0);if(total<=0)return [];return rows.map(row=>{const meta=stageMeta[row.stage.toLowerCase()];return {stage:row.stage,label:meta?.label||row.stage||'未知阶段',tone:meta?.tone||'var(--viz-7)',minutes:row.minutes,pct:Math.round(row.minutes/total*100)}})}
function persist(mode:'push'|'replace'='replace'){const hash=healthViewHash(date.value,from.value,to.value)+(detailView.value==='sleep'?'':'&detail='+detailView.value)+(props.returnTo?'&return='+encodeURIComponent(props.returnTo):'');if(mode==='push')history.pushState(null,'',hash);else history.replaceState(null,'',hash)}
function setRange(value:{from:string;to:string}){if(!healthRangeValid(value.from,value.to)){rangeError.value='请选择连续 1 至 366 天。';return}const changed=value.from!==from.value||value.to!==to.value;from.value=value.from;to.value=value.to;draftFrom.value=value.from;draftTo.value=value.to;if(date.value<value.from||date.value>value.to)date.value=value.to;persist(changed?'push':'replace');void loadRange();void loadDay()}
function preset(days:number){const end=today();setRange({from:addDays(end,1-days),to:end})}
function isPreset(days:number){const end=today();return to.value===end&&from.value===addDays(end,1-days)}
function applyCustom(){if(healthRangeValid(draftFrom.value,draftTo.value)){customOpen.value=false;rangeCalendarOpen.value=false}setRange({from:draftFrom.value,to:draftTo.value})}
function openRangeCalendar(side:'from'|'to'){rangePickSide.value=side;rangeCalendarOpen.value=true}
function chooseRangeDate(value:string){if(!isDate(value))return;if(rangePickSide.value==='from')draftFrom.value=value;else draftTo.value=value;rangeCalendarOpen.value=false;void nextTick(()=>(rangePickSide.value==='from'?rangeStartButton.value:rangeEndButton.value)?.focus())}
function closeRangeCalendar(event:KeyboardEvent){event.preventDefault();event.stopPropagation();rangeCalendarOpen.value=false;void nextTick(()=>(rangePickSide.value==='from'?rangeStartButton.value:rangeEndButton.value)?.focus())}
function closeDayCalendar(event:KeyboardEvent){event.preventDefault();event.stopPropagation();calendarOpen.value=false;void nextTick(()=>datePickerButton.value?.focus())}
function toggleDayCalendar(){calendarOpen.value=!calendarOpen.value;if(calendarOpen.value)void nextTick(()=>dayCalendar.value?.focusSelected())}
function chooseCalendarDay(value:string){chooseDayInput(value);calendarOpen.value=false;void nextTick(()=>datePickerButton.value?.focus())}
function openRangeCalendarAndFocus(side:'from'|'to'){openRangeCalendar(side);void nextTick(()=>rangeCalendar.value?.focusSelected())}
function selectDate(value:string){if(value<from.value||value>to.value)return;date.value=value;hover.value='';persist();void loadDay()}
function selectMetricDate(value:string,metricKey:MetricKey){detailView.value=metricKey==='steps'?'activity':metricKey;selectDate(value);void nextTick(()=>selectedDayPanel.value?.scrollIntoView({block:'start',behavior:'smooth'}))}
function emptyMetricMessage(key:'spo2'|'stress'|'workouts'){
  const result=status.value?.sync.metric_result?.[key],state=typeof result==='string'?result:result?.state
  const name={spo2:'血氧',stress:'压力',workouts:'专项运动'}[key]
  if(!status.value)return `${name}暂无记录；同步状态正在读取。`
  if(!state)return `${name}尚未同步。可打开“连接与同步”同步最近 7 天。`
  if(state==='error'||state==='failed')return `最近一次${name}同步失败${typeof result==='object'&&result.error_code?'（'+result.error_code+'）':''}。可在“连接与同步”重试。`
  return `这一天暂无已同步的${name}记录。`
}
const spo2Samples=computed(()=>(day.value?.spo2?.samples||[]).map(sample=>({id:sample.id,at:sample.at,value:sample.spo2_pct})))
const stressSamples=computed(()=>(day.value?.stress?.samples||[]).map(sample=>({id:sample.id,at:sample.at,value:sample.score})))
function workoutName(value:string|null){return ({walking:'步行',outdoor_walking:'户外步行',core_training:'核心训练'} as Record<string,string>)[value||'']||value||'未提供类型'}
function setDetailView(value:HealthDetailView){detailView.value=value;persist()}
function moveDate(offset:number){const next=addDays(date.value,offset);if(next<from.value||next>to.value){const delta=offset<0?-1:1;const shifted={from:addDays(from.value,delta),to:addDays(to.value,delta)};date.value=next;setRange(shifted)}else selectDate(next)}
async function loadRange(){const n=++rangeGeneration;rangeLoading.value=true;rangeError.value='';range.value=null;const window=domain.value,chunks=healthChunks(window.from,window.to),days:RangeDay[]=[],failures:string[]=[];let index=0
  async function worker(){while(index<chunks.length&&n===rangeGeneration&&!stopped){const chunk=chunks[index++]!;try{const result=await healthGet<HealthRange>('/range?from='+chunk.from+'&to='+chunk.to);if(n===rangeGeneration)days.push(...result.days)}catch{if(n===rangeGeneration)failures.push(chunk.from+' 至 '+chunk.to)}}}
  try{await Promise.all(Array.from({length:Math.min(3,chunks.length)},()=>worker()));if(n!==rangeGeneration)return;days.sort((a,b)=>a.date.localeCompare(b.date));if(days.length){range.value={days};lastRange.value={days}}else if(!failures.length)range.value={days:[]};if(failures.length)rangeError.value=`${failures.length} 段范围读取失败（${failures.join('、')}）；已读取的资料仍可查看，请重试。`}
  finally{if(n===rangeGeneration)rangeLoading.value=false}
}
async function loadDay(){const n=++dayGeneration;dayLoading.value=true;day.value=null;dayError.value='';try{const result=await healthGet<HealthDay>('/day?date='+encodeURIComponent(date.value));if(n===dayGeneration)day.value=result}catch(e){if(n===dayGeneration)dayError.value=message(e)}finally{if(n===dayGeneration)dayLoading.value=false}}
async function loadData(){await Promise.all([loadRange(),loadDay()])}
async function loadStatus(){status.value=await healthGet<HealthStatus>('/status')}
async function loadHealthPolicy(resetDraft=true){policyLoading.value=true;policyError.value='';try{const result=await healthGet<HealthKnowledgePolicy>('/knowledge-policy');healthPolicy.value=result;if(resetDraft){policyEnabled.value=result.enabled;policyMetrics.value=[...result.allowed_metrics]}}catch(e){policyError.value=message(e)}finally{policyLoading.value=false}}
function togglePolicyMetric(value:HealthMetric,checked:boolean){policyMetrics.value=checked?[...new Set([...policyMetrics.value,value])]:policyMetrics.value.filter(item=>item!==value)}
async function savePolicy(){const current=healthPolicy.value;if(!current)return;if(policyEnabled.value&&!policyMetrics.value.length){policyError.value='开启前至少选择一种摘要范围。';return}policySaving.value=true;policyError.value='';try{const result=await saveHealthKnowledgePolicy({enabled:policyEnabled.value,allowed_metrics:[...policyMetrics.value]},current.revision,crypto.randomUUID());healthPolicy.value=result;policyEnabled.value=result.enabled;policyMetrics.value=[...result.allowed_metrics];notice.value=result.enabled?'已保存健康摘要授权；此操作没有调用模型。':'已关闭后续健康摘要授权；已生成的历史内容不会追溯删除。'}catch(e){if(e instanceof ApiError&&e.status===412){await loadHealthPolicy(false);policyError.value='设置已在其他位置更新。已读取最新版本；核对当前选择后可再次保存。'}else policyError.value=message(e)}finally{policySaving.value=false}}
function openAuthorizedHealthKnowledge(){if(!policyEnabled.value||!healthPolicy.value?.enabled)return;healthKnowledgeOpen.value=false;emit('openKnowledge',date.value)}
async function refresh(){try{await loadStatus();if(['queued','running'].includes(status.value?.sync.state||''))schedule()}catch(e){connectionError.value=message(e)}void loadData()}
async function sync(){busy.value=true;connectionError.value='';notice.value='';try{await healthPost('/sync');await loadStatus();notice.value='已开始同步最近 7 天。';schedule()}catch(e){connectionError.value=message(e)}finally{busy.value=false}}
async function startQr(){busy.value=true;generatingQr.value=true;connectionError.value='';pollError.value='';notice.value='';if(timer)clearTimeout(timer);try{qr.value=await healthPost<QrSession>('/qr/start',{region:'cn'});schedule()}catch(e){connectionError.value=message(e);if(qr.value)pollError.value='新二维码生成失败，仍可重试检查之前的二维码。'}finally{generatingQr.value=false;busy.value=false}}
async function poll(){if(stopped||polling.value)return;polling.value=true;pollError.value='';try{if(qr.value){const session=qr.value.qr_session_id;let result:{state:'waiting'|'authorized'|'expired'|'failed';error_code:string|null};try{result=await healthPost<typeof result>('/qr/poll',{qr_session_id:session})}catch(e){if(qr.value?.qr_session_id!==session)return;if(e instanceof ApiError&&e.code==='HEALTH_QR_EXPIRED'){qr.value=null;connectionError.value='二维码已过期，请重新生成。'}else pollError.value=`无法检查扫码状态：${message(e)} 二维码仍保留，可重试检查。`;return}if(qr.value?.qr_session_id!==session)return;if(result.state==='authorized'){qr.value=null;await sync();return}if(result.state==='expired'||result.state==='failed'){qr.value=null;connectionError.value=result.state==='expired'?'二维码已过期，请重新生成。':`授权未完成（${result.error_code||'未知原因'}），请重新生成二维码。`}}
  await loadStatus();if(['succeeded','partial','failed'].includes(status.value?.sync.state||''))await loadData();if(qr.value||['queued','running'].includes(status.value?.sync.state||''))schedule()}catch(e){if(qr.value)pollError.value=`无法检查连接状态：${message(e)} 二维码仍保留，可重试检查。`;else connectionError.value=message(e)}finally{polling.value=false}}
function schedule(){if(timer)clearTimeout(timer);timer=setTimeout(()=>void poll(),3000)}
async function settings(enabled:boolean){busy.value=true;connectionError.value='';try{status.value=await request<HealthStatus>('/health/settings',{method:'PATCH',body:JSON.stringify({auto_sync_enabled:enabled})});notice.value=enabled?'已启用每 30 分钟同步最近 7 天。':'已关闭自动同步。'}catch(e){connectionError.value=message(e)}finally{busy.value=false}}
async function disconnect(){if(!window.confirm('断开小米运动健康？已同步的历史数据会保留，自动同步将停止。'))return;busy.value=true;connectionError.value='';try{status.value=await healthPost<HealthStatus>('/disconnect');qr.value=null;notice.value='已断开连接，已同步的历史数据保留。'}catch(e){connectionError.value=message(e)}finally{busy.value=false}}
function onHealthHashChange(){const view=readHealthView(location.hash,today());if(!view)return;date.value=view.date;from.value=view.from;to.value=view.to;detailView.value=healthDetailViewFromHash(location.hash);draftFrom.value=view.from;draftTo.value=view.to;void loadData()}
function showSelectedDay(){selectedDayPanel.value?.scrollIntoView({block:'start',behavior:'smooth'});selectedDayPanel.value?.focus({preventScroll:true})}
function stageCodeLabel(value:string){return value||'未知编码'}
function toggleConnection(){connectionOpen.value=!connectionOpen.value}
function onDocumentPointerDown(event:PointerEvent){if(!calendarOpen.value&&!rangeCalendarOpen.value)return;const target=event.target as Node|null;if(!target)return;const el=target instanceof Element?target:target.parentElement;if(el?.closest('.date-anchor'))return;calendarOpen.value=false;rangeCalendarOpen.value=false}
onMounted(()=>{window.addEventListener('hashchange',onHealthHashChange);document.addEventListener('pointerdown',onDocumentPointerDown);if(typeof ResizeObserver!=='undefined')tabObserver=new ResizeObserver(()=>measureTab());persist();void refresh();void loadHealthPolicy()})
onUnmounted(()=>{stopped=true;rangeGeneration++;dayGeneration++;if(timer)clearTimeout(timer);tabObserver?.disconnect();window.removeEventListener('hashchange',onHealthHashChange);document.removeEventListener('pointerdown',onDocumentPointerDown)})
</script>
<template>
<div class="health-page">
  <header class="hp-head">
    <div class="hp-title-row">
      <button v-if="props.returnTo" class="secondary back-pill" type="button" @click="emit('back')"><span aria-hidden="true">←</span> 返回</button>
      <h1>健康</h1>
      <button type="button" class="sync-badge" :class="syncBadge.tone" :aria-expanded="connectionOpen" aria-controls="health-connection" :title="status?.connection?.last_sync_at?'最近同步 '+localTime(status.connection.last_sync_at):'打开连接与同步'" @click="toggleConnection"><i aria-hidden="true"></i><span>{{syncBadge.text}}</span><small v-if="status?.connection?.last_sync_at">最近 {{localTime(status.connection.last_sync_at)}}</small></button>
    </div>
    <div class="hp-controls">
      <div class="date-stepper" role="group" aria-label="切换健康日期">
        <button class="step" type="button" aria-label="前一天" @click="moveDate(-1)"><span aria-hidden="true">‹</span></button>
        <div class="date-anchor">
          <button ref="datePickerButton" class="date-pill" type="button" aria-haspopup="dialog" :aria-expanded="calendarOpen" aria-controls="health-day-calendar" @click="toggleDayCalendar"><strong>{{date}}</strong><small>{{weekdayLabel}}<template v-if="isToday"> · 今天</template></small><span class="caret" :class="{open:calendarOpen}" aria-hidden="true">▾</span></button>
          <Transition name="pop"><div v-if="calendarOpen" id="health-day-calendar" class="calendar-popover" @keydown.esc="closeDayCalendar"><HealthDayPicker ref="dayCalendar" :date="date" :observed-dates="observedDates" @select="chooseCalendarDay"/></div></Transition>
        </div>
        <button class="step" type="button" aria-label="后一天" :disabled="date>=today()" @click="moveDate(1)"><span aria-hidden="true">›</span></button>
        <Transition name="fade"><button v-if="!isToday" class="text-button jump-today" type="button" @click="chooseDayInput(today())">回到今天</button></Transition>
      </div>
      <div class="hp-actions">
        <button class="secondary action-pill" :class="{on:aiScopeOpen}" type="button" :aria-expanded="aiScopeOpen" aria-controls="health-ai-scope" @click="aiScopeOpen=!aiScopeOpen">AI 摘要授权<span v-if="healthPolicy?.enabled" class="pill-dot" aria-label="已授权"></span></button>
        <button class="secondary action-pill" :class="{on:connectionOpen}" type="button" :aria-expanded="connectionOpen" aria-controls="health-connection" @click="toggleConnection">连接与同步</button>
      </div>
    </div>
  </header>
  <p v-if="policyError&&!aiScopeOpen" class="error" role="alert">AI 摘要授权读取失败：{{policyError}}</p><p v-if="connectionError&&!connectionOpen" class="error" role="alert">连接状态读取失败：{{connectionError}}</p>
  <Transition name="fade"><div v-if="notice" class="notice-bar" role="status"><span>{{notice}}</span><button type="button" class="text-button" aria-label="关闭提示" @click="notice=''">知道了</button></div></Transition>
  <Transition name="collapse"><div v-if="aiScopeOpen" class="collapse"><div class="collapse-inner">
    <section id="health-ai-scope" class="panel ai-scope" :aria-busy="policyLoading||policySaving">
      <header class="scope-heading"><div><h2>AI 摘要授权</h2><p>这是对健康日摘要的持久授权，与小米云连接和自动同步相互独立。断开连接不会撤回已保存健康资料的授权。</p></div><span class="scope-state" :class="{on:healthPolicy?.enabled}">{{healthPolicy?healthPolicy.enabled?'已授权':'默认关闭':policyLoading?'读取中':'状态未读取'}}</span></header>
      <p v-if="policyLoading" class="subtle" role="status">正在读取健康摘要授权设置…</p><p v-if="policyError" class="error" role="alert">{{policyError}} <button class="text-button" :disabled="policyLoading||policySaving" @click="loadHealthPolicy()">重试 / 读取最新设置</button></p>
      <template v-if="healthPolicy"><label class="policy-enable"><input v-model="policyEnabled" type="checkbox" :disabled="policySaving"/>允许按此范围引用健康日摘要</label>
        <p v-if="policyDirty" class="warning" role="status">更改尚未保存。查看已授权资料会在保存后按新的范围更新。</p><p>所选日摘要可由现有 AI 分析及统一知识接口按需引用（包括你连接的外部 AI）；开关本身不调模型。</p>
        <fieldset class="metric-choices" :disabled="policySaving"><legend>可授权的日摘要范围</legend><label><input type="checkbox" :checked="policyMetrics.includes('sleep')" @change="togglePolicyMetric('sleep',($event.target as HTMLInputElement).checked)"/>睡眠</label><label><input type="checkbox" :checked="policyMetrics.includes('heart_rate')" @change="togglePolicyMetric('heart_rate',($event.target as HTMLInputElement).checked)"/>心率摘要</label><label><input type="checkbox" :checked="policyMetrics.includes('activity')" @change="togglePolicyMetric('activity',($event.target as HTMLInputElement).checked)"/>活动摘要</label><label><input type="checkbox" :checked="policyMetrics.includes('spo2')" @change="togglePolicyMetric('spo2',($event.target as HTMLInputElement).checked)"/>血氧</label><label><input type="checkbox" :checked="policyMetrics.includes('stress')" @change="togglePolicyMetric('stress',($event.target as HTMLInputElement).checked)"/>压力</label><label><input type="checkbox" :checked="policyMetrics.includes('workouts')" @change="togglePolicyMetric('workouts',($event.target as HTMLInputElement).checked)"/>专项运动</label></fieldset>
        <p class="coverage-note">此服务已保存健康资料覆盖 {{policyCoverage?.day_count??0}} 天<template v-if="policyCoverage?.from&&policyCoverage?.to">（{{policyCoverage.from}} 至 {{policyCoverage.to}}）</template>；这是所有已保存健康观测的覆盖范围，不会随当前草稿的指标选择变化；没有资料的日期不补零。撤回只影响后续查询和主动分析，不追溯删除已生成的内容。可移植档案暂不包含健康摘要。</p>
        <section class="day-preview" aria-label="当天健康摘要预览"><h3>{{date}} · 日摘要预览</h3><p class="subtle">仅在本页预览已同步的设备数据，不调用模型。按上方当前选择显示；保存授权后才会纳入统一知识查询。</p><p v-if="!day&&!dayLoading" class="subtle">当天摘要尚未读取。</p><p v-else-if="dayLoading" class="subtle">正在读取当天设备数据…</p><dl v-else><template v-for="row in dayPreview" :key="row.key"><dt>{{row.label}}</dt><dd>{{row.value}}</dd></template></dl><p v-if="day&&!dayPreview.length" class="subtle">请至少选择一种摘要范围以预览。</p></section>
        <div class="scope-actions"><button class="primary" :disabled="policySaving||policyLoading||(!policyMetrics.length&&policyEnabled)" @click="savePolicy">{{policySaving?'保存中…':'保存授权范围'}}</button><button class="secondary" :disabled="!healthPolicy.enabled||!policyEnabled||policyDirty" @click="openAuthorizedHealthKnowledge">查看已授权健康资料</button></div>
      </template>
    </section>
  </div></div></Transition>
  <Transition name="collapse"><div v-if="connectionOpen" class="collapse"><div class="collapse-inner">
    <section id="health-connection" class="panel connection-panel"><div><h2>连接与同步</h2><p v-if="!status">正在读取连接状态…</p><p v-else-if="authorized">已授权 · {{syncLabel}}<template v-if="status.connection?.last_sync_at"> · 最近同步 {{localTime(status.connection.last_sync_at)}}</template></p><p v-else-if="status.connection?.state==='reauth_required'">授权已失效，请重新扫码；已有数据仍保留。</p><p v-else>连接后可同步最近 7 天的睡眠、心率和步数。</p><p class="subtle">健康数据保存在当前服务；同步不会调用 AI。</p></div><div class="connection-actions"><button v-if="!authorized" class="primary" :disabled="busy||polling" @click="startQr">{{generatingQr?'正在生成二维码…':qr?'重新生成二维码':'扫码连接'}}</button><template v-else><button class="primary" :disabled="busy||status?.sync.state==='running'||status?.sync.state==='queued'" @click="sync">同步最近 7 天</button><button class="secondary" :disabled="busy" @click="disconnect">断开连接</button></template></div>
      <div v-if="qr" class="qr-box"><img :src="qr.qr_image_data_url" alt="小米账号登录二维码"/><div><strong>用手机扫码登录小米账号</strong><p>请使用手机扫描并确认授权。授权完成后会开始同步最近 7 天。</p><p>有效期至 {{localTime(qr.expires_at)}}</p><p v-if="pollError" class="error" role="alert">{{pollError}}</p><button v-if="pollError" class="secondary" :disabled="polling||busy" @click="poll">{{polling?'正在检查…':'重试检查扫码状态'}}</button><a v-if="qr.login_url" :href="qr.login_url" target="_blank" rel="noopener noreferrer">打开登录链接</a></div></div>
      <label v-if="authorized" class="auto-sync"><input type="checkbox" :checked="status?.auto_sync.enabled" :disabled="busy" @change="settings(($event.target as HTMLInputElement).checked)"/> 每 30 分钟自动同步最近 7 天</label>
      <p v-if="status?.sync.state==='partial'" class="warning">部分指标同步失败，已成功的数据保留。可再次同步；若持续失败，请检查小米运动健康中的数据。</p><p v-if="status?.sync.state==='failed'" class="warning">同步未完成{{status.sync.error_code?'（'+status.sync.error_code+'）':''}}。请检查连接后重试；授权失效时重新扫码。</p><p v-if="connectionError" class="error" role="alert">{{connectionError}}</p>
    </section>
  </div></div></Transition>

  <!-- ── 当天：指标卡 + 详情工作区 ── -->
  <section ref="selectedDayPanel" class="day-focus" tabindex="-1" aria-label="所选日的健康">
    <header class="focus-head"><div><h2>{{date}} 的健康</h2><p>所选日的真实设备记录；点指标卡切换下方详情。</p></div><span v-if="day&&coverageTag" class="cov-tag" :class="{warn:day.coverage.state==='partial'}">{{coverageTag}}</span></header>
    <p v-if="dayLoading" class="subtle" role="status">正在读取当天健康记录…</p>
    <p v-else-if="dayError" class="error" role="alert">当天记录读取失败：{{dayError}} <button class="text-button" @click="loadDay">重试</button></p>
    <template v-else-if="day"><p v-if="!hasHealthObservation(day)" class="subtle">这一天暂无已同步健康数据。</p><p v-else-if="day.coverage.state==='partial'" class="warning">这一天同步不完整，已保存的记录仍可查看。</p><p v-else-if="day.coverage.state==='stale'" class="subtle">这一天的数据可能不是最新。</p></template>
    <TransitionGroup v-if="!dayError" name="vital" tag="div" class="vital-strip" role="group" aria-label="当天指标">
      <button v-for="(item,index) in vitals" :key="item.id" type="button" class="vital" :class="[item.state,{active:detailView===item.id}]" :style="{'--tone':item.tone,'--i':index}" :aria-pressed="detailView===item.id" @click="setDetailView(item.id)">
        <span class="vital-title"><i class="vital-dot" aria-hidden="true"></i>{{item.title}}<em v-if="item.state==='ok'&&coverageTag" class="vital-tag">{{coverageTag}}</em></span>
        <span v-if="item.state==='ok'" class="vital-value"><template v-for="part in item.parts" :key="part.u"><b>{{part.n}}</b><small>{{part.u}}</small></template></span>
        <span v-else class="vital-value empty">{{item.text}}</span>
        <span class="vital-sub">{{item.sub||'\u00a0'}}</span>
      </button>
    </TransitionGroup>
    <section v-if="day" class="panel detail-workspace" aria-label="当天健康详情">
      <div ref="tabsEl" class="seg-tabs detail-tabs" role="tablist" aria-label="当天健康详情" @keydown="onTabKey">
        <span class="slider" :class="{ready:tabSlider.ready}" :style="{'--x':tabSlider.x+'px','--w':tabSlider.w+'px'}" aria-hidden="true"></span>
        <button v-for="tab in detailTabs" :key="tab.id" type="button" role="tab" :aria-selected="detailView===tab.id" :tabindex="detailView===tab.id?0:-1" :class="{active:detailView===tab.id}" @click="setDetailView(tab.id)">{{tab.label}}</button>
      </div>
      <div class="detail-grid">
        <Transition name="swap" mode="out-in">
        <article v-if="detailView==='sleep'" key="sleep" class="detail-block" role="tabpanel"><header class="detail-head"><h3>睡眠</h3><span class="head-note">按醒来日期归属</span></header><p v-if="!hasHealthSection(day,'sleep')" class="empty-detail">这一天没有睡眠记录。</p><template v-else><div v-if="day.sleep.total_asleep_minutes!=null" class="metric-lead"><span>当天实际睡眠</span><strong>{{duration(day.sleep.total_asleep_minutes)}}</strong></div><p v-if="!day.sleep.sessions.length" class="subtle">已有睡眠摘要，未提供睡眠时段。</p><div v-else class="session-grid"><section v-for="(session,index) in day.sleep.sessions" :key="session.id" class="session-card" :style="{'--i':index}"><header><span class="kind-badge">{{session.is_nap?'小睡':'睡眠'}}</span><strong>{{duration(session.time_asleep_minutes)}}</strong></header>
          <div class="range-line"><span><small>起睡</small>{{localTime(session.start_at)}}</span><i class="range-arrow" aria-hidden="true"></i><span><small>醒来</small>{{localTime(session.end_at)}}</span></div>
          <div v-if="stageBars(session).length" class="stage-block"><div class="stage-bar" role="img" :aria-label="'睡眠阶段比例：'+stageBars(session).map(seg=>seg.label+' '+seg.pct+'%').join('，')"><i v-for="seg in stageBars(session)" :key="seg.stage" class="seg" :style="{flexGrow:seg.minutes,background:seg.tone}" :title="seg.label+' · '+duration(seg.minutes)"></i></div><ul class="stage-legend"><li v-for="seg in stageBars(session)" :key="seg.stage"><i class="swatch" :style="{background:seg.tone}" aria-hidden="true"></i>{{seg.label}}<b>{{duration(seg.minutes)}}</b><em>{{seg.pct}}%</em></li></ul></div>
          <dl class="session-fields"><div><dt>完整时段</dt><dd>{{duration(session.duration_minutes)}}</dd></div><div v-if="session.time_awake_minutes!=null"><dt>设备自报清醒</dt><dd>{{duration(session.time_awake_minutes)}}</dd></div><div v-if="session.sleep_score!=null"><dt>设备评分</dt><dd>{{session.sleep_score}}</dd></div></dl>
          <details v-if="session.source_stages?.length" class="samples"><summary>查看来源阶段（编码释义待核实）</summary><div class="stage-list"><p class="subtle">按来源代码汇总；比例以来源阶段分钟数为分母，不表示发生顺序。</p><div v-for="stage in aggregateSourceStages(session.source_stages||[])" :key="stage.code" class="stage-row"><span>{{stageCodeLabel(stage.code)}} · {{duration(stage.minutes)}}<template v-if="stageTotal(session.source_stages||[])>0"> · {{Math.round(stage.minutes/stageTotal(session.source_stages||[])*100)}}%</template></span><div v-if="stageTotal(session.source_stages||[])>0" class="stage-track"><i :style="{width:(stage.minutes/stageTotal(session.source_stages||[])*100)+'%'}"></i></div></div><div class="sample-list"><p v-for="(stage,stageIndex) in session.source_stages" :key="stageIndex">{{stageCodeLabel(stage.code)}} · {{duration(stage.minutes)}}</p></div></div></details></section></div></template></article>
        <article v-else-if="detailView==='heart'" key="heart" class="detail-block" role="tabpanel"><header class="detail-head"><h3>心率</h3><span class="head-note">{{day.heart_rate.sample_count}} 个已同步样本</span></header><p v-if="!hasHealthSection(day,'heart')" class="empty-detail">这一天没有心率记录。</p><template v-else><div v-if="day.heart_rate.avg_bpm!=null" class="metric-lead"><span>样本均值</span><strong>{{metric(day.heart_rate.avg_bpm,'次/分')}}</strong></div><ul class="stat-pills"><li v-if="day.heart_rate.min_bpm!=null"><span>最低</span><b>{{metric(day.heart_rate.min_bpm,'次/分')}}</b></li><li v-if="day.heart_rate.max_bpm!=null"><span>最高</span><b>{{metric(day.heart_rate.max_bpm,'次/分')}}</b></li><li v-if="day.heart_rate.resting_bpm!=null"><span>静息类型样本</span><b>{{metric(day.heart_rate.resting_bpm,'次/分')}}</b></li></ul>
          <HealthSamplePlot label="心率" unit="次/分" tone="var(--viz-4)" :domain="[30,220]" :samples="heartSamples"/>
          <details class="samples"><summary>图表与采样说明</summary><p>曲线按北京时间显示实际采样时刻，日均值由已同步样本计算，并非全天连续测量。</p><p v-if="day.heart_rate.samples.length>240">按时间分区保留极值，显示 {{heartPlotCount}} / {{day.heart_rate.samples.length}} 个样本；原样本可另行展开。</p><p v-else-if="heartPlotCount<day.heart_rate.samples.length">部分样本缺少有效时间，未绘制；原样本可另行展开。</p></details>
          <details v-if="day.heart_rate.samples.length" class="samples"><summary>查看原始心率样本（{{day.heart_rate.samples.length}} 个）</summary><div class="sample-list"><p v-for="sample in day.heart_rate.samples.slice(0,sampleLimit)" :key="sample.id"><span>{{sampleTime(sample.at)}}</span><b>{{metric(sample.bpm,'次/分')}}</b><em>{{({resting:'静息',active:'活动',passive:'常规'} as Record<string,string>)[sample.sample_type]||sample.sample_type}}</em></p><button v-if="sampleLimit<day.heart_rate.samples.length" class="text-button" @click="sampleLimit+=50">再显示 50 条</button></div></details></template></article>
        <article v-else-if="detailView==='activity'" key="activity" class="detail-block" role="tabpanel"><header class="detail-head"><h3>活动</h3></header><p v-if="!hasHealthSection(day,'activity')" class="empty-detail">这一天没有活动记录。</p><template v-else><div v-if="day.activity?.steps!=null" class="metric-lead"><span>步数</span><strong>{{metric(day.activity.steps,'步')}}</strong></div><dl class="mini-metrics"><div v-if="day.activity?.distance_m!=null"><dt>距离</dt><dd>{{metric(day.activity.distance_m,'米')}}</dd></div><div v-if="day.activity?.step_calories_kcal!=null"><dt>步数记录热量</dt><dd>{{metric(day.activity.step_calories_kcal,'千卡')}}</dd></div><div v-if="day.activity?.device_calories_kcal!=null"><dt>设备热量</dt><dd>{{metric(day.activity.device_calories_kcal,'千卡')}}</dd></div><div v-if="day.activity?.active_kcal!=null"><dt>设备活动热量</dt><dd>{{metric(day.activity.active_kcal,'千卡')}}</dd></div></dl><details class="samples"><summary>热量数据说明</summary><p>各热量字段来自不同数据流，不相加；距离和热量目前仅提供按日详情。</p></details></template></article>
        <article v-else-if="detailView==='spo2'" key="spo2" class="detail-block" role="tabpanel"><header class="detail-head"><h3>血氧</h3><span class="head-note">{{day.spo2?.sample_count??0}} 个已同步样本</span></header>
          <p v-if="!hasHealthSection(day,'spo2')" class="empty-detail">{{emptyMetricMessage('spo2')}}</p>
          <template v-else><div v-if="day.spo2?.avg_pct!=null" class="metric-lead"><span>当天样本均值</span><strong>{{metric(day.spo2.avg_pct,'%')}}</strong></div><ul class="stat-pills"><li v-if="day.spo2?.min_pct!=null"><span>最低</span><b>{{metric(day.spo2.min_pct,'%')}}</b></li><li v-if="day.spo2?.max_pct!=null"><span>最高</span><b>{{metric(day.spo2.max_pct,'%')}}</b></li></ul><HealthSamplePlot label="血氧" unit="%" tone="var(--viz-3)" :domain="[0,100]" :samples="spo2Samples"/><details class="samples"><summary>采样与原始记录</summary><p>按北京时间显示实际采样时刻；日均值仅来自已同步样本。</p><div class="sample-list"><p v-for="sample in day.spo2?.samples||[]" :key="sample.id"><span>{{sampleTime(sample.at)}}</span><b>{{metric(sample.spo2_pct,'%')}}</b></p></div></details></template>
        </article>
        <article v-else-if="detailView==='stress'" key="stress" class="detail-block" role="tabpanel"><header class="detail-head"><h3>压力</h3><span class="head-note">{{day.stress?.sample_count??0}} 个已同步样本</span></header>
          <p v-if="!hasHealthSection(day,'stress')" class="empty-detail">{{emptyMetricMessage('stress')}}</p>
          <template v-else><div v-if="day.stress?.avg_score!=null" class="metric-lead"><span>当天样本均值</span><strong>{{metric(day.stress.avg_score,'分')}}</strong></div><ul class="stat-pills"><li v-if="day.stress?.min_score!=null"><span>最低</span><b>{{metric(day.stress.min_score,'分')}}</b></li><li v-if="day.stress?.max_score!=null"><span>最高</span><b>{{metric(day.stress.max_score,'分')}}</b></li></ul><HealthSamplePlot label="压力" unit="分" tone="var(--viz-6)" :domain="[0,100]" :samples="stressSamples"/><details class="samples"><summary>采样与原始记录</summary><p>仅显示设备原始分值，不推断等级。按北京时间显示实际采样时刻。</p><div class="sample-list"><p v-for="sample in day.stress?.samples||[]" :key="sample.id"><span>{{sampleTime(sample.at)}}</span><b>{{metric(sample.score,'分')}}</b></p></div></details></template>
        </article>
        <article v-else-if="detailView==='workouts'" key="workouts" class="detail-block" role="tabpanel"><header class="detail-head"><h3>专项运动</h3><span class="head-note">按开始日期归属</span></header>
          <p v-if="!hasHealthSection(day,'workouts')" class="empty-detail">{{emptyMetricMessage('workouts')}}</p>
          <template v-else><div v-if="day.workouts?.total_duration_minutes!=null" class="metric-lead"><span>{{day.workouts?.session_count??0}} 次运动</span><strong>{{duration(day.workouts.total_duration_minutes)}}</strong></div><dl class="mini-metrics"><div v-if="day.workouts?.distance_m!=null"><dt>专项运动距离</dt><dd>{{metric(day.workouts.distance_m,'米')}}</dd></div><div v-if="day.workouts?.calories_kcal!=null"><dt>专项运动热量</dt><dd>{{metric(day.workouts.calories_kcal,'千卡')}}</dd></div></dl><div class="session-grid"><section v-for="(session,index) in day.workouts?.sessions||[]" :key="session.id" class="session-card workout-card" :style="{'--i':index}"><header><span class="workout-name">{{workoutName(session.activity_type)}}</span><span v-if="session.duration_minutes!=null" class="duration-badge">{{duration(session.duration_minutes)}}</span></header><div class="range-line"><span><small>开始</small>{{localTime(session.start_at)}}</span><i class="range-arrow" aria-hidden="true"></i><span><small>结束</small>{{localTime(session.end_at)}}</span></div><dl class="session-fields"><div v-if="session.distance_m!=null"><dt>距离</dt><dd>{{metric(session.distance_m,'米')}}</dd></div><div v-if="session.calories_kcal!=null"><dt>热量</dt><dd>{{metric(session.calories_kcal,'千卡')}}</dd></div><div v-if="session.total_steps!=null"><dt>运动步数</dt><dd>{{metric(session.total_steps,'步')}}</dd></div><div v-if="session.avg_heart_rate_bpm!=null"><dt>平均心率</dt><dd>{{metric(session.avg_heart_rate_bpm,'次/分')}}</dd></div><div v-if="session.max_heart_rate_bpm!=null"><dt>最高心率</dt><dd>{{metric(session.max_heart_rate_bpm,'次/分')}}</dd></div></dl><details class="samples"><summary>来源与时长说明</summary><p>来源类型：{{session.activity_type||'未提供'}}。运动时长使用来源记录，可能短于开始至结束的时间跨度（{{clock(session.start_at)}} – {{clock(session.end_at)}}）。</p></details></section></div></template>
        </article>
        </Transition>
      </div>
    </section>
  </section>

  <!-- ── 区间趋势 ── -->
  <section class="range-section" aria-label="区间趋势">
    <header class="range-head"><div><h2>区间趋势</h2><p>{{from}} 至 {{to}} · 点趋势图上的某一天，会把它设为上方查看的日期。</p></div>
      <div class="range-command">
        <div class="seg-tabs presets" role="group" aria-label="健康快捷时段" :style="{'--i':Math.max(presetIndex,0)}"><span class="slider" :class="{ready:presetIndex>=0}" aria-hidden="true"></span><button v-for="n in [7,30,90]" :key="n" type="button" :class="{active:isPreset(n)}" :aria-pressed="isPreset(n)" @click="preset(n)">近 {{n}} 天</button></div>
        <button class="secondary tray-toggle" :class="{on:customOpen}" type="button" :aria-expanded="customOpen" aria-controls="health-custom-range" @click="customOpen=!customOpen">自定义日期<span class="caret" :class="{open:customOpen}" aria-hidden="true">▾</span></button>
      </div>
    </header>
    <Transition name="collapse"><div v-if="customOpen" class="collapse"><div class="collapse-inner"><div id="health-custom-range" class="range-edit"><div class="date-fields"><div class="date-anchor"><button ref="rangeStartButton" type="button" class="secondary" :aria-expanded="rangeCalendarOpen&&rangePickSide==='from'" @click="openRangeCalendarAndFocus('from')">开始 {{draftFrom}}</button><Transition name="pop"><div v-if="rangeCalendarOpen&&rangePickSide==='from'" class="calendar-popover" @keydown.esc="closeRangeCalendar"><HealthDayPicker ref="rangeCalendar" :date="draftFrom" :observed-dates="observedDates" @select="chooseRangeDate"/></div></Transition></div><span class="to-sep" aria-hidden="true">→</span><div class="date-anchor"><button ref="rangeEndButton" type="button" class="secondary" :aria-expanded="rangeCalendarOpen&&rangePickSide==='to'" @click="openRangeCalendarAndFocus('to')">结束 {{draftTo}}</button><Transition name="pop"><div v-if="rangeCalendarOpen&&rangePickSide==='to'" class="calendar-popover" @keydown.esc="closeRangeCalendar"><HealthDayPicker ref="rangeCalendar" :date="draftTo" :observed-dates="observedDates" @select="chooseRangeDate"/></div></Transition></div><button class="primary" @click="applyCustom">应用日期</button></div></div></div></div></Transition>
    <TimeRangeBrush :domain-from="domain.from" :domain-to="domain.to" :from="from" :to="to" :points="brushPoints" :loading="rangeLoading" @change="setRange"/>
    <p v-if="rangeError" class="error" role="alert">{{rangeError}} <button class="text-button" @click="loadRange">重试</button></p><p v-if="rangeLoading" class="subtle" role="status">正在读取所选范围…</p>
    <section class="chart-grid" aria-label="健康趋势"><StatisticsTrendChart v-for="item in visibleMetrics" :key="item.id" :title="item.title" :tone="item.tone" :unit="item.unit" :description="item.description" :summary="chartSummaries[item.id]" :compare-summary="null" :summary-label="item.label" :from="from" :to="to" grain="day" :points="chartBuckets[item.id]" :comparison="[]" :selected="date" :hover="hover" :format="item.format" :loading="rangeLoading" :load-error="!!rangeError&&!range" @hover="hover=$event" @select="selectMetricDate($event,item.id)"/></section>
    <nav class="link-row" aria-label="相关页面"><button class="link-card" type="button" @click="showSelectedDay"><span>回到 {{date}} 的详情</span><i aria-hidden="true">↑</i></button><a class="link-card" :href="linkedPages.day"><span>打开我的每一天</span><i aria-hidden="true">→</i></a><a class="link-card" :href="linkedPages.statistics"><span>到统计看同一时段</span><i aria-hidden="true">→</i></a></nav>
  </section>
  <details class="data-notes"><summary>数据说明</summary><p>趋势只绘制设备实际已同步的指标；没有记录的日期不补零。睡眠按醒来日期、专项运动按开始日期归属。分布柱显示当天有记录的指标类别数。</p><p>同步操作只获取最近 7 天；较长视图展示当前服务已积累的数据。<template v-if="coverageNotes.partial">{{coverageNotes.partial}} 天部分同步。</template><template v-if="coverageNotes.stale">{{coverageNotes.stale}} 天可能不是最新。</template></p></details>
</div>
</template>
<style scoped>
.health-page{display:grid;gap:var(--space-5);width:100%;max-width:none;min-width:0}
.health-page h1,.health-page h2,.health-page h3{margin:0}
.health-page h2{font-size:var(--text-xl)}
.subtle{font-size:var(--text-sm);color:var(--ink-3);line-height:var(--leading-ui);margin:0}
.error{color:var(--danger);margin:0}.warning{color:var(--warning);margin:0}
.panel{padding:var(--space-4)}
/* header */
.hp-head{display:grid;gap:var(--space-3)}
.hp-title-row{display:flex;align-items:center;gap:var(--space-3);flex-wrap:wrap;min-width:0}
.hp-title-row h1{font-size:var(--text-4xl);line-height:var(--leading-tight);letter-spacing:-.01em}
.back-pill{min-height:34px;border-radius:var(--radius-pill);padding:0 var(--space-3)}
.sync-badge{display:inline-flex;align-items:center;gap:var(--space-2);max-width:100%;min-height:30px;padding:0 var(--space-3);border:1px solid var(--line);border-radius:var(--radius-pill);background:var(--surface);color:var(--ink-2);font-size:var(--text-sm);cursor:pointer;transition:border-color var(--motion-fast) var(--motion-ease),background var(--motion-fast) var(--motion-ease),transform var(--motion-fast) var(--motion-ease-spring)}
.sync-badge:hover{border-color:var(--line-strong);background:var(--surface-2)}
.sync-badge:active{transform:scale(.97)}
.sync-badge i{width:8px;height:8px;border-radius:var(--radius-pill);background:var(--ink-4);flex:none}
.sync-badge span{min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.sync-badge small{color:var(--ink-3);font-size:var(--text-xs);white-space:nowrap}
.sync-badge.ok i{background:var(--success)}.sync-badge.warn{border-color:var(--warning-line);background:var(--warning-bg);color:var(--warning)}.sync-badge.warn i{background:var(--warning-solid)}
.sync-badge.danger{border-color:var(--danger-line);background:var(--danger-bg);color:var(--danger)}.sync-badge.danger i{background:var(--danger)}
.sync-badge.busy i{background:var(--accent);animation:pulse 1.2s var(--motion-ease) infinite}
.hp-controls{display:flex;align-items:center;justify-content:space-between;gap:var(--space-3);flex-wrap:wrap}
.date-stepper{display:flex;align-items:center;gap:var(--space-2);flex-wrap:wrap;min-width:0}
.step{width:40px;min-height:40px;padding:0;border:1px solid var(--line);border-radius:var(--radius-pill);background:var(--surface);color:var(--ink-2);font-size:var(--text-2xl);line-height:1;box-shadow:var(--shadow-xs);cursor:pointer;transition:transform var(--motion-fast) var(--motion-ease-spring),border-color var(--motion-fast) var(--motion-ease),background var(--motion-fast) var(--motion-ease)}
.step:hover:not(:disabled){border-color:var(--line-strong);background:var(--surface-2);transform:translateY(-1px)}
.step:active:not(:disabled){transform:scale(.92)}
.step:disabled{opacity:.4;cursor:not-allowed}
.date-anchor{position:relative;display:inline-flex;min-width:0}
.date-pill{display:inline-flex;align-items:baseline;gap:var(--space-2);min-height:40px;padding:0 var(--space-4);border:1px solid var(--line);border-radius:var(--radius-pill);background:var(--surface);color:var(--ink);box-shadow:var(--shadow-xs);cursor:pointer;transition:transform var(--motion-fast) var(--motion-ease-spring),border-color var(--motion-fast) var(--motion-ease),box-shadow var(--motion-fast) var(--motion-ease)}
.date-pill:hover{border-color:var(--line-strong);box-shadow:var(--shadow-sm)}
.date-pill:active{transform:scale(.97)}
.date-pill[aria-expanded=true]{border-color:var(--accent-line);box-shadow:var(--ring)}
.date-pill strong{font-size:var(--text-lg);font-variant-numeric:tabular-nums;align-self:center}
.date-pill small{font-size:var(--text-sm);color:var(--ink-3);align-self:center}
.caret{display:inline-block;align-self:center;margin-left:var(--space-1);color:var(--ink-3);font-size:var(--text-sm);transition:transform var(--motion-control) var(--motion-ease)}
.caret.open{transform:rotate(180deg)}
.jump-today{margin:0;padding:var(--space-1) var(--space-3);border-radius:var(--radius-pill);background:var(--accent-soft)}
.hp-actions{display:flex;align-items:center;gap:var(--space-2);flex-wrap:wrap}
.action-pill{position:relative;min-height:36px;border-radius:var(--radius-pill);padding:0 var(--space-4);font-size:var(--text-sm);transition:transform var(--motion-fast) var(--motion-ease-spring),border-color var(--motion-fast) var(--motion-ease),background var(--motion-fast) var(--motion-ease)}
.action-pill:active{transform:scale(.96)}
.action-pill.on,.tray-toggle.on{border-color:var(--accent-line);background:var(--accent-soft);color:var(--accent-ink)}
.pill-dot{display:inline-block;width:6px;height:6px;margin-left:var(--space-2);border-radius:var(--radius-pill);background:var(--success);vertical-align:middle}
.notice-bar{display:flex;align-items:center;justify-content:space-between;gap:var(--space-3);padding:var(--space-2) var(--space-4);border:1px solid var(--accent-line);border-radius:var(--radius-md);background:var(--accent-soft);color:var(--ink);font-size:var(--text-sm)}
/* popovers + collapse */
.calendar-popover{position:absolute;z-index:var(--z-overlay);top:calc(100% + var(--space-2));left:0;width:min(360px,calc(100vw - 2 * var(--space-3)));transform-origin:top left}
.calendar-popover:focus-within{z-index:calc(var(--z-overlay) + 1)}
.collapse{display:grid;grid-template-rows:1fr}
.collapse-inner{min-height:0}
.collapse-enter-active,.collapse-leave-active{transition:grid-template-rows var(--motion-panel) var(--motion-ease),opacity var(--motion-control) var(--motion-ease)}
.collapse-enter-active>.collapse-inner,.collapse-leave-active>.collapse-inner{overflow:hidden}
.collapse-enter-from,.collapse-leave-to{grid-template-rows:0fr;opacity:0}
.pop-enter-active,.pop-leave-active{transition:opacity var(--motion-control) var(--motion-ease),transform var(--motion-control) var(--motion-ease-spring)}
.pop-enter-from,.pop-leave-to{opacity:0;transform:translateY(calc(-1 * var(--space-2))) scale(.97)}
.fade-enter-active,.fade-leave-active{transition:opacity var(--motion-control) var(--motion-ease)}
.fade-enter-from,.fade-leave-to{opacity:0}
/* connection + AI panels */
.connection-panel{display:grid;grid-template-columns:1fr auto;gap:var(--space-3);box-shadow:var(--shadow-sm)}
.connection-panel p{margin:var(--space-2) 0}
.connection-actions,.scope-actions,.date-fields{display:flex;gap:var(--space-2);align-items:center;flex-wrap:wrap}
.qr-box{grid-column:1/-1;display:flex;gap:var(--space-5);align-items:center;padding:var(--space-4);background:var(--surface-2);border-radius:var(--radius-lg)}
.qr-box img{width:180px;height:180px;max-width:45%;object-fit:contain}
.qr-box a{color:var(--accent)}
.auto-sync{grid-column:1/-1;display:flex;align-items:center;gap:var(--space-2);font-size:var(--text-sm)}
.auto-sync input,.policy-enable input,.metric-choices input{width:auto;height:auto}
.ai-scope{display:grid;gap:var(--space-3);box-shadow:var(--shadow-sm)}
.scope-heading{display:flex;justify-content:space-between;align-items:flex-start;gap:var(--space-3);flex-wrap:wrap}
.scope-heading p,.coverage-note{max-width:90ch;font-size:var(--text-sm);line-height:1.7;color:var(--ink-2);margin:var(--space-1) 0}
.scope-state{font-size:var(--text-xs);color:var(--ink-2);padding:var(--space-1) var(--space-3);border:1px solid var(--line);border-radius:var(--radius-pill)}
.scope-state.on{border-color:var(--success-line);background:var(--success-bg);color:var(--success)}
.policy-enable{display:flex;align-items:center;gap:var(--space-2);font-weight:600}
.metric-choices{display:flex;gap:var(--space-4);flex-wrap:wrap;border:1px solid var(--line);border-radius:var(--radius-md);padding:var(--space-3);min-width:0}
.metric-choices legend{padding-inline:var(--space-2);font-size:var(--text-sm);color:var(--ink-2)}
.metric-choices label{display:flex;align-items:center;gap:var(--space-2);font-size:var(--text-sm)}
.day-preview{padding:var(--space-3);background:var(--surface-2);border-radius:var(--radius-md)}
.day-preview h3{font-size:var(--text-md)}
.day-preview dl{display:grid;grid-template-columns:100px minmax(0,1fr);gap:var(--space-2);font-size:var(--text-sm)}
.day-preview dt{color:var(--ink-2)}.day-preview dd{margin:0;overflow-wrap:anywhere}
/* day focus + vital strip */
.day-focus{display:grid;gap:var(--space-3);min-width:0;scroll-margin-top:calc(var(--topbar-h) + var(--space-3));outline:none}
.focus-head{display:flex;justify-content:space-between;align-items:flex-end;gap:var(--space-3);flex-wrap:wrap}
.focus-head p{margin:var(--space-1) 0 0;font-size:var(--text-sm);color:var(--ink-3)}
.cov-tag{padding:var(--space-1) var(--space-3);border-radius:var(--radius-pill);border:1px solid var(--line);background:var(--surface-3);font-size:var(--text-xs);color:var(--ink-2)}
.cov-tag.warn{border-color:var(--warning-line);background:var(--warning-bg);color:var(--warning)}
.vital-strip{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,160px),1fr));gap:var(--space-3);min-width:0}
.vital{position:relative;display:grid;align-content:start;gap:var(--space-1);min-width:0;padding:var(--space-4);border:1px solid var(--line);border-radius:var(--radius-lg);background:var(--surface);color:var(--ink);text-align:left;box-shadow:var(--shadow-xs);cursor:pointer;overflow:hidden;animation:rise var(--motion-panel) var(--motion-ease) backwards;animation-delay:calc(var(--i,0) * var(--motion-stagger));transition:transform var(--motion-control) var(--motion-ease-spring),box-shadow var(--motion-control) var(--motion-ease),border-color var(--motion-control) var(--motion-ease)}
.vital::before{content:'';position:absolute;inset:0 0 auto 0;height:3px;background:var(--tone);opacity:.25;transition:opacity var(--motion-control) var(--motion-ease)}
.vital:hover{transform:translateY(-3px);box-shadow:var(--shadow-md);border-color:var(--line-strong)}
.vital:hover::before,.vital.active::before{opacity:1}
.vital:active{transform:scale(.98)}
.vital.active{border-color:var(--tone);box-shadow:var(--shadow-sm),var(--ring)}
.vital:focus-visible{outline:2px solid var(--accent);outline-offset:2px}
.vital-title{display:flex;align-items:center;gap:var(--space-2);font-size:var(--text-sm);color:var(--ink-3);font-weight:600;min-width:0}
.vital-dot{width:8px;height:8px;border-radius:var(--radius-pill);background:var(--tone);flex:none}
.vital-tag{margin-left:auto;padding:0 var(--space-2);border-radius:var(--radius-pill);background:var(--warning-bg);color:var(--warning);font-size:var(--text-xs);font-style:normal;font-weight:500;white-space:nowrap}
.vital-value{display:flex;align-items:baseline;flex-wrap:wrap;gap:0 var(--space-1);margin-top:var(--space-2);font-variant-numeric:tabular-nums;min-width:0}
.vital-value b{font-size:var(--text-4xl);line-height:var(--leading-tight);font-weight:650;letter-spacing:-.01em}
.vital-value small{margin-right:var(--space-1);font-size:var(--text-sm);color:var(--ink-3)}
.vital-value.empty{font-size:var(--text-lg);line-height:var(--leading-tight);color:var(--ink-3);font-weight:550;min-height:calc(var(--text-4xl) * 1.3);align-items:center}
.vital.loading .vital-value.empty{animation:pulse-text 1.2s var(--motion-ease) infinite}
.vital-sub{font-size:var(--text-xs);color:var(--ink-3);overflow-wrap:anywhere}
.vital-move,.vital-enter-active,.vital-leave-active{transition:opacity var(--motion-control) var(--motion-ease),transform var(--motion-control) var(--motion-ease)}
.vital-enter-from,.vital-leave-to{opacity:0;transform:scale(.96)}
/* detail workspace */
.detail-workspace{display:grid;gap:var(--space-4);padding:var(--space-4);min-width:0}
.seg-tabs{position:relative;display:inline-flex;gap:2px;max-width:100%;padding:3px;border-radius:var(--radius-md);background:var(--surface-3);overflow-x:auto;scrollbar-width:none;justify-self:start}
.seg-tabs::-webkit-scrollbar{display:none}
.seg-tabs button{position:relative;z-index:1;min-width:72px;min-height:34px;padding:0 var(--space-4);border:0;border-radius:var(--radius-sm);background:transparent;color:var(--ink-3);font-size:var(--text-sm);font-weight:550;white-space:nowrap;cursor:pointer;transition:color var(--motion-control) var(--motion-ease),transform var(--motion-fast) var(--motion-ease-spring)}
.seg-tabs button:hover{color:var(--ink)}
.seg-tabs button:active{transform:scale(.96)}
.seg-tabs button.active,.seg-tabs button[aria-selected=true]{color:var(--ink)}
.seg-tabs button:focus-visible{outline:2px solid var(--accent);outline-offset:-2px}
.seg-tabs .slider{position:absolute;top:3px;bottom:3px;left:0;width:var(--w,0);transform:translateX(var(--x,0));border-radius:var(--radius-sm);background:var(--surface);box-shadow:var(--shadow-sm);opacity:0;pointer-events:none;transition:transform var(--motion-control) var(--motion-ease-spring),width var(--motion-control) var(--motion-ease),opacity var(--motion-fast) var(--motion-ease)}
.seg-tabs .slider.ready{opacity:1}
.seg-tabs.presets{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));overflow:visible}
.seg-tabs.presets .slider{left:3px;width:calc((100% - 10px) / 3);transform:translateX(calc(var(--i,0) * (100% + 2px)))}
.seg-tabs.presets button{min-width:0;padding:0 var(--space-3)}
.detail-grid{display:block;min-width:0}
.detail-block{display:grid;gap:var(--space-3);min-width:0;padding:var(--space-4);background:var(--surface-2);border-radius:var(--radius-md)}
.detail-head{display:flex;align-items:baseline;justify-content:space-between;gap:var(--space-3);flex-wrap:wrap}
.detail-head h3{font-size:var(--text-lg)}
.head-note{font-size:var(--text-sm);color:var(--ink-3)}
.swap-enter-active,.swap-leave-active{transition:opacity var(--motion-control) var(--motion-ease),transform var(--motion-control) var(--motion-ease)}
.swap-enter-from{opacity:0;transform:translateY(var(--space-2))}
.swap-leave-to{opacity:0;transform:translateY(calc(-1 * var(--space-1)))}
.metric-lead{display:flex;align-items:baseline;flex-wrap:wrap;gap:var(--space-2) var(--space-4)}
.metric-lead span{font-size:var(--text-md);color:var(--ink-2)}
.metric-lead strong{font-size:var(--text-3xl);line-height:var(--leading-ui);font-variant-numeric:tabular-nums}
.stat-pills{display:flex;flex-wrap:wrap;gap:var(--space-2);margin:0;padding:0;list-style:none}
.stat-pills li{display:inline-flex;align-items:baseline;gap:var(--space-2);padding:var(--space-1) var(--space-3);border:1px solid var(--line);border-radius:var(--radius-pill);background:var(--surface)}
.stat-pills span{font-size:var(--text-sm);color:var(--ink-3)}
.stat-pills b{font-size:var(--text-md);font-variant-numeric:tabular-nums}
.empty-detail{margin:0;color:var(--ink-3);font-size:var(--text-md);line-height:var(--leading-ui)}
.detail-block p{font-size:var(--text-sm);line-height:1.6;color:var(--ink-2);overflow-wrap:anywhere;margin:var(--space-1) 0}
.session-grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,420px),1fr));gap:var(--space-3)}
.session-card{display:grid;gap:var(--space-3);min-width:0;padding:var(--space-4);border:1px solid var(--line);border-radius:var(--radius-md);background:var(--surface);animation:rise var(--motion-panel) var(--motion-ease) backwards;animation-delay:calc(var(--i,0) * var(--motion-stagger));transition:box-shadow var(--motion-control) var(--motion-ease),transform var(--motion-control) var(--motion-ease-spring)}
.session-card:hover{box-shadow:var(--shadow-sm);transform:translateY(-1px)}
.session-card>header{display:flex;align-items:center;justify-content:space-between;gap:var(--space-3);min-width:0}
.session-card>header strong{font-size:var(--text-xl);font-variant-numeric:tabular-nums}
.kind-badge,.duration-badge{display:inline-flex;align-items:center;padding:var(--space-1) var(--space-3);border-radius:var(--radius-pill);background:var(--surface-3);color:var(--ink-2);font-size:var(--text-sm);font-weight:600;font-variant-numeric:tabular-nums}
.duration-badge{background:var(--accent-soft);color:var(--accent-ink)}
.workout-name{font-size:var(--text-lg);font-weight:600;overflow-wrap:anywhere}
.range-line{display:flex;align-items:center;gap:var(--space-3);flex-wrap:wrap;font-size:var(--text-md);font-variant-numeric:tabular-nums}
.range-line span{display:grid;gap:2px}
.range-line small{font-size:var(--text-xs);color:var(--ink-3)}
.range-arrow{flex:1;min-width:var(--space-6);height:2px;border-radius:var(--radius-pill);background:linear-gradient(90deg,var(--line),var(--line-strong))}
.stage-block{display:grid;gap:var(--space-2)}
.stage-bar{display:flex;gap:2px;height:14px;border-radius:var(--radius-pill);overflow:hidden;background:var(--surface-3);animation:bar-reveal var(--dur-hero) var(--ease-out-expo) both}
.stage-bar .seg{flex:0 1 0;min-width:2px;transition:flex-grow var(--motion-panel) var(--motion-ease)}
.stage-legend{display:flex;flex-wrap:wrap;gap:var(--space-1) var(--space-4);margin:0;padding:0;list-style:none;font-size:var(--text-sm);color:var(--ink-2)}
.stage-legend li{display:inline-flex;align-items:baseline;gap:var(--space-2)}
.stage-legend b{font-variant-numeric:tabular-nums}
.stage-legend em{font-style:normal;color:var(--ink-3);font-variant-numeric:tabular-nums}
.swatch{width:8px;height:8px;border-radius:var(--radius-pill);flex:none;align-self:center}
.session-fields,.mini-metrics{display:grid;grid-template-columns:repeat(auto-fit,minmax(130px,1fr));gap:var(--space-3);margin:0}
.session-fields>div,.mini-metrics>div{display:grid;gap:var(--space-1);min-width:0}
.mini-metrics>div{padding:var(--space-3);border:1px solid var(--line);border-radius:var(--radius-md);background:var(--surface)}
.session-fields dt,.mini-metrics dt{color:var(--ink-3);font-size:var(--text-sm)}
.session-fields dd,.mini-metrics dd{margin:0;color:var(--ink);font-size:var(--text-lg);font-weight:600;font-variant-numeric:tabular-nums;overflow-wrap:anywhere}
.stage-list{display:grid;gap:var(--space-2)}
.stage-list p{margin:0}
.stage-row span{font-size:var(--text-xs);color:var(--ink-2)}
.stage-track{height:6px;background:var(--surface-3);border-radius:var(--radius-pill);overflow:hidden}
.stage-track i{display:block;height:100%;background:var(--viz-5);border-radius:var(--radius-pill);transition:width var(--motion-panel) var(--motion-ease)}
.samples summary{color:var(--accent-ink);cursor:pointer;font-size:var(--text-sm);transition:color var(--motion-fast) var(--motion-ease)}
.samples summary:hover{color:var(--accent-hover)}
.samples[open]>*:not(summary){animation:rise var(--motion-control) var(--motion-ease) backwards}
.sample-list{max-height:260px;overflow:auto;display:grid;gap:2px;margin-top:var(--space-2)}
.sample-list p{display:flex;gap:var(--space-3);align-items:baseline;margin:0;padding:var(--space-1) var(--space-2);border-radius:var(--radius-xs);font-variant-numeric:tabular-nums}
.sample-list p:hover{background:var(--surface-3)}
.sample-list p b{font-weight:600;color:var(--ink)}
.sample-list p em{font-style:normal;color:var(--ink-3);margin-left:auto}
/* range section */
.range-section{display:grid;gap:var(--space-4);min-width:0}
.range-head{display:flex;justify-content:space-between;align-items:flex-end;gap:var(--space-3);flex-wrap:wrap}
.range-head p{margin:var(--space-1) 0 0;font-size:var(--text-sm);color:var(--ink-3)}
.range-command{display:flex;align-items:center;gap:var(--space-2);flex-wrap:wrap;min-width:0}
.range-command .presets{min-width:min(100%,260px)}
.tray-toggle{min-height:40px;border-radius:var(--radius-md);gap:var(--space-1)}
.range-edit{display:grid;gap:var(--space-3);padding:var(--space-4);border:1px solid var(--line);border-radius:var(--radius-md);background:var(--surface)}
.to-sep{color:var(--ink-3)}
.range-edit .date-anchor:first-child .calendar-popover{left:0;right:auto}
.chart-grid{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:var(--space-4)}
.link-row{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,220px),1fr));gap:var(--space-3)}
.link-card{display:flex;align-items:center;justify-content:space-between;gap:var(--space-3);min-height:48px;padding:var(--space-3) var(--space-4);border:1px solid var(--line);border-radius:var(--radius-md);background:var(--surface);color:var(--ink-2);font:inherit;font-size:var(--text-md);text-align:left;text-decoration:none;box-shadow:var(--shadow-xs);cursor:pointer;transition:transform var(--motion-control) var(--motion-ease-spring),border-color var(--motion-fast) var(--motion-ease),box-shadow var(--motion-control) var(--motion-ease),color var(--motion-fast) var(--motion-ease)}
.link-card i{font-style:normal;color:var(--accent);transition:transform var(--motion-control) var(--motion-ease-spring)}
.link-card:hover{transform:translateY(-2px);border-color:var(--accent-line);color:var(--ink);box-shadow:var(--shadow-sm)}
.link-card:hover i{transform:translateX(3px)}
.link-card:active{transform:scale(.98)}
.link-card:focus-visible{outline:2px solid var(--accent);outline-offset:2px}
.data-notes{font-size:var(--text-sm);color:var(--ink-3)}
.data-notes summary{cursor:pointer;justify-self:start}
.data-notes p{max-width:90ch;line-height:var(--leading-ui)}
@keyframes rise{from{opacity:0;transform:translateY(var(--space-3))}to{opacity:1;transform:none}}
@keyframes bar-reveal{from{clip-path:inset(0 100% 0 0)}to{clip-path:inset(0 0 0 0)}}
@keyframes pulse{0%,100%{opacity:1}50%{opacity:.3}}
@keyframes pulse-text{0%,100%{opacity:1}50%{opacity:.4}}
@media(max-width:1500px){.chart-grid{grid-template-columns:repeat(2,minmax(0,1fr))}}
@media(max-width:850px){.chart-grid{grid-template-columns:1fr}}
@media(max-width:680px){
  .hp-title-row h1{font-size:var(--text-3xl)}
  .sync-badge small{display:none}
  .hp-controls,.date-stepper{width:100%}
  .date-stepper .date-anchor{flex:1}.date-pill{width:100%;justify-content:center}
  .hp-actions{width:100%}.hp-actions .action-pill{flex:1}
  .connection-panel{grid-template-columns:1fr}.qr-box{align-items:start}
  .detail-workspace,.detail-block{padding:var(--space-3)}
  .vital-value b{font-size:var(--text-2xl)}
  .range-command{width:100%}.range-command .presets{flex:1 1 100%}.tray-toggle{flex:1 1 100%}
  .calendar-popover,.range-edit .date-anchor:first-child .calendar-popover{position:fixed;inset:calc(var(--topbar-h) + var(--space-2)) var(--space-2) auto var(--space-2);width:auto;max-height:calc(100dvh - var(--topbar-h) - var(--tabbar-h) - var(--space-4));overflow:auto}
  .day-preview dl{grid-template-columns:80px minmax(0,1fr)}
}
@media(prefers-reduced-motion:reduce){.health-page *,.health-page *::before,.health-page *::after{animation:none!important;transition:none!important;scroll-behavior:auto!important}.vital:hover,.link-card:hover,.session-card:hover,.step:hover:not(:disabled){transform:none}}
</style>
