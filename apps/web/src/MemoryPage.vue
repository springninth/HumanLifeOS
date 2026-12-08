<script setup lang="ts">
import {computed,defineAsyncComponent,nextTick,onBeforeUnmount,onMounted,ref,watch} from 'vue'
import {request,mutate} from './api'
import Icon from './Icon.vue'
const PortableKnowledgeArchive=defineAsyncComponent(()=>import('./PortableKnowledgeArchive.vue'))
const HistoryMemorySource=defineAsyncComponent(()=>import('./HistoryMemorySource.vue'))
import {type HistoryMemoryLocator} from './history-memory'
import HistoryMemoryCoverage from './HistoryMemoryCoverage.vue'
import MemoryTopicReview from './MemoryTopicReview.vue'
import MemoryTopicSynthesis from './MemoryTopicSynthesis.vue'
import {memoryEvidenceDateLabel,type MemoryObserved} from './memory-evolution'
import {automaticEffectLabel,type MemoryAutomation} from './automatic-memory-policy'
import {autoMemoryPolicy} from './automatic-memory'
import MemoryEvidenceList from './MemoryEvidenceList.vue'
import MemoryReplacementLinks from './MemoryReplacementLinks.vue'
import type {MemoryEvidenceSummary,MemoryReplacementRelation,MemoryReplacementCoverage} from './memory-evidence'
import { knowledgeRead, type EvidenceItem } from './knowledge-access'
import { evidenceDisplay } from './evidence-display'
import {searchHash,validObjectId} from './route'
import type { RichDoc } from './rich-document'

const props=defineProps<{seedId?:string;seedCounter?:number;historyTarget?:HistoryMemoryLocator|null;automaticEnabled?:boolean;settingsRevision?:number}>()
const emit=defineEmits<{backReview:[];openEvidence:[item:EvidenceItem];writeRecord:[];reviewSuggestions:[];historyClosed:[];understanding:[type:'capture'|'journal',id:string,date:string|null];openAssistant:[mode:'ask'|'settings']}>()
type MemoryTab='confirmed'|'portable'
const memoryTab=ref<MemoryTab>('confirmed')
const showArchive=ref(false)
const visitedPortable=ref(false)
function chooseMemoryTab(tab:MemoryTab){memoryTab.value=tab;if(tab==='portable')visitedPortable.value=true}
const memorySearch=ref(''),memoryKind=ref<'all'|'fact'|'experience'|'preference'>('all')
const memoryTotal=ref(0),memoryHasMore=ref(false),memoryNextOffset=ref<number|null>(0),loadingMore=ref(false)
const documentCounts=ref<Record<string,number>>({})
const pinnedMemory=ref<Memory|null>(null)
let applyingDeepLink=false
const reviewOnly=ref(false)
function focusIdFromHash(){
  if(!location.hash.startsWith('#memory?'))return ''
  const id=new URLSearchParams(location.hash.slice(8)).get('focus')||''
  return validObjectId(id)?id:''
}
const requestedFocusId=ref(focusIdFromHash())
const focusedMemoryId=ref('')
const focusMessage=ref('')
const memoryFacets=[{id:'experience',label:'经历'},{id:'preference',label:'偏好'},{id:'fact',label:'事实'}] as const
const availableFacets=computed(()=>memoryFacets.filter(item=>(documentCounts.value[item.id]??0)>0))
const documentTitle=computed(()=>memoryTab.value==='portable'?'导出档案':!showArchive.value?'我最近怎么样':memoryView.value==='history'?'过去的认识':'记忆资料库')
const documentId=computed(()=>memoryView.value==='history'?'history':memoryKind.value)
const openDetails=ref<string[]>([])
function toggleDetails(event:Event,id:string){
  const isOpen=(event.target as HTMLDetailsElement).open
  openDetails.value=isOpen?[...new Set([...openDetails.value,id])]:openDetails.value.filter(value=>value!==id)
}
function openMemoryDocument(value:'all'|'fact'|'experience'|'preference'){
  chooseMemoryTab('confirmed')
  showArchive.value=true
  if(memoryView.value==='history')changeMemoryView('current')
  memoryKind.value=value
  reviewOnly.value=false
  memorySearch.value=''
}
function returnToRecent(){
  showArchive.value=false
  memoryView.value='current';memoryKind.value='all';memorySearch.value='';reviewOnly.value=false;pinnedMemory.value=null
  void loadProfile();void loadHistoricalMemories()
}
function folderCount(value:'all'|'fact'|'experience'|'preference'){
  return documentCounts.value[value]??null
}
async function loadDocumentCounts(){
  try{const result=await request<{documents:{id:string;count:number}[]}>('/memories/documents')
    if(memoryAlive)documentCounts.value=Object.fromEntries(result.documents.map(doc=>[doc.id,doc.count]))
  }catch{/* the reader remains available when the folder index cannot load */}
}

let profileTimer:ReturnType<typeof setInterval>|null=null
const historyTarget=ref<HistoryMemoryLocator|null>(null)
watch(()=>props.historyTarget,value=>{if(value)historyTarget.value=value},{immediate:true})
type Source={source_type:string;id:string;title?:string;text?:string;body?:string;revision?:number;label?:string;occurred_on?:string|null;content_doc?:RichDoc|null;source_date?:string|null;direct_review?:boolean}
type Memory=MemoryObserved&{chronology?:{date:string|null;group:'past'|'future'|'undated'};reading_claim?:string;id:string;claim:string;kind:'fact'|'experience'|'preference';status:'active'|'retired';revision:number;source_type:string;source_id:string;source_revision:number;source_review_state:string;primary_source_review_state?:string;evidence_summary?:MemoryEvidenceSummary;replacement_relations?:MemoryReplacementRelation[];replacement_coverage?:MemoryReplacementCoverage;context_source_reference?:{type:string;id:string;version:string}|null;source_current_revision?:number|null;source_date?:string|null;source_title?:string|null;origin?:'manual'|'understanding_confirmed'|'automatic';automation?:(MemoryAutomation&{life_evidence?:LifeEvidence[]});basis?:string;evidence_quote?:string|null;source_hash?:string|null}
type FocusNote={id:string;body:string;created_at:string}
type LifeEvidence={id:string;label:string;domain:string;from:string;to:string;observed_to?:string;href?:string;summary?:Record<string,unknown>}
type Profile={composition?:string;needs_review?:boolean;revision:number;generated_at:string;as_of:string;overview:string;domains:{title:string;body:string;memory_ids:string[];life_evidence_ids?:string[]}[];memory_ids:string[];life_evidence_ids?:string[];life_evidence?:LifeEvidence[]}
function profileSources(ids?:string[]){const wanted=new Set(ids??[]);return (profile.value?.life_evidence??[]).filter(item=>wanted.has(item.id))}
type PurchaseClue={date:string;name:string;amount:number;status?:string}
function purchaseClues(source:LifeEvidence):PurchaseClue[]{
  const rows=source.summary?.['代表性购买线索']
  if(!Array.isArray(rows))return []
  return rows.filter((row):row is PurchaseClue=>!!row&&typeof row==='object'&&typeof row.date==='string'&&typeof row.name==='string'&&typeof row.amount==='number'&&Number.isFinite(row.amount)).slice(0,4)
}
function purchaseStatus(status?:string){return ({candidate:'候选账单',organised:'已整理',organized:'已整理',manual:'手工记录'} as Record<string,string>)[status??'']||''}
function safeEvidenceHref(href?:string){return href&&(/^(#|\/(?!\/))/.test(href))&&!/[\\\u0000-\u001f]/.test(href)?href:undefined}
const detailDomainTitles=new Set(['健康设备记录','电脑活动','电脑前台活动','财务','财务记录'])
const isLegacyDetail=(title:string)=>!profile.value?.composition&&detailDomainTitles.has(title)
const narrativeDomains=computed(()=>profile.value?.domains.filter(domain=>!isLegacyDetail(domain.title))??[])
const detailDomains=computed(()=>profile.value?.domains.filter(domain=>isLegacyDetail(domain.title))??[])
const profile=ref<Profile|null>(null),profileLoading=ref(false),profileError=ref('')
async function loadProfile(){if(profileLoading.value)return;profileLoading.value=true;profileError.value='';try{const result=await request<{item:Profile|null}>('/memories/profile');if(memoryAlive)profile.value=result.item??null}catch{profileError.value='暂时无法读取，请稍后重试。'}finally{profileLoading.value=false}}
type PendingTopic={topic:string;state:'queued'|'running'|'waiting_budget'}
const historicalMemories=ref<Memory[]>([]),historicalLoading=ref(false),historicalError=ref(''),pendingTopic=ref<PendingTopic|null>(null)
const pendingTopicText={queued:'等待整理',running:'正在整理',waiting_budget:'等待每日额度恢复'}
let historicalGeneration=0
async function loadHistoricalMemories(){
  const current=++historicalGeneration;historicalLoading.value=true;historicalError.value=''
  try{const result=await request<{items:Memory[];pending_topic?:PendingTopic|null}>('/memories?status=active&kind=experience&historical_topics=true&limit=6');if(memoryAlive&&current===historicalGeneration){historicalMemories.value=result.items;pendingTopic.value=result.pending_topic??null}}
  catch(cause){if(memoryAlive&&current===historicalGeneration)historicalError.value=(cause as Error).message}
  finally{if(memoryAlive&&current===historicalGeneration)historicalLoading.value=false}
}
const archiveToolsOpen=ref(false)
const focusNotes=ref<FocusNote[]>([]),focusLoading=ref(false),focusSaving=ref(false),focusDeleting=ref(''),focusError=ref(''),focusDraft=ref('')
function topicFromHash(){return location.hash.startsWith('#memory?')?(new URLSearchParams(location.hash.slice(8)).get('topic')||'').trim().slice(0,200):''}
const topic=ref(topicFromHash()),recordSearch=ref(topic.value),topicToolsOpen=ref(false)
let focusGeneration=0,focusMutationGeneration=0
async function loadFocusNotes(){
  const current=++focusGeneration,mutation=focusMutationGeneration;focusLoading.value=true;focusError.value=''
  try{const result=await request<{items:FocusNote[]}>('/memories/focus-notes');if(memoryAlive&&current===focusGeneration&&mutation===focusMutationGeneration)focusNotes.value=result.items}
  catch(cause){if(memoryAlive&&current===focusGeneration&&mutation===focusMutationGeneration)focusError.value=(cause as Error).message}
  finally{if(memoryAlive&&current===focusGeneration)focusLoading.value=false}
}
async function saveFocusNote(){
  const body=focusDraft.value;if(!body.trim()||focusSaving.value)return
  const mutation=++focusMutationGeneration;focusSaving.value=true;focusError.value=''
  try{await mutate('/memories/focus-notes','POST',{body});if(mutation!==focusMutationGeneration)return;focusDraft.value='';await loadFocusNotes()}
  catch(cause){focusError.value='保存关注失败，输入仍保留：'+(cause as Error).message}
  finally{focusSaving.value=false}
}
async function deleteFocusNote(item:FocusNote){
  if(focusDeleting.value)return
  const mutation=++focusMutationGeneration;focusDeleting.value=item.id;focusError.value=''
  try{await mutate('/memories/focus-notes/'+encodeURIComponent(item.id),'DELETE',{});if(mutation===focusMutationGeneration){focusNotes.value=focusNotes.value.filter(note=>note.id!==item.id);void loadFocusNotes()}}
  catch(cause){focusError.value='删除关注失败：'+(cause as Error).message}
  finally{focusDeleting.value=''}
}
function openTopic(){const value=recordSearch.value.trim();if(value)location.hash='#memory?'+new URLSearchParams({topic:value}).toString()}
function closeTopic(){location.hash='#memory'}
function searchOriginalRecords(){const value=recordSearch.value.trim();if(value)location.hash=searchHash(value)}
const today=()=>new Date().toLocaleDateString('sv-SE')
const date=ref(today()),sources=ref<Source[]>([]),selectedSource=ref(''),claim=ref(''),kind=ref<Memory['kind']>('fact')
const memoryView=ref<'current'|'history'>('current')
const list=ref<Memory[]>([])
const filteredMemories=computed(()=>list.value.filter(item=>item.id!==pinnedMemory.value?.id))
const displayedMemories=computed(()=>[...(pinnedMemory.value?[pinnedMemory.value]:[]),...filteredMemories.value])
function groups(items:Memory[]){
  const sections=new Map<string,{key:string;label:string;items:Memory[]}>()
  for(const item of items){
    const day=item.chronology?.date??item.observed_on??item.source_date
    const kind=item.chronology?.group??(day?'past':'undated')
    const month=day?.slice(0,7)??''
    const key=kind==='past'?month:kind
    const label=kind==='future'?'日期在未来':kind==='undated'?'日期未明':month.replace('-', ' 年 ')+ ' 月'
    if(!sections.has(key))sections.set(key,{key,label,items:[]})
    sections.get(key)!.items.push(item)
  }
  return [...sections.values()]
}
const archiveGroups=computed(()=>groups(displayedMemories.value))
const historyGroups=computed(()=>groups(historicalMemories.value))

// Query and folder selection run on the server; the browser only controls rendering density.
watch([memorySearch,memoryKind,reviewOnly],([term],[oldTerm])=>{
  if(applyingDeepLink)return
  pinnedMemory.value=null
  list.value=[]
  memoryTotal.value=0
  memoryHasMore.value=false
  memoryNextOffset.value=0
  if(searchTimer)clearTimeout(searchTimer)
  // Invalidate in-flight responses immediately, even during the short typing debounce.
  memoryGeneration++
  if(term!==oldTerm)searchTimer=setTimeout(()=>{searchTimer=null;void load()},250)
  else void load()
})
const currentNeedsReview=(item:Memory)=>(item.primary_source_review_state||item.source_review_state)!=='current'
  ||(item.evidence_summary?.needs_review||0)>0||(item.evidence_summary?.unavailable||0)>0
const memoryReviewLabel=(item:Memory)=>item.status==='retired'?'已归档'
  :(item.primary_source_review_state||item.source_review_state)!=='current'?'主来源需要复核'
  :(item.evidence_summary?.needs_review||0)>0?'补充依据需要复核'
  :(item.evidence_summary?.unavailable||0)>0?'部分依据不可用':'来源状态正常'
let focusedResolvedId=''
let startupFocusObserver:MutationObserver|null=null
function stopStartupFocusObserver(){startupFocusObserver?.disconnect();startupFocusObserver=null}
async function revealRequestedMemory(){
  const id=requestedFocusId.value
  if(!id||focusedResolvedId===id)return
  showArchive.value=true
  try{
    const result=await request<{item:Memory}>('/memories/'+encodeURIComponent(id))
    if(!memoryAlive||requestedFocusId.value!==id)return
    const target=result.item
    if(!target||target.id!==id)throw new Error('未找到对应的认识')
    if((target.status==='retired')!==(memoryView.value==='history')){
      changeMemoryView(target.status==='retired'?'history':'current')
      return
    }
    applyingDeepLink=true
    memorySearch.value=''
    memoryKind.value='all'
    reviewOnly.value=false
    pinnedMemory.value=target
    focusMessage.value=''
    focusedMemoryId.value=id
    await nextTick()
    applyingDeepLink=false
    if(!memoryAlive||requestedFocusId.value!==id)return
    const card=document.getElementById('memory-'+id)
    if(!card)return
    stopStartupFocusObserver()
    const focusCard=()=>{
      if(!memoryAlive||requestedFocusId.value!==id||!card.isConnected)return
      if(getComputedStyle(card).visibility!=='visible')return
      stopStartupFocusObserver()
      card.scrollIntoView({behavior:window.matchMedia('(prefers-reduced-motion: reduce)').matches?'auto':'smooth',block:'center'})
      card.focus({preventScroll:true})
      if(document.activeElement===card)focusedResolvedId=id
    }
    if(getComputedStyle(card).visibility==='visible')focusCard()
    else{
      startupFocusObserver=new MutationObserver(focusCard)
      startupFocusObserver.observe(document.documentElement,{attributes:true,attributeFilter:['class']})
    }
  }catch{
    applyingDeepLink=false
    if(memoryAlive&&requestedFocusId.value===id)focusMessage.value='未找到这条认识，可能已经不存在。'
  }
}
const memoryOriginLabel=(item:Memory)=>item.origin==='automatic'?automaticEffectLabel(item.automation)
  :item.origin==='understanding_confirmed'?'本人确认的原文建议':item.origin==='manual'?'人工补充或维护':'形成方式未标记'
const memoryBasisLabel=(item:Memory)=>item.basis==='inferred'?'有来源支持的推断':item.basis==='explicit'?'本人明确表达':'表达依据未标记'
function memoryDateLabel(item:Memory){
  if(item.observation_range?.from&&item.observation_range.to&&item.observation_range.from!==item.observation_range.to)
    return item.observation_range.from+' ～ '+item.observation_range.to
  return item.chronology?.date??memoryEvidenceDateLabel(item)
}
const loading=ref(false),busy=ref(false),error=ref(''),notice=ref(''),sourceError=ref(''),editing=ref<Memory|null>(null)
const editorPanel=ref<HTMLElement|null>(null),claimInput=ref<HTMLTextAreaElement|null>(null)
type Jump={date:string;sourceType:string;sourceId:string;revision:number|null}
function readJump():Jump|null{const params=new URLSearchParams(window.location.search),day=params.get('memory_date')||'',sourceType=params.get('memory_source_type')||'',sourceId=params.get('memory_source_id')||'',rawRevision=params.get('memory_source_revision');if(!/^\d{4}-\d{2}-\d{2}$/.test(day)||!['daily_event','capture','journal','source'].includes(sourceType)||!sourceId)return null;return {date:day,sourceType,sourceId,revision:rawRevision!==null&&/^\d+$/.test(rawRevision)?Number(rawRevision):null}}
const jump=ref<Jump|null>(readJump()),jumpMessage=ref(''),needsReconfirm=ref(false)
const manualExpanded=ref(!!props.seedId||!!jump.value)
if(jump.value){date.value=jump.value.date;chooseMemoryTab('confirmed');showArchive.value=true}
const sourceLabel=(value:string)=>({daily_event:'生活事项',capture:'随手记',journal:'人工日记',source:'日记／来源原文'}[value]||value)
const stateLabel=(value:string)=>({current:'依据当前',needs_review:'依据待复核',changed:'来源已修改',deleted:'来源已删除',missing:'来源不可用',upstream_changed:'事项的上游资料已变'}[value]||value)
const selected=()=>sources.value.find(item=>item.source_type+':'+item.id===selectedSource.value)
function sourceDisplay(item:Source){const display=evidenceDisplay(item.content_doc,item.text||item.body||'',sourceLabel(item.source_type));return item.source_type==='daily_event'&&item.title?{...display,title:item.title}:display}
const selectedTitle=computed(()=>selected()?sourceDisplay(selected()!).title:'')
const selectedSourceDate=computed(()=>selected()?.direct_review?(selected()?.source_date||'未指定日期'):null)
function suggestedClaim(item:Source){const display=sourceDisplay(item);return [display.title,display.preview].filter(Boolean).join('\n').slice(0,320)}
const automaticEnabled=ref<boolean|null>(props.automaticEnabled??null)
watch(()=>props.automaticEnabled,value=>{if(typeof value==='boolean')automaticEnabled.value=value})
let memoryAlive=true,memoryGeneration=0,memoryPollGeneration=0,memoryPoll:ReturnType<typeof setInterval>|null=null
const canPollMemory=()=>!historyTarget.value&&memoryAlive&&!document.hidden&&memoryTab.value==='confirmed'&&memoryView.value==='current'&&automaticEnabled.value&&!busy.value&&!editing.value&&!pinnedMemory.value&&list.value.length<=MEMORY_PAGE_SIZE
function stopMemoryPoll(){if(memoryPoll)clearInterval(memoryPoll);memoryPoll=null}
function syncMemoryPoll(){memoryPollGeneration++;stopMemoryPoll();if(canPollMemory())memoryPoll=setInterval(()=>{if(canPollMemory()&&!loading.value)void load(true)},15000)}
let focusNeedsCurrentView=false
function changeMemoryView(value:'current'|'history'){
  showArchive.value=true
  memoryView.value=value;reviewOnly.value=false;list.value=[];memorySearch.value='';memoryKind.value='all'
  pinnedMemory.value=null;void load()
}
watch(loading,active=>{
  if(!active&&focusNeedsCurrentView){
    focusNeedsCurrentView=false
    changeMemoryView('current')
  }
})
function onMemoryHashChange(){
  const nextTopic=topicFromHash();if(nextTopic!==topic.value){topic.value=nextTopic;if(nextTopic){recordSearch.value=nextTopic;chooseMemoryTab('confirmed');showArchive.value=false;memoryView.value='current'}}
  stopStartupFocusObserver()
  const id=focusIdFromHash()
  if(id===requestedFocusId.value)return
  requestedFocusId.value=id
  focusedResolvedId=''
  focusedMemoryId.value=''
  pinnedMemory.value=null
  focusMessage.value=''
  if(!id){
    if(location.hash==='#memory')returnToRecent()
    return
  }
  chooseMemoryTab('confirmed')
  showArchive.value=true
  memorySearch.value=''
  memoryKind.value='all'
  reviewOnly.value=false
  if(memoryView.value==='history'){
    if(loading.value)focusNeedsCurrentView=true
    else changeMemoryView('current')
  }else if(!loading.value&&list.value.length)void revealRequestedMemory()
  else if(!loading.value)void load()
}
function openOverviewMemory(item:Memory){
  showArchive.value=true
  location.hash='#memory?focus='+encodeURIComponent(item.id)
}
const MEMORY_PAGE_SIZE=12
let searchTimer:ReturnType<typeof setTimeout>|null=null
function queryUrl(offset:number){
  const params=new URLSearchParams({status:memoryView.value==='history'?'retired':'active',offset:String(offset),limit:String(MEMORY_PAGE_SIZE)})
  if(memoryKind.value!=='all')params.set('kind',memoryKind.value)
  if(memorySearch.value.trim())params.set('q',memorySearch.value.trim())
  if(reviewOnly.value)params.set('review_only','true')
  return '/memories?'+params.toString()
}
async function load(background=false){
  const current=++memoryGeneration,pollGeneration=memoryPollGeneration
  // Clear rendered results on a new query; keep stable items during automatic refresh.
  if(!background){loading.value=true;error.value=''}
  const url=queryUrl(0)
  try{
    const result=await request<{items:Memory[];total:number;has_more:boolean;next_offset:number|null}>(url)
    if(!memoryAlive||current!==memoryGeneration||(background&&(!canPollMemory()||pollGeneration!==memoryPollGeneration)))return
    list.value=result.items
    memoryTotal.value=result.total
    memoryHasMore.value=result.has_more
    memoryNextOffset.value=result.next_offset
    if(!background&&!focusNeedsCurrentView&&requestedFocusId.value&&focusedResolvedId!==requestedFocusId.value)void revealRequestedMemory()
    if(!background)void loadDocumentCounts()
  }catch(cause){
    if(!background&&memoryAlive&&current===memoryGeneration)error.value=(cause as Error).message
  }finally{if(!background&&memoryAlive&&current===memoryGeneration)loading.value=false}
}
async function loadMore(){
  if(loading.value||loadingMore.value||!memoryHasMore.value||memoryNextOffset.value===null)return
  const current=memoryGeneration,offset=memoryNextOffset.value
  loadingMore.value=true
  try{
    const result=await request<{items:Memory[];total:number;has_more:boolean;next_offset:number|null}>(queryUrl(offset))
    if(!memoryAlive||current!==memoryGeneration)return
    const seen=new Set(list.value.map(item=>item.id))
    list.value=[...list.value,...result.items.filter(item=>!seen.has(item.id))]
    memoryTotal.value=result.total
    memoryHasMore.value=result.has_more
    memoryNextOffset.value=result.next_offset
  }catch(cause){if(memoryAlive&&current===memoryGeneration)error.value=(cause as Error).message}
  finally{loadingMore.value=false}
}
watch([memoryTab,memoryView,historyTarget,automaticEnabled,busy,editing],syncMemoryPoll)
watch(()=>props.settingsRevision,revision=>{if(revision){void load()}})

let sourceLoadGeneration=0
async function loadSources(){const generation=++sourceLoadGeneration,requestedDate=date.value;sourceError.value='';sources.value=[];selectedSource.value='';jumpMessage.value='';needsReconfirm.value=false;try{const result=await request<{evidence:Source[]}>('/context/day?date='+encodeURIComponent(requestedDate));if(generation!==sourceLoadGeneration)return;sources.value=result.evidence.filter(item=>['daily_event','capture','journal','source'].includes(item.source_type)&&!!item.id&&(item.source_type!=='capture'||item.occurred_on===requestedDate));const target=jump.value?.date===requestedDate?jump.value:null;if(target){const found=sources.value.find(item=>item.source_type===target.sourceType&&item.id===target.sourceId);if(found){selectedSource.value=found.source_type+':'+found.id;if(!claim.value.trim()&&!editing.value)claim.value=suggestedClaim(found);if(target.revision!==null&&found.revision!==target.revision){needsReconfirm.value=true;jumpMessage.value=`该记录从 v${target.revision} 变为 v${found.revision??'未知'}。请核对当前来源后再保存。`}else jumpMessage.value='已定位这条记录。请核对并编辑下方内容，再亲自保存。'}else jumpMessage.value='跳转的来源在这一天已不存在或不可用，请重新选择当天记录。';jump.value=null}else if(sources.value[0])selectedSource.value=sources.value[0].source_type+':'+sources.value[0].id}catch(e){if(generation===sourceLoadGeneration)sourceError.value=(e as Error).message}}
function changeDate(){editGeneration+=1;jump.value=null;claim.value='';void loadSources()}
function changeSource(){editGeneration+=1;needsReconfirm.value=!!editing.value&&(editing.value.primary_source_review_state||editing.value.source_review_state)!=='current';jumpMessage.value=needsReconfirm.value?'请核对新选来源与这条记忆，确认后再保存。':'请核对当前所选来源与记忆内容。'}
function acceptCurrentSource(){needsReconfirm.value=false;jumpMessage.value='请核对并编辑内容后，保存将依据当前来源版本。'}
async function save(){const source=selected();if(!source||!claim.value.trim()||needsReconfirm.value)return;busy.value=true;error.value='';notice.value='';const editedId=editing.value?.id;const payload={claim:claim.value.trim(),kind:kind.value,source_type:source.source_type,source_id:source.id,expected_source_revision:source.revision??null};try{await mutate(editing.value?'/memories/'+editing.value.id:'/memories',editing.value?'PATCH':'POST',payload,editing.value?.revision);notice.value=editing.value?'已更新记忆项。':'已建立有依据的记忆项。';claim.value='';editing.value=null;jumpMessage.value='';if(pinnedMemory.value?.id===editedId){pinnedMemory.value=null;focusedResolvedId=''}await load();void loadProfile()}catch(e){error.value='保存失败，输入仍保留：'+(e as Error).message}finally{busy.value=false}}
let editGeneration=0
async function edit(item:Memory){
  const generation=++editGeneration
  manualExpanded.value=true;chooseMemoryTab('confirmed');showArchive.value=true;jump.value=null;editing.value=item;claim.value=item.claim;kind.value=item.kind;date.value=item.source_date||date.value
  await loadSources()
  if(generation!==editGeneration||editing.value?.id!==item.id)return
  let found=sources.value.find(source=>source.source_type===item.source_type&&source.id===item.source_id)
  if(!found){
    try{
      const result=await knowledgeRead({type:item.source_type,id:item.source_id,version:''},0,true)
      if(generation!==editGeneration||editing.value?.id!==item.id)return
      const current=result.item,revision=Number(current.version)
      if(current.type!==item.source_type||current.id!==item.source_id||!current.available||current.current_available===false)throw new Error('原依据已删除、归档或不可用，不能据此保存修改。')
      if(!Number.isInteger(revision)||revision<1)throw new Error('当前原依据缺少可核对版本，不能据此保存修改。')
      found={source_type:current.type,id:current.id,revision,title:current.title,text:current.text,content_doc:current.content_doc,occurred_on:current.type==='capture'?current.date:null,source_date:current.date,direct_review:true}
      sources.value=[found,...sources.value];sourceError.value=''
    }catch(cause){
      if(generation!==editGeneration||editing.value?.id!==item.id)return
      sourceError.value='无法读取原记忆依据：'+(cause as Error).message
    }
  }
  selectedSource.value=found?found.source_type+':'+found.id:''
  if((item.primary_source_review_state||item.source_review_state)!=='current'||(found&&found.revision!==item.source_revision)){
    needsReconfirm.value=true
    jumpMessage.value=found?`这条记忆的依据状态为「${stateLabel(item.primary_source_review_state||item.source_review_state)}」（保存时 v${item.source_revision}，当前 v${found.revision??'未知'}）。请核对当前来源版本后再保存。`:'原依据记录已删除或不可用，不能据此保存修改。请先核对并选择确实支持这句话的记录。'
  }else if(!found&&!sourceError.value)jumpMessage.value='原依据记录当前不可用，不能据此保存修改。请重新选择确实支持这句话的记录。'
  await nextTick()
  editorPanel.value?.scrollIntoView({behavior:'smooth',block:'start'})
  claimInput.value?.focus({preventScroll:true})
}
function cancelManualEdit(){editGeneration+=1;editing.value=null;claim.value=''}
function openSelectedSource(){
  const source=selected();if(!source?.revision)return
  const version=String(source.revision),display=sourceDisplay(source)
  emit('openEvidence',{type:source.source_type,id:source.id,version,reference:{type:source.source_type,id:source.id,version},title:display.title,excerpt:display.preview,date:source.direct_review?source.source_date??null:source.occurred_on||date.value,date_basis:source.direct_review&&!source.source_date?null:'source_date',available:true,evidence_class:'source_text',source_review_state:'current'})
}
let seedGeneration=0
watch(()=>[props.seedId,props.seedCounter] as const,async([id])=>{
  const generation=++seedGeneration
  if(!id)return
  chooseMemoryTab('confirmed')
  error.value='';notice.value='';editing.value=null;claim.value='';selectedSource.value='';needsReconfirm.value=true
  try{
    const result=await request<{item:Memory}>('/memories/'+encodeURIComponent(id))
    if(generation!==seedGeneration)return
    if(!result.item||result.item.id!==id)throw new Error('返回的记忆项与所选记录不一致。')
    await edit(result.item)
  }catch(e){if(generation===seedGeneration)error.value='无法打开所选记忆项：'+(e as Error).message}
},{immediate:true})
async function retire(item:Memory){if(!window.confirm('将这条记忆项归档？原记录和修订历史会保留。'))return;busy.value=true;error.value='';try{await mutate('/memories/'+item.id+'/retire','POST',{},item.revision);notice.value='已归档记忆项。';if(pinnedMemory.value?.id===item.id){pinnedMemory.value=null;focusedResolvedId=''}await load();void loadProfile()}catch(e){error.value=(e as Error).message}finally{busy.value=false}}
watch([memoryTab,manualExpanded],([value,expanded])=>{if(value==='confirmed'&&expanded&&!sources.value.length&&!props.seedId&&!editing.value)void loadSources()})
onMounted(()=>{window.addEventListener('hashchange',onMemoryHashChange);void load();void loadProfile();void loadHistoricalMemories();profileTimer=setInterval(()=>{if(!document.hidden&&!historyTarget.value&&memoryTab.value==='confirmed'&&!showArchive.value&&memoryView.value==='current'&&!topic.value){if(!profileLoading.value)void loadProfile();if((!historicalMemories.value.length||pendingTopic.value)&&!historicalLoading.value)void loadHistoricalMemories()}},60000);if(memoryTab.value==='confirmed'&&manualExpanded.value&&!props.seedId)void loadSources();document.addEventListener('visibilitychange',syncMemoryPoll);syncMemoryPoll();if(props.automaticEnabled===undefined)void autoMemoryPolicy.read().then(value=>{if(memoryAlive&&props.automaticEnabled===undefined)automaticEnabled.value=value.auto_memory_enabled===true}).catch(()=>{})})
onBeforeUnmount(()=>{memoryAlive=false;memoryGeneration++;historicalGeneration++;if(profileTimer)clearInterval(profileTimer);if(searchTimer)clearTimeout(searchTimer);stopStartupFocusObserver();stopMemoryPoll();window.removeEventListener('hashchange',onMemoryHashChange);document.removeEventListener('visibilitychange',syncMemoryPoll)})
</script>

<template>
  <HistoryMemorySource v-if="historyTarget" :target="historyTarget" @close="historyTarget=null;emit('historyClosed')" @changed="load()"/>
  <section v-show="!historyTarget" class="memory-document-workspace" aria-label="我的认识">
    <nav class="memory-folder-tree" aria-label="个人档案文件夹">
      <h2>个人档案</h2>
      <div class="memory-folder-group">
        <button type="button" :class="{active:!showArchive&&memoryTab==='confirmed'}" :aria-current="!showArchive&&memoryTab==='confirmed'?'page':undefined" @click="chooseMemoryTab('confirmed');returnToRecent()"><Icon name="sparkles" :size="15"/><span>近况概览</span></button>
        <button type="button" :class="{active:showArchive&&memoryTab==='confirmed'}" :aria-current="showArchive&&memoryTab==='confirmed'?'page':undefined" @click="openMemoryDocument('all')"><Icon name="book" :size="15"/><span>记忆资料库</span><small v-if="folderCount('all')!==null">{{folderCount('all')}}</small></button>
      </div>
      <div class="memory-folder-group">
        <strong><Icon name="folder" :size="15"/> 生活原文</strong>
        <a href="#life"><Icon name="calendar" :size="15"/> <span>按日期阅读</span><Icon name="arrow" :size="14"/></a>
      </div>
      <details class="memory-folder-more" @toggle="archiveToolsOpen=($event.target as HTMLDetailsElement).open">
        <summary>更多</summary>
        <div class="memory-folder-more-body">
          <button type="button" :class="{active:memoryTab==='portable'}" @click="chooseMemoryTab('portable')"><Icon name="download" :size="15"/><span>导出完整档案</span></button>
          <button type="button" @click="emit('reviewSuggestions')"><Icon name="inbox" :size="15"/><span>待确认建议</span></button>
          <button type="button" @click="emit('openAssistant','settings')"><Icon name="settings" :size="15"/><span>AI 设置</span></button>
          <HistoryMemoryCoverage v-if="archiveToolsOpen" @open="historyTarget=$event"/>
          <details class="archive-focus" @toggle="($event.target as HTMLDetailsElement).open && loadFocusNotes()">
            <summary>我的关注</summary>
            <form class="archive-focus-form" @submit.prevent="saveFocusNote">
              <textarea v-model="focusDraft" maxlength="1000" rows="3" :disabled="focusSaving" aria-label="新增本人关注" placeholder="记录最近想持续关注的问题…"/>
              <button type="submit" class="secondary" :disabled="focusSaving||!focusDraft.trim()">保存关注</button>
            </form>
            <p v-if="focusError" class="memory-now-error" role="alert">{{focusError}}</p>
            <TransitionGroup v-if="focusNotes.length" name="memory-note-list" tag="ul" class="focus-note-list">
              <li v-for="note in focusNotes" :key="note.id">
                <span>{{note.body}}</span>
                <button type="button" class="focus-note-delete" :disabled="focusDeleting===note.id" @click="deleteFocusNote(note)">删除</button>
              </li>
            </TransitionGroup>
          </details>
        </div>
      </details>
    </nav>
    <div class="memory-document-reader">
      <header class="memory-document-header">
        <div class="memory-document-heading">
          <h1 id="memory-list-heading">{{documentTitle}}</h1>
          <p v-if="memoryTab==='confirmed'&&showArchive" class="memory-document-count">{{loading?'读取中…':memoryTotal+' 条认识'}}</p>
        </div>
        <div class="memory-document-actions">
          <button v-if="memoryTab==='confirmed'&&!showArchive" type="button" class="secondary" @click="openMemoryDocument('all')"><Icon name="book" :size="15"/> 查看完整档案</button>
          <button v-if="memoryTab==='confirmed'&&showArchive" type="button" class="secondary" @click="returnToRecent"><Icon name="chevron-left" :size="15"/> 返回近况</button>
          <a v-if="memoryTab==='confirmed'&&showArchive" class="memory-document-download" :href="'/api/v1/memories/documents/'+documentId+'.md'" download><Icon name="download" :size="15"/> 下载完整文档</a>
          <button type="button" class="primary" @click="emit('openAssistant','ask')"><Icon name="leaf" :size="15"/> 问我的生活</button>
        </div>
      </header>
      <PortableKnowledgeArchive v-if="visitedPortable" v-show="memoryTab==='portable'" :active="memoryTab==='portable'"/>
      <div v-show="memoryTab==='confirmed'" class="memory-reader-stage">
        <Transition name="memory-banner">
          <p v-if="error" class="error-banner" role="alert">{{error}}</p>
        </Transition>
        <Transition name="memory-banner">
          <p v-if="notice" class="notice" role="status">{{notice}}</p>
        </Transition>
        <section v-if="memoryView==='current'&&!showArchive" class="memory-now" aria-label="近况概览">
          <section v-if="!topic" class="memory-profile" aria-label="现在的我">
            <div class="memory-profile-head">
              <h2>现在的我</h2>
              <time v-if="profile" class="memory-profile-date" :datetime="profile.as_of">依据记录至 {{profile.as_of}}</time>
            </div>
            <p v-if="profileLoading&&!profile" class="memory-now-empty">正在读取…</p>
            <p v-else-if="profileError&&!profile" class="memory-now-error" role="alert">{{profileError}} <button type="button" class="text-button" @click="loadProfile">重试</button></p>
            <template v-else-if="profile">
              <p v-if="profile.needs_review" class="memory-entry-warning memory-warning-pill">部分依据已有变化，等待更新。</p>
              <p class="memory-profile-prose memory-profile-overview">{{profile.overview}}</p>
              <details class="profile-evidence"><summary>综合依据（{{profile.memory_ids.length + profileSources(profile.life_evidence_ids).length}}）</summary>
                <div class="profile-evidence-links">
                  <a v-for="(id,index) in profile.memory_ids" :key="id" :href="'#memory?focus='+encodeURIComponent(id)">认识 {{index+1}}</a>
                  <template v-for="source in profileSources(profile.life_evidence_ids)" :key="source.id"><a v-if="safeEvidenceHref(source.href)" :href="safeEvidenceHref(source.href)">{{source.label}} · {{source.from.slice(5)}} 至 {{source.to.slice(5)}}</a><span v-else class="profile-evidence-plain">{{source.label}}</span></template>
                </div>
              </details>
              <div v-if="profile.domains.length" class="memory-profile-domains">
                <section v-for="domain in narrativeDomains" :key="domain.title" class="memory-domain-card">
                  <h3>{{domain.title}}</h3>
                  <p class="memory-profile-prose">{{domain.body}}</p>
                  <details class="profile-evidence"><summary>查看依据（{{domain.memory_ids.length + profileSources(domain.life_evidence_ids).length}}）</summary>
                    <div class="profile-evidence-links">
                      <a v-for="(id,index) in domain.memory_ids" :key="id" :href="'#memory?focus='+encodeURIComponent(id)">认识 {{index+1}}</a>
                      <template v-for="source in profileSources(domain.life_evidence_ids)" :key="source.id"><a v-if="safeEvidenceHref(source.href)" :href="safeEvidenceHref(source.href)">{{source.label}} · {{source.from.slice(5)}} 至 {{source.to.slice(5)}}</a><span v-else class="profile-evidence-plain">{{source.label}}</span></template>
                    </div>
                  </details>
                </section>
                <details v-if="detailDomains.length" class="profile-evidence memory-detail-disclosure"><summary>数据明细</summary>
                  <div class="memory-detail-grid">
                    <section v-for="domain in detailDomains" :key="domain.title" class="memory-detail-domain">
                      <h3>{{domain.title}}</h3>
                      <p class="memory-profile-prose">{{domain.body}}</p>
                      <details class="profile-evidence"><summary>查看依据（{{domain.memory_ids.length + profileSources(domain.life_evidence_ids).length}}）</summary>
                        <div class="profile-evidence-links">
                          <a v-for="(id,index) in domain.memory_ids" :key="id" :href="'#memory?focus='+encodeURIComponent(id)">认识 {{index+1}}</a>
                          <template v-for="source in profileSources(domain.life_evidence_ids)" :key="source.id"><a v-if="safeEvidenceHref(source.href)" :href="safeEvidenceHref(source.href)">{{source.label}} · {{source.from.slice(5)}} 至 {{source.to.slice(5)}}</a><span v-else class="profile-evidence-plain">{{source.label}}</span></template>
                        </div>
                      </details>
                    </section>
                  </div>
                </details>
              </div>
            </template>
            <p v-else class="memory-now-empty">近况综合生成后会显示在这里。</p>
          </section>
          <section v-if="!topic" class="memory-historical" aria-label="历史综合认识">
            <div class="memory-now-section-title"><h2>我的变化</h2><span v-if="historicalLoading">读取中…</span></div>
            <p v-if="historicalError" class="memory-now-error" role="alert">历史认识读取失败。<button type="button" class="text-button" @click="loadHistoricalMemories">重试</button></p>
            <p v-if="pendingTopic" class="memory-now-empty memory-pending-pill">{{pendingTopic.topic}} · {{pendingTopicText[pendingTopic.state]}}</p>
            <p v-else-if="!historicalError&&!historicalLoading&&!historicalMemories.length" class="memory-now-empty">还没有保存的历史综合认识。</p>
            <div v-if="historicalMemories.length" class="memory-now-list">
              <section v-for="group in historyGroups" :key="group.key" class="memory-period memory-history-period">
                <h3>{{group.label}}</h3>
                <div class="memory-history-cards">
                  <article v-for="item in group.items" :key="item.id" class="memory-now-item">
                    <div class="memory-now-item-head">
                      <strong v-if="item.automation?.topic" class="memory-topic-chip">{{item.automation.topic}}</strong>
                      <time>{{memoryDateLabel(item)}}</time>
                      <span v-if="currentNeedsReview(item)" class="memory-entry-warning memory-warning-pill">来源待核对</span>
                    </div>
                    <p class="memory-historical-claim">{{item.claim}}</p>
                    <details v-if="item.automation?.life_evidence?.length" class="profile-evidence"><summary>生活资料（{{item.automation.life_evidence.length}}）</summary>
                      <div class="memory-life-sources">
                        <div v-for="source in item.automation.life_evidence" :key="source.id" class="memory-life-source">
                          <div class="memory-life-source-head">
                            <a v-if="safeEvidenceHref(source.href)" :href="safeEvidenceHref(source.href)">{{source.label}}</a><span v-else>{{source.label}}</span>
                            <span class="memory-life-source-range">{{source.from}} 至 {{source.to}}<template v-if="source.observed_to && source.observed_to!==source.to">（观察至 {{source.observed_to}}）</template></span>
                          </div>
                          <ul v-if="purchaseClues(source).length" class="memory-purchase-clues"><li v-for="(clue,index) in purchaseClues(source)" :key="index">{{clue.date}} {{clue.name}} ¥{{clue.amount}}<template v-if="purchaseStatus(clue.status)">（{{purchaseStatus(clue.status)}}）</template></li></ul>
                        </div>
                      </div>
                    </details>
                    <MemoryEvidenceList v-if="item.evidence_summary" :memory-id="item.id" :revision="item.revision" :summary="item.evidence_summary" :context-source="item.context_source_reference" @open="emit('openEvidence',$event)"/>
                    <button v-else type="button" class="text-button memory-now-evidence" @click="openOverviewMemory(item)">查看认识与依据</button>
                  </article>
                </div>
              </section>
            </div>
          </section>
          <details class="profile-evidence memory-topic-drawer" :open="!!topic||topicToolsOpen" @toggle="topicToolsOpen=($event.target as HTMLDetailsElement).open"><summary>按主题回看</summary>
            <div class="memory-topic-drawer-body">
              <form class="memory-record-search" @submit.prevent="searchOriginalRecords">
                <label><Icon name="search" :size="15"/><input v-model="recordSearch" type="search" maxlength="200" placeholder="按关键词回看原记录" aria-label="按关键词搜索原记录"/></label>
                <button type="button" class="secondary" :disabled="!recordSearch.trim()" @click="openTopic">按主题回看</button>
                <button type="submit" class="secondary" :disabled="!recordSearch.trim()">搜索原记录</button>
              </form>
              <MemoryTopicSynthesis :topic="recordSearch.trim()" @saved="loadHistoricalMemories();loadProfile()"/>
            </div>
          </details>
          <MemoryTopicReview v-if="topic" :topic="topic" @open="emit('openEvidence',$event)" @close="closeTopic"/>
        </section>
        <section v-if="showArchive" class="memory-panel memory-list" aria-label="认识正文">
          <Transition name="memory-banner">
            <div v-if="focusMessage" class="memory-focus-notice" role="status">
              <span>{{focusMessage}}</span>
              <button v-if="memoryView==='current'" type="button" class="secondary" :disabled="loading" @click="changeMemoryView('history')">查看过去的认识</button>
            </div>
          </Transition>
          <div class="memory-document-toolbar">
            <div class="memory-facet-pills" role="group" aria-label="档案分类">
              <button type="button" :aria-pressed="memoryView==='current'&&memoryKind==='all'" @click="openMemoryDocument('all')">全部 <span v-if="folderCount('all')!==null">{{folderCount('all')}}</span></button>
              <button v-for="facet in availableFacets" :key="facet.id" type="button" :aria-pressed="memoryView==='current'&&memoryKind===facet.id" @click="openMemoryDocument(facet.id)">{{facet.label}} {{folderCount(facet.id)}}</button>
              <button v-if="documentCounts.history" type="button" :aria-pressed="memoryView==='history'" @click="changeMemoryView('history')">过去的认识 {{documentCounts.history}}</button>
            </div>
            <div class="memory-command-tools">
              <label class="memory-search"><Icon name="search" :size="15"/><input v-model="memorySearch" type="search" maxlength="200" aria-label="搜索当前档案" placeholder="在这份档案中查找…"/></label>
              <button v-if="memoryView==='current'" type="button" class="memory-review-toggle" :aria-pressed="reviewOnly" @click="reviewOnly=!reviewOnly">{{reviewOnly?'显示全部':'只看待核对'}}</button>
              <button type="button" class="memory-refresh" :class="{'is-loading':loading}" :disabled="loading" @click="load()"><Icon name="refresh" :size="14"/> 刷新</button>
            </div>
          </div>
          <div class="memory-list-meta" role="status">{{loading?'正在读取认识…':error?'读取失败':`${memoryTotal} 条 · 当前显示 ${displayedMemories.length} 条`}}</div>
          <div v-if="loading&&!list.length" class="memory-state" role="status">
            <span class="memory-state-mark" aria-hidden="true"></span><strong>正在读取已保存的认识</strong>
          </div>
          <div v-else-if="!loading&&!error&&!filteredMemories.length" class="memory-state">
            <Icon name="leaf" :size="24"/>
            <strong>{{memorySearch.trim()||reviewOnly||memoryKind!=='all'?'当前筛选没有符合的认识':memoryView==='history'?'还没有以前的认识':'认识会随着记录慢慢积累'}}</strong>
            <button v-if="memorySearch.trim()||reviewOnly||memoryKind!=='all'" type="button" class="secondary" @click="memorySearch='';memoryKind='all';reviewOnly=false">清除筛选</button>
            <button v-else-if="memoryView==='current'" type="button" class="secondary" @click="emit('writeRecord')">写下一份记录</button>
          </div>
          <div class="memory-entry-list">
            <section v-for="group in archiveGroups" :key="group.key" class="memory-period memory-archive-period">
              <h2>{{group.label}}</h2>
              <TransitionGroup name="memory-card-list" tag="div" class="memory-period-items">
                <article v-for="item in group.items" :key="item.id" :id="'memory-'+item.id"
                  class="memory-entry" :class="{'memory-entry-focused':focusedMemoryId===item.id}" :tabindex="focusedMemoryId===item.id?0:-1">
                  <div class="memory-entry-meta">
                    <span class="memory-entry-date">{{memoryDateLabel(item)}}</span>
                    <span v-if="currentNeedsReview(item)" class="memory-entry-warning memory-warning-pill">来源待核对</span>
                  </div>
                  <p class="memory-claim">{{item.reading_claim??item.claim}}</p>
                  <details class="memory-entry-details" :open="openDetails.includes(item.id)" @toggle="toggleDetails($event,item.id)">
                    <summary>来源与修改 <Icon name="chevron" :size="14"/></summary>
                    <div v-if="openDetails.includes(item.id)" class="memory-entry-inspector">
                      <p v-if="item.reading_claim&&item.reading_claim!==item.claim">存档表述：{{item.claim}}</p>
                      <p>{{memoryOriginLabel(item)}} · {{memoryBasisLabel(item)}}<template v-if="item.observation_range"> · 跨记录综合</template></p>
                      <p>{{sourceLabel(item.source_type)}} · {{item.source_title||'原始记录'}} · v{{item.source_revision}}</p>
                      <p v-if="currentNeedsReview(item)" class="memory-entry-warning">{{memoryReviewLabel(item)}}</p>
                      <MemoryReplacementLinks v-if="item.replacement_relations?.length" :key="item.id+':'+item.revision"
                        :relations="item.replacement_relations" :coverage="item.replacement_coverage" @open="emit('openEvidence',$event)"/>
                      <MemoryEvidenceList v-if="item.evidence_summary" :memory-id="item.id" :revision="item.revision"
                        :summary="item.evidence_summary" :context-source="item.context_source_reference"
                        @open="emit('openEvidence',$event)" @refreshed="load()"/>
                      <blockquote v-else-if="item.evidence_quote">{{item.evidence_quote}}</blockquote>
                      <div v-if="item.status!=='retired'" class="memory-entry-actions"><button type="button" :disabled="busy" @click="edit(item)">修改</button><button type="button" :disabled="busy" @click="retire(item)">归档</button></div>
                    </div>
                  </details>
                </article>
              </TransitionGroup>
            </section>
          </div>
          <button v-if="memoryHasMore" type="button" class="memory-more"
            :disabled="loadingMore" @click="loadMore()">
            {{loadingMore?'正在读取…':'继续阅读'}}
            <span>剩余 {{Math.max(0,memoryTotal-list.length)}} 条未读取</span>
          </button>
        </section>
        <details v-if="showArchive&&(manualExpanded||editing||jump)" class="memory-manual-tools" :open="manualExpanded" @toggle="manualExpanded=($event.target as HTMLDetailsElement).open">
          <summary>手动修正或补充</summary>
          <div class="memory-columns">
            <section ref="editorPanel" class="memory-panel">
              <h3>{{editing?'修改记忆项':'手动补充认识'}}</h3>
              <form @submit.prevent="save">
                <label>资料日期<input v-model="date" type="date" @change="changeDate"/></label>
                <label>依据记录<select v-model="selectedSource" aria-label="记忆依据" @change="changeSource"><option value="" disabled>{{sources.length?'选择记录':'当天没有可用的事项、随手记或人工日记'}}</option><option v-for="item in sources" :key="item.source_type+item.id" :value="item.source_type+':'+item.id">{{sourceLabel(item.source_type)}} · {{sourceDisplay(item).title.slice(0,90)}}{{item.direct_review?' · '+(item.source_date||'未指定日期'):''}}</option></select></label>
                <p v-if="selected()" class="memory-hint">当前依据：{{sourceLabel(selected()!.source_type)}} · {{selectedTitle}} · 来源 v{{selected()!.revision??'未知'}}</p>
                <button v-if="selected()" type="button" class="secondary" @click="openSelectedSource">查看当前原依据</button>
                <p v-if="selectedSourceDate!==null" class="memory-hint">原依据日期：{{selectedSourceDate}}。这是按已有记忆的来源身份读取；上方日期只用于筛选，不改变原依据日期。</p>
                <p v-if="jumpMessage" class="memory-hint" role="status">{{jumpMessage}}</p>
                <button v-if="needsReconfirm" type="button" class="secondary" :disabled="!selectedSource" @click="acceptCurrentSource">已核对当前来源版本</button>
                <p v-if="sourceError" class="memory-hint">来源读取失败：{{sourceError}}</p>
                <label>类别<select v-model="kind"><option value="fact">事实</option><option value="experience">经历</option><option value="preference">偏好</option></select></label>
                <label>我确认的内容<textarea ref="claimInput" v-model="claim" maxlength="2000" rows="5" placeholder="例如：2026 年秋季，我正在开发自己的 DJlife_OS。"/></label>
                <p class="memory-hint"></p>
                <div class="memory-actions">
                  <button class="primary" :disabled="busy||needsReconfirm||!selectedSource||!claim.trim()">{{busy?'保存中…':editing?'保存修改':'保存记忆项'}}</button>
                  <button v-if="editing" type="button" class="secondary" @click="cancelManualEdit">取消修改</button>
                </div>
              </form>
            </section>
          </div>
        </details>
      </div>
    </div>
  </section>
</template>

<style scoped>
.memory-document-workspace {
  display: grid;
  grid-template-columns: minmax(200px, 240px) minmax(0, 1fr);
  gap: var(--space-6);
  max-width: 1480px;
  margin: 0 auto;
  padding: var(--space-3) 0 var(--space-8);
  align-items: start;
  color: var(--ink);
}

/* ── Sticky Archive Sidebar ───────────────────────────────── */
.memory-folder-tree {
  position: sticky;
  top: calc(var(--topbar-h) + var(--space-5));
  display: grid;
  align-content: start;
  gap: var(--space-5);
  min-width: 0;
  padding: var(--space-4) var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-lg);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
  transition: border-color var(--motion-control) var(--motion-ease), box-shadow var(--motion-control) var(--motion-ease);
}
.memory-folder-tree:hover {
  border-color: var(--line);
  box-shadow: var(--shadow-sm);
}
.memory-folder-tree h2 {
  margin: 0;
  padding: 0 var(--space-3);
  font-size: var(--text-md);
  font-weight: 700;
  letter-spacing: -.02em;
  color: var(--ink);
}
.memory-folder-group {
  display: grid;
  gap: 4px;
  min-width: 0;
}
.memory-folder-group strong {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  padding: var(--space-1) var(--space-3);
  font-size: var(--text-xs);
  font-weight: 650;
  letter-spacing: .04em;
  color: var(--ink-3);
}
.memory-folder-tree button,
.memory-folder-tree a {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  width: 100%;
  min-height: 38px;
  padding: var(--space-2) var(--space-3);
  border: 1px solid transparent;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-2);
  text-align: left;
  text-decoration: none;
  font: inherit;
  font-size: var(--text-sm);
  font-weight: 500;
  cursor: pointer;
  transition:
    background-color var(--dur-fast) var(--ease),
    border-color var(--dur-fast) var(--ease),
    color var(--dur-fast) var(--ease),
    box-shadow var(--dur-fast) var(--ease),
    transform var(--dur-fast) var(--ease);
}
.memory-folder-tree button span,
.memory-folder-tree a span {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  transition: transform var(--motion-control) var(--motion-ease);
}
.memory-folder-tree button small {
  margin-left: auto;
  padding: 1px 7px;
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.memory-folder-tree button.active,
.memory-folder-tree button[aria-current=page] {
  border-color: var(--signal-line);
  background: var(--signal-soft);
  color: var(--signal-ink);
  font-weight: 650;
  box-shadow: var(--shadow-xs);
}
.memory-folder-tree button.active small,
.memory-folder-tree button[aria-current=page] small {
  background: var(--surface);
  color: var(--signal-ink);
}
.memory-folder-tree button:hover:not(.active),
.memory-folder-tree a:hover {
  background: var(--surface-2);
  color: var(--ink);
}
.memory-folder-tree button:hover span,
.memory-folder-tree a:hover span {
  transform: translateX(2px);
}
.memory-folder-tree button:active {
  transform: scale(.98);
}
.memory-folder-tree button:focus-visible,
.memory-folder-tree a:focus-visible,
.memory-folder-more summary:focus-visible,
.archive-focus summary:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}
.memory-folder-more {
  border-top: 1px solid var(--line-soft);
  padding-top: var(--space-3);
}
.memory-folder-more > summary {
  cursor: pointer;
  padding: var(--space-2) var(--space-3);
  border-radius: var(--radius-sm);
  color: var(--ink-3);
  font-size: var(--text-sm);
  font-weight: 550;
  transition: background-color var(--dur-fast) var(--ease), color var(--dur-fast) var(--ease);
}
.memory-folder-more > summary:hover {
  background: var(--surface-2);
  color: var(--ink);
}
.memory-folder-more-body {
  display: grid;
  gap: 4px;
  margin-top: var(--space-2);
  animation: memory-reveal var(--motion-control) var(--motion-ease) both;
}
.archive-focus {
  margin-top: var(--space-2);
  padding: var(--space-2);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface-2);
}
.archive-focus > summary {
  padding: var(--space-1) var(--space-2);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
}
.archive-focus-form {
  display: grid;
  gap: var(--space-2);
  margin-top: var(--space-2);
}
.archive-focus textarea {
  width: 100%;
  min-width: 0;
  resize: vertical;
  font: inherit;
  font-size: var(--text-xs);
  padding: var(--space-2);
}
.archive-focus-form button {
  justify-content: center;
  min-height: 34px;
  border: 1px solid var(--line);
  background: var(--surface);
  color: var(--accent-ink);
  font-weight: 600;
}

/* ── Main Document Reader ─────────────────────────────────── */
.memory-document-reader {
  min-width: 0;
  min-height: 75vh;
  padding: var(--space-6) var(--space-8);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-xl);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
}
.memory-document-header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-4);
  padding-bottom: var(--space-5);
  border-bottom: 1px solid var(--line-soft);
}
.memory-document-heading {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
  min-width: 0;
}
.memory-document-header h1 {
  margin: 0;
  font-size: var(--text-3xl);
  font-weight: 720;
  letter-spacing: -.035em;
  line-height: 1.25;
}
.memory-document-count {
  display: inline-flex;
  align-items: center;
  align-self: flex-start;
  margin: 0;
  padding: 2px var(--space-3);
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  font-size: var(--text-xs);
  font-weight: 600;
  color: var(--ink-3);
  font-variant-numeric: tabular-nums;
}
.memory-document-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
  align-items: center;
}
.memory-document-actions button,
.memory-document-actions .memory-document-download {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-height: 38px;
  padding: 0 var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink-2);
  font: inherit;
  font-size: var(--text-sm);
  font-weight: 550;
  cursor: pointer;
  text-decoration: none;
  transition:
    border-color var(--dur-fast) var(--ease),
    background-color var(--dur-fast) var(--ease),
    color var(--dur-fast) var(--ease),
    box-shadow var(--dur-fast) var(--ease),
    transform var(--dur-fast) var(--ease);
}
.memory-document-actions button:hover:not(:disabled),
.memory-document-actions .memory-document-download:hover {
  border-color: var(--line-strong);
  background: var(--surface-2);
  color: var(--ink);
}
.memory-document-actions button:active:not(:disabled),
.memory-document-actions .memory-document-download:active {
  transform: scale(.98);
}
.memory-document-actions button.primary {
  border-color: var(--accent);
  background: var(--accent);
  color: var(--on-accent);
  font-weight: 600;
  box-shadow: var(--shadow-xs);
}
.memory-document-actions button.primary:hover:not(:disabled) {
  border-color: var(--accent-hover);
  background: var(--accent-hover);
  color: var(--on-accent);
  box-shadow: var(--shadow-sm);
}
.memory-document-actions button:disabled { opacity: .5; cursor: default; }

.memory-reader-stage {
  display: grid;
  gap: var(--space-4);
}

/* ── Recent Overview ("我最近怎么样") ─────────────────────── */
.memory-now {
  display: grid;
  gap: var(--space-8);
  padding: var(--space-6) 0 var(--space-4);
  animation: memory-section-enter var(--motion-panel) var(--motion-ease) both;
}
.memory-profile {
  display: grid;
  gap: var(--space-4);
}
.memory-profile-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-2) var(--space-4);
}
.memory-profile h2,
.memory-profile h3,
.memory-period h2,
.memory-period h3 { margin: 0; }
.memory-profile h2 {
  font-size: var(--text-xl);
  font-weight: 700;
  letter-spacing: -.02em;
}
.memory-profile-date {
  padding: 2px var(--space-3);
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 550;
  font-variant-numeric: tabular-nums;
}
.memory-profile-prose {
  margin: 0;
  max-width: 68ch;
  color: var(--ink-2);
  line-height: var(--leading-read);
  font-size: var(--text-read);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.memory-profile-overview {
  color: var(--ink);
}
.memory-profile-domains {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-4);
  margin-top: var(--space-2);
}
.memory-domain-card {
  display: flex;
  flex-direction: column;
  gap: var(--space-3);
  min-width: 0;
  padding: var(--space-5);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-lg);
  background: var(--brand-paper);
  transition:
    border-color var(--motion-control) var(--motion-ease),
    box-shadow var(--motion-panel) var(--motion-ease),
    transform var(--motion-panel) var(--motion-ease);
}
.memory-domain-card:hover {
  border-color: var(--line);
  box-shadow: var(--shadow-card-lift);
  transform: translateY(-2px);
}
.memory-domain-card h3 {
  font-size: var(--text-lg);
  font-weight: 680;
  letter-spacing: -.015em;
  color: var(--ink);
}
.memory-domain-card .profile-evidence {
  margin-top: auto;
  padding-top: var(--space-1);
}
.memory-detail-disclosure {
  grid-column: 1 / -1;
}
.memory-detail-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-3);
  margin-top: var(--space-3);
  animation: memory-reveal var(--motion-control) var(--motion-ease) both;
}
.memory-detail-domain {
  display: grid;
  gap: var(--space-2);
  min-width: 0;
  padding: var(--space-4);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface-2);
}
.memory-detail-domain h3 {
  font-size: var(--text-md);
  font-weight: 650;
  color: var(--ink);
}

/* ── Disclosure Chips ("综合依据" / "查看依据" / "生活资料" / "数据明细") */
.profile-evidence {
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.profile-evidence > summary {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-pill);
  background: var(--surface-2);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
  list-style: none;
  transition:
    border-color var(--dur-fast) var(--ease),
    background-color var(--dur-fast) var(--ease),
    color var(--dur-fast) var(--ease);
}
.profile-evidence > summary::-webkit-details-marker { display: none; }
.profile-evidence > summary::before {
  content: '▸';
  display: inline-block;
  color: var(--ink-3);
  transition: transform var(--motion-control) var(--motion-ease), color var(--dur-fast) var(--ease);
}
.profile-evidence[open] > summary::before {
  transform: rotate(90deg);
  color: var(--signal-ink);
}
.profile-evidence > summary:hover {
  border-color: var(--line-strong);
  background: var(--surface-3);
  color: var(--ink);
}
.profile-evidence[open] > summary {
  border-color: var(--signal-line);
  background: var(--signal-soft);
  color: var(--signal-ink);
}
.profile-evidence-links {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
  margin-top: var(--space-3);
  animation: memory-reveal var(--motion-control) var(--motion-ease) both;
}
.profile-evidence a {
  display: inline-flex;
  align-items: center;
  padding: 4px var(--space-3);
  border: 1px solid var(--accent-line);
  border-radius: var(--radius-pill);
  background: var(--accent-soft);
  color: var(--accent-ink);
  font-size: var(--text-xs);
  font-weight: 550;
  text-decoration: none;
  transition: background-color var(--dur-fast) var(--ease), border-color var(--dur-fast) var(--ease), transform var(--dur-fast) var(--ease);
}
.profile-evidence a:hover {
  border-color: var(--accent);
  background: var(--accent-soft-2);
  transform: translateY(-1px);
}
.profile-evidence-plain {
  display: inline-flex;
  align-items: center;
  padding: 4px var(--space-3);
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  color: var(--ink-2);
  font-size: var(--text-xs);
}

/* ── Historical Synthesis ("我的变化" / 历史综合认识) ─────── */
.memory-historical {
  display: grid;
  gap: var(--space-4);
  padding-top: var(--space-6);
  border-top: 1px solid var(--line-soft);
}
.memory-historical h2 {
  margin: 0;
  font-size: var(--text-xl);
  font-weight: 700;
  letter-spacing: -.02em;
}
.memory-now-section-title {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--space-3);
}
.memory-now-section-title span {
  color: var(--ink-3);
  font-size: var(--text-xs);
}
.memory-now-empty {
  margin: 0;
  color: var(--ink-3);
  font-size: var(--text-sm);
  line-height: 1.65;
}
.memory-pending-pill {
  display: inline-flex;
  align-items: center;
  justify-self: start;
  padding: 4px var(--space-3);
  border: 1px solid var(--signal-line);
  border-radius: var(--radius-pill);
  background: var(--signal-soft);
  color: var(--signal-ink);
  font-size: var(--text-xs);
  font-weight: 600;
}
.memory-now-error {
  margin: 0;
  color: var(--danger);
  font-size: var(--text-sm);
}
.memory-now-list {
  display: grid;
  gap: var(--space-5);
}
.memory-history-period {
  display: grid;
  gap: var(--space-3);
  padding-top: 0;
  border-top: 0;
}
.memory-history-period > h3 {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  font-size: var(--text-xs);
  font-weight: 650;
  letter-spacing: .05em;
  color: var(--ink-3);
}
.memory-history-cards {
  display: grid;
  gap: var(--space-3);
  padding-left: var(--space-4);
  border-left: 2px solid var(--line);
}
.memory-now-item {
  display: grid;
  gap: var(--space-3);
  padding: var(--space-4) var(--space-5);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-lg);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
  transition:
    border-color var(--motion-control) var(--motion-ease),
    box-shadow var(--motion-panel) var(--motion-ease),
    transform var(--motion-panel) var(--motion-ease);
}
.memory-now-item:hover {
  border-color: var(--line);
  box-shadow: var(--shadow-card-lift);
  transform: translateY(-2px);
}
.memory-now-item-head {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.memory-topic-chip {
  padding: 2px var(--space-3);
  border-radius: var(--radius-pill);
  background: var(--signal-soft);
  color: var(--signal-ink);
  font-size: var(--text-xs);
  font-weight: 650;
  overflow-wrap: anywhere;
}
.memory-now-item time {
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-variant-numeric: tabular-nums;
}
.memory-historical-claim {
  margin: 0;
  max-width: 68ch;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  color: var(--ink);
  line-height: var(--leading-read);
  font-size: var(--text-read);
}
.memory-now-evidence {
  justify-self: start;
}
.memory-life-sources {
  display: grid;
  gap: var(--space-2);
  margin-top: var(--space-3);
  animation: memory-reveal var(--motion-control) var(--motion-ease) both;
}
.memory-life-source {
  display: grid;
  gap: var(--space-2);
  padding: var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface-2);
}
.memory-life-source-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.memory-life-source-range {
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-variant-numeric: tabular-nums;
}
.memory-purchase-clues {
  margin: 0;
  padding-left: var(--space-5);
  color: var(--ink-2);
  font-size: var(--text-xs);
  line-height: 1.7;
  overflow-wrap: anywhere;
}

/* ── Topic Review Drawer ("按主题回看") ───────────────────── */
.memory-topic-drawer {
  padding-top: var(--space-4);
  border-top: 1px solid var(--line-soft);
}
.memory-topic-drawer-body {
  display: grid;
  gap: var(--space-4);
  margin-top: var(--space-3);
  padding: var(--space-4);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-lg);
  background: var(--surface-2);
  animation: memory-reveal var(--motion-control) var(--motion-ease) both;
}
.memory-record-search {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  max-width: 660px;
}
.memory-record-search label {
  display: flex;
  align-items: center;
  flex: 1;
  gap: var(--space-2);
  min-width: 0;
  padding: 0 var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface);
  color: var(--ink-3);
  transition: border-color var(--dur-fast) var(--ease), box-shadow var(--dur-fast) var(--ease);
}
.memory-record-search input {
  flex: 1;
  min-width: 0;
  min-height: 38px;
  border: 0;
  outline: 0;
  background: transparent;
  color: var(--ink);
  font: inherit;
  font-size: var(--text-sm);
}
.memory-record-search:focus-within label {
  border-color: var(--accent);
  box-shadow: var(--ring);
}
.memory-record-search .secondary {
  min-height: 38px;
  padding: 0 var(--space-3);
  white-space: nowrap;
}

/* ── Document Archive ("记忆资料库") ──────────────────────── */
.memory-panel.memory-list {
  min-width: 0;
  animation: memory-section-enter var(--motion-panel) var(--motion-ease) both;
}
.memory-document-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-3);
  padding: var(--space-5) 0 var(--space-2);
}
.memory-facet-pills {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
  padding: 4px;
  border-radius: var(--radius-md);
  background: var(--surface-3);
}
.memory-facet-pills button {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  min-height: 32px;
  padding: 0 var(--space-3);
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-3);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 550;
  cursor: pointer;
  transition:
    background-color var(--motion-control) var(--motion-ease),
    color var(--motion-control) var(--motion-ease),
    box-shadow var(--motion-control) var(--motion-ease),
    transform var(--dur-fast) var(--ease);
}
.memory-facet-pills button:hover:not([aria-pressed='true']) {
  color: var(--ink);
}
.memory-facet-pills button:active {
  transform: scale(.97);
}
.memory-facet-pills button[aria-pressed='true'] {
  background: var(--surface);
  color: var(--signal-ink);
  font-weight: 650;
  box-shadow: var(--shadow-xs);
}
.memory-command-tools {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
  flex: 1 1 280px;
  justify-content: flex-end;
  min-width: 0;
}
.memory-search {
  display: flex;
  align-items: center;
  flex: 1 1 200px;
  min-width: 0;
  gap: var(--space-2);
  padding: 0 var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-pill);
  background: var(--surface-2);
  color: var(--ink-3);
  transition: border-color var(--dur-fast) var(--ease), background-color var(--dur-fast) var(--ease), box-shadow var(--dur-fast) var(--ease);
}
.memory-search:hover {
  border-color: var(--line-strong);
}
.memory-search input {
  flex: 1;
  min-width: 0;
  min-height: 36px;
  border: 0;
  outline: 0;
  background: transparent;
  color: var(--ink);
  font: inherit;
  font-size: var(--text-sm);
}
.memory-search:focus-within {
  border-color: var(--accent);
  background: var(--surface);
  box-shadow: var(--ring);
}
.memory-review-toggle,
.memory-refresh {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-height: 36px;
  padding: 0 var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-pill);
  background: var(--surface);
  color: var(--ink-2);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 550;
  white-space: nowrap;
  cursor: pointer;
  transition:
    border-color var(--dur-fast) var(--ease),
    background-color var(--dur-fast) var(--ease),
    color var(--dur-fast) var(--ease),
    transform var(--dur-fast) var(--ease);
}
.memory-review-toggle:hover,
.memory-refresh:hover:not(:disabled) {
  border-color: var(--line-strong);
  background: var(--surface-2);
  color: var(--ink);
}
.memory-review-toggle:active,
.memory-refresh:active:not(:disabled) {
  transform: scale(.97);
}
.memory-review-toggle[aria-pressed='true'] {
  border-color: var(--warning-line);
  background: var(--warning-bg);
  color: var(--warning);
  font-weight: 650;
}
.memory-refresh.is-loading svg {
  animation: memory-spin .9s linear infinite;
}

.memory-list-meta {
  padding: var(--space-2) 0 var(--space-3);
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-variant-numeric: tabular-nums;
}
.memory-focus-notice {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-3);
  margin-top: var(--space-4);
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--signal-line);
  border-radius: var(--radius-md);
  background: var(--signal-soft);
  font-size: var(--text-sm);
  color: var(--signal-ink);
}

.memory-entry-list {
  display: grid;
  gap: var(--space-5);
}
.memory-period {
  padding-top: var(--space-4);
  border-top: 1px solid var(--line-soft);
}
.memory-archive-period {
  display: grid;
  gap: var(--space-3);
}
.memory-archive-period:first-child {
  padding-top: var(--space-1);
  border-top: 0;
}
.memory-period > h2 {
  font-size: var(--text-xs);
  font-weight: 680;
  letter-spacing: .05em;
  color: var(--ink-3);
}
.memory-period-items {
  display: grid;
  gap: var(--space-3);
}
.memory-entry {
  padding: var(--space-5);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-lg);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
  scroll-margin-top: calc(var(--topbar-h) + var(--space-6));
  transition:
    border-color var(--motion-control) var(--motion-ease),
    box-shadow var(--motion-panel) var(--motion-ease),
    background-color var(--motion-control) var(--motion-ease),
    transform var(--motion-panel) var(--motion-ease);
}
.memory-entry:hover {
  border-color: var(--line);
  box-shadow: var(--shadow-card-lift);
}
.memory-entry:focus { outline: none; }
.memory-entry:focus-visible,
.memory-entry-focused {
  border-color: var(--signal-line);
  background: color-mix(in srgb, var(--signal-soft) 32%, var(--surface));
  outline: 2px solid var(--signal-line);
  outline-offset: 2px;
}
.memory-entry-focused {
  animation: memory-focus-pulse 1.5s var(--motion-ease) 1;
}
.memory-entry-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
  font-size: var(--text-xs);
  color: var(--ink-3);
  line-height: 1.5;
}
.memory-entry-date {
  font-variant-numeric: tabular-nums;
}
.memory-entry-warning {
  font-size: var(--text-xs);
  color: var(--warning);
}
.memory-warning-pill {
  display: inline-flex;
  align-items: center;
  padding: 2px var(--space-2);
  border: 1px solid var(--warning-line);
  border-radius: var(--radius-pill);
  background: var(--warning-bg);
  color: var(--warning);
  font-weight: 600;
}
.memory-claim {
  margin: var(--space-3) 0;
  max-width: 68ch;
  color: var(--ink);
  font-size: var(--text-read);
  line-height: var(--leading-read);
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.memory-entry-details {
  margin-top: var(--space-2);
}
.memory-entry-details > summary {
  display: inline-flex;
  align-items: center;
  gap: var(--space-1);
  list-style: none;
  padding: 4px var(--space-2);
  margin-left: calc(var(--space-2) * -1);
  border-radius: var(--radius-sm);
  color: var(--ink-3);
  cursor: pointer;
  font-size: var(--text-xs);
  font-weight: 550;
  transition: background-color var(--dur-fast) var(--ease), color var(--dur-fast) var(--ease);
}
.memory-entry-details > summary::-webkit-details-marker { display: none; }
.memory-entry-details > summary:hover {
  background: var(--surface-2);
  color: var(--ink);
}
.memory-entry-details > summary svg {
  transition: transform var(--motion-control) var(--motion-ease);
}
.memory-entry-details[open] > summary {
  color: var(--accent-ink);
}
.memory-entry-details[open] > summary svg {
  transform: rotate(90deg);
}
.memory-entry-inspector {
  display: grid;
  gap: var(--space-3);
  margin-top: var(--space-3);
  padding: var(--space-4);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface-2);
  color: var(--ink-2);
  font-size: var(--text-sm);
  animation: memory-reveal var(--motion-control) var(--motion-ease) both;
}
.memory-entry-inspector p { margin: 0; line-height: 1.7; overflow-wrap: anywhere; }
.memory-entry-inspector blockquote {
  margin: 0;
  padding: var(--space-3);
  border-left: 3px solid var(--signal-line);
  border-radius: var(--radius-xs);
  background: var(--surface);
  white-space: pre-wrap;
  line-height: 1.7;
}
.memory-entry-actions {
  display: flex;
  gap: var(--space-2);
  justify-content: flex-end;
  padding-top: var(--space-2);
  border-top: 1px solid var(--line-soft);
}
.memory-entry-actions button {
  min-height: 34px;
  padding: 0 var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--accent-ink);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 600;
  cursor: pointer;
  transition: border-color var(--dur-fast) var(--ease), background-color var(--dur-fast) var(--ease), transform var(--dur-fast) var(--ease);
}
.memory-entry-actions button:hover:not(:disabled) {
  border-color: var(--accent-line);
  background: var(--accent-soft);
}
.memory-entry-actions button:last-child { color: var(--ink-3); }
.memory-entry-actions button:last-child:hover:not(:disabled) {
  border-color: var(--line-strong);
  background: var(--surface-3);
  color: var(--ink);
}
.memory-entry-actions button:active:not(:disabled) { transform: scale(.97); }

.memory-state {
  display: grid;
  gap: var(--space-3);
  justify-items: start;
  padding: var(--space-8) var(--space-5);
  border: 1px dashed var(--line);
  border-radius: var(--radius-lg);
  background: var(--surface-2);
  color: var(--ink-2);
}
.memory-state strong { font-size: var(--text-md); color: var(--ink); }
.memory-state p { margin: 0; color: var(--ink-3); font-size: var(--text-sm); }
.memory-state button,
.memory-focus-notice button {
  min-height: 36px;
  padding: 0 var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--accent-ink);
  font-weight: 600;
}
.memory-state-mark {
  width: 28px;
  height: 3px;
  border-radius: var(--radius-pill);
  background: var(--signal);
  animation: memory-pulse-bar 1.2s var(--motion-ease) infinite;
}

.memory-more {
  display: flex;
  justify-content: center;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
  width: 100%;
  min-height: 44px;
  margin-top: var(--space-5);
  border: 1px solid var(--line);
  border-radius: var(--radius-md);
  background: var(--surface-2);
  color: var(--accent-ink);
  font-size: var(--text-sm);
  font-weight: 600;
  cursor: pointer;
  transition: border-color var(--dur-fast) var(--ease), background-color var(--dur-fast) var(--ease), box-shadow var(--dur-fast) var(--ease), transform var(--dur-fast) var(--ease);
}
.memory-more:hover:not(:disabled) {
  border-color: var(--accent-line);
  background: var(--accent-soft);
  box-shadow: var(--shadow-xs);
}
.memory-more:active:not(:disabled) { transform: scale(.99); }
.memory-more span { color: var(--ink-3); font-size: var(--text-xs); font-weight: 500; }

.memory-manual-tools {
  margin-top: var(--space-8);
  padding-top: var(--space-4);
  border-top: 1px solid var(--line-soft);
}
.memory-manual-tools > summary { cursor: pointer; color: var(--ink-3); font-size: var(--text-sm); font-weight: 550; }
.memory-columns { max-width: 760px; margin-top: var(--space-5); }
.memory-columns .memory-panel {
  padding: var(--space-5);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-lg);
  background: var(--surface-2);
}
.memory-panel h3 { margin: 0 0 var(--space-4); font-size: var(--text-lg); }
.memory-panel form,
.memory-panel label { display: grid; gap: var(--space-2); }
.memory-panel form { gap: var(--space-4); }
.memory-panel label { font-size: var(--text-sm); font-weight: 600; color: var(--ink-2); }
.memory-panel input,
.memory-panel select,
.memory-panel textarea {
  box-sizing: border-box;
  width: 100%;
  padding: var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  background: var(--surface);
  color: var(--ink);
  font: inherit;
  font-size: var(--text-sm);
}
.memory-panel textarea { resize: vertical; }
.memory-actions { display: flex; flex-wrap: wrap; gap: var(--space-2); }
.memory-hint { font-size: var(--text-xs); line-height: 1.6; color: var(--ink-3); }
.memory-panel .secondary,
.memory-panel .primary { min-height: 38px; padding: 0 var(--space-4); }

.focus-note-list {
  display: grid;
  gap: 0;
  margin: var(--space-2) 0 0;
  padding: 0;
  list-style: none;
}
.focus-note-list li {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: var(--space-2);
  align-items: start;
  padding: var(--space-2) 0;
  border-top: 1px solid var(--line-soft);
  font-size: var(--text-xs);
  line-height: 1.55;
  color: var(--ink-2);
}
.focus-note-list span { overflow-wrap: anywhere; }
.focus-note-list .focus-note-delete {
  width: auto;
  min-height: 28px;
  padding: 0 var(--space-2);
  border: 1px solid var(--line);
  border-radius: var(--radius-xs);
  background: var(--surface);
  color: var(--ink-3);
  font-size: var(--text-xs);
}
.focus-note-list .focus-note-delete:hover:not(:disabled) {
  border-color: var(--danger-line);
  background: var(--danger-bg);
  color: var(--danger);
}

/* ── Transitions & Keyframes ──────────────────────────────── */
.memory-banner-enter-active,
.memory-banner-leave-active {
  transition: opacity var(--motion-control) var(--motion-ease), transform var(--motion-control) var(--motion-ease);
}
.memory-banner-enter-from,
.memory-banner-leave-to {
  opacity: 0;
  transform: translateY(-6px);
}

.memory-card-list-enter-active,
.memory-card-list-leave-active {
  transition: opacity var(--motion-control) var(--motion-ease), transform var(--motion-control) var(--motion-ease);
}
.memory-card-list-enter-from {
  opacity: 0;
  transform: translateY(8px);
}
.memory-card-list-leave-to {
  opacity: 0;
  transform: translateY(-4px);
}
.memory-card-list-move {
  transition: transform var(--motion-panel) var(--motion-ease);
}

.memory-note-list-enter-active,
.memory-note-list-leave-active {
  transition: opacity var(--motion-control) var(--motion-ease), transform var(--motion-control) var(--motion-ease);
}
.memory-note-list-enter-from,
.memory-note-list-leave-to {
  opacity: 0;
  transform: translateY(-4px);
}

@keyframes memory-section-enter {
  from { opacity: 0; transform: translateY(6px); }
  to { opacity: 1; transform: translateY(0); }
}
@keyframes memory-reveal {
  from { opacity: 0; transform: translateY(-4px); }
  to { opacity: 1; transform: translateY(0); }
}
@keyframes memory-focus-pulse {
  0% { box-shadow: var(--shadow-inspected-signal); }
  55% { box-shadow: var(--shadow-card-lift); }
  100% { box-shadow: var(--shadow-xs); }
}
@keyframes memory-spin {
  to { transform: rotate(360deg); }
}
@keyframes memory-pulse-bar {
  0%, 100% { opacity: .4; transform: scaleX(.85); }
  50% { opacity: 1; transform: scaleX(1.15); }
}

/* ── Responsive Breakpoints ───────────────────────────────── */
@media (max-width: 1120px) {
  .memory-document-workspace {
    grid-template-columns: minmax(180px, 216px) minmax(0, 1fr);
    gap: var(--space-4);
  }
  .memory-document-reader { padding: var(--space-5); }
  .memory-profile-domains,
  .memory-detail-grid { grid-template-columns: 1fr; }
}
@media (max-width: 760px) {
  .memory-document-workspace {
    display: flex;
    flex-direction: column;
    gap: var(--space-3);
    padding: 0;
  }
  .memory-folder-tree {
    position: static;
    display: flex;
    align-items: center;
    gap: var(--space-2);
    width: 100%;
    padding: var(--space-2);
    border-radius: var(--radius-md);
    overflow-x: auto;
    overscroll-behavior-x: contain;
  }
  .memory-folder-tree h2,
  .memory-folder-group strong { display: none; }
  .memory-folder-group {
    display: flex;
    gap: var(--space-1);
    flex: none;
  }
  .memory-folder-tree button,
  .memory-folder-tree a {
    width: auto;
    min-height: 36px;
    padding: 0 var(--space-2);
    gap: 5px;
    font-size: var(--text-xs);
    white-space: nowrap;
    flex: none;
  }
  .memory-folder-tree button span,
  .memory-folder-tree a span { flex: none; }
  .memory-folder-tree button small { display: none; }
  .memory-folder-more {
    border: 0;
    padding: 0;
    flex: none;
  }
  .memory-folder-more > summary {
    min-height: 36px;
    padding: var(--space-1) var(--space-2);
    font-size: var(--text-xs);
    white-space: nowrap;
  }
  .memory-document-reader {
    width: 100%;
    box-sizing: border-box;
    padding: var(--space-4);
    border-radius: var(--radius-lg);
  }
  .memory-document-header {
    gap: var(--space-3);
    padding-bottom: var(--space-4);
  }
  .memory-document-header h1 { font-size: var(--text-2xl); }
  .memory-document-actions { width: 100%; }
  .memory-document-actions button,
  .memory-document-actions .memory-document-download {
    flex: 1 1 auto;
    justify-content: center;
  }
  .memory-document-toolbar { gap: var(--space-2); }
  .memory-facet-pills { width: 100%; }
  .memory-command-tools {
    width: 100%;
    flex-basis: 100%;
    justify-content: flex-start;
  }
  .memory-search { flex: 1 1 100%; }
  .memory-claim { font-size: var(--text-md); }
  .memory-entry { padding: var(--space-4); }
  .memory-entry-inspector { padding: var(--space-3); }
  .memory-columns .memory-panel { padding: var(--space-3); }
  .memory-now { padding: var(--space-4) 0; gap: var(--space-6); }
  .memory-domain-card { padding: var(--space-4); }
  .memory-history-cards { padding-left: var(--space-3); }
  .memory-now-item { padding: var(--space-4); }
  .memory-record-search {
    align-items: stretch;
    flex-direction: column;
  }
  .memory-record-search .secondary { width: 100%; }
}

@media (prefers-reduced-motion: reduce) {
  .memory-now,
  .memory-panel.memory-list,
  .memory-folder-more-body,
  .memory-detail-grid,
  .profile-evidence-links,
  .memory-life-sources,
  .memory-topic-drawer-body,
  .memory-entry-inspector,
  .memory-entry-focused,
  .memory-refresh.is-loading svg,
  .memory-state-mark {
    animation: none;
  }
  .memory-folder-tree,
  .memory-folder-tree button,
  .memory-folder-tree a,
  .memory-folder-tree button span,
  .memory-folder-tree a span,
  .memory-document-actions button,
  .memory-document-actions .memory-document-download,
  .memory-domain-card,
  .memory-now-item,
  .memory-entry,
  .memory-entry-details > summary svg,
  .profile-evidence > summary::before,
  .profile-evidence a,
  .memory-facet-pills button,
  .memory-review-toggle,
  .memory-refresh,
  .memory-more,
  .memory-banner-enter-active,
  .memory-banner-leave-active,
  .memory-card-list-enter-active,
  .memory-card-list-leave-active,
  .memory-card-list-move,
  .memory-note-list-enter-active,
  .memory-note-list-leave-active {
    transition: none;
  }
  .memory-domain-card:hover,
  .memory-now-item:hover,
  .memory-folder-tree button:hover span,
  .memory-folder-tree a:hover span,
  .profile-evidence a:hover {
    transform: none;
  }
}
</style>
