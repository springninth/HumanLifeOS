<script setup lang="ts">
import { defineAsyncComponent, ref, computed, onMounted, onUnmounted, watch, nextTick } from 'vue'
import Icon from './Icon.vue'
import HealthDayPicker from './HealthDayPicker.vue'
const TaskBoard=defineAsyncComponent(()=>import('./TaskBoard.vue'))
const DiaryLibrary=defineAsyncComponent(()=>import('./DiaryLibrary.vue'))
const MarkdownReader=defineAsyncComponent(()=>import('./MarkdownReader.vue'))
import type {SourceNote} from './DiaryLibrary.vue'
const StatisticsWorkspace=defineAsyncComponent(()=>import('./StatisticsWorkspace.vue'))
const CollectionsPage=defineAsyncComponent(()=>import('./CollectionsPage.vue'))
const BackupPanel=defineAsyncComponent(()=>import('./BackupPanel.vue'))
const ReviewInboxPage=defineAsyncComponent(()=>import('./ReviewInboxPage.vue'))
const FinancePage=defineAsyncComponent(()=>import('./FinancePage.vue'))
const LifeTimePage=defineAsyncComponent(()=>import('./LifeTimePage.vue'))
const DayExplorerWorkspace=defineAsyncComponent(()=>import('./DayExplorerWorkspace.vue'))
const HealthPage=defineAsyncComponent(()=>import('./HealthPage.vue'))
const WorldWorkspace=defineAsyncComponent(()=>import('./WorldWorkspace.vue'))
const DashboardPage=defineAsyncComponent(()=>import('./DashboardPage.vue'))
const SteamPage=defineAsyncComponent(()=>import('./SteamPage.vue'))
const MemoryPage=defineAsyncComponent(()=>import('./MemoryPage.vue'))
const GlobalPersonalAssistant=defineAsyncComponent(()=>import('./GlobalPersonalAssistant.vue'))
const GlobalComposer=defineAsyncComponent(()=>import('./GlobalComposer.vue'))
const LifeEditor=defineAsyncComponent(()=>import('./LifeEditor.vue'))
const GlobalSearchPage=defineAsyncComponent(()=>import('./GlobalSearchPage.vue'))
const SourceInspector=defineAsyncComponent(()=>import('./SourceInspector.vue'))
const ObjectWorkspacePage=defineAsyncComponent(()=>import('./ObjectWorkspacePage.vue'))
const EventWorkspacePage=defineAsyncComponent(()=>import('./EventWorkspacePage.vue'))
import {parseRoute,validRouteDate,validObjectId,dayHash,normalizeDetailTab,normalizeFinanceTab,financeHash,searchHash,objectHash,collectionEditHash,safeReturnHash,editorHash,canonicalLegacyHash} from './route'
import type {Page,DetailTab,FinanceTab,ObjectKind} from './route'
import appPackage from '../package.json'
import { request, mutate, ApiError, pendingAll, pendingPut, download } from './api'
import type { Item, State, Pending } from './api'
import { enqueueCapture, syncCaptureQueue } from './capture-queue'
import { markStartup, startupClock } from './startup-performance'
import { isWorkspaceRootRoute, persistWorkspaceRoute, restoredWorkspaceRoute, workspaceForHash, type WorkspaceId } from './workspace-navigation'
import {hasReadingPosition,rememberReadingPosition} from './reading-return'
import { assistantPageContext, type AssistantPageContext } from './global-assistant-context'
import type { AIQueuedTask } from './ai-control-state'
import type { HistoryMemoryLocator } from './history-memory'
import { cleanTechnicalPreview, evidenceDisplay } from './evidence-display'

const readRoute=()=>{
  const canonical=canonicalLegacyHash(location.hash)
  if(canonical)window.history.replaceState(null,'',canonical)
  return parseRoute(location.hash)
}
const routePage=():Page=>readRoute().page
const page=ref<Page>(routePage()), online=ref(false), loading=ref(true), busy=ref(false), error=ref(''), toast=ref('')
const deploymentMode=ref('local_only')
const cloudDeployment=computed(()=>deploymentMode.value==='private_cloud')
const navPanelOpen=ref(false),activeWorkspace=ref<WorkspaceId|null>(workspaceForHash(location.hash)||'dashboard')
const sidebarPreferenceKey='djlife.sidebar-expanded.v1'
function readSidebarPreference(){
  try{return localStorage.getItem(sidebarPreferenceKey)!=='false'}catch{return true}
}
const navigationPinned=ref(readSidebarPreference())
function focusMainContent(){document.getElementById('app-main-content')?.focus()}
function toggleNavigationPinned(){
  navigationPinned.value=!navigationPinned.value
  try{localStorage.setItem(sidebarPreferenceKey,String(navigationPinned.value))}catch{ /* Browsing continues without saved preferences. */ }
}
const assistantOpen=ref(false),assistantEverOpened=ref(false),assistantMode=ref<'ask'|'settings'>('ask'),assistantContext=ref<AssistantPageContext|null>(null),assistantContextEnabled=ref(true)
const assistantAskTrigger=ref<HTMLButtonElement|null>(null),assistantSettingsTrigger=ref<HTMLButtonElement|null>(null)
const assistantTarget=ref<{conversationId:string;turnId:string;sequence:number}|null>(null),assistantAutomaticEnabled=ref<boolean|undefined>(undefined),assistantSettingsRevision=ref(0)
function refreshAssistantContext(){assistantContext.value=assistantPageContext(location.hash)}
const assistantContextProvider=()=>assistantContextEnabled.value?assistantPageContext(location.hash):null
function openAssistant(mode:'ask'|'settings'='ask'){assistantEverOpened.value=true;refreshAssistantContext();assistantMode.value=mode;assistantOpen.value=true}
function closeAssistant(){assistantOpen.value=false;void nextTick(()=>(assistantMode.value==='settings'?assistantSettingsTrigger.value:assistantAskTrigger.value)?.focus())}
function openAssistantHistory(target:HistoryMemoryLocator){historyMemoryTarget.value=target;assistantOpen.value=false;go('memory')}
function openAssistantTask(task:AIQueuedTask){const locator=task.locator;if(task.kind==='day_writing_polish'&&locator.date&&validRouteDate(locator.date)){assistantOpen.value=false;location.hash=dayHash(locator.date,'detail','journal');onRouteChange();return}if(task.kind==='record_understanding'&&locator.source_type&&locator.source_id){if(locator.purpose==='memory_history'||locator.source_type==='source'){openAssistantHistory({source_type:locator.source_type,source_id:locator.source_id,source_date:locator.source_date??null,purpose:'memory_history',job_id:locator.job_id});return}openUnderstanding(locator.source_type,locator.source_id,locator.source_date??null);return}if(task.kind==='history_answer'&&locator.conversation_id&&locator.turn_id){assistantTarget.value={conversationId:locator.conversation_id,turnId:locator.turn_id,sequence:(assistantTarget.value?.sequence||0)+1};openAssistant('ask')}}
const mobileNavMore=ref<HTMLButtonElement|null>(null),sidebarElement=ref<HTMLElement|null>(null)
const taskView=ref<'list'|'board'>('list')
const taskScope=ref<'open'|'all'|'done'>('open')
const taskScopes=[{id:'open',label:'待推进'},{id:'all',label:'全部'},{id:'done',label:'已完成'}] as const
const journalMode=ref<'library'|'write'>('library'),collectionSeed=ref<SourceNote|null>(null),sourceToOpen=ref(''),sourceReturnHash=ref('')
const diaryDaySeed=ref(0),diaryDayDate=ref(''),diaryFinanceBatch=ref(''),financeGroupSeed=ref(''),financeSeedCounter=ref(0)
const historyMemoryTarget=ref<import('./history-memory').HistoryMemoryLocator|null>(null)
const memorySeedId=ref(''),memorySeedCounter=ref(0)
const reviewReturnHash=ref('')
const lifeDaySeed=ref(readRoute().date),lifeDaySeedCounter=ref(0)
const lifeDetailTab=ref<DetailTab>(readRoute().detailTab)
const financeTab=ref<FinanceTab>(readRoute().financeTab||'overview')
const financeManualDate=ref(readRoute().financeDate||''),financeManualRecord=ref(readRoute().financeRecordId||'')
const objectKind=ref<ObjectKind|undefined>(readRoute().objectKind),objectId=ref(readRoute().objectId||''),returnHash=ref(readRoute().returnHash||''),collectionEditId=ref(readRoute().editId||'')
const searchQuery=ref(readRoute().query),searchTypes=ref(readRoute().searchTypes||[]),searchFrom=ref(readRoute().searchFrom||''),searchTo=ref(readRoute().searchTo||''),composerOpen=ref(false),sourceTab=ref<'obsidian'|'steam'>(readRoute().sourceTab)
const editorKind=ref<'capture'|'journal'>(readRoute().editorKind||'capture'),editorCaptureId=ref(readRoute().captureId||''),editorDate=ref(readRoute().date)
function openLifeEditor(kind:'capture'|'journal'='capture',selected=day(),id?:string){if(page.value==='day-detail')rememberReadingPosition('day-detail');location.hash=editorHash(kind,selected,id,location.hash);onRouteChange()}
function openKnowledgeEvidence(item:import('./knowledge-access').EvidenceItem){
  switch(item.type){
    case 'health_day':if(item.date)openHealthDay(item.date);break
    case 'capture':openLifeCapture(item.id);break
    case 'journal':if(item.date)openTimelineDay(item.date);break
    case 'source':openSource(item.id);break
    case 'daily_event':openLifeEvent(item.id);break
    case 'project':openSearchProject(item.id);break
    case 'task':openSearchTask(item.id);break
    case 'collection':openLifeCollection(item.id);break
    case 'memory':openReviewMemory(item.id);break
    case 'finance_manual_record':if(item.date)openLinkedFinance(item.date,item.id);break
    case 'finance_ledger_event':{const fields=item.fields||item.source_locator||{};if(fields.group_id&&fields.batch_id)openFinanceSource(String(fields.group_id),String(fields.batch_id));else if(item.date)openTimelineDay(item.date);break}
    case 'steam':go('steam');break
    default:if(item.date)openTimelineDay(item.date)
  }
}
function openHealthKnowledge(date:string){if(!validRouteDate(date))return;location.hash=searchHash('', ['health_day'], date, date);onRouteChange()}
const healthReturn=ref(safeReturnHash(new URLSearchParams(location.hash.split('?')[1]||'').get('return')||'')||'')
function openHealthDay(date:string){if(!validRouteDate(date))return;const back=safeReturnHash(location.hash)||'';location.hash='#health?date='+date+(back?'&return='+encodeURIComponent(back):'');onRouteChange()}
function backFromHealth(){const target=safeReturnHash(healthReturn.value);if(target){location.hash=target;onRouteChange()}}
function openUnderstanding(sourceType:'capture'|'journal'|'source',sourceId:string,date:string|null,purpose?:'record'|'memory_history',jobId?:string|null){if(purpose==='memory_history'||sourceType==='source'){historyMemoryTarget.value={source_type:sourceType,source_id:sourceId,source_date:date,purpose:'memory_history',job_id:jobId};go('memory');return}location.hash=editorHash(sourceType,date||day(),sourceId,location.hash)+'&understanding=1';onRouteChange()}
function closeLifeEditor(){location.hash=safeReturnHash(returnHash.value)||dayHash(editorDate.value||day(),'detail');onRouteChange()}
function retargetEditorReturn(back:string,date:string){
  const match=/^(#\/?day\/)(\d{4}-\d{2}-\d{2})(?:\?(.*))?$/.exec(back)
  if(!match||match[2]===date)return back
  const params=new URLSearchParams(match[3]||''),from=params.get('from'),to=params.get('to')
  if(from&&to&&validRouteDate(from)&&validRouteDate(to)&&(date<from||date>to)){params.set('from',date);params.set('to',date);params.set('mode','day')}
  for(const key of ['offset','anchor','page'])params.delete(key)
  try{
    for(const key of ['djlife-life-time-view','djlife-day-explorer-view']){const raw=sessionStorage.getItem(key);if(!raw)continue;const value=JSON.parse(raw) as {from?:string;to?:string;mode?:string;selected?:string;focus?:string};if(!value.from||!value.to||date<value.from||date>value.to){value.from=date;value.to=date;value.mode='day'}if(key==='djlife-life-time-view')value.selected=date;else value.focus=date;sessionStorage.setItem(key,JSON.stringify(value))}
    for(const key of ['djlife-reading-return:day-detail','djlife-day-explorer-view:return','djlife-day-explorer-view:offset'])sessionStorage.removeItem(key)
  }catch{/* Navigation remains usable without session storage. */}
  const query=params.toString();return match[1]+date+(query?'?'+query:'')
}
function onLifeEditorSaved(value:{kind:'capture'|'journal';id:string;date:string;revision:number}){void refresh();const back=safeReturnHash(returnHash.value);if(back)returnHash.value=retargetEditorReturn(back,value.date);window.history.replaceState(null,'',editorHash(value.kind,value.date,value.id,returnHash.value));editorDate.value=value.date;editorCaptureId.value=value.id;notify('已保存到这一天。')}

const composerInitialMode=ref<'capture'|'event'>('capture'),composerDate=ref('')
function openComposer(mode:'capture'|'event'='capture',date=''){composerInitialMode.value=mode;composerDate.value=date;composerOpen.value=true}
const lifeFinanceBatch=ref('')
function collectSource(source:SourceNote){go('collections');collectionSeed.value=source}
function openSource(id:string){
  if(page.value==='day-detail')rememberReadingPosition('day-detail')
  const origin=location.hash
  go('journal')
  sourceReturnHash.value=parseRoute(origin).page==='journal'?'':safeReturnHash(origin)||''
  sourceToOpen.value=id
  journalMode.value='library'
}
function returnFromSource(){const target=sourceReturnHash.value;if(!target)return;sourceReturnHash.value='';location.hash=target;onRouteChange()}
function openFinanceDay(date:string,batch:string){openLifeOverview(date,batch)}
function openFinanceSource(group:string,batch:string){go('finance','organize');financeGroupSeed.value=group;financeSeedCounter.value++;diaryFinanceBatch.value=batch}
function openReviewMemory(id:string){reviewReturnHash.value=readRoute().page==='review'?location.hash:'';go('memory');memorySeedId.value=id;memorySeedCounter.value++}
function backFromReviewMemory(){const target=reviewReturnHash.value;if(target&&parseRoute(target).page==='review'){location.hash=target;onRouteChange()}else go('review')}
const objectHistoryTargets:string[]=[]
let collectionEditOpenedHere=false
function openObject(kind:ObjectKind,id:string){try{const next=objectHash(kind,id,location.hash);objectHistoryTargets.push(next);location.hash=next;onRouteChange()}catch{notify('这条记录的链接无效。')}}
function backFromObject(){if(objectHistoryTargets.at(-1)===location.hash){objectHistoryTargets.pop();window.history.back();return}location.hash=safeReturnHash(returnHash.value)||'#life';onRouteChange()}
function editObject(kind:ObjectKind,item:Item){if(kind==='collection'){collectionEditOpenedHere=true;location.hash=collectionEditHash(item.id,location.hash);onRouteChange()}else if(kind!=='event') openEditor(kind,item)}
function finishCollectionEdit(){if(collectionEditOpenedHere){collectionEditOpenedHere=false;window.history.back();return}const destination=safeReturnHash(returnHash.value)||'#collections';window.history.replaceState(null,'',destination);onRouteChange()}
function openLifeEvent(id:string){openObject('event',id)}
function openLinkedFinance(date:string,id:string){if(!validRouteDate(date))return;location.hash=financeHash('transactions',date,id,location.hash);onRouteChange()}
function openFinanceDate(date:string){if(!validRouteDate(date))return;location.hash=financeHash('transactions',date,undefined,location.hash);onRouteChange()}
function backFromFinance(){const target=safeReturnHash(returnHash.value);if(target){location.hash=target;onRouteChange()}}
function onManualFinanceDateChange(date:string){if(!validRouteDate(date)||date===financeManualDate.value)return;financeManualDate.value=date;financeManualRecord.value='';location.hash=financeHash(financeTab.value,date,undefined,returnHash.value);onRouteChange()}
function openLifeTask(id:string){openObject('task',id)}
function openLifeProject(id:string){openObject('project',id)}
function openLifeJournal(selected:string,id?:string){openLifeEditor('journal',selected,id)}
function openManualJournal(selected=day(),id?:string){
  const target=validRouteDate(selected)?selected:day()
  date.value=target
  if(localStorage.getItem('djlife-journal:'+target)){
    if(page.value!=='journal')go('journal')
    journalMode.value='write'
    void loadJournal()
    notify('已打开这一天的旧版草稿，保存后可使用新版编辑器。')
    return
  }
  journalMode.value='library'
  openLifeEditor('journal',target,id)
}
type NarrativeSuggestion={date:string;revision:number;body:string}
const narrativeSuggestion=ref<NarrativeSuggestion|null>(null)
const narrativeReviewNotice=ref<{date:string;message:string}|null>(null)
let narrativeReviewRequest=0
async function openNarrativeReview(draft:NarrativeSuggestion){
  go('journal');journalMode.value='write';date.value=draft.date
  const n=++narrativeReviewRequest
  narrativeReviewNotice.value={date:draft.date,message:'正在核对已保存草稿的版本…'}
  void loadJournal()
  try {
    const result=await request<{item:NarrativeSuggestion|null}>('/day-narrative-drafts/'+draft.date)
    if(n!==narrativeReviewRequest||date.value!==draft.date||page.value!=='journal'||journalMode.value!=='write')return
    if(result.item?.revision===draft.revision&&result.item.body===draft.body){narrativeSuggestion.value={...draft};narrativeReviewNotice.value=null}
    else narrativeReviewNotice.value={date:draft.date,message:'已保存草稿有新版本或已不存在。请返回当天详情核对后重新进入审阅。'}
  }catch(e){if(n===narrativeReviewRequest&&date.value===draft.date&&page.value==='journal'&&journalMode.value==='write')narrativeReviewNotice.value={date:draft.date,message:'草稿版本核对失败：'+(e as Error).message+'。请稍后重试。'}}
}
function openLifeCapture(id:string){openLifeSource(id)}
function openLifeSource(id:string,sourceId?:string){sourceInspectorCaptureId.value=id;sourceInspectorSourceId.value=sourceId||''}
function closeLifeSource(){sourceInspectorCaptureId.value='';sourceInspectorSourceId.value=''}
async function editInspectedCapture(id:string){closeLifeSource();await editLifeCapture(id)}
async function editLifeCapture(id:string){try{const result=await request<{item:Item}>('/captures/'+id);openLifeEditor('capture',result.item.occurred_on||day(),id)}catch(e){report(e)}}
function openLifeCollection(id:string){openObject('collection',id)}
function openTimelineDay(selected:string){openLifeOverview(selected,'')}
function openLifeDetail(selected:string,batch:string){if(!validRouteDate(selected))return;lifeDaySeed.value=selected;lifeFinanceBatch.value=batch;lifeDaySeedCounter.value++;lifeDetailTab.value='all';go('day-detail')}
function openExplorerEvidence(item:{date:string;source_type:string;id:string}){
  if(!validRouteDate(item.date))return
  if(item.source_type==='source'){openSource(item.id);return}
  if(item.source_type==='journal'){openLifeEditor('journal',item.date);return}
  if(!validObjectId(item.id)){openLifeDetail(item.date,'');return}
  switch(item.source_type){
    case 'capture':openLifeSource(item.id);break
    case 'daily_event':openLifeEvent(item.id);break
    case 'collection':openLifeCollection(item.id);break
    case 'task':case 'planned_task':openLifeTask(item.id);break
    case 'project':openLifeProject(item.id);break
    case 'finance_manual_record':openLinkedFinance(item.date,item.id);break
    default:openLifeDetail(item.date,'')
  }
}
function openLifeOverview(selected:string,batch:string){if(!validRouteDate(selected))return;lifeDaySeed.value=selected;lifeFinanceBatch.value=batch;lifeDaySeedCounter.value++;lifeDetailTab.value='all';go('life')}
function onLifeDateChange(selected:string){if(!validRouteDate(selected))return;lifeDaySeed.value=selected;const target=dayHash(selected,page.value==='day-detail'?'detail':'overview',lifeDetailTab.value);if(location.hash!==target)location.hash=target}
function onLifeDetailTabChange(selected:string){if(page.value!=='day-detail')return;lifeDetailTab.value=normalizeDetailTab(selected);const target=dayHash(lifeDaySeed.value||day(),'detail',lifeDetailTab.value);if(location.hash!==target)location.hash=target}
function onFinanceTabChange(selected:string){if(page.value!=='finance')return;financeTab.value=normalizeFinanceTab(selected);const target=financeHash(financeTab.value,financeManualDate.value||undefined,financeManualRecord.value||undefined,returnHash.value);if(location.hash!==target)location.hash=target}
const state=ref<State>({captures:[],projects:[],tasks:[],journals:[],capture_count:0,cursor:0,blocked_jobs:0})
const manualJournalDays=computed(()=>[...state.value.journals].filter(item=>!!item.journal_date).sort((a,b)=>(b.journal_date||'').localeCompare(a.journal_date||'')))
type MyWritingEntry={key:string;kind:'journal'|'capture';id:string;date:string;sortTime:string;title:string;preview:string;isLongform:boolean;meta:string}
const writingFilter=ref<'all'|'longform'|'moment'>('all')
const myWritingItems=computed<MyWritingEntry[]>(()=>{
  const entries:MyWritingEntry[]=[]
  for(const item of state.value.journals){
    if(!item.journal_date||item.deleted_at)continue
    const raw=cleanTechnicalPreview(item.body||item.preview||'')
    const display=raw?evidenceDisplay(null,raw,'当日日记'):{title:'查看日记',preview:'',plain:''}
    const title=display.title||item.preview||'查看日记'
    const preview=display.preview&&display.preview!==title?display.preview:''
    entries.push({key:'journal:'+item.id,kind:'journal',id:item.id,date:item.journal_date,sortTime:item.updated_at||item.created_at||'',title,preview,isLongform:true,meta:`第 ${item.revision} 版`})
  }
  for(const item of state.value.captures){
    if(item.deleted_at)continue
    const raw=cleanTechnicalPreview(item.content||'')
    const hasMarkdownHeading=/^\s*#\s+\S/m.test(raw)
    const explicitLabel=item.source_label?.trim()||''
    const bodyLength=raw.replace(/\s+/g,'').length
    const isLongform=Boolean(explicitLabel||hasMarkdownHeading||bodyLength>=200)
    const display=evidenceDisplay(null,raw,explicitLabel||'随手记')
    const title=explicitLabel&&!hasMarkdownHeading?explicitLabel:display.title
    const preview=explicitLabel&&!hasMarkdownHeading?display.plain.replace(/\s+/g,' ').trim().slice(0,140):(display.preview&&display.preview!==title?display.preview:'')
    const entryDate=item.occurred_on||(item.created_at?item.created_at.slice(0,10):'')
    entries.push({key:'capture:'+item.id,kind:'capture',id:item.id,date:entryDate,sortTime:item.updated_at||item.created_at||'',title,preview,isLongform,meta:item.created_at?time(item.created_at):''})
  }
  return entries.sort((a,b)=>b.date.localeCompare(a.date)||b.sortTime.localeCompare(a.sortTime))
})
const myWritingLongformCount=computed(()=>myWritingItems.value.filter(item=>item.isLongform).length)
const myWritingMomentCount=computed(()=>myWritingItems.value.length-myWritingLongformCount.value)
const filteredMyWriting=computed(()=>{
  if(writingFilter.value==='longform')return myWritingItems.value.filter(item=>item.isLongform)
  if(writingFilter.value==='moment')return myWritingItems.value.filter(item=>!item.isLongform)
  return myWritingItems.value
})
function openMyWritingItem(item:MyWritingEntry){
  if(item.kind==='journal')openManualJournal(item.date,item.id)
  else openLifeCapture(item.id)
}
const pending=ref<Pending[]>([]), syncing=ref(false), q=ref(''), offset=ref(0), trash=ref(false)
const trashedJournals=ref<Item[]>([]),journalTrashError=ref(''),journalRestoreConflict=ref(''),journalRestoreDate=ref('')
async function loadJournalTrash(){try{trashedJournals.value=(await request<{items:Item[]}>('/journals/trash')).items;journalTrashError.value=''}catch(cause){journalTrashError.value=(cause as Error).message}}
async function restoreJournal(item:Item){if(busy.value)return;busy.value=true;error.value='';try{await mutate(`/journals/by-id/${encodeURIComponent(item.id)}/restore`,'POST',journalRestoreConflict.value===item.id?{journal_date:journalRestoreDate.value}:{},item.revision);journalRestoreConflict.value='';await Promise.all([refresh(),loadJournalTrash()]);notify('已恢复日记')}catch(cause){if(cause instanceof ApiError&&cause.status===409){journalRestoreConflict.value=item.id;journalRestoreDate.value=item.journal_date||day()}report(cause)}finally{busy.value=false}}
type CaptureDraft={content:string;occurred_on?:string;source_label?:string;file_name?:string}
function restoreCaptureDraft():CaptureDraft{try{const raw=localStorage.getItem('djlife-capture-draft')||'';if(!raw)return {content:''};const value=JSON.parse(raw) as Partial<CaptureDraft>;return typeof value.content==='string'?{content:value.content,occurred_on:typeof value.occurred_on==='string'?value.occurred_on:'',source_label:typeof value.source_label==='string'?value.source_label:'',file_name:typeof value.file_name==='string'?value.file_name:''}:{content:raw}}catch{return {content:localStorage.getItem('djlife-capture-draft')||''}}}
const savedCaptureDraft=restoreCaptureDraft()
const capture=ref(savedCaptureDraft.content)
const captureOccurredOn=ref(savedCaptureDraft.occurred_on||''), captureSourceLabel=ref(savedCaptureDraft.source_label||''), captureFileName=ref(savedCaptureDraft.file_name||'')
const day=()=>new Date().toLocaleDateString('sv-SE')
const date=ref(day()), journalBody=ref(''), journalRev=ref(0), journalDirty=ref(false), journalReady=ref(false)
const journalConflict=ref<Item|null>(null), journalDraftPresent=ref(false)
const projectFilter=ref('all'), projectStatusFilter=ref<'active'|'completed'|'all'>('active'), taskTitle=ref(''), taskProject=ref(''), taskDate=ref(day())
const edit=ref<{kind:'capture'|'project'|'task';item?:Item;title:string;body:string;status:string;project_id:string;planned_date:string;start_date:string;end_date:string;occurred_on:string;date_basis:'user_supplied'|'source_date'|'';source_label:string}|null>(null)
const conflict=ref<Item|null>(null), history=ref<{revision:number;created_at:string;snapshot:Item}[]|null>(null)
const sourceInspectorCaptureId=ref(''),sourceInspectorSourceId=ref('')
const primaryNav:{id:Page;label:string;icon:string}[]=[{id:'dashboard',label:'首页',icon:'sun'},{id:'life',label:'生活时间',icon:'clock'},{id:'analytics',label:'生活分析',icon:'chart'},{id:'world',label:'我的世界',icon:'box'},{id:'memory',label:'我的认识',icon:'leaf'}]
const domainNav:{id:Page;label:string;icon:string}[]=[{id:'health',label:'健康',icon:'heart'},{id:'projects',label:'项目与任务',icon:'folder'},{id:'journal',label:'日记资料',icon:'book'},{id:'finance',label:'财务',icon:'database'},{id:'collections',label:'物品与足迹',icon:'box'},{id:'steam',label:'游戏与 Steam',icon:'game'}]
const manageNav:{id:Page;label:string;icon:string}[]=[{id:'review',label:'待确认',icon:'check'},{id:'sources',label:'数据来源',icon:'inbox'},{id:'captures',label:'记录检索',icon:'search'},{id:'data',label:'系统状态',icon:'database'}]
const currentCoreWorkspace=computed<Page|null>(()=>{
  const current=activeWorkspace.value
  if(current==='health'||current==='finance')return 'analytics'
  if(current==='projects'||current==='collections'||current==='steam')return 'world'
  if(current==='journal'||current==='captures')return 'life'
  return current==='dashboard'||current==='life'||current==='analytics'||current==='world'||current==='memory'?current:null
})
const selectedNavWorkspace=computed<WorkspaceId|null>(()=>page.value==='editor'?(returnHash.value?workspaceForHash(returnHash.value)||'life':'life'):activeWorkspace.value)
const currentCoreIndex=computed(()=>primaryNav.findIndex(item=>item.id===selectedNavWorkspace.value))
function onPrimaryNavKeydown(event:KeyboardEvent){
  const horizontal=window.innerWidth<=820&&!navPanelOpen.value
  const forward=horizontal?'ArrowRight':'ArrowDown'
  const backward=horizontal?'ArrowLeft':'ArrowUp'
  if(![forward,backward,'Home','End'].includes(event.key))return
  const buttons=Array.from((event.currentTarget as HTMLElement).querySelectorAll<HTMLButtonElement>('.nav-link'))
  const index=buttons.indexOf(event.target as HTMLButtonElement)
  if(index<0)return
  event.preventDefault()
  const next=event.key==='Home'?0:event.key==='End'?buttons.length-1:
    (index+(event.key===forward?1:-1)+buttons.length)%buttons.length
  buttons[next]?.focus()
}
watch([page,objectKind,editorKind,returnHash,sourceTab],()=>{activeWorkspace.value=workspaceForHash(location.hash)||null})
const labels:Record<Page,string>={health:'健康',editor:'写下生活',object:'对象详情',dashboard:'首页',life:'生活时间','day-detail':'这一天',today:'今日',captures:'记录检索',projects:'项目与任务',journal:'日记资料',timeline:'生活日历',data:'系统状态',analytics:'生活分析',world:'我的世界',collections:'物品与足迹',review:'待确认',finance:'财务',steam:'游戏与 Steam',memory:'我的认识',search:'搜索',sources:'数据来源'}
const coreSpaceLabel=computed(()=>{
  const core=currentCoreWorkspace.value
  return core?labels[core]:null
})
watch(page,value=>{document.title='LifeOS · '+labels[value]},{immediate:true})
// Animate route changes without remounting any editor or replacing its live selection.
const motionRouteKey=computed(()=>page.value==='object'?`object:${objectKind.value||''}:${objectId.value}`:page.value)
let activePageMotion:Animation|null=null
watch(motionRouteKey,(next,previous)=>{
  if(next===previous||window.matchMedia('(prefers-reduced-motion: reduce)').matches)return
  void nextTick(()=>{
    if(motionRouteKey.value!==next)return // A newer navigation superseded this queued animation.
    const surface=document.getElementById('app-main-content')
    if(!surface)return
    activePageMotion?.cancel()
    activePageMotion=surface.animate(
      [{opacity:0.76,transform:'translateY(7px)'},{opacity:1,transform:'translateY(0)'}],
      {duration:page.value==='editor'?160:300,easing:'cubic-bezier(.22, 1, .36, 1)',fill:'none'}
    )
  })
})
const activeProjects=computed(()=>state.value.projects.filter(p=>p.status==='active'&&!p.deleted_at))
const projectStatusRank:Record<string,number>={active:0,paused:1,completed:2,archived:3}
const workProjects=computed(()=>[...state.value.projects].filter(p=>!p.deleted_at).sort((a,b)=>{
  const order=(p:Item)=>projectStatusRank[p.status||'']??4
  return order(a)-order(b)||(b.updated_at||'').localeCompare(a.updated_at||'')
}))
const completedProjectsCount=computed(()=>workProjects.value.filter(p=>p.status==='completed'||p.status==='archived').length)
const visibleWorkProjects=computed(()=>{
  if(projectStatusFilter.value==='all')return workProjects.value
  if(projectStatusFilter.value==='completed')return workProjects.value.filter(p=>p.status==='completed'||p.status==='archived')
  return workProjects.value.filter(p=>p.status==='active'||p.status==='paused')
})
function projectDaysInclusive(start:string,end:string){
  const a=Date.parse(start+'T00:00:00Z'),b=Date.parse(end+'T00:00:00Z')
  if(Number.isNaN(a)||Number.isNaN(b)||b<a)return null
  return Math.floor((b-a)/86400000)+1
}
function projectSpanText(p:Item){
  const start=p.start_date||'',end=p.end_date||''
  if(start&&end){
    const days=projectDaysInclusive(start,end)
    return days!==null?`${start} → ${end} · 共 ${days} 天`:`${start} → ${end}`
  }
  if(start){
    if(p.status==='completed')return `${start} 开始 · 已结束`
    if(p.status==='archived')return `${start} 开始 · 已归档`
    if(p.status==='paused')return `${start} 开始 · 已暂停`
    const days=projectDaysInclusive(start,day())
    return days!==null?`${start} 开始 · 已进行 ${days} 天`:`${start} 开始 · 进行中`
  }
  if(end)return `截至 ${end}`
  return p.created_at?`创建于 ${p.created_at.slice(0,10)}`:''
}
const workTasks=computed(()=>state.value.tasks.filter(t=>!t.deleted_at&&t.status!=='cancelled'&&t.status!=='archived'))
const workOpenCount=computed(()=>workTasks.value.filter(t=>t.status!=='done').length)
const workDoneCount=computed(()=>workTasks.value.filter(t=>t.status==='done').length)
const workProgressIndex=computed(()=>{
  const index=new Map<string,{done:number;total:number;percent:number}>()
  for(const task of workTasks.value){
    if(!task.project_id)continue
    const previous=index.get(task.project_id)||{done:0,total:0,percent:0}
    previous.total+=1
    if(task.status==='done')previous.done+=1
    index.set(task.project_id,previous)
  }
  for(const item of index.values())item.percent=Math.round(item.done/item.total*100)
  return index
})
function projectTaskProgress(id:string){return workProgressIndex.value.get(id)||{done:0,total:0,percent:0}}
const visibleTasks=computed(()=>{
  const base=workTasks.value
  return base.filter(t=>(projectFilter.value==='all'||t.project_id===projectFilter.value)
    &&(!q.value||((t.title||'')+' '+(t.notes||'')).includes(q.value))
    &&(page.value!=='projects'||taskScope.value==='all'||(taskScope.value==='done'?t.status==='done':t.status!=='done')))
    .slice().sort((a,b)=>{
      if(page.value!=='projects')return 0
      const aDate=a.planned_date||'9999-12-31',bDate=b.planned_date||'9999-12-31'
      return aDate.localeCompare(bDate)||Number(a.status==='done')-Number(b.status==='done')||(a.created_at||'').localeCompare(b.created_at||'')
    })
})
const statusLabel=(s?:string)=>({active:'进行中',paused:'已暂停',completed:'已结束',archived:'已归档',todo:'待开始',doing:'进行中',done:'已完成'}[s||'']||s)
const time=(s:string)=>new Date(s).toLocaleString('zh-CN',{month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',hour12:false})
const projectName=(id?:string|null)=>state.value.projects.find(p=>p.id===id)?.title||'独立任务'
let requestNumber=0, poll:ReturnType<typeof setInterval>, noticeTimer:ReturnType<typeof setTimeout>, searchTimer:ReturnType<typeof setTimeout>
let firstStateProbeStarted=false, lastForegroundRefresh=Date.now(), initialSyncTimer:ReturnType<typeof setTimeout>|null=null
function notify(message:string) { toast.value=message; clearTimeout(noticeTimer); noticeTimer=setTimeout(()=>toast.value='',4000) }
function report(e:unknown) { error.value=e instanceof Error?e.message:'操作未完成，请重试。' }
async function refresh(silent=false) {
  const n=++requestNumber
  const started=startupClock(),measure=!firstStateProbeStarted
  if(measure)firstStateProbeStarted=true
  const stateRequest=request<State>(`/state?q=${encodeURIComponent(q.value)}&trash=${trash.value}&offset=${offset.value}`)
  const timedStateRequest=measure?stateRequest.then(result=>{
    markStartup('home_state_api',startupClock()-started,true)
    return result
  },cause=>{
    markStartup('home_state_api',startupClock()-started,false)
    throw cause
  }):stateRequest
  try {
    const [result,health]=await Promise.all([timedStateRequest,request<{mode?:string}>('/health').catch(()=>null)])
    if(n===requestNumber) { state.value=result; online.value=true;if(health?.mode)deploymentMode.value=health.mode }
  } catch(e) { if(n===requestNumber) {online.value=false; if(!silent) report(e)} }
  finally { if(n===requestNumber) loading.value=false }
}
async function flush() {
  if(syncing.value) return
  syncing.value=true
  try {
    const result=await syncCaptureQueue()
    pending.value=result.pending
    if(!result.reachable) online.value=false
    if(result.saved.length) notify(`已同步 ${result.saved.length} 条记录到数据库`)
    await refresh(true)
  } catch(e) { report(e) }
  finally {syncing.value=false}
}
async function saveCapture() {
  if(!capture.value.trim()||busy.value) return
  busy.value=true; error.value=''
  try {
    await enqueueCapture({content:capture.value,occurred_on:captureOccurredOn.value||undefined,date_basis:captureOccurredOn.value?'user_supplied':undefined,source_label:captureSourceLabel.value.trim()||undefined})
    capture.value=''; captureOccurredOn.value=''; captureSourceLabel.value=''; captureFileName.value=''; localStorage.removeItem('djlife-capture-draft')
    pending.value=await pendingAll(); notify('已写入本机队列，正在保存到数据库')
    await flush(); if(!pending.value.length) notify('已保存 · 这段记录可以随时找回')
  } catch(e) {report(e)} finally {busy.value=false}
}
watch([capture,captureOccurredOn,captureSourceLabel,captureFileName],([content,occurred_on,source_label,file_name])=>{try {localStorage.setItem('djlife-capture-draft',JSON.stringify({content,occurred_on,source_label,file_name}))} catch {error.value='浏览器草稿空间不足，请尽快保存或复制原文。'}})
async function loadCaptureFile(event:Event) {
  const input=event.target as HTMLInputElement, file=input.files?.[0]
  input.value=''
  if(!file)return
  if(!/\.(md|txt)$/i.test(file.name)){error.value='这里只能读取一份 UTF-8 的 .md 或 .txt；账单 Excel 和聊天导出尚未在此入口自动导入。';return}
  if(file.size>100000){error.value='文件过大；当前入口只适合一份单日文字材料，请先拆分。';return}
  if(capture.value.trim()&&!window.confirm('载入文件会替换当前未保存的输入。是否继续？'))return
  try {
    const text=await file.text()
    if(text.length>20000){error.value='文件内容超过 20,000 字符的当前随手记上限，请先拆成一份单日材料。';return}
    capture.value=text; captureFileName.value=file.name
    if(!captureSourceLabel.value.trim())captureSourceLabel.value=file.name
    notify('已载入到可编辑输入框；请确认日期和正文后再保存。')
  } catch {error.value='无法读取该文件，请确认它是可读取的 UTF-8 文本。'}
}
watch(q,()=>{offset.value=0; clearTimeout(searchTimer); searchTimer=setTimeout(()=>refresh(),250)})
watch(trash,()=>{offset.value=0;void refresh();if(trash.value)void loadJournalTrash();else trashedJournals.value=[]})
watch(projectFilter,value=>{taskProject.value=value==='all'?'':value})
function focusProjectTasks(id:string){
  projectFilter.value=projectFilter.value===id?'all':id
  taskScope.value='open'
  void nextTick(()=>{
    document.getElementById('work-tasks-heading')?.scrollIntoView({
      behavior:window.matchMedia('(prefers-reduced-motion: reduce)').matches?'auto':'smooth',
      block:'start'
    })
  })
}
function cleanOnlineState(){return !loading.value&&online.value&&!q.value&&!trash.value&&offset.value===0}
function returningToReading(to:Page){return to==='life'||to==='timeline'?sessionStorage.getItem('djlife-day-explorer-view:return')==='1'&&hasReadingPosition('life'):to==='day-detail'?hasReadingPosition('day-detail',location.hash):false}
function go(to:Page,financeDestination:FinanceTab='overview') { const lifeInternal=cleanOnlineState()&&((page.value==='life'&&to==='day-detail')||(page.value==='day-detail'&&to==='life')); const returnToReading=returningToReading(to);sourceReturnHash.value='';narrativeReviewRequest++;narrativeSuggestion.value=null;narrativeReviewNotice.value=null;page.value=to;if(to==='finance')financeTab.value=financeDestination; location.hash=to==='life'||to==='day-detail'?dayHash(lifeDaySeed.value||day(),to==='day-detail'?'detail':'overview',lifeDetailTab.value):to==='finance'?financeHash(financeDestination):'#'+to; if(!returnToReading)window.requestAnimationFrame(()=>window.scrollTo(0,0)); q.value=''; offset.value=0; trash.value=false; projectFilter.value='all'; collectionSeed.value=null; sourceToOpen.value=''; if(to==='journal'){diaryDayDate.value='';diaryFinanceBatch.value='';journalMode.value='library'}if(to==='finance'){financeGroupSeed.value='';diaryFinanceBatch.value=''}memorySeedId.value='';error.value=''; if(!lifeInternal)void refresh() }
function workspaceFallback(workspace:WorkspaceId) { return workspace==='life'?dayHash(lifeDaySeed.value||day(),'overview'):workspace==='finance'?financeHash('overview'):`#${workspace}` }
function navigateWorkspace(workspace:WorkspaceId) {
  const currentHash=location.hash,currentWorkspace=workspaceForHash(currentHash)
  if(currentWorkspace===workspace&&isWorkspaceRootRoute(currentHash,workspace)){closeMobileNav(true);return}
  try { persistWorkspaceRoute(window.sessionStorage,currentHash) } catch { /* Navigation must work when session storage is blocked. */ }
  let target=workspaceFallback(workspace)
  try { target=restoredWorkspaceRoute(window.sessionStorage,workspace,target) } catch { /* Use the safe default route. */ }
  closeMobileNav(true)
  if(location.hash!==target) location.hash=target
  if(workspace!=='life'||!cleanOnlineState())void refresh(true)
}
function navigateFromSidebar(event:MouseEvent,workspace:WorkspaceId){
  const mobile=navPanelOpen.value
  navigateWorkspace(workspace)
  if(event.detail>0&&!mobile)(event.currentTarget as HTMLElement|null)?.blur()
}
function openMobileNav() { navPanelOpen.value=true;void nextTick(()=>sidebarElement.value?.querySelector<HTMLButtonElement>('.mobile-nav-close')?.focus()) }
function syncMobileNavigation(){if(window.innerWidth>820&&navPanelOpen.value)navPanelOpen.value=false}
function closeMobileNav(returnFocus=false) { if(!navPanelOpen.value)return;navPanelOpen.value=false;if(returnFocus)void nextTick(()=>mobileNavMore.value?.focus()) }
function sidebarKeydown(event:KeyboardEvent) {
  if(!navPanelOpen.value)return
  if(event.key==='Escape'){event.preventDefault();closeMobileNav(true);return}
  if(event.key!=='Tab')return
  const controls=Array.from(sidebarElement.value?.querySelectorAll<HTMLElement>('button:not(:disabled),a[href]')||[]).filter(element=>element.getClientRects().length>0&&element.tabIndex>=0)
  const first=controls[0],last=controls.at(-1)
  if(event.shiftKey&&document.activeElement===first){event.preventDefault();last?.focus()}
  else if(!event.shiftKey&&document.activeElement===last){event.preventDefault();first?.focus()}
}
function onRouteChange(){const route=readRoute();healthReturn.value=route.page==='health'?(safeReturnHash(new URLSearchParams(location.hash.split('?')[1]||'').get('return')||'')||''):'';editorKind.value=route.editorKind||'capture';editorCaptureId.value=route.captureId||'';if(route.page==='editor')editorDate.value=route.date||day();const changed=route.page!==page.value;page.value=route.page;lifeDetailTab.value=route.detailTab;if(route.page==='finance'){financeTab.value=route.financeTab||'overview';financeManualDate.value=route.financeDate||'';financeManualRecord.value=route.financeRecordId||'';}if(route.page!=='memory')memorySeedId.value='';objectKind.value=route.objectKind;objectId.value=route.objectId||'';returnHash.value=route.returnHash||'';collectionEditId.value=route.editId||'';if(route.page==='object'){while(objectHistoryTargets.length&&objectHistoryTargets.at(-1)!==location.hash)objectHistoryTargets.pop()}else if(!route.editId){objectHistoryTargets.length=0;collectionEditOpenedHere=false}if(route.page!=='health'&&route.date&&route.date!==lifeDaySeed.value){lifeDaySeed.value=route.date;lifeDaySeedCounter.value++}if(route.page==='search'){searchQuery.value=route.query;searchTypes.value=route.searchTypes||[];searchFrom.value=route.searchFrom||'';searchTo.value=route.searchTo||''}if(route.page==='sources')sourceTab.value=route.sourceTab;if(changed){if(!returningToReading(route.page))window.requestAnimationFrame(()=>window.scrollTo(0,0));error.value='';if(route.page==='journal')journalMode.value='library'}if(assistantOpen.value)refreshAssistantContext()}
function openSearch(){navigateWorkspace('search')}
function onGlobalShortcut(event:KeyboardEvent){
  if((event.ctrlKey||event.metaKey)&&event.key.toLowerCase()==='k'&&!event.altKey){
    const target=event.target instanceof Element?event.target:null
    if(target?.closest('input,textarea,select,[contenteditable="true"],[role="textbox"]'))return
    event.preventDefault()
    openSearch()
  }
}
function openGlobalRecord(){try{persistWorkspaceRoute(window.sessionStorage,location.hash)}catch{/* Preserve the current page hash for its editor return link even if storage is blocked. */}openLifeEditor('capture',page.value==='life'||page.value==='day-detail'?lifeDaySeed.value||day():day())}
function onSearchQuery(value:string){searchQuery.value=value;const next=searchHash(value,searchTypes.value,searchFrom.value||undefined,searchTo.value||undefined);if(location.hash!==next)window.history.replaceState(null,'',next)}
function onSearchFilter(types:string[],from:string,to:string){const sameTypes=[...types].sort().join(',')===[...searchTypes.value].sort().join(',');if(sameTypes&&searchFrom.value===from&&searchTo.value===to)return;searchTypes.value=[...types];searchFrom.value=from;searchTo.value=to;const next=searchHash(searchQuery.value,searchTypes.value,from||undefined,to||undefined);if(location.hash!==next)window.history.replaceState(null,'',next)}
function onComposerSaved(value:{kind:'capture'|'event'|'task'|'collection'|'activity'|'finance';id:string;date:string;composed?:boolean}){composerOpen.value=false;void refresh();if(value.composed&&validRouteDate(value.date)){openLifeDetail(value.date,lifeFinanceBatch.value);return}if(value.kind==='task'||value.kind==='collection'){openObject(value.kind,value.id);return}if(value.kind==='event'){openObject('event',value.id);return}if((value.kind==='activity'||value.kind==='finance')&&validRouteDate(value.date)){lifeDaySeed.value=value.date;lifeDaySeedCounter.value++;lifeDetailTab.value='activity';go('day-detail');return}if(validRouteDate(value.date))openTimelineDay(value.date)}
async function onComposerQueued(value:{date:string;id:string;saved:boolean}){
  composerOpen.value=false
  pending.value=await pendingAll()
  notify(value.saved?'已保存到数据库':'已保存在本机，服务恢复后自动同步。')
}
function onComposerExistingEvent(value:{id:string;date:string}){composerOpen.value=false;openObject('event',value.id);notify('已打开这份记录对应的事项。')}
function onComposerJournal(selected:string){composerOpen.value=false;openLifeJournal(selected)}
async function retryPending(item:Pending){await pendingPut({...item,error:undefined});await flush()}
function openSearchProject(id:string){openObject('project',id)}
function openSearchTask(id:string){openObject('task',id)}
function openSourcesTab(tab:'obsidian'|'steam'){sourceTab.value=tab;location.hash='#sources?tab='+tab}
function upsertStateItem(kind:'capture'|'project'|'task',item:Item){
  const list=kind==='project'?state.value.projects:kind==='task'?state.value.tasks:state.value.captures
  const idx=list.findIndex(entry=>entry.id===item.id)
  if(idx>=0)list[idx]=item
  else list.unshift(item)
}
function openEditor(kind:'capture'|'project'|'task',item?:Item) {
  conflict.value=null
  edit.value={
    kind,item,title:item?.title||'',body:item?.content||item?.description||item?.notes||'',
    status:item?.status||(kind==='project'?'active':'todo'),project_id:item?.project_id||'',
    planned_date:item?.planned_date||'',
    start_date:item?(item.start_date||''):(kind==='project'?day():''),
    end_date:item?.end_date||'',
    occurred_on:item?.occurred_on||'',date_basis:item?.date_basis||'',source_label:item?.source_label||''
  }
}
function onEditStatusChange(){
  if(edit.value?.kind==='project'&&edit.value.status==='completed'&&!edit.value.end_date){
    edit.value.end_date=day()
  }
}
async function saveEditor() {
  if(!edit.value||busy.value) return
  busy.value=true; error.value=''; const e=edit.value
  const occurrenceChanged=e.kind==='capture'&&e.occurred_on!==(e.item?.occurred_on||'')
  const body=e.kind==='capture'?{content:e.body,occurred_on:e.occurred_on||null,date_basis:e.occurred_on?(occurrenceChanged?'user_supplied':e.date_basis||'user_supplied'):null,source_label:e.source_label.trim()||null}:e.kind==='project'?{title:e.title,description:e.body,status:e.status,start_date:e.start_date||null,end_date:e.end_date||null}:{title:e.title,notes:e.body,status:e.status,project_id:e.project_id||null,planned_date:e.planned_date||null}
  const base=e.kind==='capture'?'/captures':e.kind==='project'?'/projects':'/tasks'
  try {
    const res=await mutate(base+(e.item?'/'+e.item.id:''),e.item?'PATCH':'POST',body,e.item?.revision)
    upsertStateItem(e.kind,res.item)
    if(res.committed_change_cursor>state.value.cursor)state.value.cursor=res.committed_change_cursor
    conflict.value=null
    edit.value=null
    notify(e.item?'修改已保存':(e.kind==='project'?'项目已创建':e.kind==='task'?'任务已创建':'记录已保存'))
    void refresh(true)
  }
  catch(err) {if(err instanceof ApiError&&err.status===412) conflict.value=err.details.current||null;report(err)}
  finally {busy.value=false}
}
async function completeProject(p:Item){
  if(busy.value)return
  busy.value=true;error.value=''
  const body={title:p.title||'',description:p.description||'',status:'completed',start_date:p.start_date||null,end_date:p.end_date||day()}
  try{
    const res=await mutate('/projects/'+p.id,'PATCH',body,p.revision)
    upsertStateItem('project',res.item)
    if(res.committed_change_cursor>state.value.cursor)state.value.cursor=res.committed_change_cursor
    notify('项目已标记为已结束')
    void refresh(true)
  }catch(err){report(err)}
  finally{busy.value=false}
}
async function changeCapture(item:Item,action:'delete'|'restore') {
  if(busy.value) return
  if(action==='delete'&&!window.confirm('移到回收站？之后可以恢复这条随手记。')) return
  busy.value=true
  try {await mutate(`/captures/${item.id}/${action}`,'POST',{},item.revision);await refresh();notify(action==='delete'?'已移入回收站':'已恢复记录')}
  catch(e){report(e)} finally{busy.value=false}
}
async function addTask() {
  if(!taskTitle.value.trim()||busy.value) return
  busy.value=true;error.value=''
  try{await mutate('/tasks','POST',{title:taskTitle.value,notes:'',project_id:taskProject.value||null,status:'todo',planned_date:taskDate.value||null});taskTitle.value='';taskScope.value='open';await refresh();notify('任务已添加')}
  catch(e){report(e)}finally{busy.value=false}
}
async function toggleTask(item:Item) {
  await setTaskStatus(item,item.status==='done'?'todo':'done')
}
async function setTaskStatus(item:Item,status:string) {
  if(item.status===status)return
  if(busy.value)return;busy.value=true
  try{await mutate('/tasks/'+item.id,'PATCH',{title:item.title,notes:item.notes,status,project_id:item.project_id,planned_date:item.planned_date},item.revision);await refresh();notify('任务已更新为'+statusLabel(status))}
  catch(e){report(e);await refresh(true)}finally{busy.value=false}
}
let journalRequest=0
async function loadJournal() {
  const n=++journalRequest, selected=date.value; if(narrativeSuggestion.value?.date!==selected)narrativeSuggestion.value=null; if(narrativeReviewNotice.value?.date!==selected){narrativeReviewRequest++;narrativeReviewNotice.value=null} journalReady.value=false; journalConflict.value=null; journalDraftPresent.value=false
  try {
    const result=await request<{item:Item|null}>('/journals/'+selected)
    if(n!==journalRequest)return
    const draft=localStorage.getItem('djlife-journal:'+selected)
    const saved=draft?JSON.parse(draft):null
    journalBody.value=saved?.body??result.item?.body??''; journalRev.value=saved?.revision??result.item?.revision??0
    journalDirty.value=!!saved; journalDraftPresent.value=!!saved
    if(saved&&(result.item?.revision||0)!==saved.revision) journalConflict.value=result.item
    journalReady.value=true
  }catch(e){if(n===journalRequest)report(e)}
}
const narrativeAlreadyIncluded=computed(()=>!!narrativeSuggestion.value?.body&&journalBody.value.includes(narrativeSuggestion.value.body))
function adoptNarrative(){
  const suggestion=narrativeSuggestion.value
  if(!suggestion||suggestion.date!==date.value||!journalReady.value||journalConflict.value||narrativeAlreadyIncluded.value)return
  const next=journalBody.value.trim()?journalBody.value.replace(/\s*$/,'')+'\n\n'+suggestion.body:suggestion.body
  if(next.length>50000){error.value='合并后超过人工日记的 50000 字符上限，请手动精简后再采用。';return}
  journalBody.value=next;editJournal()
}
function editJournal() {
  journalDirty.value=true
  try { localStorage.setItem('djlife-journal:'+date.value,JSON.stringify({body:journalBody.value,revision:journalRev.value})) }
  catch {error.value='本机草稿保存失败，请复制原文。'}
}
async function saveJournal() {
  if(busy.value||!journalReady.value)return;busy.value=true;error.value=''
  const selected=date.value, body=journalBody.value, rev=journalRev.value
  try {
    const result=await mutate('/journals/'+selected,'PUT',{body},rev)
    if(date.value===selected) {
      journalRev.value=result.item.revision;journalConflict.value=null
      if(journalBody.value===body) {journalDirty.value=false;journalDraftPresent.value=false;localStorage.removeItem('djlife-journal:'+selected)}
      else editJournal()
    }
    await refresh();notify('日记已保存到数据库')
  }catch(e){if(e instanceof ApiError&&e.status===412)journalConflict.value=e.details.current||null;report(e)}finally{busy.value=false}
}
function historyText(snapshot:Item){
  const s=snapshot as Item & {platform?:string;alias?:string;relationship?:string;active?:boolean}
  if(s.platform&&s.alias){const relations:Record<string,string>={self:'本人其他账号',father:'父亲',mother:'母亲',employer:'工资 / 勤工助学单位',other:'其他',unknown:'尚未确认'};return JSON.stringify({平台:s.platform==='wechat'?'微信':'支付宝',对方名称:s.alias,关系:relations[s.relationship||'']||s.relationship,状态:s.active?'已启用':'已停用',说明:s.notes},null,2)}
  return s.content??s.body??JSON.stringify({title:s.title,status:s.status,notes:s.notes,description:s.description},null,2)
}
async function showHistory(type:string,id:string) {
  try {history.value=(await request<{items:{revision:number;created_at:string;snapshot:Item}[]}>(`/history/${type}/${id}`)).items} catch(e){report(e)}
}
function captureExcerpt(content:string){
  const lines=content.replace(/来源汇总\s*SHA-256\s*[:：]\s*[a-f0-9]{64}/gi,'').split(/\r?\n/)
  const meaningful=lines.filter(line=>{
    const value=line.replace(/^\s*(?:#{1,6}\s*|[-*+]\s*)/,'').trim()
    return value&&!/^(?:保研日期记录\s*[:：]\s*\d{4}-\d{2}-\d{2}|日期取自汇总表中的事项日期或邮件头原始日期|申请材料日期只表示最早留痕|计划与回顾按原文标注|来源汇总已核验|来源\s*[:：]|SHA-256\s*[:：])/i.test(value)
  })
  const preview=(meaningful.length?meaningful:lines).join('\n').trim()
  return preview.length>440?preview.slice(0,440).trimEnd()+'…':preview
}
async function exportData() {
  try{const result=await request<unknown>('/export');download(`DJlife_OS-${day()}.json`,JSON.stringify(result,null,2));notify('数据已导出，包含回收站及修订历史')}catch(e){report(e)}
}
function openStartupDiagnostics(){
  // Same-origin navigation keeps the installed app's own local timing history.
  // No telemetry or user data is sent to a server.
  window.location.assign('/?startup_perf=1#data')
}
function journalMarkdown() {download(`日记-${date.value}.md`,`# ${date.value}\n\n${journalBody.value}\n`,'text/markdown')}
async function syncOnFocus(){
  // iOS standalone can emit several focus/online events while opening. Avoid duplicating /state.
  if(Date.now()-lastForegroundRefresh<20000&&online.value)return
  lastForegroundRefresh=Date.now()
  try{
    pending.value=await pendingAll()
    if(pending.value.length)await flush()
    else await refresh(true)
  }catch{if(!online.value)void refresh(true)}
}
onMounted(()=>{
  // The shell and home state must render without waiting for IndexedDB, queue sync or /health.
  void refresh(true)
  poll=setInterval(async()=>{
    if(document.hidden)return
    if(pending.value.length||!online.value){await flush();return}
    try{const result=await request<{items:unknown[]}>('/changes?after='+state.value.cursor);if(result.items.length)await refresh(true)}catch{online.value=false}
  },15000)
  window.addEventListener('online',syncOnFocus);window.addEventListener('focus',syncOnFocus)
  window.addEventListener('hashchange',onRouteChange)
  window.addEventListener('keydown',onGlobalShortcut)
  window.addEventListener('resize',syncMobileNavigation)
  // Queue synchronization is needed for offline records, but never a prerequisite for first paint.
  initialSyncTimer=window.setTimeout(()=>{
    void pendingAll().then(items=>{
      pending.value=items
      if(items.length)void flush()
    }).catch(()=>{/* A blocked IndexedDB must not prevent opening the app. */})
  },500)
})
onUnmounted(()=>{clearInterval(poll);if(initialSyncTimer!==null)clearTimeout(initialSyncTimer);clearTimeout(searchTimer);clearTimeout(noticeTimer);window.removeEventListener('online',syncOnFocus);window.removeEventListener('focus',syncOnFocus);window.removeEventListener('hashchange',onRouteChange);window.removeEventListener('keydown',onGlobalShortcut);window.removeEventListener('resize',syncMobileNavigation);activePageMotion?.cancel()})
</script>

<template>
<div class="app-shell" :class="{'nav-pinned':navigationPinned}">
  <button type="button" class="skip-link" @click="focusMainContent">跳转到主要内容</button>
  <Transition name="archive-mobile-scrim"><button v-if="navPanelOpen" type="button" class="mobile-nav-scrim" aria-label="关闭导航菜单" tabindex="-1" @click="closeMobileNav()"></button></Transition>
  <aside id="workspace-navigation-panel" ref="sidebarElement" :class="['sidebar',{'mobile-open':navPanelOpen}]" :role="navPanelOpen?'dialog':undefined" :aria-modal="navPanelOpen?true:undefined" aria-label="工作区导航" @keydown="sidebarKeydown">
    <div class="sidebar-head"><a class="brand" href="#" @click.prevent="navigateFromSidebar($event,'dashboard')"><span class="brand-mark" aria-hidden="true"><svg class="brand-emblem" viewBox="0 0 32 32" width="22" height="22" fill="none"><circle class="brand-emblem-orbit" cx="16" cy="16" r="11.5"/><path class="brand-emblem-horizon" d="M6.4 19.6c2.9-2.3 6.1-3.5 9.6-3.5s6.7 1.2 9.6 3.5"/><path class="brand-emblem-ground" d="M9.6 23.4c2-1.3 4.1-1.9 6.4-1.9s4.4.6 6.4 1.9"/><circle class="brand-emblem-sun" cx="16" cy="10.6" r="2.9"/></svg></span><span class="brand-word">LifeOS<small>你的生活，持续生长</small></span></a><button type="button" class="sidebar-pin" :aria-pressed="navigationPinned" :aria-label="navigationPinned?'收起桌面侧栏':'固定展开桌面侧栏'" :title="navigationPinned?'收起桌面侧栏':'固定展开桌面侧栏'" @click="toggleNavigationPinned"><Icon :name="navigationPinned?'sidebar-collapse':'sidebar-expand'" :size="17"/></button><button class="mobile-nav-close" type="button" aria-label="关闭导航菜单" @click="closeMobileNav(true)">关闭</button></div>
    <div class="sidebar-scroll">
      <div class="space-label">核心空间</div>
      <nav class="primary-nav" :class="{'has-primary-selection':currentCoreIndex>=0}" :style="{'--core-nav-y':(currentCoreIndex*46)+'px','--core-nav-x':`calc(${currentCoreIndex*20}% + ${currentCoreIndex*.4}px)`}" aria-label="核心生活工作区" @keydown="onPrimaryNavKeydown"><button v-for="item in primaryNav" :key="item.id" :class="['nav-link',{active:selectedNavWorkspace===item.id}]" :aria-label="item.label" :aria-current="selectedNavWorkspace===item.id?'page':undefined" :title="item.label" @click="navigateFromSidebar($event,item.id as WorkspaceId)"><Icon :name="item.icon" :size="24"/><span>{{item.label}}</span></button></nav>
      <div class="space-label secondary-space-label">生活领域</div>
      <nav class="secondary-nav domain-nav" aria-label="生活领域"><button v-for="item in domainNav" :key="item.id" :class="['nav-link',{active:selectedNavWorkspace===item.id}]" :aria-label="item.label" :aria-current="selectedNavWorkspace===item.id?'page':undefined" :title="item.label" @click="navigateFromSidebar($event,item.id as WorkspaceId)"><Icon :name="item.icon" :size="24"/><span>{{item.label}}</span></button></nav>
      <div class="space-label secondary-space-label">资料与管理</div>
      <nav class="secondary-nav manage-nav" aria-label="资料与管理"><button v-for="item in manageNav" :key="item.id" :class="['nav-link',{active:selectedNavWorkspace===item.id}]" :aria-label="item.label" :aria-current="selectedNavWorkspace===item.id?'page':undefined" :title="item.label" @click="navigateFromSidebar($event,item.id as WorkspaceId)"><Icon :name="item.icon" :size="24"/><span>{{item.label}}</span></button></nav>
    </div>
    <div class="sidebar-bottom"><div class="profile"><span class="avatar" aria-hidden="true"><Icon name="user" :size="17"/></span><div>我的个人空间<small>{{cloudDeployment?'云端版本':'本机版本'}} · {{appPackage.version}}</small></div><span :class="['status-dot',{offline:!online}]" :title="online?'服务已连接':'服务未连接'"></span></div></div>
    <button ref="mobileNavMore" type="button" class="mobile-nav-more" :aria-expanded="navPanelOpen" aria-label="打开全部工作区导航" aria-controls="workspace-navigation-panel" @click="navPanelOpen?closeMobileNav(true):openMobileNav()"><Icon name="menu" :size="19"/><span>全部导航</span></button>
  </aside>
  <div class="workspace">
    <header class="topbar"><nav class="breadcrumb" aria-label="当前页面位置"><span>我的空间</span><span aria-hidden="true">/</span><template v-if="coreSpaceLabel&&coreSpaceLabel!==labels[page]"><span class="breadcrumb-space">{{coreSpaceLabel}}</span><span aria-hidden="true">/</span></template><strong aria-current="page">{{labels[page]}}</strong></nav><div class="top-actions"><button class="topbar-action" aria-label="搜索生活记录，快捷键 Ctrl 或 Command 加 K" title="搜索生活记录（Ctrl/⌘ K）" @click="openSearch"><Icon name="search" :size="17"/><span>搜索</span></button><button ref="assistantAskTrigger" class="topbar-action" aria-label="打开个人 AI 助手" aria-controls="global-personal-assistant" :aria-expanded="assistantOpen" @click="openAssistant('ask')"><Icon name="leaf" :size="17"/><span>问生活</span></button><button ref="assistantSettingsTrigger" class="topbar-action" aria-label="打开系统设置" aria-controls="global-personal-assistant" :aria-expanded="assistantOpen&&assistantMode==='settings'" @click="openAssistant('settings')"><Icon name="settings" :size="17"/><span>设置</span></button><button class="topbar-action primary" aria-label="新增记录" @click="openGlobalRecord"><Icon name="plus" :size="17"/><span>记录</span></button><span :class="['connection',{offline:!online}]"><i></i>{{online?(cloudDeployment?'云端已连接':'本机已连接'):(cloudDeployment?'等待云端服务':'等待本机服务')}}</span><button class="icon-button" aria-label="刷新" @click="flush"><Icon name="refresh" :size="17"/></button></div></header>
    <main id="app-main-content" tabindex="-1" :class="{'full-day-main':page==='day-detail'||page==='object'||page==='editor','editor-page':page==='editor','statistics-page':page==='analytics','health-page-canvas':page==='health'}">
      <div v-if="error" role="alert" class="error-banner"><span>{{error}}</span><button class="icon-button" aria-label="关闭提示" @click="error=''">×</button></div>
      <section v-if="pending.length" class="pending-panel"><div class="section-heading"><h2>本机待同步 <span>{{pending.length}}</span></h2><button class="text-button" :disabled="syncing" @click="flush">{{syncing?'同步中…':'重试同步'}}</button></div><article v-for="p in pending" :key="p.id"><p class="preserve">{{p.content}}</p><small v-if="p.occurred_on">归属 {{p.occurred_on}} · 手动指定<span v-if="p.source_label"> · {{p.source_label}}</span></small><button v-if="p.error" class="text-button" :disabled="syncing" @click="retryPending(p)">重试这条记录</button><small>{{p.error||'已写入浏览器队列，尚未确认保存到数据库。'}}</small></article><button class="text-button" @click="download('待同步随手记.json',JSON.stringify(pending,null,2))">导出待同步原文</button></section>
      <section v-if="!['dashboard','health','life','day-detail','timeline','analytics','world','finance','search','sources','object','editor','collections','steam','memory'].includes(page)" class="page-heading"><div><div class="eyebrow">LIFEOS</div><h1>{{labels[page]}}</h1></div><button v-if="page==='projects'" class="primary" @click="openEditor('project')"><Icon name="plus" :size="17"/>新建项目</button></section>

      <template v-if="page==='captures'">
        <div class="capture-index">
          <div class="main-column">
            <div class="capture-entry-actions">
              <button type="button" class="primary" @click="openLifeEditor('capture')"><Icon name="edit" :size="17"/>写记录</button>
              <details class="capture-import-panel">
                <summary>导入 MD / TXT</summary>
                <section class="capture-card"><div class="card-heading"><h2><Icon name="book" :size="18"/>导入或粘贴原始文字</h2></div><form @submit.prevent="saveCapture"><textarea v-model="capture" aria-label="随手记内容" placeholder="一个想法、刚发生的事，或者今天的心情……" maxlength="20000" @keydown.ctrl.enter.prevent="saveCapture"/><div class="capture-details"><label>归属日期（可选）<input v-model="captureOccurredOn" type="date" aria-label="随手记归属日期"/></label><label>原始资料名称（可选）<input v-model="captureSourceLabel" maxlength="255" placeholder="例如：日记-2026-09-24.md；自己写的可留空" aria-label="随手记来源标记"/></label><label class="file-input">载入一份 MD / TXT<input type="file" accept=".md,.txt,text/markdown,text/plain" @change="loadCaptureFile"/></label></div><p v-if="captureFileName" class="capture-hint">已载入 {{captureFileName}}，核对正文后保存。</p><div class="composer-footer"><span><span class="key-hint">Ctrl ↵</span> 保存 <span class="draft-note">{{capture?'· 草稿保留在此浏览器':''}}</span></span><button class="primary" :disabled="!capture.trim()||busy">{{busy?'保存中…':'留下这一刻'}}<Icon name="arrow" :size="17"/></button></div></form></section>
              </details>
            </div>

            <section class="records-section"><div class="section-heading"><h2>{{trash?'回收站':'全部记录'}} <span>{{state.capture_count}}</span></h2><div class="record-filters"><label class="search-box"><Icon name="search" :size="16"/><input v-model="q" placeholder="搜索原文" aria-label="搜索原文"/></label><button :class="['text-button',{selected:trash}]" @click="trash=!trash">{{trash?'返回记录':'回收站'}}</button></div></div><div v-if="loading" class="empty">正在读取你的记录…</div><div v-else-if="!state.captures.length&&(!trash||!trashedJournals.length)" class="empty panel"><Icon name="inbox" :size="29"/><h3>{{q?'暂时没有匹配的记录':trash?'回收站是空的':'你的第一段记录，从这里开始'}}</h3><p>{{q?'换一个关键词试试。':'在上方随手写下一句，之后随时回来看看。'}}</p></div><p v-if="trash&&journalTrashError" role="alert">日记回收站读取失败：{{journalTrashError}}</p><article v-for="item in trash?trashedJournals:[]" :key="'journal:'+item.id" class="record-card"><MarkdownReader class="record-reader" :source="captureExcerpt(item.body||'')" empty="没有记录内容。" :hide-technical-metadata="true" :show-source="false"/><div class="record-meta"><span>归属 {{item.journal_date}}</span><span>日记</span></div><footer><span class="saved-label">已移入回收站</span><button type="button" class="text-button" :disabled="busy" @click="restoreJournal(item)">恢复日记</button></footer><div v-if="journalRestoreConflict===item.id"><p>原日期已有日记，请选择空日期恢复。</p><HealthDayPicker :date="journalRestoreDate" label="选择恢复日期" :show-legend="false" @select="journalRestoreDate=$event"/><button type="button" class="secondary" :disabled="busy||!journalRestoreDate" @click="restoreJournal(item)">恢复到 {{journalRestoreDate}}</button></div></article><article v-for="item in state.captures" :key="item.id" class="record-card"><MarkdownReader class="record-reader" :source="captureExcerpt(item.content||'')" empty="没有记录内容。" :hide-technical-metadata="true" :show-source="false"/><div class="record-meta"><span><i class="record-dot"></i>{{item.occurred_on?`归属 ${item.occurred_on}`:time(item.created_at)}}</span><span>随手记</span></div><p v-if="item.source_label" class="record-source">资料：{{item.source_label}}</p><footer><span class="saved-label"><Icon name="check" :size="13"/>{{item.deleted_at?'已移入回收站':'已保存到数据库'}}</span><div class="record-actions"><button class="text-button" @click="openLifeSource(item.id)">阅读全文与来源</button><button class="icon-button" title="修订历史" aria-label="修订历史" @click="showHistory('capture',item.id)"><Icon name="clock" :size="16"/></button><button v-if="!trash" class="icon-button" title="编辑记录" aria-label="编辑记录" @click="openEditor('capture',item)"><Icon name="edit" :size="16"/></button><button class="icon-button" :title="trash?'恢复记录':'移到回收站'" :aria-label="trash?'恢复记录':'移到回收站'" @click="changeCapture(item,trash?'restore':'delete')"><Icon :name="trash?'refresh':'trash'" :size="16"/></button></div></footer></article><div v-if="state.capture_count>50" class="pagination"><button :disabled="offset===0" @click="offset=Math.max(0,offset-50);refresh()">上一页</button><span>{{offset+1}}–{{Math.min(offset+50,state.capture_count)}} / {{state.capture_count}}</span><button :disabled="offset+50>=state.capture_count" @click="offset+=50;refresh()">下一页</button></div></section>
          </div>
        </div>
      </template>

      <template v-if="page==='projects'">
        <section class="work-index" aria-labelledby="work-projects-title">
          <div class="work-index-heading">
            <div><p class="eyebrow">THE THINGS IN PROGRESS</p><h2 id="work-projects-title">正在投入</h2><p>每个项目都是一段持续的生活。选中项目，可以直接查看它的下一步任务。</p></div>
            <div class="work-quick-stats" aria-label="真实项目与任务数量">
              <span><strong>{{activeProjects.length}}</strong> 个进行中项目</span>
              <span><strong>{{workOpenCount}}</strong> 项待推进</span>
            </div>
          </div>
          <div v-if="workProjects.length" class="work-project-toolbar">
            <div class="work-task-scope work-project-filters" role="group" aria-label="项目状态筛选">
              <button type="button" :class="{active:projectStatusFilter==='active'}" :aria-pressed="projectStatusFilter==='active'" @click="projectStatusFilter='active'">进行中<small>{{workProjects.length - completedProjectsCount}}</small></button>
              <button type="button" :class="{active:projectStatusFilter==='completed'}" :aria-pressed="projectStatusFilter==='completed'" @click="projectStatusFilter='completed'">已结束<small>{{completedProjectsCount}}</small></button>
              <button type="button" :class="{active:projectStatusFilter==='all'}" :aria-pressed="projectStatusFilter==='all'" @click="projectStatusFilter='all'">全部<small>{{workProjects.length}}</small></button>
            </div>
          </div>
          <div v-if="workProjects.length" class="project-grid work-project-grid">
            <article v-for="p in visibleWorkProjects" :key="p.id" :class="['panel','project-card','work-project-card',{chosen:projectFilter===p.id}]">
              <header class="work-project-top">
                <span class="project-icon"><Icon name="folder" :size="19"/></span>
                <span :class="['pill',p.status]">{{statusLabel(p.status)}}</span>
                <button class="icon-button" type="button" :aria-label="'编辑项目：'+p.title" @click="openEditor('project',p)"><Icon name="edit" :size="16"/></button>
              </header>
              <button class="project-title work-project-title" type="button" @click="openObject('project',p.id)"><h3>{{p.title||'未命名项目'}}</h3></button>
              <div v-if="projectSpanText(p)" class="work-project-span"><Icon name="calendar" :size="13"/><span>{{projectSpanText(p)}}</span></div>
              <p>{{p.description||'为在意的事留下一个持续推进的空间。'}}</p>
              <div v-if="projectTaskProgress(p.id).total" class="work-project-progress">
                <div><span>关联任务完成情况</span><span>{{projectTaskProgress(p.id).done}} / {{projectTaskProgress(p.id).total}}</span></div>
                <span class="work-progress-track" role="progressbar" :aria-label="(p.title||'项目')+'关联任务完成比例'" :aria-valuenow="projectTaskProgress(p.id).percent" aria-valuemin="0" aria-valuemax="100"><span :style="{width:projectTaskProgress(p.id).percent+'%'}"></span></span>
              </div>
              <small v-else class="work-unplanned">尚未安排具体任务</small>
              <footer class="work-project-actions">
                <button type="button" class="work-project-filter" :aria-pressed="projectFilter===p.id" @click="focusProjectTasks(p.id)">{{projectFilter===p.id?'查看全部任务':'查看相关任务'}} <Icon name="arrow" :size="14"/></button>
                <div class="work-project-footer-right">
                  <button v-if="p.status==='active'||p.status==='paused'" type="button" class="work-project-complete" :disabled="busy" @click="completeProject(p)">标记已结束</button>
                  <button type="button" class="work-project-open" @click="openObject('project',p.id)">项目详情 <Icon name="chevron" :size="14"/></button>
                </div>
              </footer>
            </article>
            <div v-if="!visibleWorkProjects.length" class="panel work-project-filter-empty">
              <p>{{projectStatusFilter==='completed'?'还没有已结束或已归档的项目。':'当前没有进行中的项目。'}}</p>
              <button v-if="projectStatusFilter==='active'&&completedProjectsCount" type="button" class="text-button" @click="projectStatusFilter='completed'">查看已结束项目（{{completedProjectsCount}}）</button>
            </div>
            <button class="new-project-card work-new-project" type="button" @click="openEditor('project')"><span class="work-new-project-icon"><Icon name="plus" :size="19"/></span><strong>开启一个新项目</strong><small>给想做的事一个起点</small></button>
          </div>
          <div v-else class="work-no-projects">
            <Icon name="folder" :size="22"/><div><strong>还没有自己的项目</strong><p>从一件想长期完成的事开始。</p></div>
            <button class="secondary" type="button" @click="openEditor('project')">创建项目 <Icon name="arrow" :size="15"/></button>
          </div>
        </section>
        <section class="panel tasks-panel work-tasks-panel" aria-labelledby="work-tasks-heading">
          <div class="work-task-heading">
            <div><p class="eyebrow">NEXT ACTIONS</p><h2 id="work-tasks-heading">下一步任务 <span>{{visibleTasks.length}}</span></h2><p>{{projectFilter==='all'?'所有项目与独立任务':(workProjects.find(p=>p.id===projectFilter)?.title||'当前项目')}} · {{taskScope==='open'?'未完成':taskScope==='done'?'已完成':'全部状态'}}</p></div>
            <div class="work-task-controls">
              <div class="view-switch" role="group" aria-label="任务展示方式"><button type="button" :class="{selected:taskView==='list'}" :aria-pressed="taskView==='list'" @click="taskView='list'">列表</button><button type="button" :class="{selected:taskView==='board'}" :aria-pressed="taskView==='board'" @click="taskView='board'">看板</button></div>
              <select v-model="projectFilter" aria-label="筛选所属项目"><option value="all">全部项目</option><option v-for="p in workProjects" :key="p.id" :value="p.id">{{p.title||'未命名项目'}}</option></select>
            </div>
          </div>
          <div class="work-task-scope" role="group" aria-label="任务完成状态">
            <button v-for="scope in taskScopes" :key="scope.id" type="button" :class="{active:taskScope===scope.id}" :aria-pressed="taskScope===scope.id" @click="taskScope=scope.id">{{scope.label}}<small v-if="scope.id==='open'">{{workOpenCount}}</small><small v-if="scope.id==='done'">{{workDoneCount}}</small></button>
          </div>
          <form class="task-create-form work-task-create" @submit.prevent="addTask">
            <input v-model="taskTitle" aria-label="新任务标题" placeholder="下一件要做的小事…" maxlength="200" required/>
            <select v-model="taskProject" aria-label="任务所属项目"><option value="">独立任务</option><option v-for="p in workProjects" :key="p.id" :value="p.id">{{p.title||'未命名项目'}}</option></select>
            <input v-model="taskDate" type="date" aria-label="任务计划日期"/>
            <button class="primary" :disabled="busy||!taskTitle.trim()"><Icon name="plus" :size="16"/>添加任务</button>
          </form>
          <TaskBoard v-if="taskView==='board'" :tasks="visibleTasks" :projects="workProjects" :busy="busy" :scope="taskScope" @open="openLifeTask" @edit="openEditor('task',$event)" @status="setTaskStatus"/>
          <template v-else>
            <div v-if="!visibleTasks.length" class="work-task-empty">
              <Icon name="check" :size="21"/><strong>{{taskScope==='done'?'目前没有已完成的任务':projectFilter!=='all'?'这个项目下暂时没有符合条件的任务':'暂时没有待推进的任务'}}</strong>
              <p>可以更换上方筛选条件，或直接添加下一步。</p>
            </div>
            <div v-for="task in visibleTasks" :key="task.id" class="task-row work-task-row">
              <button type="button" :class="['task-check',{checked:task.status==='done'}]" :disabled="busy" :aria-label="(task.status==='done'?'重新打开：':'完成：')+task.title" @click="toggleTask(task)"><Icon v-if="task.status==='done'" name="check" :size="13"/></button>
              <button type="button" class="task-content" @click="openObject('task',task.id)"><strong :class="{struck:task.status==='done'}">{{task.title||'未命名任务'}}</strong><small>{{projectName(task.project_id)}} · {{task.planned_date||'未设日期'}}</small></button>
              <span :class="['pill',task.status]">{{statusLabel(task.status)}}</span>
              <button class="icon-button" type="button" :aria-label="'任务历史：'+task.title" @click="showHistory('task',task.id)"><Icon name="clock" :size="16"/></button>
            </div>
          </template>
        </section>
      </template>

      <template v-if="page==='journal'">
        <template v-if="journalMode==='library'">
          <button v-if="sourceReturnHash" class="text-button journal-back-origin" @click="returnFromSource">← 返回之前的页面</button>
          <section v-if="!sourceToOpen" class="journal-manual-strip" aria-label="我的写作">
            <header class="journal-manual-header">
              <div class="journal-writing-heading">
                <h2>我的写作</h2>
                <p class="journal-writing-sub">人写下的长文、日记与轻记录，独立于设备与账单采集数据</p>
              </div>
              <div class="journal-writing-controls">
                <div class="view-switch journal-writing-filter" role="group" aria-label="筛选我的写作">
                  <button type="button" :class="{active:writingFilter==='all'}" :aria-pressed="writingFilter==='all'" @click="writingFilter='all'">全部写作<small>{{myWritingItems.length}}</small></button>
                  <button type="button" :class="{active:writingFilter==='longform'}" :aria-pressed="writingFilter==='longform'" @click="writingFilter='longform'">仅长文与日记<small>{{myWritingLongformCount}}</small></button>
                  <button type="button" :class="{active:writingFilter==='moment'}" :aria-pressed="writingFilter==='moment'" @click="writingFilter='moment'">轻记录流<small>{{myWritingMomentCount}}</small></button>
                </div>
                <button type="button" class="primary journal-write-btn" @click="openLifeEditor('capture',day())"><Icon name="edit" :size="15"/>写一条</button>
              </div>
            </header>
            <div v-if="filteredMyWriting.length" class="journal-manual-list">
              <button v-for="item in filteredMyWriting" :key="item.key" type="button" :class="['journal-manual-item',item.isLongform?'is-longform':'is-moment']" @click="openMyWritingItem(item)">
                <div class="journal-item-top">
                  <strong>{{item.date||'未设日期'}}</strong>
                  <span :class="['writing-form-badge',item.isLongform?'is-longform':'is-moment']">{{item.isLongform?'长文':'轻记录'}}</span>
                </div>
                <span class="journal-item-title">{{item.title}}</span>
                <span v-if="item.preview" class="journal-item-preview">{{item.preview}}</span>
                <small v-if="item.meta">{{item.meta}}</small>
              </button>
            </div>
            <p v-else class="journal-writing-empty">{{writingFilter==='all'?'还没有自己写下的文字，点击右上角「写一条」开始记录。':writingFilter==='longform'?'当前还没有长文或日记记录。':'当前还没有短句轻记录。'}}</p>
          </section>
          <DiaryLibrary :cursor="state.cursor" :initial-id="sourceToOpen" :day-date="diaryDayDate" :finance-batch="diaryFinanceBatch" :day-seed="diaryDaySeed" @write="openManualJournal" @collect="collectSource" @history="showHistory('source',$event)" @finance-source="openFinanceSource" @exit-source="sourceToOpen=''"/>
        </template><template v-else><button class="text-button back-library" @click="journalMode='library';sourceToOpen='';narrativeSuggestion=null;narrativeReviewNotice=null;narrativeReviewRequest++">← 返回日记库与每日素材</button><section class="panel journal-editor"><h2>旧版草稿与叙事审阅</h2><div class="section-heading"><input v-model="date" type="date" aria-label="日记日期" :disabled="busy" @change="loadJournal"/><span class="saved-label">{{journalDirty?'本机草稿 · 尚未保存到数据库':journalRev?'已保存 · v'+journalRev:'尚未创建'}}</span></div><p v-if="journalDraftPresent" class="inline-note">已恢复此浏览器的未提交草稿。</p><div v-if="journalConflict" class="conflict-panel"><h3>这一天的日记有了新版本</h3><p>下面是数据库中的内容；编辑区仍保留你的草稿。请比较并合并后，再选择以当前版本保存。</p><pre>{{journalConflict.body}}</pre><button class="secondary" @click="journalRev=journalConflict.revision;journalConflict=null;editJournal()">已比较，使用当前版本作为基线</button></div><p v-if="narrativeReviewNotice&&narrativeReviewNotice.date===date" class="inline-note" role="status">{{narrativeReviewNotice.message}}</p><div v-if="narrativeSuggestion&&narrativeSuggestion.date===date&&journalReady" class="conflict-panel" role="region" aria-label="日记草稿审阅"><h3>审阅已保存的日记草稿 · 第 {{narrativeSuggestion.revision}} 版</h3><p>下方是草稿与当前人工日记编辑内容。草稿不会自动进入正文；请核对事实和措辞后，明确采用并继续编辑。只有点击“保存日记”才会保存人工日记；不会写入 Obsidian 原文。</p><div class="narrative-review-compare"><div><strong>待审阅草稿</strong><pre>{{narrativeSuggestion.body}}</pre></div><div><strong>当前人工日记编辑内容{{journalDirty?'（含本机未保存修改）':''}}</strong><pre>{{journalBody||'（当前为空）'}}</pre></div></div><p v-if="narrativeAlreadyIncluded" role="status">当前编辑内容已包含这版草稿，无需重复加入。</p><p v-if="journalConflict">请先比较并处理上方的日记版本冲突，再采用草稿。</p><button class="secondary" :disabled="!journalReady||!!journalConflict||narrativeAlreadyIncluded" @click="adoptNarrative">{{journalBody.trim()?'追加到编辑区':'填入空白编辑区'}}</button><button class="text-button" @click="narrativeSuggestion=null">关闭草稿审阅</button></div><textarea v-model="journalBody" aria-label="日记正文" :disabled="!journalReady" placeholder="今天发生了什么？&#10;&#10;可以从一件小事写起。支持保存 Markdown 原文。" maxlength="50000" @input="editJournal"/><footer><span>{{journalBody.length}} 字符 · 人工正文</span><div><button class="text-button" @click="journalMarkdown"><Icon name="download" :size="16"/>导出 Markdown</button><button class="primary" :disabled="busy||!journalReady||!!journalConflict" @click="saveJournal">{{busy?'保存中…':'保存日记'}}</button></div></footer></section><button v-if="state.journals.find(j=>j.journal_date===date)" type="button" class="text-button" @click="showHistory('journal',state.journals.find(j=>j.journal_date===date)!.id)">查看这一天的修订历史</button></template></template>


      <template v-if="page==='data'"><BackupPanel/><div class="data-grid"><section class="panel"><Icon name="database" :size="27"/><h2>{{cloudDeployment?'数据保存在你的云端空间':'数据保存在本机'}}</h2><p>{{cloudDeployment?'正式记录由云端 PostgreSQL 保存，尚未提交的文字仍保留在当前浏览器。请定期确认独立备份。':'正式记录由本机 PostgreSQL 保存，待同步文字保存在当前浏览器。浏览器队列不是长期备份。'}}</p><dl><dt>数据库连接</dt><dd>{{online?'已连接':'未连接'}}</dd><dt>已提交变更</dt><dd>{{state.cursor}}</dd><dt>本机待同步</dt><dd>{{pending.length}} 条</dd><dt>AI 分析</dt><dd>按需生成与保存；是否可调用以页面实时状态为准</dd></dl><button class="primary" @click="exportData"><Icon name="download" :size="17"/>导出全部 JSON</button></section><section class="panel"><Icon name="leaf" :size="27"/><h2>回看生活与个人认识</h2><p>日记、事件、账单线索和设备资料可以按日期回看。AI 的自动理解与长期认识功能取决于当前部署配置与授权，可在「我的认识」查看实际结果。</p><p>{{cloudDeployment?'目前通过私人云端提供多设备访问。':'目前在本机运行。'}}数据导出、数据库备份和原始附件各有独立的保存范围，可以在上方检查。</p><button class="secondary" @click="go('memory')">查看记忆系统进度</button><button type="button" class="secondary" @click="openStartupDiagnostics">查看启动速度诊断</button><button class="secondary" @click="go('captures');trash=true"><Icon name="trash" :size="16"/>查看回收站</button></section></div></template>
      <GlobalSearchPage v-if="page==='search'" :initial-query="searchQuery" :initial-types="searchTypes" :initial-from="searchFrom" :initial-to="searchTo" @filter="onSearchFilter" @query="onSearchQuery" @open-day="openTimelineDay" @open-health-day="openHealthDay" @open-capture="openLifeCapture" @open-project="openSearchProject" @open-task="openSearchTask" @open-event="openLifeEvent" @open-collection="openLifeCollection" @open-source="openSource" @open-finance="openFinanceSource" @open-manual-finance="openLinkedFinance" @open-memory="openReviewMemory"/>
      <section v-if="page==='sources'" class="sources-page">
        <div class="page-heading"><div><div class="eyebrow">LIFEOS / SOURCES</div><h1>数据来源</h1><p>查看已接入的日记原文和本机 Steam 资料。</p></div></div>
        <div class="sources-tabs" role="tablist" aria-label="数据来源"><button :class="{active:sourceTab==='obsidian'}" role="tab" :aria-selected="sourceTab==='obsidian'" @click="openSourcesTab('obsidian')">Obsidian 日记原文</button><button :class="{active:sourceTab==='steam'}" role="tab" :aria-selected="sourceTab==='steam'" @click="openSourcesTab('steam')">Steam</button></div>
        <DiaryLibrary v-if="sourceTab==='obsidian'" :cursor="state.cursor" :initial-id="sourceToOpen" :day-date="diaryDayDate" :finance-batch="diaryFinanceBatch" :day-seed="diaryDaySeed" @write="openManualJournal" @collect="collectSource" @history="showHistory('source',$event)" @finance-source="openFinanceSource" @exit-source="sourceToOpen=''"/><SteamPage v-else/>
      </section><LifeEditor v-if="page==='editor'" :key="editorKind+':'+editorDate+':'+editorCaptureId" :kind="editorKind" :date="editorDate||day()" :capture-id="editorCaptureId||undefined" @close="closeLifeEditor" @saved="onLifeEditorSaved" @changed="refresh()" @advanced="openComposer('capture',editorDate||day())" @day="openLifeDetail($event,'')"/><WorldWorkspace v-if="page==='world'" :projects="state.projects" :tasks="state.tasks" @navigate="go" @project="openLifeProject" @task="openLifeTask"/><DashboardPage v-if="page==='dashboard'" :cursor="state.cursor" :state="state" :ready="!loading" @event="openLifeEvent" @day="openTimelineDay" @task="openLifeTask" @project="openLifeProject" @compose="openLifeEditor('capture',$event)" @navigate="go"/><HealthPage v-if="page==='health'" :return-to="healthReturn" @back="backFromHealth" @open-knowledge="openHealthKnowledge"/><DayExplorerWorkspace :ready="!loading" v-if="page==='life'||page==='timeline'" :cursor="state.cursor" :seed-date="lifeDaySeed" :seed-counter="lifeDaySeedCounter" :initial-mode="page==='timeline'?'month':'day'" @detail="openLifeDetail" @read="openExplorerEvidence" @focus-change="lifeDaySeed=$event" @compose-record="openLifeEditor('capture',$event)" @compose-event="openComposer('event',$event)" @health="openHealthDay" @finance="openFinanceDate"/><LifeTimePage v-if="page==='day-detail'" :detail-view="page==='day-detail'" :initial-detail-tab="lifeDetailTab" @detail-tab-change="onLifeDetailTabChange" @detail="openLifeDetail" @overview="openLifeOverview" :cursor="state.cursor" :seed-date="lifeDaySeed" :seed-counter="lifeDaySeedCounter" :seed-finance-batch="lifeFinanceBatch" initial-mode="day" @source="openSource" @journal="openLifeJournal" @review-narrative="openNarrativeReview" @capture="openLifeCapture" @inspect-source="openLifeSource" @edit-capture="editLifeCapture" @health="openHealthDay" @changed="refresh()" @collection="openLifeCollection" @project="openLifeProject" @task="openLifeTask" @event="openLifeEvent" @compose-record="openLifeEditor('capture',$event)" @compose-event="openComposer('event',$event)" @linked-finance="openLinkedFinance" @finance="openFinanceSource" @module="go" @date-change="onLifeDateChange"/><ObjectWorkspacePage v-if="page==='object'&&objectKind&&objectKind!=='event'&&objectId" :kind="objectKind" :id="objectId" :cursor="state.cursor" @back="backFromObject" @open-object="openObject" @open-event="openLifeEvent" @open-finance="openLinkedFinance" @edit="editObject" @changed="refresh()"/><EventWorkspacePage v-if="page==='object'&&objectKind==='event'&&objectId" :id="objectId" :cursor="state.cursor" @back="backFromObject" @open-object="openObject" @source="openLifeSource" @day="openTimelineDay" @open-finance="openLinkedFinance" @changed="refresh()"/><FinancePage v-if="page==='finance'" :cursor="state.cursor" :initial-tab="financeTab" :seed-manual-date="financeManualDate" :seed-manual-record-id="financeManualRecord" :return-to="returnHash" @manual-date-change="onManualFinanceDateChange" @open-event="openLifeEvent" @open-finance="openLinkedFinance" @back="backFromFinance" :seed-group="financeGroupSeed" :seed-batch="diaryFinanceBatch" :seed-counter="financeSeedCounter" @tab-change="onFinanceTabChange" @changed="refresh()" @history="showHistory('finance_party',$event)" @day="openFinanceDay"/><ReviewInboxPage v-if="page==='review'" :cursor="state.cursor" :projects="state.projects" @changed="refresh()" @collections="go('collections')" @finance="openFinanceSource" @memory="openReviewMemory" @understanding="openUnderstanding"/><StatisticsWorkspace v-if="page==='analytics'" :cursor="state.cursor" @day="openFinanceDay" @detail="openLifeDetail" @read="openExplorerEvidence"/><CollectionsPage v-if="page==='collections'" :projects="state.projects" :cursor="state.cursor" :seed="collectionSeed" :seed-edit-id="collectionEditId" @edit-finished="finishCollectionEdit" @open-object="openObject" @changed="refresh();collectionSeed=null" @source="openSource" @history="showHistory('collection',$event)"/><SteamPage v-if="page==='steam'"/><MemoryPage v-if="page==='memory'" :automatic-enabled="assistantAutomaticEnabled" :settings-revision="assistantSettingsRevision" @open-assistant="openAssistant" :history-target="historyMemoryTarget" @history-closed="historyMemoryTarget=null" :seed-id="memorySeedId" :seed-counter="memorySeedCounter" @back-review="backFromReviewMemory" @open-evidence="openKnowledgeEvidence" @write-record="openLifeEditor('capture',day())" @review-suggestions="go('review')" @understanding="openUnderstanding"/><footer v-if="page!=='editor'" class="page-footer"><span>LifeOS</span> 留下真实的生活，让理解慢慢发生。<span class="footer-version">{{cloudDeployment?'CLOUD':'LOCAL'}} · {{appPackage.version}}</span></footer>
    </main>
    <GlobalPersonalAssistant v-if="assistantEverOpened" :open="assistantOpen" :mode="assistantMode" :context="assistantContext" :context-enabled="assistantContextEnabled" :context-provider="assistantContextProvider" :target="assistantTarget" @close="closeAssistant" @mode="assistantMode=$event" @context-toggle="assistantContextEnabled=$event" @refresh-context="refreshAssistantContext" @open-evidence="openKnowledgeEvidence" @task="openAssistantTask" @history="openAssistantHistory" @policy-state="assistantAutomaticEnabled=$event" @policy-changed="assistantSettingsRevision++" />
  </div>
  <GlobalComposer v-if="composerOpen" :initial-mode="composerInitialMode" :collection-id="page==='object'&&objectKind==='collection'?objectId:undefined" :projects="state.projects" :date="composerDate||(page==='editor'?editorDate:page==='life'||page==='day-detail'?lifeDaySeed||day():undefined)" :project-id="page==='object'&&objectKind==='project'?objectId:page==='projects'&&projectFilter!=='all'?projectFilter:undefined" @close="composerOpen=false" @saved="onComposerSaved" @changed="refresh()" @queued="onComposerQueued" @journal="onComposerJournal" @existing-event="onComposerExistingEvent"/>
  <div v-if="toast" class="toast" role="status"><Icon name="check" :size="17"/>{{toast}}</div>
  <div v-if="edit" class="modal-overlay" @click.self="!busy&&(edit=null)"><section class="modal" role="dialog" aria-modal="true" aria-labelledby="edit-title"><div class="section-heading"><h2 id="edit-title">{{edit.item?'编辑':'新建'}}{{{capture:'随手记',project:'项目',task:'任务'}[edit.kind]}}</h2><button class="icon-button" aria-label="关闭编辑" :disabled="busy" @click="edit=null"><Icon name="close"/></button></div><form @submit.prevent="saveEditor"><label v-if="edit.kind!=='capture'">名称<input v-model="edit.title" required maxlength="200" aria-label="名称"/></label><label>{{edit.kind==='capture'?'记录正文':'说明 / 备注'}}<textarea v-model="edit.body" :required="edit.kind==='capture'" :maxlength="edit.kind==='capture'?20000:10000" aria-label="编辑内容"/></label><div v-if="edit.kind==='capture'" class="form-two"><label>归属日期（可清空）<input v-model="edit.occurred_on" type="date"/></label><label>来源标记（可清空）<input v-model="edit.source_label" maxlength="255"/></label></div><p v-if="edit.kind==='capture'" class="inline-note">归属日期只来自你的手动选择；清空后这条记录会按保存时间显示。</p><label v-if="edit.kind!=='capture'">状态<select v-model="edit.status" aria-label="状态" @change="onEditStatusChange"><option v-for="s in edit.kind==='project'?['active','paused','completed','archived']:['todo','doing','done']" :key="s" :value="s">{{statusLabel(s)}}</option></select></label><div v-if="edit.kind==='project'" class="form-two"><label>开始日期<input v-model="edit.start_date" type="date" aria-label="开始日期"/></label><label>结束日期（可选）<input v-model="edit.end_date" type="date" aria-label="结束日期"/></label></div><div v-if="edit.kind==='task'" class="form-two"><label>项目<select v-model="edit.project_id"><option value="">独立任务</option><option v-for="p in state.projects" :key="p.id" :value="p.id">{{p.title}}</option></select></label><label>计划日期<input v-model="edit.planned_date" type="date"/></label></div><div v-if="conflict" class="conflict-panel"><strong>数据库中的新版本（v{{conflict.revision}}）</strong><pre>{{conflict.content||conflict.body||JSON.stringify({title:conflict.title,notes:conflict.notes,description:conflict.description,status:conflict.status},null,2)}}</pre><button type="button" class="secondary" @click="edit.item=conflict;conflict=null">已比较，保留编辑内容并使用新基线</button></div><p v-if="error" class="form-error">{{error}}</p><footer><span>修改会保留修订历史</span><button class="primary" :disabled="busy||!!conflict">{{busy?'保存中…':'保存修改'}}</button></footer></form></section></div>
  <div v-if="history" class="modal-overlay" @click.self="history=null"><section class="modal history-modal" role="dialog" aria-modal="true" aria-labelledby="history-title"><div class="section-heading"><h2 id="history-title">修订历史</h2><button class="icon-button" aria-label="关闭历史" @click="history=null"><Icon name="close"/></button></div><article v-for="h in history" :key="h.revision"><div class="record-meta"><strong>版本 {{h.revision}}</strong><span>{{time(h.created_at)}}</span></div><pre>{{historyText(h.snapshot)}}</pre></article></section></div>
  <SourceInspector v-if="sourceInspectorCaptureId" :capture-id="sourceInspectorCaptureId" :initial-source-id="sourceInspectorSourceId" @close="closeLifeSource" @edit="editInspectedCapture"/>
</div>
</template>

<style scoped>
.settings-glyph{font-size:var(--text-lg);font-weight:400;line-height:1}
.narrative-review-compare{display:grid;grid-template-columns:repeat(auto-fit,minmax(250px,1fr));gap:14px;margin:12px 0}
.narrative-review-compare>div{min-width:0;padding:14px;border:1px solid var(--line);border-radius:var(--radius-md);background:var(--surface-2)}
.narrative-review-compare strong{display:block;margin-bottom:10px;color:var(--ink)}
main.editor-page{padding:0;max-width:none;width:100%}
.journal-manual-strip{margin-bottom:var(--space-5);padding:var(--space-4) var(--space-5);border:1px solid var(--line-soft);border-radius:var(--radius-lg);background:var(--brand-paper)}
.journal-manual-header{display:flex;align-items:center;justify-content:space-between;gap:var(--space-3);flex-wrap:wrap}
.journal-manual-header h2{margin:0;font-size:var(--text-lg);color:var(--ink)}
.journal-writing-heading{display:grid;gap:2px}
.journal-writing-sub{margin:0;color:var(--ink-3);font-size:var(--text-xs)}
.journal-writing-controls{display:flex;align-items:center;gap:var(--space-3);flex-wrap:wrap}
.journal-writing-filter{margin-left:0}
.journal-writing-filter button{display:inline-flex;align-items:center;gap:var(--space-1);font-size:var(--text-xs)}
.journal-writing-filter small{color:var(--ink-4);font-variant-numeric:tabular-nums}
.journal-manual-list{display:grid;grid-template-columns:repeat(auto-fill,minmax(230px,1fr));gap:var(--space-2);max-height:360px;overflow-y:auto;margin-top:var(--space-3);padding:2px}
.journal-manual-item{display:grid;align-content:start;gap:var(--space-1);text-align:left;min-width:0;padding:var(--space-3);border:1px solid var(--line-soft);border-radius:var(--radius-md);background:var(--surface);color:var(--ink-2);transition:transform var(--motion-control) var(--motion-ease),border-color var(--motion-control) var(--motion-ease)}
.journal-manual-item.is-moment{border-left:2px solid var(--line-strong);background:var(--surface-2)}
.journal-item-top{display:flex;align-items:center;justify-content:space-between;gap:var(--space-2)}
.journal-item-top strong{color:var(--ink);font-size:var(--text-xs);font-variant-numeric:tabular-nums}
.writing-form-badge{display:inline-flex;align-items:center;padding:1px var(--space-2);border:1px solid var(--line-soft);border-radius:var(--radius-pill);background:var(--surface-3);color:var(--ink-3);font-size:var(--text-xs);font-weight:600;line-height:var(--leading-tight)}
.writing-form-badge.is-longform{border-color:var(--signal-line);background:var(--signal-soft);color:var(--signal-ink)}
.journal-item-title{overflow:hidden;text-overflow:ellipsis;white-space:nowrap;color:var(--ink);font-size:var(--text-sm);font-weight:600}
.journal-item-preview{display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden;color:var(--ink-3);font-size:var(--text-xs);line-height:var(--leading-ui)}
.journal-manual-item small{color:var(--ink-4);font-size:var(--text-xs);font-variant-numeric:tabular-nums}
.journal-writing-empty{margin:var(--space-3) 0 0;color:var(--ink-3);font-size:var(--text-sm)}
.journal-manual-item:hover{border-color:var(--signal-line);transform:translateY(-2px)}
.journal-manual-item:focus-visible{outline:2px solid var(--accent);outline-offset:2px}
@media(max-width:640px){.journal-manual-strip{padding:var(--space-3)}.journal-manual-list{grid-template-columns:1fr}}
@media(prefers-reduced-motion:reduce){.journal-manual-item{transition:none}.journal-manual-item:hover{transform:none}}
.capture-entry-actions{display:flex;align-items:center;gap:var(--space-3);flex-wrap:wrap;margin-bottom:var(--space-5)}
.capture-import-panel{min-width:0}
.capture-import-panel>summary{cursor:pointer;list-style:none;min-height:40px;padding:var(--space-2) var(--space-3);border:1px solid var(--line);border-radius:var(--radius-md);background:var(--surface);color:var(--ink-2);font-size:var(--text-sm);font-weight:600;display:flex;align-items:center}
.capture-import-panel>summary::-webkit-details-marker{display:none}
.capture-import-panel>summary:focus-visible{outline:2px solid var(--accent);outline-offset:2px}
.capture-import-panel[open]{flex:1 0 100%}
.capture-import-panel[open]>summary{width:max-content}
.capture-import-panel .capture-card{margin-top:var(--space-3)}

.narrative-review-compare pre{box-sizing:border-box;max-height:260px;margin:0;overflow:auto;white-space:pre-wrap;overflow-wrap:anywhere;line-height:1.7;font:inherit;color:var(--ink-2)}
.journal-back-origin{display:inline-flex;margin:0 0 var(--space-4);padding:var(--space-2) 0;min-height:40px;align-items:center}
.pill.completed{background:var(--success-bg);color:var(--success)}
.work-project-toolbar{margin-bottom:var(--space-4)}
.work-project-filters{margin-bottom:0}
.work-project-span{display:inline-flex;align-items:center;gap:var(--space-1);margin-top:var(--space-2);color:var(--ink-3);font-size:var(--text-xs);font-variant-numeric:tabular-nums}
.work-project-footer-right{display:inline-flex;align-items:center;gap:var(--space-3);margin-left:auto}
.work-project-actions .work-project-complete{color:var(--signal-ink);padding:4px var(--space-2);border-radius:var(--radius-xs);background:var(--signal-soft);transition:background-color var(--motion-fast) var(--motion-ease),color var(--motion-fast) var(--motion-ease)}
.work-project-actions .work-project-complete:hover:not(:disabled){background:var(--accent-soft);color:var(--accent-ink)}
.work-project-filter-empty{display:flex;flex-direction:column;justify-content:center;align-items:flex-start;gap:var(--space-2);min-height:180px;padding:var(--space-5);color:var(--ink-3);font-size:var(--text-sm)}
.work-project-filter-empty p{margin:0}
</style>


