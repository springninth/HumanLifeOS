<script setup lang="ts">
import {defineAsyncComponent, computed, nextTick, onMounted, onUnmounted, ref, watch} from 'vue'
import {associationOriginLabel,type DayWorkAssociations} from './association-origin'
import {objectHash,editorHash} from './route'
import {hasReadingPosition,restoreReadingPosition} from './reading-return'
import {request,mutate,ApiError} from './api'
import {draftRecoveryText,recoveryForError,type AiRecovery} from './ai-recovery'
import MarkdownReader from './MarkdownReader.vue'
import AnalysisHistoryPanel from './AnalysisHistoryPanel.vue'
import {exactTextHash,replacesAnalysisOnPaste,type AnalysisGenerationContext,type AnalysisGenerationRead,type AnalysisGenerationCurrent} from './analysis-history'
const RichDocumentReader=defineAsyncComponent(()=>import('./RichDocumentReader.vue'))
import ManualFinancePanel from './ManualFinancePanel.vue'
import DayExperienceLinks from './DayExperienceLinks.vue'
import HealthDaySummary from './HealthDaySummary.vue'
import HealthDayPicker from './HealthDayPicker.vue'
import {peekDayContext,readDayContext,invalidateDayContexts} from './day-context-cache'
import DayWritingJournal, {type DayWriting,type WritingEntry} from './DayWritingJournal.vue'

type Batch={id:string;source_batch:string;group_count:number;observation_count:number;file_count:number}
type Counts={source_diaries:number;manual_journals:number;captures:number;daily_events:number;planned_tasks:number;completed_tasks:number;collections:number;finance_groups:number;finance_manual_records?:number;app_activity?:number}
type Day=Counts & {date:string}
type Range={mode:'evidence_coverage_only';from:string;to:string;totals:Counts & {evidence_days:number};days:Day[]}
type SourceReviewState='none'|'current'|'changed'|'deleted'|'untracked'
type Evidence={work_associations?:DayWorkAssociations;source_type:string;id:string;label:string;title?:string;text?:string;body?:string;category?:string;event_date?:string;source_capture_id?:string|null;collection_id?:string|null;reference?:string;revision?:number;status?:string;planned_date?:string;project_id?:string|null;project_title?:string|null;amount?:number|null;kind?:string|null;note?:string|null;kind_label?:string|null;image_count?:number;cover_image_id?:string|null;finance_batch_id?:string;finance_group_id?:string;occurred_on?:string;date_basis?:'user_supplied'|'source_date';source_label?:string;source_review_state?:SourceReviewState;source_capture_revision?:number|null;source_current_revision?:number|null;source_excerpt?:string|null}
type DailyEvent={id:string;event_date:string;category:string;title:string;body:string;status:string;revision:number;project_id:string|null;source_capture_id:string|null;collection_id:string|null;source_review_state?:SourceReviewState;source_capture_revision?:number|null;source_current_revision?:number|null;source_excerpt?:string|null}
type ProjectOption={id:string;title:string}
type FinanceSummary={total:number;shown:number;truncated:boolean}
type FinanceDaySummary={date:string;batch_id:string|null;available:boolean;mode:string;summary:{candidate_expense:number|null;candidate_expense_group_count:number;confirmed_expense:null;group_count:number;excluded_group_count:number};categories:{key:string;amount:number;group_count:number;group_ids:string[]}[];merchants:{key:string;amount:number;group_count:number;group_ids:string[]}[];exclusions:{reason:string;label:string;group_count:number;amount:number;amount_known_group_count:number;group_ids:string[]}[];items:{id:string;time:string|null;merchant:string;description:string|null;description_source:string|null;category:string;amount:number;classification:string;reason:string|null;platform:string|null;review_status:string|null;observation_count:number}[];shown:number;total:number;truncated:boolean;note:string}
type FinanceAnalysisSlice={daily:{key:string;amount:number;group_count:number}[]}
type DayLedger={summary:{gross_expense:number;refund_income:number;net_expense:number;event_count:number;pending_group_count:number};items:{id:string;group_id:string;kind:string;origin?:string;event_date:string;amount:number;title:string;category:string;revision:number}[]}
type HealthReference={id:string;version:string}
type DayResponse={date:string;evidence:Evidence[];finance:FinanceSummary|null;health_refs?:HealthReference[]}
type FinanceDay={date:string;group_count:number;ambiguous_count:number}
type DayBatch={id:string;source_batch:string;day_group_count:number}
type DisplayEntry={key:string;item:Evidence;category:string;heading:string;body:string;derived:boolean;sourceStatement?:string}
type DaySection={key:string;label:string;entries:DisplayEntry[]}
type DayAnalysis={body:string;context_text:string;source_label:string;revision:number;generation_context?:AnalysisGenerationContext|null}
type DayMemoryContext={date:string;context_text:string;context_hash:string;selected_count:number;excluded_needs_review:number;omitted_budget_or_limit:number;candidate_window_truncated:boolean;items?:{claim:string;kind:string;memory_reference:string;source_reference:string}[]}
type NarrativeDraft=DayAnalysis & {updated_at?:string}
type AnalysisProvider={provider:'codex_chatgpt'|'openai_compatible'|'antigravity_cli';model?:string;connected:boolean;reason:string}
type CollectionImage={id:string;filename:string}
type SourceReference={id:string;source_id:string;relative_path:string;bytes:number;locator:string|null;status:string}
type ManicTimeDay={date:string;available:boolean;total_seconds:number;applications:{common_id:number;name:string;seconds:number}[];hours:{hour_local:string;seconds:number}[];imported_at:string|null;source_version:string|null;note:string}
type ManicTimeSyncStatus={receipt:{state:string;message?:string;last_attempt_at?:string;last_success_at?:string;last_finished_at?:string;last_result?:string;source_coverage?:{reported_days?:number|null;synced_days?:number;first_date?:string|null;last_date?:string|null}};stored_coverage:{synced_days:number;first_date:string|null;last_date:string|null;last_imported_at:string|null};check_starting:boolean}
type SteamLocalDay={date:string;available:boolean;items:{account:string;appid:number;name:string;last_played_at:string|null;observed_at:string|null}[];note:string}
type SteamLocalDays={items:{date:string;count:number}[]}
type ManualActivityKind='software'|'game'
type ManualActivity={id:string;date:string;kind:ManualActivityKind;name:string;duration_seconds:number|null;start_local:string|null;end_local:string|null;note:string|null;steam_account_id:string|null;steam_app_id:number|null;revision:number;reconciliation:'same_activity'|'separate'|null;manic_common_id:number|null;manic_application:string|null;possible_overlaps:{manic_common_id:number;manic_application:string;seconds:number}[];matched_manictime:{manic_common_id:number;manic_application:string;seconds:number}|null;relationship_status:'same_activity'|'separate'|'possible_overlap'|'source_changed'|'unmatched'|'source_missing';steam_note:string|null}
type ManualActivityDay={date:string;activities:ManualActivity[];manictime_applications:{manic_common_id:number;manic_application:string;seconds:number}[];manual_known_seconds:number;manictime_foreground_seconds:number;combined_known_seconds:number;unresolved_manual_seconds:number;note:string}
type DetailTab='all'|'journal'|'activity'|'files'|'relations'|'analysis'
const detailTabs:{id:DetailTab;label:string}[]=[{id:'all',label:'全部记录'},{id:'journal',label:'日记与想法'},{id:'activity',label:'活动与消费'},{id:'files',label:'照片与文件'},{id:'relations',label:'关联'},{id:'analysis',label:'分析'}]
function normalizeDetailTab(value?:string):DetailTab{return detailTabs.find(tab=>tab.id===value)?.id||'all'}
const props=defineProps<{cursor:number;seedDate?:string;seedCounter?:number;seedFinanceBatch?:string;initialMode?:'day'|'month'|'year';hideIntro?:boolean;detailView?:boolean;initialDetailTab?:string}>()
const emit=defineEmits<{composeRecord:[date:string];health:[date:string];composeEvent:[date:string];source:[id:string];journal:[date:string,id?:string];reviewNarrative:[draft:{date:string;revision:number;body:string}];capture:[id:string];inspectSource:[id:string,sourceId?:string];editCapture:[id:string];changed:[];collection:[id:string];project:[id:string];task:[id:string];event:[id:string];linkedFinance:[date:string,id:string];finance:[group:string,batch:string];module:[name:'journal'|'captures'|'projects'|'collections'|'finance'|'health'];detail:[date:string,batch:string];overview:[date:string,batch:string];dateChange:[date:string];detailTabChange:[tab:string]}>()
const detailTab=ref<DetailTab>(normalizeDetailTab(props.initialDetailTab))
const manualFinanceCount=ref<number|null>(null)
watch(()=>props.initialDetailTab,value=>{detailTab.value=normalizeDetailTab(value)})
function chooseDetailTab(tab:DetailTab){if(detailTab.value===tab)return;detailTab.value=tab;emit('detailTabChange',tab)}
const today=()=>new Date().toLocaleDateString('sv-SE')
const monthStart=()=>{const d=new Date();d.setDate(1);return d.toLocaleDateString('sv-SE')}
type SavedView={mode:'day'|'month'|'year'|'custom';from:string;to:string;selected:string;batch:string}
const storageKey='djlife-life-time-view'
function validDate(value:unknown):value is string{return typeof value==='string'&&/^\d{4}-\d{2}-\d{2}$/.test(value)&&!Number.isNaN(new Date(value+'T00:00:00').getTime())}
function restoreView():SavedView|null{try{const value=JSON.parse(sessionStorage.getItem(storageKey)||'null') as Partial<SavedView>;const span=validDate(value.from)&&validDate(value.to)?Math.floor((new Date(value.to+'T00:00:00').getTime()-new Date(value.from+'T00:00:00').getTime())/86400000)+1:0;return value&&['day','month','year','custom'].includes(value.mode||'')&&span>=1&&span<=366?{mode:value.mode!,from:value.from!,to:value.to!,selected:validDate(value.selected)?value.selected:'',batch:typeof value.batch==='string'?value.batch:''}:null}catch{return null}}
const restored=restoreView()
const mode=ref<'day'|'month'|'year'|'custom'>(props.initialMode||restored?.mode||'day'), from=ref(restored?.from||monthStart()), to=ref(restored?.to||today()), selected=ref(validDate(props.seedDate)?props.seedDate!:restored?.selected||today())
watch(selected,value=>{if(mode.value==='day'&&validDate(value))emit('dateChange',value)})
const batches=ref<Batch[]>([]), batch=ref(''), recentFinanceDate=ref(''), recentEvidenceDate=ref(''), recentEvidenceLoading=ref(false), recentEvidenceChecked=ref(false), recentEvidenceError=ref(false), data=ref<Range|null>(null), evidence=ref<Evidence[]>([]), financeSummary=ref<FinanceSummary|null>(null), dayFinanceSummary=ref<FinanceDaySummary|null>(null), dayFinanceError=ref(''), dayFinanceLoading=ref(false), dayFinanceTrend=ref<FinanceAnalysisSlice|null>(null), dayFinanceTrendLoading=ref(false), dayFinanceTrendError=ref(''), loading=ref(false), dayLoading=ref(false), error=ref('')
const dayLedger=ref<DayLedger|null>(null),dayLedgerLoading=ref(false),dayLedgerError=ref('')
const dayBatches=ref<DayBatch[]>([]),dayBatchesError=ref(''),dayBatchesLoading=ref(false)
const monthEvidence=ref<Record<string,Evidence[]>>({}), monthLoading=ref(false)
const manicTimeDay=ref<ManicTimeDay|null>(null),manicTimeError=ref(''),manicTimeLoading=ref(false),steamLocalDay=ref<SteamLocalDay|null>(null),steamLocalError=ref(''),steamLocalLoading=ref(false)
const manicTimeSync=ref<ManicTimeSyncStatus|null>(null),manicTimeSyncLoading=ref(false),manicTimeSyncStarting=ref(false),manicTimeSyncNotice=ref(''),manicTimeSyncError=ref('')
const manualActivityDay=ref<ManualActivityDay|null>(null),manualActivityError=ref(''),manualActivityLoading=ref(false),manualActivitySaving=ref(false),manualActivityNotice=ref(''),manualActivityFormError=ref('')
const manualActivityEditing=ref<ManualActivity|null>(null),manualActivityKind=ref<ManualActivityKind>('software'),manualActivityName=ref(''),manualActivityMinutes=ref<string>(''),manualActivityNote=ref(''),manualActivitySteamAccount=ref(''),manualActivitySteamApp=ref<string>('')
const manualActivityEditor=ref<HTMLDetailsElement|null>(null)
const eventCategories=['邮件往来','申请与活动材料','考核与行程','购物','生活','其他']
const eventStatuses=[{value:'occurred',label:'已发生'},{value:'planned',label:'计划中'},{value:'changed',label:'有变更'},{value:'cancelled',label:'已取消'},{value:'unknown',label:'待核实'}]
const eventEditorOpen=ref(false), eventEditingId=ref(''), eventRevision=ref<number|undefined>(), eventSaving=ref(false), eventError=ref(''), eventNotice=ref('')
const eventDate=ref(''), eventCategory=ref(''), eventTitle=ref(''), eventBody=ref(''), eventStatus=ref('occurred'), eventProject=ref(''), eventSourceCapture=ref(''), eventCollection=ref('')
const eventSelectedSource=ref<{id:string;heading:string;category:string;excerpt:string}|null>(null)
const eventSourceLoading=ref(false), eventSourceFeedback=ref<{id:string;captureId:string;date:string}|null>(null), eventSourceMessage=ref<{captureId:string;text:string}|null>(null), eventJumpId=ref('')
const eventSourceExcerpt=ref<string|null>(null), eventOriginalSourceCapture=ref(''), eventOriginalSourceExcerpt=ref<string|null>(null), eventExpectedSourceRevision=ref<number|null>(null)
type CapturePreview={content:string;revision?:number}
const eventSourcePreviews=ref<Record<string,CapturePreview>>({}), eventSourcePreviewLoading=ref<Record<string,boolean>>({}), eventSourcePreviewErrors=ref<Record<string,string>>({}), eventSourcePreviewOpen=ref<Record<string,boolean>>({}), eventSourceAdoptedExcerpts=ref<Record<string,string>>({}), eventSourceConfirmSaving=ref<Record<string,boolean>>({}), eventSourceConfirmErrors=ref<Record<string,string>>({})
const projectOptions=ref<ProjectOption[]>([]), collectionOptions=ref<ProjectOption[]>([]), fullRecords=ref<Record<string,string>>({}),fullDocuments=ref<Record<string,any>>({}), fullRecordLoading=ref<Record<string,boolean>>({}), fullRecordError=ref<Record<string,string>>({})
const collectionImages=ref<Record<string,CollectionImage[]>>({}), photoViewer=ref<{item:Evidence;images:CollectionImage[];index:number}|null>(null)
const captureReferences=ref<Record<string,SourceReference[]>>({}), captureReferenceErrors=ref<Record<string,string>>({}), sourcePreviewFailures=ref<Record<string,boolean>>({})
const eventEditor=ref<HTMLElement|null>(null)
const eventTitleInput=ref<HTMLInputElement|null>(null)
const eventReady=computed(()=>validDate(eventDate.value)&&!!eventCategory.value.trim()&&!!eventTitle.value.trim()&&!!eventBody.value.trim())
watch(eventSourceCapture,id=>{if(eventSelectedSource.value&&id!==eventSelectedSource.value.id)eventSelectedSource.value=null;if(id===eventOriginalSourceCapture.value){eventSourceExcerpt.value=eventOriginalSourceExcerpt.value;eventExpectedSourceRevision.value=null}else{eventSourceExcerpt.value=null;eventExpectedSourceRevision.value=evidence.value.find(item=>item.source_type==='capture'&&item.id===id)?.revision??null}})
async function loadProjects(){try{projectOptions.value=(await request<{projects:ProjectOption[]}>('/state')).projects}catch{/* project link remains optional */}}
async function loadCollections(){try{collectionOptions.value=(await request<{items:ProjectOption[]}>('/collections?limit=200')).items}catch{/* collection link remains optional */}}
function focusEventEditor(){void nextTick(()=>{eventEditor.value?.scrollIntoView({behavior:'smooth',block:'start'});eventTitleInput.value?.focus({preventScroll:true})})}
function newEvent(){emit('composeEvent',selected.value)}
function scrollToLinkedEvent(id:string){chooseDetailTab('all');void nextTick(()=>document.getElementById('day-event-'+id)?.scrollIntoView({behavior:'smooth',block:'center'}))}
async function existingEventForCapture(captureId:string){const result=await request<{items:DailyEvent[]}>('/daily-events?source_capture_id='+encodeURIComponent(captureId));return result.items[0]||null}
function showExistingEvent(item:{id:string;event_date?:string},captureId:string){eventSourceMessage.value={captureId,text:'这份随手记已有整理后的事件，已定位到原事件。'};eventJumpId.value=item.id;if(item.event_date&&item.event_date!==selected.value)openDay(item.event_date);else scrollToLinkedEvent(item.id)}
async function createEventFromSource(entry:DisplayEntry){
  if(entry.item.source_type!=='capture'||eventSourceLoading.value)return
  const existing=linkedEvent(entry.item.id)
  if(existing){showExistingEvent(existing.item,entry.item.id);return}
  eventSourceLoading.value=true;eventSourceMessage.value=null
  try{
    const linked=await existingEventForCapture(entry.item.id)
    if(linked){showExistingEvent(linked,entry.item.id);return}
    const result=await request<{item:{content:string;revision:number;occurred_on?:string|null;deleted_at?:string|null}}>('/captures/'+encodeURIComponent(entry.item.id))
    const source=result.item
    if(source.deleted_at)throw new Error('来源记录已移入回收站')
    if(!source.content?.trim())throw new Error('来源正文为空')
    const latest=linkedEvent(entry.item.id)
    if(latest){showExistingEvent(latest.item,entry.item.id);return}
    const heading=title(entry.item)
    eventEditingId.value='';eventRevision.value=undefined;eventDate.value=source.occurred_on||selected.value
    eventCategory.value=entry.item.category||'其他'
    eventTitle.value=heading.slice(0,200)
    eventBody.value=source.content
    eventStatus.value='unknown';eventProject.value='';eventCollection.value=''
    eventOriginalSourceCapture.value=entry.item.id;eventSourceCapture.value=entry.item.id
    eventSourceExcerpt.value=source.content.slice(0,4000);eventOriginalSourceExcerpt.value=eventSourceExcerpt.value
    eventExpectedSourceRevision.value=source.revision
    eventSelectedSource.value={id:entry.item.id,heading,category:eventCategory.value,excerpt:source.content.slice(0,220)}
    eventError.value='';eventNotice.value='';eventEditorOpen.value=true
    void loadProjects();void loadCollections();focusEventEditor()
  }catch(e){eventSourceMessage.value={captureId:entry.item.id,text:'暂时无法读取完整来源，未打开整理表单：'+(e as Error).message}}
  finally{eventSourceLoading.value=false}
}
async function editEvent(item:Evidence){eventError.value='';eventNotice.value='';eventSelectedSource.value=null;eventEditorOpen.value=true;eventEditingId.value=item.id;eventRevision.value=item.revision;eventDate.value=item.event_date||selected.value;eventCategory.value=item.category||'';eventTitle.value=item.title||'';eventBody.value=item.body||item.text||'';eventStatus.value=item.status||'unknown';eventProject.value=item.project_id||'';eventOriginalSourceCapture.value=item.source_capture_id||'';eventOriginalSourceExcerpt.value=item.source_excerpt||null;eventSourceCapture.value=item.source_capture_id||'';eventSourceExcerpt.value=item.source_excerpt||null;eventExpectedSourceRevision.value=null;eventCollection.value=item.collection_id||'';void loadProjects();void loadCollections();focusEventEditor();try{const result=await request<{item:DailyEvent}>('/daily-events/'+item.id);if(eventEditingId.value!==item.id)return;const entry=result.item;eventRevision.value=entry.revision;eventDate.value=entry.event_date;eventCategory.value=entry.category;eventTitle.value=entry.title;eventBody.value=entry.body;eventStatus.value=entry.status;eventProject.value=entry.project_id||'';eventOriginalSourceCapture.value=entry.source_capture_id||'';eventOriginalSourceExcerpt.value=entry.source_excerpt||null;eventSourceCapture.value=entry.source_capture_id||'';eventSourceExcerpt.value=entry.source_excerpt||null;eventExpectedSourceRevision.value=null;eventCollection.value=entry.collection_id||''}catch(e){eventError.value='完整记录读取失败：'+(e as Error).message}}
async function saveEvent(){if(!eventReady.value||eventSaving.value)return;eventSaving.value=true;eventError.value='';eventNotice.value='';const payload={event_date:eventDate.value,category:eventCategory.value.trim(),title:eventTitle.value.trim(),body:eventBody.value,status:eventStatus.value,project_id:eventProject.value||null,source_capture_id:eventSourceCapture.value||null,source_excerpt:eventSourceExcerpt.value,collection_id:eventCollection.value||null,...(eventExpectedSourceRevision.value==null?{}:{expected_source_revision:eventExpectedSourceRevision.value})};try{if(!eventEditingId.value&&eventSelectedSource.value&&eventSourceCapture.value){const existing=await existingEventForCapture(eventSourceCapture.value);if(existing){eventError.value='这份随手记已有整理后的事件，已定位到原事件；当前未重复保存。';showExistingEvent(existing,eventSourceCapture.value);return}}const result=await mutate(eventEditingId.value?'/daily-events/'+eventEditingId.value:'/daily-events',eventEditingId.value?'PATCH':'POST',payload,eventRevision.value);const date=eventDate.value;eventSourceFeedback.value=eventSourceCapture.value&&result.item?.id?{id:result.item.id,captureId:eventSourceCapture.value,date}:null;eventEditorOpen.value=false;emit('changed');openDay(date)}catch(e){eventError.value='保存失败，输入内容仍在这里：'+(e as Error).message}finally{eventSaving.value=false}}
function sourceReviewState(item:Evidence):SourceReviewState{return item.source_review_state||'none'}
function sourceReviewLabel(item:Evidence){return ({none:'未关联来源',current:'来源已核对',changed:'来源已变更，需核对',deleted:'关联来源已删除，需核对',untracked:'关联来源的旧版本未记录'})[sourceReviewState(item)]}
function sourceReviewHint(item:Evidence){const state=sourceReviewState(item);if(state==='changed')return '关联随手记已修改，请对照内容和日期后决定是否确认。';if(state==='deleted')return '原随手记已删除，无法再读取或确认。';if(state==='untracked')return '这件事来自早期关联，保存时没有记录来源版本；请阅读当前随手记后再确认。';return ''}
function currentCaptureText(value:CapturePreview){return value.content.trim()||'当前随手记没有可显示的正文。'}
async function toggleEventSourcePreview(item:Evidence){const id=item.id;if(sourceReviewState(item)==='deleted'||!item.source_capture_id)return;const open=!eventSourcePreviewOpen.value[id];eventSourcePreviewOpen.value={...eventSourcePreviewOpen.value,[id]:open};if(!open||eventSourcePreviewLoading.value[id])return;eventSourcePreviewLoading.value={...eventSourcePreviewLoading.value,[id]:true};eventSourcePreviewErrors.value={...eventSourcePreviewErrors.value,[id]:''};try{const result=await request<{item:{content?:string;body?:string;text?:string;revision?:number}}>('/captures/'+encodeURIComponent(item.source_capture_id));eventSourcePreviews.value={...eventSourcePreviews.value,[id]:{content:result.item?.content||result.item?.body||result.item?.text||'',revision:result.item?.revision}};if(!(id in eventSourceAdoptedExcerpts.value))eventSourceAdoptedExcerpts.value={...eventSourceAdoptedExcerpts.value,[id]:item.source_excerpt||''}}catch(e){eventSourcePreviewErrors.value={...eventSourcePreviewErrors.value,[id]:'当前随手记暂时无法读取：'+(e as Error).message}}finally{eventSourcePreviewLoading.value={...eventSourcePreviewLoading.value,[id]:false}}}
async function refreshEventSourcePreview(item:Evidence){const previews={...eventSourcePreviews.value};delete previews[item.id];eventSourcePreviews.value=previews;eventSourcePreviewOpen.value={...eventSourcePreviewOpen.value,[item.id]:false};await toggleEventSourcePreview(item)}
function canConfirmEventSource(item:Evidence){const state=sourceReviewState(item),preview=eventSourcePreviews.value[item.id];return !!item.source_capture_id&&(state==='changed'||state==='untracked')&&!!eventSourcePreviewOpen.value[item.id]&&typeof preview?.revision==='number'&&!eventSourcePreviewLoading.value[item.id]}
async function confirmEventSource(item:Evidence){if(!canConfirmEventSource(item)||eventSourceConfirmSaving.value[item.id])return;eventSourceConfirmSaving.value={...eventSourceConfirmSaving.value,[item.id]:true};eventSourceConfirmErrors.value={...eventSourceConfirmErrors.value,[item.id]:''};try{const preview=eventSourcePreviews.value[item.id]!,excerpt=eventSourceAdoptedExcerpts.value[item.id]?.trim()||null;await mutate('/daily-events/'+item.id+'/confirm-source','POST',{source_excerpt:excerpt,expected_source_revision:preview.revision},item.revision);await loadDay(selected.value);emit('changed')}catch(e){eventSourceConfirmErrors.value={...eventSourceConfirmErrors.value,[item.id]:'确认失败：'+(e as Error).message+'。请刷新当前随手记后重新对照。'}}finally{eventSourceConfirmSaving.value={...eventSourceConfirmSaving.value,[item.id]:false}}}
const deletingCapture=ref(''),captureDeleteError=ref('')
async function deleteCapture(item:Evidence){
  if(!item.id||item.revision==null||deletingCapture.value)return
  if(!window.confirm('删除这条记录？相关原始资料不会被删除。'))return
  deletingCapture.value=item.id;captureDeleteError.value=''
  try{await mutate('/captures/'+encodeURIComponent(item.id)+'/delete','POST',{},item.revision);await loadDay(selected.value);emit('changed')}
  catch(e){captureDeleteError.value='删除失败：'+(e as Error).message}
  finally{deletingCapture.value=''}
}
async function loadFullRecord(entry:DisplayEntry){const key=entry.key,item=entry.item,requestGeneration=dayGeneration;if(entry.derived||fullRecords.value[key]||!['capture','daily_event','source','journal'].includes(item.source_type))return;fullRecordLoading.value={...fullRecordLoading.value,[key]:true};fullRecordError.value={...fullRecordError.value,[key]:''};try{const path=item.source_type==='capture'?'/captures/'+item.id:item.source_type==='daily_event'?'/daily-events/'+item.id:item.source_type==='source'?'/sources/'+item.id:'/journals/'+selected.value;const result=await request<{item:{content?:string;body?:string;content_doc?:any}|null}>(path);if(requestGeneration===dayGeneration){fullRecords.value={...fullRecords.value,[key]:result.item?.content||result.item?.body||''};fullDocuments.value={...fullDocuments.value,[key]:result.item?.content_doc||null}}}catch(e){if(requestGeneration===dayGeneration)fullRecordError.value={...fullRecordError.value,[key]:(e as Error).message}}finally{if(requestGeneration===dayGeneration)fullRecordLoading.value={...fullRecordLoading.value,[key]:false}}}
const analysis=ref<DayAnalysis|null>(null), analysisDraft=ref(''), analysisQuestion=ref(''), analysisDate=ref(''), analysisLoading=ref(false), analysisSaving=ref(false), analysisError=ref(''), analysisNotice=ref(''), analysisCopiedContext=ref('')
const analysisMemory=ref<DayMemoryContext|null>(null),analysisMemoryLoading=ref(false),analysisMemoryError=ref('')
const analysisHealthRefs=ref<HealthReference[]>([])
const narrative=ref<NarrativeDraft|null>(null), narrativeBody=ref(''), narrativeContext=ref(''), narrativeLabel=ref<'规则提纲'|'人工编辑'>('规则提纲'), narrativeDate=ref(''), narrativeLoading=ref(false), narrativeSaving=ref(false), narrativeError=ref(''), narrativeNotice=ref(''), narrativeConfirm=ref(false)
const narrativePreparedBody=ref('')
const narrativeCache=new Map<string,{saved:NarrativeDraft|null;body:string;context:string;label:'规则提纲'|'人工编辑';preparedBody:string}>()
let narrativeGeneration=0
const narrativeDirty=computed(()=>narrativeBody.value!== (narrative.value?.body||''))
const narrativeReadyForReview=computed(()=>!narrativeLoading.value&&!narrativeSaving.value&&narrativeDate.value===selected.value&&!!narrative.value?.body&&!!narrative.value.revision&&!narrativeDirty.value)
function reviewNarrative(){if(narrativeReadyForReview.value&&narrative.value)emit('reviewNarrative',{date:selected.value,revision:narrative.value.revision,body:narrative.value.body})}
const narrativeCriticalLoading=computed(()=>dayLoading.value||dayFinanceLoading.value||manicTimeLoading.value||steamLocalLoading.value)
function narrativeSourceContext(){
  const records=dayEntries.value.filter(entry=>entry.item.source_type!=='finance_observation').map(entry=>({type:entry.item.source_type,id:entry.item.id,revision:entry.item.revision??null,status:entry.item.status||null,title:entry.heading,text:readable(stripImportCitation(entry.derived?entry.body:entry.body||cleanText(entry.item))).slice(0,1500),source:entry.item.source_label||null}))
  const finance=dayFinanceSummary.value
  const context={experience_links:evidence.value.filter(item=>item.source_type==='record_link'),date:selected.value,finance_batch:batch.value||null,evidence:records,manual_finance:evidence.value.filter(item=>item.source_type==='finance_manual_record').map(item=>({id:item.id,revision:item.revision??null,title:item.title,kind:item.kind,amount:item.amount,category:item.category,note:item.text||item.note||null})),finance:finance?.available?{batch_id:finance.batch_id,summary:finance.summary,shown:finance.shown,total:finance.total,truncated:finance.truncated,items:finance.items.map(item=>({id:item.id,time:item.time,merchant:item.merchant,description:item.description,category:item.category,amount:item.amount,classification:item.classification,reason:item.reason,review_status:item.review_status}))}:null,finance_fallback:financeFallbackEntries.value.map(entry=>({id:entry.item.id,revision:entry.item.revision??null,title:entry.heading,amount:entry.item.amount??null})),manictime:manicTimeDay.value?.available?{source_version:manicTimeDay.value.source_version,imported_at:manicTimeDay.value.imported_at,total_seconds:manicTimeDay.value.total_seconds,applications:manicTimeDay.value.applications}:null,manual_activities:manualActivityDay.value?.activities.map(item=>({id:item.id,kind:item.kind,name:item.name,duration_seconds:item.duration_seconds,note:item.note,relationship_status:item.relationship_status,matched_manictime:item.matched_manictime})),steam:steamLocalDay.value?.available?steamLocalDay.value.items:null,unavailable:{evidence:!!error.value,finance:!!dayFinanceError.value,manictime:!!manicTimeError.value,manual_activities:!!manualActivityError.value,steam:!!steamLocalError.value}}
  const value=JSON.stringify(context)
  return value.length<=50000?value:value.slice(0,49940)+'...[来源摘要已截断]'
}
const narrativeStale=computed(()=>!!(narrativeContext.value||narrative.value?.context_text)&&!narrativeCriticalLoading.value&&(narrativeContext.value||narrative.value?.context_text)!==narrativeSourceContext())
async function loadNarrative(date:string){
  if(!props.detailView||!validDate(date)||narrativeDate.value===date)return
  if(narrativeDate.value)narrativeCache.set(narrativeDate.value,{saved:narrative.value,body:narrativeBody.value,context:narrativeContext.value,label:narrativeLabel.value,preparedBody:narrativePreparedBody.value})
  narrativeDate.value=date;const n=++narrativeGeneration;const cached=narrativeCache.get(date)
  narrative.value=cached?.saved||null;narrativeBody.value=cached?.body||'';narrativeContext.value=cached?.context||'';narrativeLabel.value=cached?.label||'规则提纲';narrativePreparedBody.value=cached?.preparedBody||'';narrativeError.value='';narrativeNotice.value='';narrativeConfirm.value=false
  if(cached){narrativeLoading.value=false;return}
  narrativeLoading.value=true
  try{const result=await request<{item:NarrativeDraft|null}>('/day-narrative-drafts/'+date);if(n!==narrativeGeneration||selected.value!==date)return;narrative.value=result.item;narrativeBody.value=result.item?.body||'';narrativeContext.value=result.item?.context_text||'';narrativeLabel.value=result.item?.source_label==='人工编辑'?'人工编辑':'规则提纲'}
  catch(e){if(n===narrativeGeneration)narrativeError.value='日记草稿读取失败：'+(e as Error).message}
  finally{if(n===narrativeGeneration)narrativeLoading.value=false}
}
function narrativeText(){
  const entries=dayEntries.value.filter(entry=>entry.item.source_type!=='finance_observation')
  const groups=(types:string[])=>entries.filter(entry=>types.includes(entry.item.source_type))
  const sentence=(entry:DisplayEntry)=>{const raw=readable(stripImportCitation(entry.derived?entry.body:entry.body||cleanText(entry.item)));const detail=raw.length>220?raw.slice(0,220)+'…':raw;return detail&&detail!==entry.heading?`${entry.heading}：${detail}`:entry.heading}
  const happened=groups(['daily_event']).filter(entry=>entry.item.status==='occurred').map(sentence)
  const uncertain=groups(['daily_event']).filter(entry=>entry.item.status!=='occurred').map(entry=>`${statusName(entry.item.status)}：${sentence(entry)}`)
  const notes=groups(['capture','source']).map(sentence)
  const done=groups(['task']).map(sentence)
  const planned=groups(['planned_task']).map(sentence)
  const objects=groups(['collection']).map(sentence)
  const paragraphs=[`# ${selected.value} 日记草稿`, '下面根据这一天已接入的资料整理；请核对后改成自己的叙述。']
  if(happened.length||notes.length||done.length||objects.length){paragraphs.push('## 已记录的生活片段');paragraphs.push('今天留下了这些记录，可按自己的记忆补充经过与感受：');for(const line of [...happened,...notes,...done,...objects].slice(0,35))paragraphs.push(`- ${line}`)}
  if(uncertain.length||planned.length){paragraphs.push('## 计划与待核实');for(const line of [...uncertain,...planned].slice(0,25))paragraphs.push(`- ${line}`)}
  if(groups(['journal']).length)paragraphs.push('已有人工日记见本日原文；这里不重复拼接。')
  const finance=dayFinanceSummary.value
  if(finance?.available){paragraphs.push('## 账单线索');paragraphs.push(`当天有 ${finance.summary.group_count} 组账单来源线索，其中 ${finance.summary.candidate_expense_group_count} 组候选支出，金额 ${finance.summary.candidate_expense==null?'未提供':financeMoney(finance.summary.candidate_expense)}。这些记录尚待核对，不据此推断购买、到店、收货或完成行程。`);for(const item of finance.items.slice(0,8))paragraphs.push(`- ${item.time||'时间未提供'}，${item.merchant||'交易对方未填'}，${financeMoney(item.amount)}；${item.description||item.category||'描述未提供'}（${item.classification==='candidate_expense'?'候选支出':'排除线索'}）。`)}
  else if(financeFallbackEntries.value.length){paragraphs.push('## 账单线索');paragraphs.push(`当天还能看到 ${financeFallbackEntries.value.length} 组账单来源线索，账单摘要暂不可用。以下仍待核对，不能据此推断购买、到店、收货或完成行程。`);for(const entry of financeFallbackEntries.value.slice(0,8))paragraphs.push(`- ${entry.heading}，${entry.item.amount==null?'金额未提供':financeMoney(entry.item.amount)}。`)}
  if(manicTimeDay.value?.available){paragraphs.push('## 电脑应用线索');paragraphs.push(`ManicTime 记录到 ${durationLabel(manicTimeDay.value.total_seconds)} 的应用前台时间。${manicTimeApplications.value.slice(0,5).map(app=>`${app.name} ${durationLabel(app.seconds)}`).join('；')}。前台记录不说明专注状态或实际活动。`)}
  if(manualActivityDay.value?.activities.length){paragraphs.push('## 手动活动');for(const item of manualActivityDay.value.activities)paragraphs.push(`- ${activityKindLabel(item.kind)}：${item.name}${item.duration_seconds==null?'（未填写时长）':`，${durationLabel(item.duration_seconds)}`}；${activityRelationshipLabel(item)}${item.note?`；${item.note}`:''}`)}
  if(steamLocalDay.value?.items.length){paragraphs.push('## Steam 最近游玩线索');paragraphs.push(`本机最新快照在这一天显示 ${steamLocalDay.value.items.length} 条最近游玩时间线索：${steamLocalDay.value.items.slice(0,6).map(item=>`${item.account} 的 ${item.name}`).join('、')}。这不是完整历史，也不能据此断言当天游玩或计算时长。`)}
  if(!happened.length&&!notes.length&&!done.length&&!objects.length&&!uncertain.length&&!planned.length&&!finance?.available&&!manicTimeDay.value?.available&&!manualActivityDay.value?.activities.length&&!steamLocalDay.value?.items.length)paragraphs.push('这一天暂时没有可写入叙述的已接入资料，可以从自己的回忆开始补充。')
  if(error.value||dayFinanceError.value||manicTimeError.value||manualActivityError.value||steamLocalError.value)paragraphs.push('部分来源暂不可读取，请在补齐资料后重新整理。')
  return paragraphs.join('\n\n').slice(0,20000)
}
function prepareNarrative(force=false){
  if(narrativeLoading.value||narrativeCriticalLoading.value||narrativeSaving.value)return
  if(narrativeDirty.value&&!force){narrativeConfirm.value=true;return}
  narrativeBody.value=narrativeText();narrativePreparedBody.value=narrativeBody.value;narrativeContext.value=narrativeSourceContext();narrativeLabel.value='规则提纲';narrativeConfirm.value=false;narrativeNotice.value='规则提纲已整理，可直接修改；保存前不会写入日记。';narrativeError.value=''
}
async function saveNarrative(){
  const date=selected.value,body=narrativeBody.value.trim();if(!body||body.length>20000||narrativeSaving.value||narrativeLoading.value)return
  const n=narrativeGeneration;const context=(narrativeContext.value||narrativeSourceContext()).slice(0,50000)
  const source_label=narrativeLabel.value==='规则提纲'&&(body===narrativePreparedBody.value||body===narrative.value?.body)?'规则提纲':'人工编辑'
  narrativeSaving.value=true;narrativeError.value='';narrativeNotice.value=''
  try{const result=await mutate('/day-narrative-drafts/'+date,'PUT',{body,context_text:context,source_label},narrative.value?.revision??0);const saved=result.item as unknown as NarrativeDraft;if(n===narrativeGeneration&&selected.value===date){narrative.value=saved;narrativeBody.value=body;narrativeContext.value=context;narrativeLabel.value=source_label;narrativeNotice.value='草稿已保存；人工日记仍需你单独确认和填写。'}else{const cached=narrativeCache.get(date);if(cached)narrativeCache.set(date,{...cached,saved,body:cached.body===body?body:cached.body,context:cached.context===context?context:cached.context,label:cached.body===body?source_label:cached.label})}}
  catch(e){if(n===narrativeGeneration)narrativeError.value='保存失败，编辑内容仍在此页：'+(e as Error).message}
  finally{narrativeSaving.value=false}
}
async function copyNarrative(){try{await navigator.clipboard.writeText(narrativeBody.value);narrativeNotice.value='草稿已复制。'}catch{narrativeError.value='复制失败，请检查剪贴板权限。'}}
const analysisProvider=ref<AnalysisProvider|null>(null), analysisProviderLoading=ref(false), analysisGenerating=ref(false), analysisSourceLabel=ref('')
const analysisRecovery=ref<AiRecovery|null>(null)
const analysisIncludeHistory=ref(true),analysisMetadata=ref<AnalysisGenerationContext|null>(null),analysisHistoryStale=ref<boolean|null>(null),analysisGenerationCurrent=ref<AnalysisGenerationCurrent|null>(null),analysisCurrentBaseHash=ref<string|null>(null)
let analysisGeneration=0,analysisOperation=0,analysisInputRevision=0,analysisHashGeneration=0,analysisAlive=true
const analysisRequestSignature=()=>JSON.stringify([selected.value,batch.value,analysisQuestion.value,analysisIncludeHistory.value])
watch([analysisDraft,analysisSourceLabel,analysisQuestion,analysisIncludeHistory],()=>{analysisInputRevision++},{flush:'sync'})
watch(batch,()=>{analysisOperation++;analysisGenerating.value=false;analysisSaving.value=false})
const pickerOpen=ref(false), pickerMonth=ref(today().slice(0,7)), pickerYear=ref(new Date().getFullYear()), pickerMonthNumber=ref(new Date().getMonth()+1), pickerDays=ref<Day[]>([]), pickerSteamDays=ref<Record<string,number>>({}), pickerLoading=ref(false), steamRangeDays=ref<Record<string,number>>({})
let generation=0, dayGeneration=0
let manicTimeGeneration=0,steamLocalGeneration=0
let monthGeneration=0
let pickerGeneration=0
let recentEvidenceCacheKey=''
const maxDate=()=>{const d=new Date(from.value+'T00:00:00');d.setDate(d.getDate()+365);return d.toLocaleDateString('sv-SE')}
function shifted(date:string,days:number){const d=new Date(date+'T00:00:00');d.setDate(d.getDate()+days);return d.toLocaleDateString('sv-SE')}
function monthBounds(date:string){const year=Number(date.slice(0,4)),month=Number(date.slice(5,7));return {start:`${year}-${String(month).padStart(2,'0')}-01`,end:new Date(year,month,0).toLocaleDateString('sv-SE')}}
function yearBounds(date:string){return {start:`${date.slice(0,4)}-01-01`,end:`${date.slice(0,4)}-12-31`}}
function periodBounds(next:typeof mode.value,date:string){if(next==='day')return {start:date,end:date};if(next==='month')return monthBounds(date);if(next==='year')return yearBounds(date);return {start:from.value,end:to.value}}
const daysInclusive=computed(()=>{if(!from.value||!to.value)return 0;return Math.floor((new Date(to.value+'T00:00:00').getTime()-new Date(from.value+'T00:00:00').getTime())/86400000)+1})
const selectedDay=computed(()=>data.value?.days.find(d=>d.date===selected.value))
const dayEntries=computed(()=>displayEntries(evidence.value))
const expandedRecordBodies=ref<Record<string,boolean>>({})
function canCondenseRecord(entry:DisplayEntry){
  if(props.detailView)return false
  if(detailTab.value!=='all'||!['source','journal','capture'].includes(entry.item.source_type))return false
  return !!fullDocuments.value[entry.key]||(fullRecords.value[entry.key]||entry.body||'').length>500
}
function recordBodyCollapsed(entry:DisplayEntry){return canCondenseRecord(entry)&&!expandedRecordBodies.value[selected.value+':'+entry.key]}
function expandRecordBody(entry:DisplayEntry){expandedRecordBodies.value={...expandedRecordBodies.value,[selected.value+':'+entry.key]:true}}
function workTargetHref(target:DayWorkAssociations['items'][number]['target']){return objectHash(target.type,target.id,location.hash)}
function workAssociationsHref(item:Evidence){return item.source_type==='capture'||item.source_type==='journal'?editorHash(item.source_type,selected.value,item.source_type==='capture'?item.id:undefined,location.hash)+'&understanding=1':undefined}
function lastCaptureEntry(entry:DisplayEntry){return dayEntries.value.filter(candidate=>candidate.item.source_type==='capture'&&candidate.item.id===entry.item.id).at(-1)?.key===entry.key}
const eventEntries=computed(()=>dayEntries.value.filter(entry=>entry.item.source_type==='daily_event'))
function linkedEvent(captureId:string){return eventEntries.value.find(entry=>entry.item.source_capture_id===captureId)}
function linkedEventCount(captureId:string){return eventEntries.value.filter(entry=>entry.item.source_capture_id===captureId).length}
watch(eventEntries,entries=>{const feedback=eventSourceFeedback.value;if(feedback&&selected.value===feedback.date&&entries.some(entry=>entry.item.id===feedback.id))scrollToLinkedEvent(feedback.id);if(eventJumpId.value&&entries.some(entry=>entry.item.id===eventJumpId.value)){scrollToLinkedEvent(eventJumpId.value);eventJumpId.value=''}})
const noteEntries=computed(()=>dayEntries.value.filter(entry=>['capture','source','journal'].includes(entry.item.source_type)))
const objectEntries=computed(()=>dayEntries.value.filter(entry=>entry.item.source_type==='collection'))
const taskEntries=computed(()=>dayEntries.value.filter(entry=>['task','planned_task'].includes(entry.item.source_type)))
const financeFallbackEntries=computed(()=>dayEntries.value.filter(entry=>entry.item.source_type==='finance_observation'))
const overviewFacts=computed(()=>{
  const facts:string[]=[]
  if(eventEntries.value.length)facts.push(`${eventEntries.value.length} 件事件`)
  if(noteEntries.value.length)facts.push(`${noteEntries.value.length} 段日记或随手记录内容`)
  if(taskEntries.value.length)facts.push(`${taskEntries.value.length} 项任务`)
  if(objectEntries.value.length)facts.push(`${objectEntries.value.length} 件藏品或足迹`)
  if(dayFinanceSummary.value?.available)facts.push(`${dayFinanceSummary.value.summary.group_count} 组账单线索`)
  if(manualFinanceCount.value)facts.push(`${manualFinanceCount.value} 条手填流水`)
  if(manualActivityDay.value?.activities.length)facts.push(`${manualActivityDay.value.activities.length} 条手填软件或游戏活动`)
  if(manicTimeDay.value?.available)facts.push(`${durationLabel(manicTimeDay.value.total_seconds)}的电脑应用前台记录`)
  if(steamLocalDay.value?.items.length)facts.push(`${steamLocalDay.value.items.length} 条 Steam 最近游玩线索`)
  return facts.length?`已接入资料显示：${facts.join('、')}。`:manualFinanceCount.value===null?'正在核对这一天的手填流水…':'这一天暂无已接入的生活资料。'
})
  const overviewFinanceItems=computed(()=>dayFinanceSummary.value?.items.filter(item=>item.classification==='candidate_expense').slice(0,4)||[])
function showDetail(){emit('detail',selected.value,batch.value)}
function showOverview(){emit('overview',selected.value,batch.value)}
function scrollToDaySection(id:string){document.getElementById(id)?.scrollIntoView({behavior:'smooth',block:'start'})}
function collectionImage(item:Evidence){return `/api/v1/collections/${encodeURIComponent(item.id)}/images/${encodeURIComponent(item.cover_image_id||'')}/content`}
function collectionPhotoUrl(collectionId:string,imageId:string){return `/api/v1/collections/${encodeURIComponent(collectionId)}/images/${encodeURIComponent(imageId)}/content`}
async function loadCollectionImages(item:Evidence){const n=dayGeneration;if(collectionImages.value[item.id]||!item.image_count)return;try{const result=await request<{items:CollectionImage[]}>(`/collections/${encodeURIComponent(item.id)}/images`);if(n===dayGeneration)collectionImages.value={...collectionImages.value,[item.id]:result.items}}catch{/* the collection itself remains visible */}}
async function loadCaptureReferences(id:string){const n=dayGeneration;if(id in captureReferences.value)return;try{const result=await request<{items:SourceReference[]}>(`/intake/captures/${encodeURIComponent(id)}/references`);if(n===dayGeneration)captureReferences.value={...captureReferences.value,[id]:result.items}}catch(e){if(n===dayGeneration)captureReferenceErrors.value={...captureReferenceErrors.value,[id]:(e as Error).message}}}
function sourceFileName(reference:SourceReference){return reference.relative_path.split(/[\\/]/).filter(Boolean).at(-1)||'原始来源'}
function sourceDownloadUrl(sourceId:string){return '/api/v1/intake/sources/'+encodeURIComponent(sourceId)+'/download'}
function sourcePreviewUrl(sourceId:string){return '/api/v1/intake/sources/'+encodeURIComponent(sourceId)+'/preview'}
function isImageSource(reference:SourceReference){return /\.(jpe?g|png|webp|gif)$/i.test(reference.relative_path)}
function isMarkdownSource(reference:SourceReference){return /\.(md|markdown|txt)$/i.test(reference.relative_path)}
function openPhoto(item:Evidence,index:number){const images=collectionImages.value[item.id]||[];if(images.length)photoViewer.value={item,images,index}}
function stepPhoto(delta:number){if(photoViewer.value)photoViewer.value.index=(photoViewer.value.index+delta+photoViewer.value.images.length)%photoViewer.value.images.length}
const daySections=computed<DaySection[]>(()=>[
  {key:'daily_event',label:'这一天的事件',entries:dayEntries.value.filter(entry=>entry.item.source_type==='daily_event')},
  {key:'source',label:'日记原文',entries:dayEntries.value.filter(entry=>entry.item.source_type==='source')},
  {key:'journal',label:'人工日记',entries:dayEntries.value.filter(entry=>entry.item.source_type==='journal')},
  {key:'capture',label:'随手记录与导入资料',entries:dayEntries.value.filter(entry=>entry.item.source_type==='capture')},
  {key:'tasks',label:'任务与计划',entries:dayEntries.value.filter(entry=>['task','planned_task'].includes(entry.item.source_type))},
  {key:'collections',label:'藏品与足迹',entries:dayEntries.value.filter(entry=>entry.item.source_type==='collection')},
].filter(section=>section.entries.length>0))
const writing=ref<DayWriting|null>(null),writingLoading=ref(false),writingError=ref('')
const writingIds=computed(()=>new Set((writing.value?.entries||[]).map(item=>item.source_type+':'+item.id)))
const visibleDaySections=computed(()=>daySections.value.filter(section=>detailTab.value==='all'||(detailTab.value==='journal'&&['source','journal','capture'].includes(section.key))).map(section=>({...section,entries:section.entries.filter(entry=>!writingIds.value.has(entry.item.source_type+':'+entry.item.id))})).filter(section=>section.entries.length))
function editWriting(entry:WritingEntry){if(entry.source_type==='capture')emit('editCapture',entry.id);else if(entry.source_type==='journal')emit('journal',selected.value,entry.id)}
const deletedWriting=ref<{source_type:'capture'|'journal';id:string;revision:number;date:string}|null>(null),writingDeleteError=ref(''),restoreDate=ref(''),restoreConflict=ref(false),restoreNotice=ref('')
async function removeWriting(entry:WritingEntry){
  if(entry.source_type==='source'||deletingCapture.value)return
  deletingCapture.value=entry.id;writingDeleteError.value='';restoreConflict.value=false;restoreDate.value='';restoreNotice.value=''
  const date=selected.value,path=entry.source_type==='journal'?`/journals/by-id/${encodeURIComponent(entry.id)}`:`/captures/${encodeURIComponent(entry.id)}`
  try{const result=await mutate(path+'/delete','POST',{},entry.revision);const item=result.item;if(!item||typeof item.revision!=='number')throw new Error('删除回执缺少版本，请刷新后核对。');deletedWriting.value={source_type:entry.source_type,id:entry.id,revision:item.revision,date};await loadDay(selected.value);emit('changed')}
  catch(cause){writingDeleteError.value='删除失败：'+(cause as Error).message}finally{deletingCapture.value=''}
}
async function undoWritingDelete(){const item=deletedWriting.value;if(!item||deletingCapture.value)return;deletingCapture.value=item.id;writingDeleteError.value='';const path=item.source_type==='journal'?`/journals/by-id/${encodeURIComponent(item.id)}`:`/captures/${encodeURIComponent(item.id)}`
  try{await mutate(path+'/restore','POST',restoreDate.value?{journal_date:restoreDate.value}:{},item.revision);restoreNotice.value=restoreDate.value?'日记已恢复到 '+restoreDate.value:'记录已恢复。';deletedWriting.value=null;restoreConflict.value=false;await loadDay(selected.value);emit('changed')}catch(cause){if(item.source_type==='journal'&&cause instanceof ApiError&&cause.status===409){restoreConflict.value=true;restoreDate.value=item.date}writingDeleteError.value='恢复失败：'+(cause as Error).message}finally{deletingCapture.value=''}
}
async function refreshAfterUnderstanding(){
  const date=selected.value,n=dayGeneration
  try{
    const result=await request<DayResponse>('/context/day?date='+date+(batch.value?'&finance_batch='+encodeURIComponent(batch.value):''))
    if(n===dayGeneration&&selected.value===date){evidence.value=result.evidence;financeSummary.value=result.finance}
  }catch{/* Keep the journal visible even if other day sources cannot refresh. */}
  if(n===dayGeneration&&selected.value===date){void loadFinanceDay(date,n);void loadDayLedger(date,n)}
}
async function loadWriting(date:string,n:number,force=false){const url='/day-writing/'+encodeURIComponent(date)+'?include_sources=true';if(force)invalidateDayContexts();const cached=peekDayContext<DayWriting>(props.cursor,url),sameDate=writing.value?.date===date;writing.value=cached||(sameDate?writing.value:null);writingError.value='';writingLoading.value=!cached&&!sameDate;try{const result=await readDayContext(props.cursor,url,()=>request<DayWriting>(url));if(n===dayGeneration&&selected.value===date)writing.value=result;return result}catch(e){if(n===dayGeneration&&selected.value===date)writingError.value=(e as Error).message;return null}finally{if(n===dayGeneration&&selected.value===date)writingLoading.value=false}}
const linkedEvents=computed(()=>eventEntries.value.filter(entry=>entry.item.project_id||entry.item.collection_id||entry.item.source_capture_id))
const linkedCaptures=computed(()=>{const seen=new Set<string>();return dayEntries.value.filter(entry=>{if(entry.item.source_type!=='capture'||!(captureReferences.value[entry.item.id]?.length)||seen.has(entry.item.id))return false;seen.add(entry.item.id);return true})})
const diarySourceEntries=computed(()=>dayEntries.value.filter(entry=>entry.item.source_type==='source'))
const photoCollections=computed(()=>objectEntries.value.filter(entry=>(collectionImages.value[entry.item.id]?.length||0)>0))
const dayFinanceTrendDays=computed(()=>{
  const start=Math.max(1,Number(selected.value.slice(-2))-6),last=Number(selected.value.slice(-2)),month=selected.value.slice(0,7)
  const daily=new Map((dayFinanceTrend.value?.daily||[]).map(item=>[item.key, item]))
  return Array.from({length:last-start+1},(_,i)=>{const date=`${month}-${String(start+i).padStart(2,'0')}`,item=daily.get(date);return {date,amount:item?.amount||0,group_count:item?.group_count||0}})
})
const dayFinanceTrendMax=computed(()=>Math.max(1,...dayFinanceTrendDays.value.map(item=>item.amount)))
const dayFinanceTrendAverage=computed(()=>{const prior=dayFinanceTrendDays.value.slice(0,-1);return prior.length?prior.reduce((sum,item)=>sum+item.amount,0)/prior.length:null})
const dayFinanceTrendHasActivity=computed(()=>dayFinanceTrendDays.value.some(item=>item.amount>0))
const pickerCells=computed(()=>{const start=pickerMonth.value+'-01';const {end}=monthBounds(start);const leading=(new Date(start+'T00:00:00').getDay()+6)%7;return [...Array.from({length:leading},()=>null),...Array.from({length:Number(end.slice(-2))},(_,i)=>{const date=pickerMonth.value+'-'+String(i+1).padStart(2,'0');return {date,count:coverage(pickerDays.value.find(d=>d.date===date)||emptyCounts),steamCount:pickerSteamDays.value[date]||0}})]})
const emptyCounts:Counts={source_diaries:0,manual_journals:0,captures:0,daily_events:0,planned_tasks:0,completed_tasks:0,collections:0,finance_groups:0,finance_manual_records:0}
const periodLabel=computed(()=>mode.value==='day'?selected.value:mode.value==='month'?`${from.value.slice(0,4)} 年 ${Number(from.value.slice(5,7))} 月`:mode.value==='year'?`${from.value.slice(0,4)} 年`:`${from.value} 至 ${to.value}`)
function rangeSteamCount(date:string){return steamRangeDays.value[date]||0}
function rangeHasContent(day:Day){return coverage(day)>0||rangeSteamCount(day.date)>0}
const filledDays=computed(()=>(data.value?.days||[]).filter(rangeHasContent))
const periodMonths=computed(()=>{const grouped=new Map<string,{month:string;days:number;first:string}>();for(const day of filledDays.value){const month=day.date.slice(0,7);const item=grouped.get(month);if(item)item.days++;else grouped.set(month,{month,days:1,first:day.date})}return [...grouped.values()]})
const monthCells=computed(()=>{if(mode.value!=='month')return [];const start=from.value;const leading=(new Date(start+'T00:00:00').getDay()+6)%7;return [...Array.from({length:leading},()=>null),...(data.value?.days||[])]})
const yearMonths=computed(()=>Array.from({length:12},(_,i)=>{const month=`${from.value.slice(0,4)}-${String(i+1).padStart(2,'0')}`;const days=(data.value?.days||[]).filter(d=>d.date.startsWith(month));return {month,days:days.filter(rangeHasContent).map(day=>({date:day.date,contextCount:coverage(day),steamCount:rangeSteamCount(day.date)})),contextDays:days.filter(d=>coverage(d)>0).length,steamOnlyDays:days.filter(d=>coverage(d)===0&&rangeSteamCount(d.date)>0).length,total:days.reduce((sum,d)=>sum+coverage(d),0)}}))
watch([mode,from,to,selected,batch],()=>{try{sessionStorage.setItem(storageKey,JSON.stringify({mode:mode.value,from:from.value,to:to.value,selected:selected.value,batch:batch.value}))}catch{/* the view still works without browser storage */}})
function coverage(d:Counts){return d.source_diaries+d.manual_journals+d.captures+(d.daily_events||0)+d.planned_tasks+d.completed_tasks+d.collections+d.finance_groups+(d.finance_manual_records||0)+(d.app_activity||0)}
async function loadSteamDays(fromDate:string,toDate:string){try{const result=await request<SteamLocalDays>(`/steam/local/days?from=${encodeURIComponent(fromDate)}&to=${encodeURIComponent(toDate)}`);return Object.fromEntries(result.items.filter(item=>item.count>0).map(item=>[item.date,item.count]))}catch{return {}}}
function loadManicTime(date:string){const n=++manicTimeGeneration;manicTimeDay.value=null;manicTimeError.value='';manicTimeLoading.value=true;void request<ManicTimeDay>('/manictime/day?date='+encodeURIComponent(date)).then(result=>{if(n===manicTimeGeneration&&selected.value===date)manicTimeDay.value=result}).catch(e=>{if(n===manicTimeGeneration&&selected.value===date)manicTimeError.value=(e as Error).message}).finally(()=>{if(n===manicTimeGeneration)manicTimeLoading.value=false})}
async function loadManicTimeSync(){manicTimeSyncLoading.value=true;manicTimeSyncError.value='';try{manicTimeSync.value=await request<ManicTimeSyncStatus>('/manictime/sync-status')}catch(e){manicTimeSyncError.value=(e as Error).message}finally{manicTimeSyncLoading.value=false}}
function manicSyncStateLabel(state?:string){return ({ok:'最近检查成功',error:'最近检查失败',running:'正在检查',busy:'已有检查在运行',not_started:'尚未开始',unreadable:'回执暂不可读'})[state||'']||'状态未知'}
async function startManicTimeSync(){if(manicTimeSyncStarting.value)return;manicTimeSyncStarting.value=true;manicTimeSyncError.value='';manicTimeSyncNotice.value='';try{const result=await request<{accepted:boolean;message:string}>('/manictime/sync-check',{method:'POST',body:'{}'});manicTimeSyncNotice.value=result.message;setTimeout(()=>void loadManicTimeSync(),1200)}catch(e){manicTimeSyncError.value=(e as Error).message}finally{manicTimeSyncStarting.value=false}}
function loadSteamLocal(date:string){const n=++steamLocalGeneration;steamLocalDay.value=null;steamLocalError.value='';steamLocalLoading.value=true;void request<SteamLocalDay>('/steam/local/day?date='+encodeURIComponent(date)).then(result=>{if(n===steamLocalGeneration&&selected.value===date)steamLocalDay.value=result}).catch(e=>{if(n===steamLocalGeneration&&selected.value===date)steamLocalError.value=(e as Error).message}).finally(()=>{if(n===steamLocalGeneration)steamLocalLoading.value=false})}
function resetManualActivityForm(){manualActivityEditing.value=null;manualActivityKind.value='software';manualActivityName.value='';manualActivityMinutes.value='';manualActivityNote.value='';manualActivitySteamAccount.value='';manualActivitySteamApp.value='';manualActivityFormError.value=''}
function editManualActivity(item:ManualActivity){manualActivityEditing.value=item;manualActivityKind.value=item.kind;manualActivityName.value=item.name;manualActivityMinutes.value=item.duration_seconds==null?'':String(Math.round(item.duration_seconds/60*100)/100);manualActivityNote.value=item.note||'';manualActivitySteamAccount.value=item.steam_account_id||'';manualActivitySteamApp.value=item.steam_app_id==null?'':String(item.steam_app_id);manualActivityFormError.value='';if(manualActivityEditor.value){manualActivityEditor.value.open=true;nextTick(()=>manualActivityEditor.value?.scrollIntoView({behavior:'smooth',block:'center'}))}}
function activityRelationshipLabel(item:ManualActivity){return ({same_activity:'已确认与 ManicTime 同一活动，不重复计入',separate:'已确认独立活动，与 ManicTime 分开计入',possible_overlap:'可能与同名 ManicTime 应用重叠，等待你确认',source_changed:'原确认依据已变化，请复核',unmatched:'未找到同名 ManicTime 应用',source_missing:'此前确认的 ManicTime 来源已不在当天资料中'})[item.relationship_status]}
function activityKindLabel(kind:ManualActivityKind){return kind==='game'?'游戏':'软件'}
async function loadManualActivities(date:string,n=dayGeneration){manualActivityDay.value=null;manualActivityError.value='';manualActivityLoading.value=true
  try{const result=await request<ManualActivityDay>('/manual-activities?date='+encodeURIComponent(date));if(n===dayGeneration&&selected.value===date)manualActivityDay.value=result}
  catch(e){if(n===dayGeneration&&selected.value===date)manualActivityError.value=(e as Error).message}
  finally{if(n===dayGeneration)manualActivityLoading.value=false}
}
async function saveManualActivity(){
  const name=manualActivityName.value.trim(),minutes=manualActivityMinutes.value.trim(),duration=minutes===''?null:Number(minutes)*60,appId=manualActivitySteamApp.value.trim()===''?null:Number(manualActivitySteamApp.value)
  if(!name){manualActivityFormError.value='请填写软件或游戏名称。';return}
  if(minutes!==''&&(duration===null||!Number.isFinite(duration)||duration<1||duration>86400)){manualActivityFormError.value='时长请填写 1 秒至 24 小时内的分钟数。';return}
  if(manualActivityKind.value!=='game'&&(manualActivitySteamAccount.value.trim()||appId!=null)){manualActivityFormError.value='Steam 账号和 App ID 只用于游戏记录。';return}
  if(appId!=null&&(!Number.isInteger(appId)||appId<=0)){manualActivityFormError.value='Steam App ID 需要是正整数。';return}
  manualActivitySaving.value=true;manualActivityFormError.value='';manualActivityNotice.value=''
  const payload={date:selected.value,kind:manualActivityKind.value,name,duration_seconds:duration==null?null:Math.round(duration),start_local:null,end_local:null,note:manualActivityNote.value.trim()||null,steam_account_id:manualActivityKind.value==='game'?manualActivitySteamAccount.value.trim()||null:null,steam_app_id:manualActivityKind.value==='game'?appId:null,...(manualActivityEditing.value?{revision:manualActivityEditing.value.revision}:{})}
  try{await mutate(manualActivityEditing.value?'/manual-activities/'+manualActivityEditing.value.id:'/manual-activities',manualActivityEditing.value?'PATCH':'POST',payload);manualActivityNotice.value=manualActivityEditing.value?'活动已修改。若与导入记录关系仍成立，可继续保留或重新确认。':'已写入这一天的手动活动。';resetManualActivityForm();await loadManualActivities(selected.value)}
  catch(e){manualActivityFormError.value='保存失败，输入内容仍在这里：'+(e as Error).message}
  finally{manualActivitySaving.value=false}
}
async function deleteManualActivity(item:ManualActivity){if(!window.confirm(`删除“${item.name}”这条手动活动？`))return;manualActivitySaving.value=true;manualActivityFormError.value='';manualActivityNotice.value='';try{await mutate('/manual-activities/'+item.id,'DELETE',{revision:item.revision});manualActivityNotice.value='活动已删除。';if(manualActivityEditing.value?.id===item.id)resetManualActivityForm();await loadManualActivities(selected.value)}catch(e){manualActivityFormError.value='删除失败：'+(e as Error).message}finally{manualActivitySaving.value=false}}
async function reconcileManualActivity(item:ManualActivity,match:{manic_common_id:number;manic_application:string},decision:'same_activity'|'separate'){
  manualActivitySaving.value=true;manualActivityFormError.value='';manualActivityNotice.value=''
  try{await mutate('/manual-activities/'+item.id+'/reconciliation','PUT',{revision:item.revision,decision,manic_common_id:match.manic_common_id,manic_application:match.manic_application});manualActivityNotice.value=decision==='same_activity'?'已确认同一活动，汇总不会重复加时长。':'已确认是独立活动，汇总会与 ManicTime 分开计入。';await loadManualActivities(selected.value)}
  catch(e){manualActivityFormError.value='确认关系失败，请刷新后重试：'+(e as Error).message}
  finally{manualActivitySaving.value=false}
}
const manicTimeApplications=computed(()=>manicTimeDay.value?.applications.slice().sort((a,b)=>b.seconds-a.seconds)||[])
const manicTimeMainApps=computed(()=>manicTimeApplications.value.filter(app=>app.seconds>=60))
const manicTimeShortApps=computed(()=>manicTimeApplications.value.filter(app=>app.seconds<60))
const manicTimeMaxHour=computed(()=>Math.max(1,...(manicTimeDay.value?.hours||[]).map(hour=>hour.seconds)))
function durationLabel(seconds:number){if(seconds>0&&seconds<30)return '不足 1 分钟';const minutes=Math.round(seconds/60);if(minutes<60)return `${minutes} 分钟`;const hours=Math.floor(minutes/60),rest=minutes%60;return rest?`${hours} 小时 ${rest} 分钟`:`${hours} 小时`}
function localImportedAt(value:string|null){if(!value)return '时间未提供';const date=new Date(value);return Number.isNaN(date.getTime())?'时间未提供':new Intl.DateTimeFormat('zh-CN',{timeZone:'Asia/Shanghai',year:'numeric',month:'2-digit',day:'2-digit',hour:'2-digit',minute:'2-digit',hour12:false}).format(date)}
const steamAccounts=computed(()=>{const grouped=new Map<string,SteamLocalDay['items']>();for(const item of steamLocalDay.value?.items||[])grouped.set(item.account,[...(grouped.get(item.account)||[]),item]);return [...grouped.entries()].map(([account,items])=>({account,items}))})
async function findRecentEvidence(batchId:string){
  const end=today(), startDate=new Date(end+'T00:00:00');startDate.setDate(startDate.getDate()-365);const start=startDate.toLocaleDateString('sv-SE')
  const key=`${batchId}|${end}`
  if(recentEvidenceCacheKey===key)return
  recentEvidenceCacheKey=key;recentEvidenceDate.value='';recentEvidenceChecked.value=false;recentEvidenceError.value=false;recentEvidenceLoading.value=true
  try {
    const q=`/context/range?from=${start}&to=${end}`+(batchId?`&finance_batch=${encodeURIComponent(batchId)}`:'')
    const result=await request<Range>(q)
    if(batch.value!==batchId||today()!==end)return
    recentEvidenceDate.value=[...result.days].sort((a,b)=>b.date.localeCompare(a.date)).find(d=>coverage(d)>0)?.date||''
    recentEvidenceChecked.value=true
  } catch {
    if(batch.value===batchId&&today()===end){recentEvidenceCacheKey='';recentEvidenceChecked.value=true;recentEvidenceError.value=true}
  } finally {if(batch.value===batchId&&today()===end)recentEvidenceLoading.value=false}
}
function setMode(next:typeof mode.value){
  if(next===mode.value)return
  const anchor=validDate(selected.value)?selected.value:today()
  mode.value=next
  if(next==='custom'){from.value=anchor;to.value=anchor}
  else{const bounds=periodBounds(next,anchor);from.value=bounds.start;to.value=bounds.end}
  selected.value=anchor
  void load()
}
function openDate(date:string){
  if(!validDate(date)){error.value='请选择有效日期。';return}
  pickerOpen.value=false
  const changed=selected.value!==date
  selected.value=date
  if(changed&&props.detailView)emit('dateChange',date)
  if(mode.value==='day')prepareDaySwitch(date)
  if(date>=from.value&&date<=to.value){void loadDay(date);return}
  if(mode.value==='custom')mode.value='day'
  const bounds=periodBounds(mode.value,date);from.value=bounds.start;to.value=bounds.end
  void load()
}
function prepareDaySwitch(date:string){dayLoading.value=true;evidence.value=[];financeSummary.value=null;dayFinanceSummary.value=null;dayFinanceError.value='';dayLedger.value=null;dayLedgerError.value='';dayLedgerLoading.value=!!batch.value;dayFinanceTrend.value=null;dayFinanceTrendError.value='';manicTimeDay.value=null;manicTimeError.value='';manicTimeLoading.value=true;steamLocalDay.value=null;steamLocalError.value='';steamLocalLoading.value=true;manualActivityDay.value=null;manualActivityError.value='';manualActivityLoading.value=true;resetManualActivityForm();void loadAnalysis(date)}
function openDay(date:string){if(!validDate(date))return;mode.value='day';from.value=to.value=selected.value=date;emit('dateChange',date);pickerOpen.value=false;prepareDaySwitch(date);void load()}
function openMonth(month:string){const date=month+'-01';mode.value='month';const bounds=monthBounds(date);from.value=bounds.start;to.value=bounds.end;selected.value=date;void load()}
function movePeriod(direction:number){
  const anchor=validDate(selected.value)?selected.value:today()
  if(mode.value==='day'){openDate(shifted(anchor,direction));return}
  if(mode.value==='custom'){
    const span=daysInclusive.value;if(span<1||span>366)return
    from.value=shifted(from.value,direction*span);to.value=shifted(to.value,direction*span);selected.value=direction>0?from.value:to.value;void load();return
  }
  const day=new Date(anchor+'T00:00:00');const date=mode.value==='month'?new Date(day.getFullYear(),day.getMonth()+direction,Math.min(day.getDate(),new Date(day.getFullYear(),day.getMonth()+direction+1,0).getDate())).toLocaleDateString('sv-SE'):new Date(day.getFullYear()+direction,day.getMonth(),Math.min(day.getDate(),new Date(day.getFullYear()+direction,day.getMonth()+1,0).getDate())).toLocaleDateString('sv-SE')
  openDate(date)
}
async function loadPickerMonth(){
  const month=pickerMonth.value,number=++pickerGeneration;pickerLoading.value=true;pickerDays.value=[];pickerSteamDays.value={}
  try{const bounds=monthBounds(month+'-01');const q=`/context/range?from=${bounds.start}&to=${bounds.end}`+(batch.value?`&finance_batch=${encodeURIComponent(batch.value)}`:'');const [result,steamDays]=await Promise.all([request<Range>(q),loadSteamDays(bounds.start,bounds.end)]);if(number===pickerGeneration){pickerDays.value=result.days;pickerSteamDays.value=steamDays}}
  catch(e){if(number===pickerGeneration)error.value='日期资料读取失败：'+(e as Error).message}
  finally{if(number===pickerGeneration)pickerLoading.value=false}
}
function setPickerMonth(date:string){pickerMonth.value=date.slice(0,7);pickerYear.value=Number(date.slice(0,4));pickerMonthNumber.value=Number(date.slice(5,7));if(pickerOpen.value)void loadPickerMonth()}
function openPicker(){pickerOpen.value=true;setPickerMonth(validDate(selected.value)?selected.value:today())}
function shiftPickerMonth(direction:number){const d=new Date(pickerYear.value,pickerMonthNumber.value-1+direction,1);setPickerMonth(d.toLocaleDateString('sv-SE'))}
function jumpPickerMonth(){if(!Number.isInteger(pickerYear.value)||pickerYear.value<1900||pickerYear.value>9998||pickerMonthNumber.value<1||pickerMonthNumber.value>12)return;setPickerMonth(`${pickerYear.value}-${String(pickerMonthNumber.value).padStart(2,'0')}-01`)}
function onKeyDown(event:KeyboardEvent){if(event.key==='Escape')pickerOpen.value=false}
async function load(){
  if(!from.value||!to.value)return
  if(daysInclusive.value<1||daysInclusive.value>366){error.value='请选择 1 至 366 天的范围。';return}
  if(mode.value==='day'){prepareDaySwitch(selected.value);if(validDate(selected.value)){void loadDay(selected.value);setPickerMonth(selected.value)}}
  const n=++generation,rangeBatch=batch.value;loading.value=true;error.value='';data.value=null;steamRangeDays.value={};if(mode.value!=='month')++monthGeneration
  try {const q=`/context/range?from=${from.value}&to=${to.value}`+(rangeBatch?`&finance_batch=${encodeURIComponent(rangeBatch)}`:'');const [result,steamDays]=await Promise.all([request<Range>(q),loadSteamDays(from.value,to.value)]);if(n!==generation)return;steamRangeDays.value=steamDays;if(batch.value!==rangeBatch)return;data.value=result;const latest=[...result.days].reverse().find(rangeHasContent)?.date||result.days.at(-1)?.date||'';selected.value=mode.value==='day'&&validDate(selected.value)?selected.value:result.days.some(d=>d.date===selected.value)?selected.value:latest;if(mode.value==='day'&&selected.value&&!validDate(selected.value)){void loadDay(selected.value);setPickerMonth(selected.value)}if(mode.value==='month')void loadMonthEvidence(result.days);if(result.totals.evidence_days===0)void findRecentEvidence(batch.value)}
  catch(e){if(n===generation&&batch.value===rangeBatch){error.value=(e as Error).message;}} finally {if(n===generation)loading.value=false}
}
async function loadMonthEvidence(days:Day[]){
  const n=++monthGeneration;monthEvidence.value={};monthLoading.value=true
  const queue=days.filter(d=>coverage(d)>0).map(d=>d.date)
  let index=0
  async function worker(){while(index<queue.length&&n===monthGeneration){const date=queue[index++]!;try{const q='/context/day?date='+date+(batch.value?`&finance_batch=${encodeURIComponent(batch.value)}`:'');const result=await request<DayResponse>(q);if(n===monthGeneration)monthEvidence.value={...monthEvidence.value,[date]:result.evidence}}catch{/* counts remain visible if a preview fails */}}}
  await Promise.all(Array.from({length:Math.min(4,queue.length)},()=>worker()))
  if(n===monthGeneration)monthLoading.value=false
}
async function loadAnalysis(date:string,force=false){
  if(!force&&analysisDate.value===date)return
  analysisDate.value=date
  const n=++analysisGeneration;analysisOperation++;analysisRecovery.value=null;analysisSaving.value=false;analysisMetadata.value=null;analysisHistoryStale.value=null;analysisGenerationCurrent.value=null;analysisIncludeHistory.value=true
  analysis.value=null;analysisDraft.value='';analysisQuestion.value='';analysisCopiedContext.value='';analysisError.value='';analysisNotice.value='';analysisGenerating.value=false;analysisLoading.value=true
  void loadAnalysisMemory(date,n)
  try{
    const inputRevision=analysisInputRevision
    const result=await request<{item:DayAnalysis|null}&AnalysisGenerationRead>('/day-analyses/'+date)
    if(n!==analysisGeneration||selected.value!==date)return
    if(inputRevision!==analysisInputRevision){analysisNotice.value='读取期间输入已修改，已保留你的内容；如需恢复已存版本请重新载入。';return}
    analysisMetadata.value=result.item?.generation_context||null;analysisHistoryStale.value=result.history_stale??null;analysisGenerationCurrent.value=result.generation_current||null;analysisQuestion.value=result.item?.generation_context?.question||''
    analysis.value=result.item
    analysisDraft.value=result.item?.body||''
    analysisCopiedContext.value=result.item?.context_text||''
    analysisSourceLabel.value=result.item?.source_label||''
  }catch(e){if(n===analysisGeneration)analysisError.value='已保存的分析读取失败：'+(e as Error).message}
  finally{if(n===analysisGeneration)analysisLoading.value=false}
}
async function loadAnalysisMemory(date:string,generation:number){analysisMemory.value=null;analysisMemoryError.value='';analysisMemoryLoading.value=true;try{const result=await request<DayMemoryContext>('/day-analyses/'+date+'/memory-context');if(generation===analysisGeneration&&selected.value===date)analysisMemory.value=result}catch(e){if(generation===analysisGeneration&&selected.value===date)analysisMemoryError.value=(e as Error).message}finally{if(generation===analysisGeneration&&selected.value===date)analysisMemoryLoading.value=false}}
async function loadAnalysisProvider(){
  analysisProviderLoading.value=true
  try{analysisProvider.value=await request<AnalysisProvider>('/day-analyses/provider')}
  catch(e){analysisProvider.value={provider:'codex_chatgpt',connected:false,reason:(e as Error).message}}
  finally{analysisProviderLoading.value=false}
}
const analysisCriticalLoading=computed(()=>dayLoading.value||dayFinanceLoading.value||dayLedgerLoading.value||manicTimeLoading.value||steamLocalLoading.value||manualActivityLoading.value)
const analysisEvidenceEntries=computed(()=>dayEntries.value.filter(entry=>entry.item.source_type!=='finance_observation'))
const analysisSourceCoverage=computed(()=>{
  const evidenceStatus=dayLoading.value?'生活资料读取中…':error.value?'生活资料暂不可用':`${analysisEvidenceEntries.value.length} 项生活资料`
  const financeStatus=dayFinanceLoading.value?'账单读取中…':dayFinanceError.value?'账单摘要暂不可用':dayFinanceSummary.value?.available?`${dayFinanceSummary.value.summary.group_count} 组账单线索`:'当天无账单线索'
  const manualFinanceStatus=dayLoading.value?'手填流水读取中…':error.value?'手填流水暂不可用':`${evidence.value.filter(item=>item.source_type==='finance_manual_record').length} 条手填流水`
  const ledgerStatus=dayLedgerLoading.value?'已整理记录读取中…':dayLedgerError.value?'已整理记录暂不可用':!batch.value?'未选择账单批次':dayLedger.value?.summary.event_count?`${dayLedger.value.summary.event_count} 条已整理经济记录（所选批次）`:'当天无已整理经济记录（所选批次）'
  const manicStatus=manicTimeLoading.value?'ManicTime 读取中…':manicTimeError.value?'ManicTime 暂不可用':manicTimeDay.value?.available?`${manicTimeDay.value.applications.length} 个应用前台记录`:'ManicTime 当天未接入'
  const manualStatus=manualActivityLoading.value?'手动活动读取中…':manualActivityError.value?'手动活动暂不可用':manualActivityDay.value?`${manualActivityDay.value.activities.length} 条手动活动`:'手动活动当天未接入'
  const steamStatus=steamLocalLoading.value?'Steam 读取中…':steamLocalError.value?'Steam 暂不可用':steamLocalDay.value?.available===false?'Steam 当天未接入快照':steamLocalDay.value?.items.length?`${steamLocalDay.value.items.length} 条 Steam 最近游玩线索`:'Steam 已接入快照，当天没有最新游玩线索'
  return `本次来源：${evidenceStatus}；${manualFinanceStatus}；${financeStatus}；${ledgerStatus}；${manicStatus}；${manualStatus}；${steamStatus}`
})
function cappedLines(lines:string[],limit:number){return lines.length>limit?[...lines.slice(0,limit),`[其余 ${lines.length-limit} 项已省略，请回到日期页查看。]`]:lines}
function clipSummary(value:string,limit:number){return value.length>limit?value.slice(0,Math.max(0,limit-34))+'\n[本节过长，后续内容已省略。]':value}
function analysisContextWithoutQuestion(value:string){return value.split('\n\n【我的问题】')[0]?.trim()||''}
const memorySectionMarker='\n[当前有效记忆；'
function analysisBaseContext(value:string){const at=value.indexOf(memorySectionMarker);return at<0?value:value.slice(0,at)}
const analysisTruncationNotice='\n[当天资料末尾因总上下文 15000 字限制截断]\n'
const analysisStale=computed(()=>{
  if(!analysis.value||analysisCriticalLoading.value||analysisMemoryLoading.value)return false
  const metadata=analysis.value.generation_context
  if(metadata){if(analysisCurrentBaseHash.value&&metadata.base_context_hash!==analysisCurrentBaseHash.value)return true;return !analysisMemoryError.value&&!!analysisMemory.value&&metadata.memory_context_hash!==analysisMemory.value.context_hash}
  const full=analysis.value.context_text||'',saved=analysisContextWithoutQuestion(analysisBaseContext(full))
  if(!saved||!['【生活资料】','【手工财务记录（与导入账单分列）】','【账单来源线索（非确认支出）】','【已整理经济记录（所选批次、非全账户）】','【ManicTime 前台应用记录（非 Steam 游戏时长）】','【Steam 本机最近游玩线索（非历史或每日时长）】'].every(section=>saved.includes(section)))return true
  const current=analysisContext('').trim(),truncatedAt=saved.indexOf(analysisTruncationNotice.trim())
  if(truncatedAt>=0){if(!current.startsWith(saved.slice(0,truncatedAt)))return true}
  else if(saved!==current)return true
  if(analysisMemoryError.value)return false
  const at=full.indexOf(memorySectionMarker),savedMemory=at<0?'':full.slice(at).trim(),currentMemory=analysisMemory.value?.context_text?.trim()||''
  return savedMemory!==currentMemory&&(at>=0||!!analysisMemory.value?.selected_count)
})
function analysisContext(question=''){
  const entries=analysisEvidenceEntries.value.slice(0,32)
  const evidenceLines=entries.map((entry,index)=>{
    const detail=stripImportCitation(readable(entry.derived?entry.body:cleanText(entry.item))).replace(/SHA-?256\s*[:：]?\s*[a-f0-9]{8,64}/gi,'').slice(0,260)
    return `${index+1}. [${entry.category}] ${entry.heading}\n   ${provenance(entry.item)}${detail?'\n   '+detail:''}`
  })
  if(analysisEvidenceEntries.value.length>entries.length)evidenceLines.push(`[另有 ${analysisEvidenceEntries.value.length-entries.length} 项生活资料未放入本次摘要，请回到日期页查看。]`)
  const manualFinance=evidence.value.filter(item=>item.source_type==='finance_manual_record')
  const manualFinanceLines=dayLoading.value?['正在读取手填流水；本次尚未纳入。']:error.value?['手填流水暂不可用；本次未纳入。']:manualFinance.length?[
    '以下是手动填写的人民币流水，与导入账单记录可能对应同一笔，不能相加；转账不计消费，退款按发生日记录。',
    ...cappedLines(manualFinance.map((item,index)=>`${index+1}. ${item.title||'未命名'} · ${item.kind||'类型未提供'} · ${item.amount==null?'金额未提供':financeMoney(item.amount)} · ${item.category||'未分类'}${item.text||item.note?` · ${item.text||item.note}`:''} · 记录 ${item.id} 修订 ${item.revision??'未提供'}`),16),
  ]:['当天没有手填流水。']
  const finance=dayFinanceSummary.value
  const financeBatch=batches.value.find(item=>item.id===finance?.batch_id)?.source_batch||finance?.batch_id||'未指定批次'
  const financeLines=dayFinanceLoading.value?['正在读取当天账单摘要；本次尚未纳入。']:dayFinanceError.value?['账单摘要暂不可用；本次未纳入账单细节。']:!finance?.available?['当天没有可用账单线索。']:[
    `批次范围：${financeBatch}。本节只描述该批次在当天匹配到的账单来源线索，不等于确认的个人净支出。`,
    `候选支出：${finance.summary.candidate_expense==null?'金额未提供':financeMoney(finance.summary.candidate_expense)}，${finance.summary.candidate_expense_group_count} 组候选；这些是账单来源线索，不是已确认消费、到店、收货或完成事项。`,
    `当天分组：${finance.summary.group_count} 组；已排除 ${finance.summary.excluded_group_count} 组；已确认净支出尚未提供。摘要金额、类别与商家汇总覆盖该批次当天全部匹配分组；下方仅提供 ${finance.shown}/${finance.total} 条明细${finance.truncated?'（接口已截断）':''}。`,
    `类别汇总：${finance.categories.length?cappedLines(finance.categories.map(item=>`${item.key} ${financeMoney(item.amount)} · ${item.group_count} 组`),8).join('；'):'未提供类别汇总。'}`,
    ...cappedLines(finance.items.map((item,index)=>`${index+1}. ${item.time||'时间未提供'} · ${item.merchant} · ${financeMoney(item.amount)} · ${item.category} · ${item.classification==='candidate_expense'?'候选支出':'排除线索'}${item.reason?`（${financeReason(item.reason)}）`:''}`),12),
    ...cappedLines(finance.exclusions.map(item=>`排除线索：${item.label} · ${item.group_count} 组${item.amount==null?'':` · ${financeMoney(item.amount)}`}${item.reason?` · ${financeReason(item.reason)}`:''}`),8),
  ]
  const ledger=dayLedger.value
  const ledgerBatch=batches.value.find(item=>item.id===batch.value)?.source_batch||batch.value||'未选择'
  const ledgerLines=dayLedgerLoading.value?['正在读取已整理经济记录；本次尚未纳入。']:dayLedgerError.value?[`已整理记录暂不可用；本次不能判断该批次净支出。`]:!batch.value?['未选择账单批次；本次没有已整理净额。']:!ledger?.summary.event_count?[`批次：${ledgerBatch}；当天没有已整理经济记录。不能据此推断当天没有支出。`]:[
    `批次：${ledgerBatch}；仅是该批次已整理记录，不覆盖全部账户。当前普通支出规则覆盖明确的微信商户消费，另有本人明确确认的关联。金额不证明到店、收货或完成事项。`,
    `已整理记录净支出 ${financeMoney(ledger.summary.net_expense)}；已整理支出 ${financeMoney(ledger.summary.gross_expense)}；关联退款 ${financeMoney(ledger.summary.refund_income)}；共 ${ledger.summary.event_count} 条。`,
    ...cappedLines(ledger.items.map((item,index)=>`${index+1}. ${item.title||'标题未提供'} · ${financeMoney(item.amount)} · ${item.category||'类别未标注'} · ${item.kind==='expense'?'已整理支出':item.kind==='refund'?'关联退款':item.kind==='own_transfer'?'本人互转':item.kind==='duplicate'?'同次购买排除':item.kind}${item.origin==='rules_wechat_merchant_v1'?' · 规则整理':item.origin==='user_relation'?' · 本人关联确认':''} · 来源组 ${item.group_id}`),8),
  ]
  const manicLines=manicTimeLoading.value?['正在读取 ManicTime；本次尚未纳入。']:manicTimeError.value?['ManicTime 暂不可用；本次未纳入。']:!manicTimeDay.value?.available?['ManicTime 当天未接入。']:[
    `前台应用总时长：${durationLabel(manicTimeDay.value.total_seconds)}。这是电脑应用前台秒数，不代表 Steam 游戏时长。`,
    ...cappedLines(manicTimeApplications.value.map((app,index)=>`${index+1}. ${app.name} · ${durationLabel(app.seconds)}（${app.seconds} 秒）`),15),
  ]
  const manualLines=manualActivityLoading.value?['正在读取手动活动；本次尚未纳入。']:manualActivityError.value?['手动活动暂不可用；本次未纳入。']:!manualActivityDay.value?.activities.length?['当天没有手动软件或游戏活动。']:[
    `手动已知时长：${durationLabel(manualActivityDay.value.manual_known_seconds)}。与 ManicTime 合并后的已知时长 ${durationLabel(manualActivityDay.value.combined_known_seconds)}；其中 ${durationLabel(manualActivityDay.value.unresolved_manual_seconds)} 可能重叠，未自动相加。`,
    ...manualActivityDay.value.activities.map((item,index)=>`${index+1}. ${activityKindLabel(item.kind)} · ${item.name}${item.duration_seconds==null?' · 时长未填写':` · ${durationLabel(item.duration_seconds)}`} · ${activityRelationshipLabel(item)}${item.note?` · ${item.note}`:''}${item.steam_account_id?` · Steam 标识：${item.steam_account_id}${item.steam_app_id?` / ${item.steam_app_id}`:''}`:''}`),
  ]
  const steamLines=steamLocalLoading.value?['正在读取 Steam；本次尚未纳入。']:steamLocalError.value?['Steam 最近游玩线索暂不可用；本次未纳入。']:steamLocalDay.value?.available===false?['Steam 当天未接入快照。']:!steamLocalDay.value?.items.length?['Steam 已接入快照，当天没有最新游玩线索。']:[
    '以下是两个已授权账号最新快照中的应用 LastPlayed 线索；每个应用只保留最新一次时间，之后再次游玩可能使旧日期不再显示。它不是完整历史、当天游玩事件、逐次会话或每日时长。',
    ...steamAccounts.value.flatMap(group=>[`账号：${group.account}`, ...cappedLines(group.items.map((item,index)=>`${index+1}. ${item.name}（App ${item.appid}）· 本机最近游玩：${localImportedAt(item.last_played_at)}${item.observed_at?` · 快照：${localImportedAt(item.observed_at)}`:''}`),12)]),
  ]
  const sections=[
    `请分析 ${selected.value} 的生活记录。请区分来源明确的事实、推测和待回答的问题；不要编造经历。账单只代表支付线索，不证明到店、收货或完成事项。请给出简明分析并指出证据不足之处。`,
    clipSummary(`【生活资料】\n${error.value?'生活资料暂不可用；本次未纳入生活资料细节。':evidenceLines.length?evidenceLines.join('\n'):'当前日期没有已接入的生活资料。'}`,4800),
    clipSummary(`【同一经历的关联】\n${error.value?'关联资料暂不可用。':evidence.value.filter(item=>item.source_type==='record_link').map(item=>`${item.text||item.title||'关联'} · 关系 ${item.id} 修订 ${item.revision??'未提供'}`).join('\n')||'没有已建立的事项与手工账关联。'}`,1600),
    clipSummary(`【手工财务记录（与导入账单分列）】\n${manualFinanceLines.join('\n')}`,1600),
    clipSummary(`【账单来源线索（非确认支出）】\n${financeLines.join('\n')}`,1700),
    clipSummary(`【已整理经济记录（所选批次、非全账户）】\n${ledgerLines.join('\n')}`,1000),
    clipSummary(`【ManicTime 前台应用记录（非 Steam 游戏时长）】\n${manicLines.join('\n')}`,1800),
    clipSummary(`【手动软件与游戏活动】\n${manualLines.join('\n')}`,1800),
    clipSummary(`【Steam 本机最近游玩线索（非历史或每日时长）】\n${steamLines.join('\n')}`,2600),
  ]
  const questionText=question.trim()?`【我的问题】\n${question.trim().slice(0,1000)}`:''
  const context=[...sections,questionText].filter(Boolean).join('\n\n')
  return context.length<=15000?context:context.slice(0,14950)+'\n[上下文过长，后续内容已省略。]'
}
async function copyAnalysisContext(withQuestion=false){
  if(analysisCriticalLoading.value){analysisNotice.value='当天关键来源仍在读取，请稍后再复制。';return}
  const text=analysisContext(withQuestion?analysisQuestion.value:''),n=analysisGeneration,signature=analysisRequestSignature(),inputRevision=analysisInputRevision
  try{
    await navigator.clipboard.writeText(text)
    if(!analysisAlive||n!==analysisGeneration||signature!==analysisRequestSignature()||inputRevision!==analysisInputRevision)return
    analysisMetadata.value=null;analysisHistoryStale.value=null;analysisGenerationCurrent.value=null
    analysisCopiedContext.value=text
    analysisSourceLabel.value='ChatGPT 手动整理'
    analysisNotice.value=withQuestion&&analysisQuestion.value.trim()?'已复制当天资料和问题，可粘贴到 ChatGPT。':'已复制当天资料，可粘贴到 ChatGPT。'
    analysisError.value=''
  }catch{analysisNotice.value='复制失败。请检查浏览器剪贴板权限后重试。'}
}
function analysisPaste(event:ClipboardEvent){if(replacesAnalysisOnPaste(event,analysisDraft.value))markAnalysisManual()}
function markAnalysisManual(){
  analysisMetadata.value=null;analysisHistoryStale.value=null;analysisGenerationCurrent.value=null;analysisCopiedContext.value=analysisContext('');analysisSourceLabel.value='ChatGPT 手动整理';analysisNotice.value='已改为手动分析，旧生成快照不再作为这份内容的依据。'
}
async function generateAnalysis(){
  const date=selected.value
  if(!analysisProvider.value?.connected||!validDate(date)||analysisCriticalLoading.value||analysisLoading.value||analysisGenerating.value||analysisSaving.value||analysisMemoryLoading.value)return
  const n=analysisGeneration,operation=++analysisOperation,signature=analysisRequestSignature(),inputRevision=analysisInputRevision,question=analysisQuestion.value.trim(),include_history=analysisIncludeHistory.value
  analysisGenerating.value=true;analysisRecovery.value=null;analysisError.value='';analysisNotice.value=''
  try{
    await loadAnalysisMemory(date,n)
    if(!analysisAlive||operation!==analysisOperation||n!==analysisGeneration||signature!==analysisRequestSignature()||analysisMemoryError.value)return
    const context=analysisContext('')
    const payload={context_text:context,question,include_history,...(analysisHealthRefs.value.length?{health_refs:analysisHealthRefs.value.map(reference=>({...reference}))}:{})}
    const result=await request<{body:string;context_text:string;source_label:string;generation_context?:AnalysisGenerationContext|null}>('/day-analyses/'+date+'/draft',{method:'POST',body:JSON.stringify(payload),timeoutMs:200000})
    if(!analysisAlive||operation!==analysisOperation||n!==analysisGeneration||signature!==analysisRequestSignature())return
    if(inputRevision!==analysisInputRevision){analysisNotice.value='生成期间输入已修改，已保留新输入，没有用迟到结果覆盖。';return}
    if(result.generation_context&&(result.generation_context.from!==date||result.generation_context.to!==date||result.generation_context.question!==question||result.generation_context.include_history!==include_history))throw new Error('生成证据的日期、问题或历史选项未核对一致，未替换当前正文。')
    analysisMetadata.value=result.generation_context||null;analysisHistoryStale.value=null;analysisGenerationCurrent.value=null
    analysisDraft.value=result.body;analysisCopiedContext.value=result.context_text;analysisSourceLabel.value=result.source_label
    analysisNotice.value='分析已生成，检查后点击“保存分析”写入这一天。'
  }catch(e){if(analysisAlive&&operation===analysisOperation&&n===analysisGeneration&&signature===analysisRequestSignature()){analysisRecovery.value=recoveryForError(e);analysisError.value=e instanceof ApiError&&e.code==='HEALTH_CONTEXT_STALE'?'健康摘要授权或版本已变化，请刷新当天资料后再生成。':draftRecoveryText(e)}}
  finally{if(analysisAlive&&operation===analysisOperation&&n===analysisGeneration)analysisGenerating.value=false}
}
async function saveAnalysis(){
  const body=analysisDraft.value.trim(),date=selected.value
  if(!body||analysisSaving.value||analysisGenerating.value||analysisLoading.value)return
  const n=analysisGeneration,operation=++analysisOperation,signature=analysisRequestSignature(),inputRevision=analysisInputRevision,revision=analysis.value?.revision??0
  const context=analysisCopiedContext.value||analysisContext(''),metadata=analysisMetadata.value
  analysisSaving.value=true;analysisError.value='';analysisNotice.value=''
  try{
    const result=await mutate('/day-analyses/'+date,'PUT',{body,context_text:context,source_label:analysisSourceLabel.value||analysis.value?.source_label||'ChatGPT 手动整理',generation_context:metadata},revision)
    if(!analysisAlive||operation!==analysisOperation||n!==analysisGeneration||signature!==analysisRequestSignature())return
    analysis.value=result.item as unknown as DayAnalysis
    if(inputRevision!==analysisInputRevision){analysisNotice.value='发起保存时的正文已保存；期间的新输入仍保留，尚未保存。';return}
    analysisDraft.value=body;analysisCopiedContext.value=context;analysisSourceLabel.value=analysis.value.source_label;analysisMetadata.value=analysis.value.generation_context||null;analysisNotice.value='已保存这一天的分析。刷新页面只会读取这份内容和当时依据。'
  }catch(e){if(analysisAlive&&operation===analysisOperation&&n===analysisGeneration&&signature===analysisRequestSignature())analysisError.value='保存失败，输入仍在：'+(e as Error).message}
  finally{if(analysisAlive&&operation===analysisOperation&&n===analysisGeneration)analysisSaving.value=false}
}
let lastBatchRefresh='',activeWritingRequest:Promise<DayWriting|null>=Promise.resolve(null)
function applyDayContext(result:DayResponse,date:string,projected:DayWriting|null){evidence.value=result.evidence;analysisHealthRefs.value=(result.health_refs||[]).filter(reference=>reference.id===date&&typeof reference.version==='string');financeSummary.value=result.finance;if(props.detailView){const ids=new Set((projected?.entries||[]).map(item=>item.source_type+':'+item.id));for(const entry of displayEntries(result.evidence))if(!ids.has(entry.item.source_type+':'+entry.item.id))void loadFullRecord(entry);for(const item of result.evidence.filter(item=>item.source_type==='collection'))void loadCollectionImages(item);for(const item of result.evidence.filter(item=>item.source_type==='capture'))void loadCaptureReferences(item.id)}}
async function loadDay(date:string){
  lastBatchRefresh='';selected.value=date;const n=++dayGeneration;fullRecords.value={};fullDocuments.value={};fullRecordLoading.value={};fullRecordError.value={};collectionImages.value={};captureReferences.value={};captureReferenceErrors.value={};dayLoading.value=true;error.value='';evidence.value=[];analysisHealthRefs.value=[];financeSummary.value=null
  const writingRequest=props.detailView?loadWriting(date,n):Promise.resolve(null);activeWritingRequest=writingRequest
  void loadDayBatches(date,n)
  loadManicTime(date)
  loadSteamLocal(date)
  void loadManualActivities(date,n)
  void loadAnalysis(date)
  void loadFinanceDay(date,n)
  void loadDayLedger(date,n)
  const selectedBatch=batch.value
  try {const q='/context/day?date='+date+(selectedBatch?'&finance_batch='+encodeURIComponent(selectedBatch):'');const [result,projected]=await Promise.all([readDayContext(props.cursor,q,()=>request<DayResponse>(q)),writingRequest]);if(n===dayGeneration&&selected.value===date&&batch.value===selectedBatch)applyDayContext(result,date,projected)}
  catch(e){if(n===dayGeneration&&selected.value===date&&batch.value===selectedBatch){evidence.value=[];error.value=(e as Error).message}} finally {if(n===dayGeneration&&selected.value===date&&batch.value===selectedBatch)dayLoading.value=false}
}
async function loadDayBatches(date:string,n:number){
  dayBatches.value=[];dayBatchesError.value='';dayBatchesLoading.value=true
  try{
    const result=await request<{items:DayBatch[]}>('/finance/day-batches?date='+encodeURIComponent(date),{timeoutMs:30000})
    if(n!==dayGeneration||selected.value!==date)return
    dayBatches.value=result.items
    if(batch.value&&result.items.length&&!result.items.some(item=>item.id===batch.value)){
      batch.value=result.items[0]!.id
      onBatchChange()
    }
  }catch(e){if(n===dayGeneration&&selected.value===date)dayBatchesError.value=(e as Error).message}
  finally{if(n===dayGeneration&&selected.value===date)dayBatchesLoading.value=false}
}
async function loadFinanceDay(date:string,n:number){
  const selectedBatch=batch.value
  dayFinanceSummary.value=null;dayFinanceError.value='';dayFinanceLoading.value=true;dayFinanceTrend.value=null;dayFinanceTrendError.value=''
  try{const q='/finance/day-summary?date='+date+(selectedBatch?`&batch=${encodeURIComponent(selectedBatch)}`:'');const result=await request<FinanceDaySummary>(q);if(n===dayGeneration&&selected.value===date&&batch.value===selectedBatch){dayFinanceSummary.value=result;if(result.batch_id)void loadFinanceDayTrend(date,result.batch_id,n)}}
  catch(e){if(n===dayGeneration&&batch.value===selectedBatch)dayFinanceError.value=(e as Error).message}
  finally{if(n===dayGeneration&&batch.value===selectedBatch)dayFinanceLoading.value=false}
}
async function loadFinanceDayTrend(date:string,batchId:string,n:number){
  dayFinanceTrendLoading.value=true;dayFinanceTrendError.value=''
  try{const [year,month]=date.split('-').map(Number);const start=`${year}-${String(month).padStart(2,'0')}-01`;const q=new URLSearchParams({batch:batchId,from:start,to:date});const result=await request<FinanceAnalysisSlice>('/finance/analysis?'+q.toString());if(n===dayGeneration&&selected.value===date&&batch.value===batchId)dayFinanceTrend.value=result}
  catch(e){if(n===dayGeneration&&selected.value===date&&batch.value===batchId)dayFinanceTrendError.value=(e as Error).message}
  finally{if(n===dayGeneration&&selected.value===date&&batch.value===batchId)dayFinanceTrendLoading.value=false}
}
function financeMoney(value:number|null|undefined){return '¥'+Number(value||0).toLocaleString('zh-CN',{minimumFractionDigits:2,maximumFractionDigits:2})}
function financeReason(reason:string|null|undefined){return ({refund:'退款',transfer:'转账',failed_or_unsettled:'状态异常或未完成',ambiguous:'信息不明确',duplicate_observations:'重复来源'})[reason||'']||reason||'待核对'}
function financeReview(value:string|null|undefined){return ({pending:'待查看',deferred:'暂缓',reviewed:'已查看（非结算确认）'})[value||'']||''}
function financePlatform(value:string|null|undefined){return ({alipay:'支付宝',wechat:'微信'})[(value||'').toLowerCase()]||value||'来源平台未标注'}
function canOpen(item:Evidence){return ['source','journal','capture','collection','task','planned_task','finance_observation'].includes(item.source_type)}
function open(item:Evidence){if(item.source_type==='source')emit('source',item.id);else if(item.source_type==='journal')emit('journal',selected.value,item.id);else if(item.source_type==='capture')emit('capture',item.id);else if(item.source_type==='collection')emit('collection',item.id);else if(item.source_type==='finance_observation')emit('finance',item.finance_group_id||item.id,item.finance_batch_id||batch.value);else if(item.source_type==='task'||item.source_type==='planned_task')emit('task',item.id)}
function saveAsMemory(item:Evidence){
  if(!['daily_event','capture','journal'].includes(item.source_type)||!item.id)return
  const url=new URL(window.location.href)
  for(const key of ['memory_date','memory_source_type','memory_source_id','memory_source_revision'])url.searchParams.delete(key)
  url.searchParams.set('memory_date',selected.value)
  url.searchParams.set('memory_source_type',item.source_type)
  url.searchParams.set('memory_source_id',item.id)
  if(typeof item.revision==='number')url.searchParams.set('memory_source_revision',String(item.revision))
  url.hash='memory'
  window.location.assign(url.href)
}
async function loadDayLedger(date:string,n:number){
  const selectedBatch=batch.value;dayLedger.value=null;dayLedgerError.value='';dayLedgerLoading.value=!!selectedBatch
  if(!selectedBatch)return
  try{const query=new URLSearchParams({batch:selectedBatch,from:date,to:date});const result=await request<DayLedger>('/finance/ledger?'+query.toString());if(n===dayGeneration&&selected.value===date&&batch.value===selectedBatch)dayLedger.value=result}
  catch(e){if(n===dayGeneration&&selected.value===date&&batch.value===selectedBatch)dayLedgerError.value=(e as Error).message}
  finally{if(n===dayGeneration&&selected.value===date&&batch.value===selectedBatch)dayLedgerLoading.value=false}
}
function typeName(item:Evidence){return ({source:'已有日记',journal:'人工日记',capture:'随手记',daily_event:'事件',task:'已完成任务',planned_task:'计划任务',collection:'藏品 / 足迹',finance_observation:'账单线索 · 未确认',health_day:'健康日摘要'})[item.source_type]||item.label||item.source_type}
function statusName(status:string|undefined){return eventStatuses.find(item=>item.value===status)?.label||'待核实'}
function isAdmissionsImport(item:Evidence){return item.source_type==='capture'&&(/保研事项\s*[·・]\s*内容日期/.test(item.source_label||'')||/保研事项\s*[·・]\s*内容日期/.test(item.title||''))}
function stripImportCitation(value:string){return value.replace(/（\s*汇总第\d+行[^）]*）/g,'').replace(/（\s*mail\/[^）]*SHA-?256[^）]*）/gi,'').replace(/；?\s*SHA-?256\s*[:：]?\s*[a-f0-9]{8,64}/gi,'').trim()}
function importHeading(category:string,body:string){
  if(category==='申请与活动材料'&&body.startsWith('申请材料最早留痕：')){
    const match=body.match(/^申请材料最早留痕：([^；]+)；/);if(match)return match[1]!.replace(/\s*·\s*([^；]+)$/,(_all,detail:string)=>detail.trim()===match[1]!.split('·')[0]!.trim()?'':' · '+detail.trim())+'（申请资料最早留痕）'
  }
  if(category==='邮件往来'){
    const date=body.match(/^邮件头\s*([^；]+)；/)?.[1]||'';const subject=body.match(/主题：([^；]+)/)?.[1]||''
    if(subject)return `${date.slice(5,16).replace('T',' ')} · ${subject}`
  }
  const first=body.split(/[；。]/)[0]||body
  return first.length>85?first.slice(0,85)+'…':first
}
function displayEntries(items:Evidence[]):DisplayEntry[]{
  const result:DisplayEntry[]=[]
  for(const item of items){
    if(item.source_type==='finance_manual_record'||item.source_type==='record_link')continue
    if(!isAdmissionsImport(item)){result.push({key:item.source_type+item.id,item,category:typeName(item),heading:title(item),body:entryBody(item),derived:false});continue}
    let category='保研事项',index=0,active=''
    function add(){const body=stripImportCitation(active.replace(/^\s*[-*+]\s*/,''));if(body){const segments=body.split('；');const redundant=category==='邮件往来'?2:1;const detail=segments.length>redundant?segments.slice(redundant).join('；').trim():'';const statement=category==='邮件往来'&&/^邮件头\s/.test(segments[0]||'')?segments.slice(1).join('；').trim():body;result.push({key:`${item.id}:${index++}`,item,category,heading:importHeading(category,body),body:detail,derived:true,sourceStatement:statement})}active=''}
    for(const line of (item.text||'').split(/\r?\n/)){
      const section=line.match(/^\s*##\s+(.+?)\s*$/)
      if(section){add();category=section[1]!;continue}
      if(/^\s*[-*+]\s+/.test(line)){add();active=line;continue}
      if(active&&line.trim()&&!/^\s*#/.test(line))active+='\n'+line
    }
    add()
    if(index===0)result.push({key:item.source_type+item.id,item,category:typeName(item),heading:title(item),body:entryBody(item),derived:false})
  }
  return result
}
function readable(value:string){return value.replace(/^\s{0,3}#{1,6}\s*/gm,'').replace(/\*\*(.*?)\*\*/g,'$1').replace(/__(.*?)__/g,'$1').replace(/[`*_~]/g,'').replace(/\[([^\]]+)\]\([^)]*\)/g,'$1').replace(/\s+/g,' ').trim()}
function overviewExcerpt(entry:DisplayEntry){const body=readable(stripImportCitation(entry.body||entry.item.body||entry.item.text||''));if(!body||body===readable(entry.heading))return '';const text=body.startsWith(entry.heading)?body.slice(entry.heading.length).replace(/^[：:。\s]+/,''):body;return text.length>90?text.slice(0,90)+'…':text}
function bodyRepeatsHeading(entry:DisplayEntry){const body=fullRecords.value[entry.key]||entry.body;return !!body&&readable(body)===readable(entry.heading)}
function documentRepeatsHeading(entry:DisplayEntry){const first=fullDocuments.value[entry.key]?.content?.[0];if(entry.item.source_type!=='capture'||first?.type!=='heading')return false;const text=(node:any):string=>node.text||node.content?.map(text).join('')||'';const normalize=(value:string)=>value.replace(/\s+/g,' ').trim();return normalize(text(first))===normalize(entry.heading)}
function isImportNoise(value:string){return /^(保研日期记录[:：]|保研事项\s*[·・]|来源汇总|日期取自汇总表|申请材料日期只表示|计划与回顾按原文|来源[:：]\s*保研事项|SHA-?256|[a-f0-9]{48,})/i.test(value)}
function captureLines(item:Evidence){return (item.text||'').split(/\r?\n/).map(line=>readable(line.replace(/^\s*[-*+]\s*/,''))).map(line=>line.replace(/；?\s*SHA-256\s*[:：]?\s*[a-f0-9]{8,64}/gi,'').trim()).filter(line=>line&&!isImportNoise(line)&&line!=='申请与活动材料'&&line!=='推免系统结果')}
function title(item:Evidence){if(item.source_type==='capture'){const lines=captureLines(item);if(item.title&&!['随手记','direct','imported'].includes(readable(item.title))&&!isImportNoise(readable(item.title)))return readable(item.title);const line=lines.find(value=>value.length>=8)||lines[0]||'查看这条随手记';const headline=line.split(/[。！？]/)[0];return headline.length>105?headline.slice(0,105)+'…':headline}if(item.source_type==='source'){const name=(item.title||'').split(/[\\/]/).at(-1)||'';if(/^\d{4}[.年-]\d{1,2}[.月-]\d{1,2}/.test(name))return '当天的日记原文';return readable(name||item.label||'已有日记')}if(item.source_type==='journal')return '这一天写的日记';return readable(item.title||item.text||item.label||'未命名记录')}
function entryBody(item:Evidence){const body=item.source_type==='daily_event'?(item.body||item.text||''):visibleText(item);if(item.source_type!=='capture')return body;const heading=title(item);if(heading.length>=105||!body.startsWith(heading))return body;const rest=body.slice(heading.length);return /^[。！？\s]/.test(rest)?rest.replace(/^[。！？\s]+/,'').trim():body}
function cleanText(item:Evidence){if(item.source_type!=='capture')return item.text||'';return (item.text||'').split(/\r?\n/).filter(line=>!isImportNoise(readable(line))&&!/^\s*来源汇总\s*SHA-?256/i.test(line)).map(line=>line.replace(/；?\s*SHA-256\s*[:：]?\s*[a-f0-9]{8,64}/gi,'')).join('\n').trim()}
function visibleText(item:Evidence){return cleanText(item)}
function provenance(item:Evidence){if(item.source_type==='daily_event')return `事件日期：${item.event_date||selected.value} · ${statusName(item.status)}${item.source_capture_id?' · 已关联随手记':''}`;if(item.source_type==='capture')return `${item.date_basis==='source_date'?'来源日期':item.date_basis==='user_supplied'?'手动指定日期':'保存日期'} · ${item.source_label?'来源：'+item.source_label:'来源未标记'}`;if(item.source_type==='source')return '原日记 · 日期来自原件';if(item.source_type==='journal')return '人工日记 · 日记日期';if(item.source_type==='planned_task')return '计划任务 · 计划日期';if(item.source_type==='task')return '完成任务 · 完成日期';if(item.source_type==='finance_observation')return '账单来源线索 · 日期待核对';return typeName(item)+' · 记录日期'}
function previewTitles(date:string){return displayEntries(monthEvidence.value[date]||[]).map(entry=>entry.heading).filter(Boolean).slice(0,3)}
function previewCount(date:string){return displayEntries(monthEvidence.value[date]||[]).length}
async function loadFinanceDays(batchId:string){try{const r=await request<{items:FinanceDay[]}>('/finance/days?batch='+encodeURIComponent(batchId));recentFinanceDate.value=r.items.map(x=>x.date).sort().at(-1)||''}catch{recentFinanceDate.value=''}}
async function loadBatches(refreshSelection=false){try{const r=await request<{items:Batch[]}>('/finance/batches');batches.value=r.items;if(!batch.value&&r.items[0]){batch.value=r.items[0].id;if(refreshSelection&&mode.value==='day')void refreshBatchDependent()}if(batch.value)await loadFinanceDays(batch.value)}catch{/* range can work without finance */}}
async function refreshBatchDependent(){
  const date=selected.value,n=dayGeneration,selectedBatch=batch.value,signature=`${n}|${date}|${selectedBatch}`
  if(!validDate(date)||lastBatchRefresh===signature)return
  lastBatchRefresh=signature
  void loadFinanceDay(date,n);void loadDayLedger(date,n)
  const rangeGeneration=generation,rangeFrom=from.value,rangeTo=to.value
  void request<Range>(`/context/range?from=${rangeFrom}&to=${rangeTo}`+(selectedBatch?`&finance_batch=${encodeURIComponent(selectedBatch)}`:'')).then(result=>{if(rangeGeneration===generation&&n===dayGeneration&&batch.value===selectedBatch&&from.value===rangeFrom&&to.value===rangeTo)data.value=result}).catch(()=>{})
  try{const q='/context/day?date='+date+(selectedBatch?'&finance_batch='+encodeURIComponent(selectedBatch):'');const [result,projected]=await Promise.all([readDayContext(props.cursor,q,()=>request<DayResponse>(q)),activeWritingRequest]);if(n===dayGeneration&&selected.value===date&&batch.value===selectedBatch)applyDayContext(result,date,projected)}catch{/* Keep current day readable when a batch refresh fails. */}finally{if(n===dayGeneration&&selected.value===date&&batch.value===selectedBatch)dayLoading.value=false}
}
function onBatchChange(){recentEvidenceCacheKey='';recentEvidenceDate.value='';recentEvidenceChecked.value=false;recentEvidenceError.value=false;void loadFinanceDays(batch.value);if(mode.value==='day')void refreshBatchDependent();else void load()}
function showRecentEvidenceDate(){if(!recentEvidenceDate.value)return;mode.value='day';from.value=to.value=selected.value=recentEvidenceDate.value;void load()}
function showRecentFinanceDate(){if(!recentFinanceDate.value)return;mode.value='day';from.value=recentFinanceDate.value;to.value=recentFinanceDate.value;void load()}
watch(()=>[props.seedDate,props.seedCounter,props.seedFinanceBatch] as const,([date])=>{if(!validDate(date))return;if(props.seedFinanceBatch)batch.value=props.seedFinanceBatch;mode.value='day';from.value=to.value=date;selected.value=date;void load()})
watch(()=>props.initialMode,next=>{if(next&&next!==mode.value)setMode(next)})
watch(selected,date=>{void loadNarrative(date)})
watch(()=>props.cursor,async()=>{captureReferences.value={};captureReferenceErrors.value={};sourcePreviewFailures.value={};await loadBatches();await load()})
// The range request completes before the day's full records; resume only after their layout is present.
function resumeDetailReading(){
  if(!props.detailView||dayLoading.value||Object.values(fullRecordLoading.value).some(Boolean)||!hasReadingPosition('day-detail',location.hash))return
  void nextTick(()=>window.requestAnimationFrame(()=>restoreReadingPosition('day-detail')))
}
watch([dayLoading,fullRecordLoading],resumeDetailReading,{flush:'post'})
watch(()=>analysisContext(''),async text=>{const current=++analysisHashGeneration;analysisCurrentBaseHash.value=null;try{const hash=await exactTextHash(text);if(analysisAlive&&current===analysisHashGeneration)analysisCurrentBaseHash.value=hash}catch{}},{immediate:true})
onMounted(async()=>{window.addEventListener('keydown',onKeyDown);void loadAnalysisProvider();void loadManicTimeSync();if(props.seedFinanceBatch)batch.value=props.seedFinanceBatch;const initialBatch=batch.value;const batchesReady=loadBatches(true);if(validDate(props.seedDate)){mode.value='day';from.value=to.value=selected.value=props.seedDate}else if(props.initialMode){const bounds=periodBounds(props.initialMode,selected.value);from.value=bounds.start;to.value=bounds.end}else if(mode.value==='day'){from.value=to.value=selected.value}await load();await batchesReady;if(batch.value!==initialBatch&&mode.value==='day'&&validDate(selected.value))void refreshBatchDependent();void loadNarrative(selected.value);resumeDetailReading()})
onUnmounted(()=>{analysisAlive=false;analysisGeneration++;analysisOperation++;analysisHashGeneration++;window.removeEventListener('keydown',onKeyDown)})
</script>

<template>
  <section v-if="!hideIntro&&!detailView" class="life-hero">
    <div><span class="eyebrow">生活时间</span><h2>{{detailView?'这一天的全部资料':'我的每一天'}}</h2><p>{{detailView?'逐项阅读当天的记录、账单线索与来源。':'先看当天发生了什么，需要阅读全文时再进入这一天。'}}</p></div>
    <div v-if="!detailView" class="view-switch" role="group" aria-label="日历视图"><button v-for="m in [{id:'day',label:'日'},{id:'month',label:'月'},{id:'year',label:'年'}]" :key="m.id" :class="{active:mode===m.id}" :aria-pressed="mode===m.id" @click="setMode(m.id as typeof mode)">{{m.label}}</button></div>
  </section>
  <section class="period-bar"><button v-if="detailView" class="quiet-button" @click="showOverview">← 返回生活时间</button><button class="arrow" :disabled="loading" aria-label="上一段时间" @click="movePeriod(-1)">‹</button><button type="button" class="period-label" aria-label="选择任意日期" @click="openPicker">{{periodLabel}}</button><button class="arrow" :disabled="loading" aria-label="下一段时间" @click="movePeriod(1)">›</button><button v-if="!detailView" class="quiet-button" @click="openDay(today())">今天</button><button v-if="!detailView" class="quiet-button" @click="openPicker">跳到日期</button><span v-if="loading" class="muted">读取中…</span></section>
  <p v-if="error" class="error-banner" role="alert">{{error}}</p>
  <section v-if="mode==='year'" class="year-board" aria-label="全年日历"><button v-for="item in yearMonths" :key="item.month" class="year-month" @click="openMonth(item.month)"><strong>{{Number(item.month.slice(5))}} 月</strong><span>{{item.contextDays}} 天生活资料<span v-if="item.steamOnlyDays"> · {{item.steamOnlyDays}} 天仅 Steam 线索</span></span><div class="month-dots"><i v-for="day in item.days.slice(0,31)" :key="day.date" :class="{steam:day.steamCount>0}" :title="day.contextCount>0?`${day.date}：${day.contextCount} 条生活资料${day.steamCount?`；Steam 最近游玩线索 ${day.steamCount} 条`:''}`:`${day.date}：Steam 最近游玩线索 ${day.steamCount} 条`"></i></div><small>打开这个月 →</small></button></section>
  <section v-else-if="mode==='month'" class="month-board" aria-label="月日历"><div class="weekday" v-for="weekday in ['周一','周二','周三','周四','周五','周六','周日']" :key="weekday">{{weekday}}</div><template v-for="(day,index) in monthCells" :key="day?.date||'blank'+index"><span v-if="!day" class="month-blank"></span><button v-else class="month-day" :class="{hasContent:coverage(day)>0,hasSteam:rangeSteamCount(day.date)>0,isToday:day.date===today()}" @click="openDay(day.date)"><span class="cell-date">{{Number(day.date.slice(-2))}}<small v-if="day.date===today()">今天</small></span><template v-if="previewTitles(day.date).length"><span v-for="(heading,i) in previewTitles(day.date)" :key="i" class="cell-preview">{{heading}}</span><small v-if="previewCount(day.date)>3">还有 {{previewCount(day.date)-3}} 项 →</small></template><span v-else-if="coverage(day)>0" class="cell-count">{{monthLoading?'读取内容中…':`${coverage(day)} 条生活资料，点开查看`}}</span><span v-else-if="rangeSteamCount(day.date)>0" class="cell-count">Steam 最近游玩线索 {{rangeSteamCount(day.date)}} 条</span><span v-else class="cell-empty">＋ 记录这一天</span></button></template></section>
  <div v-else class="day-layout" :class="{'overview-layout':!detailView,'detail-layout':detailView}">
    <main class="day-main">
      <section class="day-heading">
        <div class="day-date-block" aria-hidden="true"><span class="dd-month">{{Number(selected.slice(5,7))}} 月</span><strong class="dd-num">{{Number(selected.slice(-2))}}</strong><span class="dd-week">{{['周日','周一','周二','周三','周四','周五','周六'][new Date(selected+'T00:00:00').getDay()]}}</span></div>
        <div class="day-heading-text"><span class="eyebrow">{{selected===today()?'今天':'这一天'}} · {{selected.slice(0,4)}}</span><h2>{{selected}} <small>{{['周日','周一','周二','周三','周四','周五','周六'][new Date(selected+'T00:00:00').getDay()]}}</small></h2><button v-if="!detailView" class="day-date-picker" type="button" @click="openPicker">选日期 · 查看其他天</button><p>{{dayLoading?'正在读取…':`${dayEntries.length} 项生活资料`}}<span v-if="!detailView&&!dayLoading&&evidence.some(item=>item.source_type==='finance_manual_record')"> · {{evidence.filter(item=>item.source_type==='finance_manual_record').length}} 条手填流水</span><span v-if="!detailView&&(manicTimeDay?.available||steamLocalDay?.items.length)"> · 同日另有{{manicTimeDay?.available?' ManicTime':''}}{{manicTimeDay?.available&&steamLocalDay?.items.length?'、':''}}{{steamLocalDay?.items.length?' Steam 最近游玩线索':''}}来源</span><span v-if="!detailView&&financeSummary?.truncated"> · 账单线索显示 {{financeSummary.shown}} / {{financeSummary.total}} 组</span></p>
          <ul v-if="!detailView" class="day-stats" aria-label="这一天的资料数量"><li><strong>{{eventEntries.length}}</strong><span>发生的事</span></li><li><strong>{{noteEntries.length}}</strong><span>日记与随手记</span></li><li><strong>{{taskEntries.length}}</strong><span>任务与计划</span></li><li><strong>{{objectEntries.length}}</strong><span>藏品与足迹</span></li></ul></div>
        <button v-if="!detailView" class="primary glance-detail-button" type="button" @click="showDetail">详细查看这一天 <span aria-hidden="true">→</span></button>
      </section>
      <div v-if="detailView&&(detailTab==='all'||detailTab==='activity')&&dayBatches.length" class="day-batch-choice"><label>当天账单来源 <select v-model="batch" aria-label="选择这一天的账单批次" @change="onBatchChange"><option v-for="item in dayBatches" :key="item.id" :value="item.id">{{item.source_batch}} · {{item.day_group_count}} 组</option></select></label><small v-if="dayBatches.length>1">这一天出现在 {{dayBatches.length}} 个导入批次；当前一次查看一个，尚未跨批合并。</small></div>
      <p v-else-if="detailView&&(detailTab==='all'||detailTab==='activity')&&dayBatchesError" class="day-batch-error">当天账单批次读取失败：{{dayBatchesError}}</p>

      <HealthDaySummary v-if="!detailView || detailTab==='all'" :date="selected" @open="emit('health',$event)"/>
      <template v-if="!detailView">
        <p class="overview-lead">{{dayLoading?'正在汇集这一天的资料…':overviewFacts}}</p>
        <div class="day-glance-grid">
          <section v-if="eventEntries.length" class="glance-panel"><header><h3>发生的事</h3><span>{{eventEntries.length}} 件</span></header><ol><li v-for="entry in eventEntries.slice(0,2)" :key="entry.key" class="glance-note"><div><strong>{{entry.heading}}</strong><p v-if="overviewExcerpt(entry)" class="glance-snippet">{{overviewExcerpt(entry)}}</p></div></li></ol></section>
          <section v-if="noteEntries.length" class="glance-panel"><header><h3>日记与随手记</h3><span>{{noteEntries.length}} 条</span></header><ol><li v-for="entry in noteEntries.slice(0,2)" :key="entry.key" class="glance-note"><div><strong>{{entry.heading}}</strong><p v-if="overviewExcerpt(entry)" class="glance-snippet">{{overviewExcerpt(entry)}}</p></div></li></ol></section>
          <section v-if="dayFinanceSummary?.available" class="glance-panel glance-money"><header><h3>财务</h3><span>{{dayFinanceSummary.summary.group_count}} 组线索</span></header><strong class="glance-amount">{{financeMoney(dayFinanceSummary.summary.candidate_expense)}}</strong><p class="glance-caveat">候选支出，尚未确认</p><p v-if="overviewFinanceItems[0]" class="glance-finance-hint">{{overviewFinanceItems[0].merchant||overviewFinanceItems[0].description||'交易对方未填'}} · {{overviewFinanceItems[0].category||'类别未标注'}}</p></section>
          <ManualFinancePanel :date="selected" :cursor="cursor" compact @changed="emit('changed')" @open-event="emit('event',$event)" @open-finance="(date,id)=>emit('linkedFinance',date,id)" @count="manualFinanceCount=$event"/>
          <section v-if="manicTimeDay?.available" class="glance-panel"><header><h3>电脑应用</h3><span>{{durationLabel(manicTimeDay.total_seconds)}}</span></header><p class="glance-finance-hint">{{manicTimeApplications.slice(0,2).map(app=>app.name).join(' · ')}} · 前台时长</p></section>
          <section v-if="manualActivityDay?.activities.length" class="glance-panel"><header><h3>手填活动</h3><span>{{manualActivityDay.activities.length}} 条</span></header><ol><li v-for="item in manualActivityDay.activities.slice(0,3)" :key="item.id"><strong>{{activityKindLabel(item.kind)}} · {{item.name}}</strong><small>{{item.duration_seconds==null?'未填时长':durationLabel(item.duration_seconds)}}</small></li></ol><small v-if="manualActivityDay.manual_known_seconds">已手填时长 {{durationLabel(manualActivityDay.manual_known_seconds)}}，按你填写的时长汇总。</small></section>
          <section v-if="steamLocalDay?.items.length" class="glance-panel"><header><h3>Steam 最近游玩</h3><span>{{steamLocalDay.items.length}} 条</span></header><p class="glance-finance-hint">{{steamLocalDay.items.slice(0,2).map(item=>item.account+' · '+item.name).join('；')}} · 本机最近游玩时间线索</p></section>
          <section v-if="objectEntries.length" class="glance-panel"><header><h3>藏品与足迹</h3><span>{{objectEntries.length}} 件</span></header><ol><li v-for="entry in objectEntries.slice(0,2)" :key="entry.key"><strong>{{entry.heading}}</strong></li></ol></section>
          <section v-if="taskEntries.length" class="glance-panel"><header><h3>任务与计划</h3><span>{{taskEntries.length}} 项</span></header><ol><li v-for="entry in taskEntries.slice(0,2)" :key="entry.key"><strong>{{entry.heading}}</strong></li></ol></section>
        </div>
        <div v-if="manicTimeError||steamLocalError" class="day-glance-footer"><p>{{manicTimeError?'电脑应用记录暂不可用。':''}}{{steamLocalError?' Steam 最近游玩线索暂不可用。':''}}</p></div>
      </template>
      <template v-else>
      <nav class="day-shortcuts" aria-label="这一天的记录入口"><button type="button" class="primary" @click="emit('composeRecord',selected)">写下生活</button></nav>
      <nav class="detail-contents" aria-label="这一天的内容" role="tablist"><button v-for="tab in detailTabs" :key="tab.id" type="button" role="tab" :aria-selected="detailTab===tab.id" :class="{active:detailTab===tab.id}" @click="chooseDetailTab(tab.id)">{{tab.label}}</button></nav>
      <form v-if="eventEditorOpen" ref="eventEditor" class="event-editor" @submit.prevent="saveEvent">
        <div class="event-editor-heading"><div><span class="eyebrow">这一天的事件</span><h3>{{eventEditingId?'编辑这件事':'添加一件事'}}</h3><p>邮件、申请、考核、行程等都可以完整记录，并关联当天资料。</p></div><button type="button" class="quiet-button" @click="eventEditorOpen=false">收起</button></div>
        <div v-if="eventSelectedSource" class="event-source-context"><strong>根据此来源填写，尚未保存</strong><p>{{eventSelectedSource.category}} · {{eventSelectedSource.heading}}</p><small>{{eventSelectedSource.excerpt}}</small><p>请核对日期和状态；来源中的计划、留痕和邮件时间不会自动认定为已发生。</p></div>
        <div class="event-fields"><label>日期<input v-model="eventDate" type="date" required/></label><label>状态<select v-model="eventStatus"><option v-for="status in eventStatuses" :key="status.value" :value="status.value">{{status.label}}</option></select></label><label class="event-category">类别<input v-model="eventCategory" list="event-categories" maxlength="80" placeholder="选择或输入自己的类别" required/><datalist id="event-categories"><option v-for="category in eventCategories" :key="category" :value="category"/></datalist></label><label class="event-title">标题<input ref="eventTitleInput" v-model="eventTitle" maxlength="200" placeholder="例如：赵先兵老师回复申请邮件" required/></label><label class="event-body">完整内容（支持 Markdown）<textarea v-model="eventBody" maxlength="20000" rows="8" placeholder="按你知道的事实写清经过、结果和待确认之处…" required></textarea></label><label>关联项目（可选）<select v-model="eventProject"><option value="">不关联项目</option><option v-for="project in projectOptions" :key="project.id" :value="project.id">{{project.title}}</option></select></label><label>关联藏品或足迹（可选）<select v-model="eventCollection"><option value="">不关联藏品或足迹</option><option v-for="collection in collectionOptions" :key="collection.id" :value="collection.id">{{collection.title}}</option></select></label><label>关联这一天的随手记（可选）<select v-model="eventSourceCapture"><option value="">不关联随手记</option><option v-for="capture in evidence.filter(item=>item.source_type==='capture')" :key="capture.id" :value="capture.id">{{title(capture)}}</option></select></label></div>
        <p class="event-editor-note">事件与随手记分别保存；关联只指向来源，不会改写原始记录。</p><p v-if="eventError" class="error-banner" role="alert">{{eventError}}</p><p v-if="eventNotice" class="muted">{{eventNotice}}</p><div class="event-editor-actions"><button type="button" class="quiet-button" @click="eventEditorOpen=false">取消</button><button type="submit" class="primary" :disabled="eventSaving||!eventReady">{{eventSaving?'保存中…':eventEditingId?'保存修改':'保存这件事'}}</button></div>
      </form>
      <p v-if="writingDeleteError" role="alert">{{writingDeleteError}}</p><p v-if="restoreNotice" role="status">{{restoreNotice}}</p><div v-if="restoreConflict&&deletedWriting"><p>原日期已有日记，请选择空日期恢复。</p><HealthDayPicker :date="restoreDate" label="选择恢复日期" :show-legend="false" @select="restoreDate=$event"/><button type="button" :disabled="!!deletingCapture||!restoreDate" @click="undoWritingDelete">恢复到 {{restoreDate}}</button></div><p v-if="deletedWriting&&deletedWriting.date===selected" role="status">记录已移至回收站。 <button type="button" :disabled="!!deletingCapture" @click="undoWritingDelete">撤销删除</button></p>
      <DayWritingJournal v-if="detailView" v-show="detailTab==='all'||detailTab==='journal'" :date="selected" :value="writing" :loading="writingLoading" :error="writingError" :deleting="deletingCapture" @edit="editWriting" @remove="removeWriting" @phase-source="emit('inspectSource',$event)" @source="emit('source',$event)" @retry="loadWriting(selected,dayGeneration,true)" @understanding-changed="refreshAfterUnderstanding"/>
      <p v-if="captureDeleteError&&(detailTab==='all'||detailTab==='journal')" role="alert" class="error-banner">{{captureDeleteError}}</p>
      <section v-for="section in visibleDaySections" :id="'day-section-'+section.key" :key="section.key" :data-reading-anchor="'section:'+section.key" class="day-section long-section" :aria-label="section.label">
        <header class="day-section-heading"><div><h3>{{section.label}}</h3></div><span>{{section.entries.length}} 条</span></header>
        <article v-for="entry in section.entries" :id="entry.item.source_type==='daily_event'?'day-event-'+entry.item.id:undefined" :key="entry.key" :data-reading-anchor="'entry:'+entry.key" class="day-record">
          <div class="day-record-heading"><h4 v-if="!documentRepeatsHeading(entry)">{{entry.heading}}</h4><span class="entry-kind">{{entry.item.source_type==='daily_event'?entry.item.category||entry.category:entry.category}}</span></div>
          <p v-if="entry.item.source_type==='daily_event'" class="event-status">{{statusName(entry.item.status)}}<span v-if="entry.item.project_id"> · 已关联项目</span><span v-if="entry.item.collection_id"> · 已关联藏品或足迹</span><span v-if="entry.item.source_capture_id"> · 已关联随手记</span></p>
          <p v-if="entry.item.source_type==='daily_event'&&eventSourceFeedback?.id===entry.item.id" class="event-source-feedback" role="status">已关联原随手记</p>
          <section v-if="detailView&&entry.item.source_type==='daily_event'&&entry.item.source_capture_id" class="event-source-review" :class="'review-'+sourceReviewState(entry.item)" aria-label="关联来源复核">
            <div class="event-source-review-heading"><strong>{{sourceReviewLabel(entry.item)}}</strong><span v-if="sourceReviewState(entry.item)==='current'">✓</span></div>
            <p v-if="sourceReviewHint(entry.item)">{{sourceReviewHint(entry.item)}}</p>

            <button v-if="sourceReviewState(entry.item)!=='deleted'" type="button" class="event-source-preview-toggle" @click="toggleEventSourcePreview(entry.item)">{{eventSourcePreviewOpen[entry.item.id]?'收起当前随手记':'查看当前随手记并对照'}}</button>
            <div v-if="eventSourcePreviewOpen[entry.item.id]" class="event-source-comparison">
              <p v-if="eventSourcePreviewLoading[entry.item.id]" class="muted">正在读取当前随手记…</p>
              <p v-else-if="eventSourcePreviewErrors[entry.item.id]" class="error-banner">{{eventSourcePreviewErrors[entry.item.id]}}</p>
              <template v-else-if="eventSourcePreviews[entry.item.id]">
                <div class="event-source-excerpt"><strong>保存时保留的来源文字（最多 4000 字）</strong><MarkdownReader v-if="entry.item.source_excerpt" class="event-source-rendered" :source="entry.item.source_excerpt" :hide-technical-metadata="true" :show-source="false"/><p v-else class="muted">这件事保存时没有保留来源文字。</p></div>
                <div class="event-source-current"><strong>当前随手记</strong><MarkdownReader class="event-source-rendered" :source="currentCaptureText(eventSourcePreviews[entry.item.id])" :hide-technical-metadata="true" :show-source="false"/></div>
                <label class="event-source-adopted">复核后采用的文字<textarea v-model="eventSourceAdoptedExcerpts[entry.item.id]" maxlength="4000" rows="4" placeholder="从当前随手记中选取可依据的文字；留空表示不保留片段。"></textarea><small>默认带入旧片段；请按当前随手记修改，不会自动认定旧片段仍有效。</small></label>
              </template>
            </div>
            <div v-if="canConfirmEventSource(entry.item)" class="event-source-confirm"><p>已阅读上方内容后，才确认这件事仍可依据当前随手记。</p><button type="button" class="primary" :disabled="eventSourceConfirmSaving[entry.item.id]" @click="confirmEventSource(entry.item)">{{eventSourceConfirmSaving[entry.item.id]?'确认中…':'已对照来源，确认这件事'}}</button></div>
            <p v-if="eventSourceConfirmErrors[entry.item.id]" class="error-banner">{{eventSourceConfirmErrors[entry.item.id]}}</p><button v-if="eventSourceConfirmErrors[entry.item.id]" type="button" class="event-source-preview-toggle" @click="refreshEventSourcePreview(entry.item)">刷新当前随手记后重新对照</button>
          </section>
          <p v-if="fullRecordLoading[entry.key]" class="muted">正在读取完整正文…</p><p v-if="fullRecordError[entry.key]" class="error-banner">完整正文暂不可用：{{fullRecordError[entry.key]}}</p>
          <div v-if="fullDocuments[entry.key]||((fullRecords[entry.key]||entry.body)&&!bodyRepeatsHeading(entry))" class="record-reading" :class="{condensed:recordBodyCollapsed(entry)}">
            <RichDocumentReader v-if="fullDocuments[entry.key]" class="entry-content" :doc="fullDocuments[entry.key]"/>
            <MarkdownReader v-else class="entry-content" :source="fullRecords[entry.key]||entry.body" :hide-technical-metadata="true" :show-source="false"/>
          </div>
          <button v-if="recordBodyCollapsed(entry)" class="record-expand" type="button" @click="expandRecordBody(entry)">展开全文 ↓</button>

          <div v-if="entry.item.source_type==='collection'&&collectionImages[entry.item.id]?.length" class="day-photos"><button v-for="(image,index) in collectionImages[entry.item.id]" :key="image.id" type="button" :aria-label="`放大 ${entry.heading} 的照片 ${index+1}`" @click="openPhoto(entry.item,index)"><img :src="collectionPhotoUrl(entry.item.id,image.id)" :alt="image.filename" loading="lazy"/></button></div>
          <div class="record-actions"><button v-if="entry.item.source_type==='daily_event'" type="button" @click="emit('event',entry.item.id)">打开完整事项 →</button><button v-if="entry.item.source_type==='daily_event'" type="button" @click="editEvent(entry.item)">编辑这件事</button><button v-else-if="entry.item.source_type==='capture'" type="button" @click="emit('editCapture',entry.item.id)">编辑随手记</button><button v-else-if="canOpen(entry.item)" type="button" @click="open(entry.item)">{{entry.item.source_type==='source'?'阅读日记原文':entry.item.source_type==='journal'?'编辑人工日记':'查看对应资料'}} →</button><button v-if="entry.item.source_type==='capture'&&lastCaptureEntry(entry)" type="button" :disabled="!!deletingCapture||entry.item.revision==null" @click="deleteCapture(entry.item)">删除记录</button><span v-if="captureDeleteError&&entry.item.source_type==='capture'" role="alert">{{captureDeleteError}}</span><button v-if="detailView&&['daily_event','capture','journal'].includes(entry.item.source_type)&&entry.item.id" type="button" @click="saveAsMemory(entry.item)">存为记忆 →</button><button v-if="entry.item.source_type==='capture'&&lastCaptureEntry(entry)&&!linkedEvent(entry.item.id)" type="button" :disabled="eventSourceLoading" @click="createEventFromSource(entry)">{{eventSourceLoading?'正在读取完整来源…':'整理成事件'}}</button><button v-if="entry.item.source_type==='capture'&&lastCaptureEntry(entry)&&linkedEvent(entry.item.id)" type="button" @click="scrollToLinkedEvent(linkedEvent(entry.item.id)!.item.id)">查看已整理事件 →</button><button v-if="entry.item.source_capture_id" type="button" @click="emit('inspectSource',entry.item.source_capture_id)">查看原件与来源 →</button><button v-if="entry.item.project_id" type="button" @click="emit('project',entry.item.project_id)">查看关联项目 →</button><button v-if="entry.item.collection_id" type="button" @click="emit('collection',entry.item.collection_id)">查看关联藏品 →</button><template v-if="entry.item.work_associations&&(entry.item.source_type!=='capture'||lastCaptureEntry(entry))"><a v-for="association in entry.item.work_associations.items" :key="association.candidate_id" :href="workTargetHref(association.target)" :title="association.target.version_current?'仅关联工作语境，不改变任务状态':'关联时目标版本已变化，打开当前记录'">{{associationOriginLabel(association)}} · {{association.target.type==='project'?'项目':'任务'}}：{{association.target.title}}<template v-if="!association.target.version_current">（内容已更新）</template></a><a v-if="entry.item.work_associations.has_more&&workAssociationsHref(entry.item)" :href="workAssociationsHref(entry.item)">还有 {{Math.max(0,entry.item.work_associations.total-entry.item.work_associations.items.length)}} 个关联，查看或更正</a></template></div>

          <p v-if="entry.item.source_type==='capture'&&lastCaptureEntry(entry)&&eventSourceMessage?.captureId===entry.item.id" class="muted" role="status">{{eventSourceMessage.text}}</p>
          <details class="record-source"><summary>来源与日期</summary><p>{{provenance(entry.item)}}</p></details>
          <section v-if="entry.item.source_type==='capture'&&lastCaptureEntry(entry)&&(captureReferences[entry.item.id]?.length||captureReferenceErrors[entry.item.id])" class="capture-inline-sources" aria-label="关联的原始来源"><p v-if="captureReferenceErrors[entry.item.id]" class="error-banner">{{captureReferenceErrors[entry.item.id]}}</p><button v-else type="button" @click="emit('inspectSource',entry.item.id)">原件 {{captureReferences[entry.item.id]?.length}} 份 →</button></section>
        </article>
      </section>
      <div v-show="detailTab==='all'||detailTab==='activity'" class="day-activity-content">
      <ManualFinancePanel v-show="detailTab==='activity'||manualFinanceCount!==0" :date="selected" :cursor="cursor" @changed="emit('changed')" @open-event="emit('event',$event)" @open-finance="(date,id)=>emit('linkedFinance',date,id)" @count="manualFinanceCount=$event"/>
      <section v-show="detailTab==='activity'||manualActivityLoading||!!manualActivityError||!!manualActivityDay?.activities.length" id="day-manual-activity" class="day-section manual-activity-detail" aria-label="手动软件与游戏活动">
        <header class="day-section-heading"><div><span class="eyebrow">自己记录的当天活动</span><h3>手动软件与游戏</h3><p>可独立记录游戏或软件；Steam 身份只是可选引用，手动游戏不需要 Steam 账号。</p></div><span>{{manualActivityDay?.activities.length||0}} 条</span></header>
        <p v-if="manualActivityLoading" class="muted">正在读取手动活动…</p><p v-else-if="manualActivityError" class="error-banner">手动活动暂不可用：{{manualActivityError}}</p>
        <template v-else>
          <p v-if="manualActivityDay" class="manual-activity-summary">{{manualActivityDay.note}} 已手填 {{durationLabel(manualActivityDay.manual_known_seconds)}}；与 ManicTime 合并的已知时长 {{durationLabel(manualActivityDay.combined_known_seconds)}}<span v-if="manualActivityDay.unresolved_manual_seconds">；{{durationLabel(manualActivityDay.unresolved_manual_seconds)}} 仍可能重叠，未自动相加</span>。</p>
          <article v-for="item in manualActivityDay?.activities||[]" :key="item.id" class="manual-activity-row"><header><div><span class="entry-kind">{{activityKindLabel(item.kind)}}</span><h4>{{item.name}}</h4><small v-if="item.duration_seconds">{{durationLabel(item.duration_seconds)}}</small><small v-else>未填写时长</small></div><div class="record-actions"><button type="button" @click="editManualActivity(item)">编辑</button><button type="button" :disabled="manualActivitySaving" @click="deleteManualActivity(item)">删除</button></div></header><p v-if="item.note" class="manual-activity-note">{{item.note}}</p><p v-if="item.steam_account_id" class="manual-activity-steam">Steam 标识：{{item.steam_account_id}}<span v-if="item.steam_app_id"> · App {{item.steam_app_id}}</span>。{{item.steam_note}}</p><div class="manual-relationship" :class="item.relationship_status"><strong>{{activityRelationshipLabel(item)}}</strong><template v-if="item.relationship_status==='possible_overlap'||item.relationship_status==='source_changed'"><p v-if="item.relationship_status==='source_changed'">此前确认时对应的 ManicTime 应用记录已改变。原确认依据已变化，请复核；手填时长暂未并入合计。</p><p v-else>同名的 ManicTime 前台记录只说明应用曾在前台，不能自行判断是否就是这次活动。请选择关系后才会影响合并时长。</p><div v-for="match in item.possible_overlaps" :key="match.manic_common_id+'-'+match.manic_application" class="manual-overlap-choice"><span>{{match.manic_application}} · {{durationLabel(match.seconds)}}</span><button type="button" :disabled="manualActivitySaving" @click="reconcileManualActivity(item,match,'same_activity')">同一活动，不重复计入</button><button type="button" :disabled="manualActivitySaving" @click="reconcileManualActivity(item,match,'separate')">独立活动，分开计入</button></div></template><p v-else-if="item.relationship_status==='source_missing'">此前确认对应的 ManicTime 应用已不在当天资料中，暂时无法重新确认，手填时长未并入合计。</p><p v-else-if="item.matched_manictime">关联 ManicTime：{{item.matched_manictime.manic_application}} · {{durationLabel(item.matched_manictime.seconds)}}。</p></div></article>
          <p v-if="!(manualActivityDay?.activities.length)" class="muted">还没有手动活动。可以记录今天玩的任何游戏，或写下用过的软件和时长。</p>
          <details ref="manualActivityEditor" class="manual-activity-editor"><summary>{{manualActivityEditing?'修改这项软件或游戏活动':'记录软件或游戏活动'}}</summary>
          <form class="manual-activity-form" @submit.prevent="saveManualActivity"><div class="compose-head"><h4>{{manualActivityEditing?'修改手动活动':'记录一项软件或游戏'}}</h4><button v-if="manualActivityEditing" type="button" @click="resetManualActivityForm">取消修改</button></div><div class="manual-activity-fields"><label>类别<select v-model="manualActivityKind"><option value="software">软件</option><option value="game">游戏</option></select></label><label>名称<input v-model="manualActivityName" maxlength="200" required placeholder="例如：Hades、VS Code、剪映"/></label><label>时长（分钟，可选）<input v-model="manualActivityMinutes" inputmode="decimal" placeholder="例如：90"/></label><label v-if="manualActivityKind==='game'">Steam 账号（可选）<input v-model="manualActivitySteamAccount" maxlength="100" placeholder="不填也可以"/></label><label v-if="manualActivityKind==='game'">Steam App ID（可选）<input v-model="manualActivitySteamApp" inputmode="numeric" placeholder="例如：1145360"/></label><label class="manual-activity-note-input">补充说明（可选）<textarea v-model="manualActivityNote" maxlength="4000" rows="3" placeholder="例如：和朋友联机；用于课程作业"/></label></div><div class="compose-bottom"><small>日期：{{selected}}。保存后会与当天 ManicTime 同名应用并列显示；只有你明确确认“同一”或“分开”才改变汇总方式。</small><button class="primary" :disabled="manualActivitySaving">{{manualActivitySaving?'保存中…':manualActivityEditing?'保存修改':'保存活动'}}</button></div><p v-if="manualActivityNotice" class="muted" role="status">{{manualActivityNotice}}</p><p v-if="manualActivityFormError" class="error-banner" role="alert">{{manualActivityFormError}}</p></form>
          </details>
        </template>
      </section>
      <p v-if="detailTab==='all'&&manualFinanceCount===0&&!manualActivityLoading&&!manualActivityError&&!manualActivityDay?.activities.length" class="day-empty-link">当天尚无手填流水或活动。<button type="button" class="text-button" @click="chooseDetailTab('activity')">去活动与消费登记</button></p><section v-if="manicTimeDay?.available" id="day-manic-time" class="day-finance-overview manic-time-detail" aria-label="电脑应用前台记录"><header><div><span class="eyebrow">ManicTime 导入</span><h3>电脑应用前台记录</h3></div><span>合计 {{durationLabel(manicTimeDay.total_seconds)}}</span></header><p class="finance-note">{{manicTimeDay.note}} · 来源：本机 ManicTime 应用时间线 · 导入 {{localImportedAt(manicTimeDay.imported_at)}}</p><section class="manic-time-apps"><h4>应用排名</h4><ol><li v-for="(app,index) in manicTimeMainApps" :key="app.common_id"><span><b>{{index+1}}.</b> {{app.name}}</span><strong>{{durationLabel(app.seconds)}}</strong></li></ol><details v-if="manicTimeShortApps.length" class="manic-time-short"><summary>另有 {{manicTimeShortApps.length}} 个不足 1 分钟的应用</summary><ul><li v-for="app in manicTimeShortApps" :key="app.common_id"><span>{{app.name}}</span><strong>{{app.seconds}} 秒</strong></li></ul></details></section><section class="manic-time-hours"><h4>按小时的应用前台记录</h4><div v-for="hour in manicTimeDay.hours.slice().sort((a,b)=>a.hour_local.localeCompare(b.hour_local))" :key="hour.hour_local" class="manic-hour"><span>{{hour.hour_local.slice(11,16)}}</span><i><b :style="{width:Math.round(hour.seconds/manicTimeMaxHour*100)+'%'}"></b></i><small>{{durationLabel(hour.seconds)}}</small></div></section><small class="manic-time-caveat">这些数据表示所选日期内应用处于前台的时间，不代表人的专注状态，也不能确认 Steam 游戏行为。</small><details class="manic-time-provenance"><summary>数据来源与版本</summary><p>本机 ManicTimeReports.db 的应用时间线；版本 {{manicTimeDay.source_version||'未提供'}}。未读取窗口标题或截图。</p></details></section>
      <section v-if="steamLocalDay?.items.length" id="day-steam-local" class="day-section steam-local-detail" aria-label="Steam 最近游玩线索"><header class="day-section-heading"><div><span class="eyebrow">本机 Steam 授权账号</span><h3>Steam 最近游玩线索</h3><p>{{steamLocalDay.note}}</p></div><span>{{steamLocalDay.items.length}} 条</span></header><section v-for="group in steamAccounts" :key="group.account" class="steam-account"><h4>{{group.account}}</h4><ol><li v-for="item in group.items" :key="item.account+'-'+item.appid"><div><strong>{{item.name}}</strong><small>应用 {{item.appid}}</small></div><span>本机最近游玩：{{localImportedAt(item.last_played_at)}}</span></li></ol></section><p class="steam-caveat">每个应用只保留最新快照里的最后一次游玩时间；再次游玩后旧日期可能不再显示。这不是完整历史，也不表示当天游玩，不推算逐次会话或每日时长。</p></section>
      <section v-if="batch&&(detailTab==='activity'||dayLedgerLoading||dayLedgerError||dayLedger?.summary.event_count)" id="day-ledger" class="day-finance-overview day-ledger" aria-label="当天已整理经济记录"><header><div><span class="eyebrow">所选账单批次</span><h3>当天已整理经济记录</h3></div><span>{{batches.find(item=>item.id===batch)?.source_batch||'当前批次'}}</span></header><p class="finance-note">仅显示这个批次已整理的记录；当前普通支出规则覆盖明确的微信商户消费，其他来源还在逐步接入。</p><p v-if="dayLedgerLoading" class="day-finance-none">正在读取已整理记录…</p><p v-else-if="dayLedgerError" class="day-finance-error" role="status">已整理记录暂不可用：{{dayLedgerError}}</p><template v-else-if="dayLedger?.summary.event_count"><div class="day-ledger-total"><div><span>已整理记录净支出</span><strong>{{financeMoney(dayLedger.summary.net_expense)}}</strong></div><div><span>已整理支出</span><strong>{{financeMoney(dayLedger.summary.gross_expense)}}</strong></div><div><span>关联退款</span><strong>{{financeMoney(dayLedger.summary.refund_income)}}</strong></div></div><div v-for="item in dayLedger.items" :key="item.id" class="day-ledger-item"><div><strong>{{item.title||'账单标题未提供'}}</strong><small>{{item.category||'类别未标注'}} · {{item.kind==='expense'?'已整理支出':item.kind==='refund'?'关联退款':item.kind==='own_transfer'?'本人互转':item.kind==='duplicate'?'同次购买排除':item.kind}}<template v-if="item.origin==='rules_wechat_merchant_v1'"> · 规则整理</template><template v-else-if="item.origin==='user_relation'"> · 本人关联确认</template></small></div><b>{{financeMoney(item.amount)}}</b><button type="button" @click="emit('finance',item.group_id,batch)">查看账单来源 →</button></div></template><p v-else class="day-finance-none">当天没有已整理经济记录。这不表示当天没有支出；可前往“花销分析”批量整理明确的微信消费。</p></section>
      <section v-if="dayFinanceSummary?.available" id="day-finance-overview" class="day-finance-overview" aria-label="当天账单概览">
        <header><div><span class="eyebrow">账户资料</span><h3>当天账单概览</h3></div><span>导入线索 · {{dayFinanceSummary.summary.group_count}} 组</span></header>
            <div class="finance-candidate"><span>候选支出 <small>待核对</small></span><strong>{{financeMoney(dayFinanceSummary.summary.candidate_expense)}}</strong><p>{{dayFinanceSummary.summary.candidate_expense_group_count}} 组 · 涉及 {{dayFinanceSummary.summary.group_count}} 组来源</p></div>
            <p class="finance-note">{{dayFinanceSummary.note}}</p>
            <div class="finance-overview-columns">
              <section><h4>类别</h4><p v-for="item in dayFinanceSummary.categories" :key="item.key"><span>{{item.key}} · {{item.group_count}} 组</span><b>{{financeMoney(item.amount)}}</b></p><p v-if="!dayFinanceSummary.categories.length" class="muted">没有候选支出类别</p></section>
              <section><h4>商户</h4><p v-for="item in dayFinanceSummary.merchants" :key="item.key"><span>{{item.key}} · {{item.group_count}} 组</span><b>{{financeMoney(item.amount)}}</b></p><p v-if="!dayFinanceSummary.merchants.length" class="muted">没有候选支出商户</p></section>
            </div>
            <details v-if="dayFinanceSummary.exclusions.length" class="finance-exclusions"><summary>未计入候选金额：{{dayFinanceSummary.summary.excluded_group_count}} 组</summary><p v-for="item in dayFinanceSummary.exclusions" :key="item.reason+item.label"><span>{{item.label}} · {{financeReason(item.reason)}} · {{item.group_count}} 组</span><b>{{financeMoney(item.amount)}}</b></p></details>
          <section v-if="dayFinanceTrendHasActivity&&(dayFinanceTrendLoading||dayFinanceTrend||dayFinanceTrendError)" class="finance-day-trend">
              <div class="trend-title"><h4>同一批次的近 7 个自然日</h4><span>每日候选支出</span></div>
              <p v-if="dayFinanceTrendError" class="muted">日趋势暂时无法读取。</p>
              <p v-else-if="dayFinanceTrendLoading" class="muted">正在整理同月对照…</p>
              <template v-else-if="dayFinanceTrend">
                <p v-if="dayFinanceTrendAverage!==null" class="trend-comparison">所选日 {{financeMoney(dayFinanceSummary.summary.candidate_expense)}}；此前 {{dayFinanceTrendDays.length-1}} 天日均 {{financeMoney(dayFinanceTrendAverage)}}（无候选账单的日期按 ¥0.00 计）。</p>
                <p v-else class="trend-comparison">这是本月第一天，暂无此前日期可对照。</p>
                <div class="finance-trend-bars"><div v-for="item in dayFinanceTrendDays" :key="item.date" class="finance-trend-day" :class="{selected:item.date===selected}" :title="`${item.date}：${financeMoney(item.amount)}，${item.group_count} 组`"><span>{{item.date.slice(-2)}}</span><i :style="{height:Math.max(3,item.amount/dayFinanceTrendMax*100)+'%'}"></i></div></div>
                <small>仅比较同一导入批次中本月截至所选日期的候选支出，不代表已确认消费，也不说明消费原因。</small>
              </template>
          </section>
      </section>
      <section v-if="dayFinanceSummary?.available" id="day-finance-evidence" class="day-section finance-evidence-section" aria-label="账单与账户线索">
        <header class="day-section-heading"><div><h3>账单与账户线索</h3><p>逐组查看来源和分类；核对状态不等于资金结算。</p></div><span>{{dayFinanceSummary.shown}} / {{dayFinanceSummary.total}} 组</span></header>
        <article v-for="item in dayFinanceSummary.items" :key="item.id" class="finance-evidence-row" :class="{excluded:item.classification==='excluded'}">
          <div><strong>{{item.merchant||'交易对方未填'}}</strong><div v-if="item.description" class="finance-purchase-description"><span>账单描述</span><strong>{{item.description}}</strong><small v-if="item.description_source">来源字段：{{item.description_source}}</small></div><span>{{item.time||'时间未提供'}} · {{item.category||'类别未标注'}} · {{item.observation_count}} 条来源</span></div>
          <div><b>{{financeMoney(item.amount)}}</b><small>{{item.classification==='candidate_expense'?'候选支出 · 待核对':`排除：${financeReason(item.reason)}`}}</small></div>
          <p v-if="item.platform||item.review_status">{{financePlatform(item.platform)}}<span v-if="financeReview(item.review_status)"> · {{financeReview(item.review_status)}}</span></p>
          <button type="button" @click="emit('finance',item.id,dayFinanceSummary!.batch_id||'')">查看这组账单来源 →</button>
        </article>
        <p v-if="dayFinanceSummary.truncated" class="muted">目前展示 {{dayFinanceSummary.shown}} / {{dayFinanceSummary.total}} 组；摘要金额和类别覆盖该批次当天的全部分组。</p>
      </section>
      <section v-else-if="financeFallbackEntries.length" id="day-finance-evidence" class="day-section finance-evidence-section" aria-label="账单与账户线索"><header class="day-section-heading"><div><h3>账单与账户线索</h3><p>当天账单摘要暂不可用，以下保留已接入的来源线索。</p></div><span>{{financeFallbackEntries.length}} 组</span></header><div v-for="entry in financeFallbackEntries" :key="entry.key" class="finance-evidence-row"><div><strong>{{entry.heading}}</strong><span>{{entry.item.category||'类别未标注'}} · {{provenance(entry.item)}}</span></div><div><b>{{entry.item.amount==null?'金额未提供':financeMoney(entry.item.amount)}}</b><small>待核对</small></div><button v-if="canOpen(entry.item)" type="button" @click="open(entry.item)">查看账单来源 →</button></div></section>
      <details v-if="detailTab==='activity'" class="sync-maintenance"><summary>ManicTime 来源维护与同步检查</summary>
      <section class="manictime-sync-card" aria-label="ManicTime 同步状态"><div><span class="eyebrow">本机同步</span><strong>ManicTime 新增记录</strong><p v-if="manicTimeSyncLoading">正在读取同步回执…</p><p v-else-if="manicTimeSyncError" class="error-banner">同步状态暂不可读：{{manicTimeSyncError}}</p><template v-else-if="manicTimeSync"><p><b>{{manicSyncStateLabel(manicTimeSync.receipt.state)}}</b><span v-if="manicTimeSync.receipt.last_success_at"> · 上次成功 {{localImportedAt(manicTimeSync.receipt.last_success_at)}}</span></p><small v-if="manicTimeSync.receipt.source_coverage?.reported_days!=null">本次来源 {{manicTimeSync.receipt.source_coverage.reported_days}} 日；已同步 {{manicTimeSync.stored_coverage.synced_days}} 日（{{manicTimeSync.stored_coverage.first_date||'—'}} 至 {{manicTimeSync.stored_coverage.last_date||'—'}}）。</small><small v-else>当前已同步 {{manicTimeSync.stored_coverage.synced_days}} 日（{{manicTimeSync.stored_coverage.first_date||'—'}} 至 {{manicTimeSync.stored_coverage.last_date||'—'}}）。</small><small v-if="manicTimeSync.receipt.message">{{manicTimeSync.receipt.message}}</small><small v-if="manicTimeSync.receipt.last_result">{{manicTimeSync.receipt.last_result}}</small></template></div><div class="manictime-sync-actions"><button type="button" :disabled="manicTimeSyncStarting||manicTimeSync?.check_starting" @click="startManicTimeSync">{{manicTimeSyncStarting||manicTimeSync?.check_starting?'正在请求…':'立即检查新增记录'}}</button><button type="button" :disabled="manicTimeSyncLoading" @click="loadManicTimeSync">刷新状态</button><p v-if="manicTimeSyncNotice" role="status">{{manicTimeSyncNotice}}</p></div></section>
      </details>
      </div>
      <div v-if="detailTab==='all'&&manualFinanceCount===0&&!dayLoading&&!dayFinanceLoading&&!manicTimeLoading&&!steamLocalLoading&&!dayFinanceSummary?.available&&!financeFallbackEntries.length&&!manicTimeDay?.available&&!steamLocalDay?.items.length&&!daySections.length" class="day-empty"><h3>这一天还没有记录</h3><p>当天的日记、随手记录、任务、收藏和账单线索都会汇总在这里。可以从上方记一笔，或从下面写一条记录。</p></div>
      <section v-if="detailTab==='files'" class="day-section day-files" aria-label="这一天的照片与文件"><header class="day-section-heading"><div><h3>照片与文件</h3><p>当天记录实际关联的原件与藏品照片。</p></div></header>
        <article v-for="entry in diarySourceEntries" :key="entry.key" class="day-file-group"><h4>{{entry.heading}}</h4><p class="muted">当天已接入的日记原文</p><button type="button" @click="open(entry.item)">阅读原文 →</button></article>
        <article v-for="entry in linkedCaptures" :key="entry.item.id" class="day-file-group"><h4>{{entry.item.source_label||entry.heading}}</h4><div v-for="reference in captureReferences[entry.item.id]||[]" :key="reference.id" class="capture-inline-source"><strong>{{sourceFileName(reference)}}</strong><small>{{reference.status==='verified'?'已核验':reference.status==='changed'?'内容已改变':'文件不可用'}}</small><button v-if="isImageSource(reference)&&reference.status==='verified'&&!sourcePreviewFailures[reference.source_id]" type="button" class="source-image-button" :aria-label="`查看 ${sourceFileName(reference)} 大图`" @click="emit('inspectSource',entry.item.id,reference.source_id)"><img :src="sourcePreviewUrl(reference.source_id)" :alt="sourceFileName(reference)" loading="lazy" @error="sourcePreviewFailures[reference.source_id]=true"/></button><p v-if="isImageSource(reference)&&sourcePreviewFailures[reference.source_id]" class="error-banner">图片暂不可预览，可尝试下载原件。</p><div class="record-actions"><button v-if="isMarkdownSource(reference)&&reference.status==='verified'" type="button" @click="emit('inspectSource',entry.item.id,reference.source_id)">阅读原件 →</button><button v-else type="button" @click="emit('inspectSource',entry.item.id,reference.source_id)">查看原件与来源 →</button><a v-if="reference.status==='verified'" :href="sourceDownloadUrl(reference.source_id)">下载原件</a><button type="button" @click="emit('capture',entry.item.id)">查看关联记录</button></div></div></article>
        <article v-for="entry in photoCollections" :key="entry.item.id" class="day-file-group"><h4>{{entry.heading}}</h4><div class="day-photos"><button v-for="(photo,index) in collectionImages[entry.item.id]||[]" :key="photo.id" type="button" :aria-label="`放大 ${entry.heading} 的照片 ${index+1}`" @click="openPhoto(entry.item,index)"><img :src="collectionPhotoUrl(entry.item.id,photo.id)" :alt="photo.filename" loading="lazy"/></button></div><button type="button" @click="emit('collection',entry.item.id)">查看藏品与足迹 →</button></article>
        <p v-if="!diarySourceEntries.length&&!linkedCaptures.length&&!photoCollections.length" class="muted">这一天已接入的记录尚无可查看的附件或照片。原件读取中时稍后会显示。</p>
      </section>
      <DayExperienceLinks v-if="detailTab==='relations'||(detailTab==='all'&&evidence.some(item=>item.source_type==='record_link'))" :key="selected" :items="evidence.filter(item=>item.source_type==='record_link')" :date="selected" :loading="dayLoading" :error="error" @changed="loadDay(selected);emit('changed')" @event="emit('event',$event)" @finance="(date,id)=>emit('linkedFinance',date,id)"/>
      <section v-if="detailTab==='relations'" class="day-section day-relations" aria-label="这一天的关联"><header class="day-section-heading"><div><h3>项目、物品与原文</h3><p>来自已保存事项的实际关联；尚未建立的人物或地点关系不会推断补齐。</p></div></header><article v-for="entry in linkedEvents" :key="entry.key" class="day-relation-row"><h4>{{entry.heading}}</h4><div class="record-actions"><button v-if="entry.item.project_id" type="button" @click="emit('project',entry.item.project_id)">项目：{{entry.item.project_title||'查看关联项目'}} →</button><button v-if="entry.item.collection_id" type="button" @click="emit('collection',entry.item.collection_id)">查看关联藏品与足迹 →</button><button v-if="entry.item.source_capture_id" type="button" @click="emit('inspectSource',entry.item.source_capture_id)">查看原件与来源 →</button><button type="button" @click="editEvent(entry.item)">编辑关联</button></div></article><p v-if="!linkedEvents.length" class="muted">这一天的事项尚未关联项目、物品或原文。可以打开完整事项继续关联。</p></section>
      <p v-if="(detailTab==='all'||detailTab==='activity')&&!dayLoading&&!dayFinanceLoading&&dayFinanceSummary&&!dayFinanceSummary.available" class="day-finance-no-data">当天没有账单线索。</p>
      <p v-if="(detailTab==='all'||detailTab==='activity')&&!dayLoading&&!dayFinanceLoading&&dayFinanceError" class="day-finance-no-data">当天账单摘要暂不可用。</p>
      <p v-if="(detailTab==='all'||detailTab==='activity')&&(dayLoading||manicTimeLoading||steamLocalLoading)" class="muted">正在汇集这一天的内容…</p><p v-else-if="(detailTab==='all'||detailTab==='activity')&&manicTimeError" class="day-finance-no-data" role="status">电脑应用前台记录暂时无法读取。</p><p v-else-if="(detailTab==='all'||detailTab==='activity')&&steamLocalError" class="day-finance-no-data" role="status">Steam 最近游玩线索暂时无法读取。</p>
      <details v-show="detailTab==='journal'" class="day-narrative-advanced"><summary>高级：原规则提纲与已保存草稿</summary><section id="day-narrative-draft" class="day-narrative-draft" aria-label="整理成日记草稿">
        <header><div><span class="eyebrow">由你审阅的写作起点</span><h3>整理成日记草稿</h3></div><span v-if="narrative">已保存 · 第 {{narrative.revision}} 版</span></header>
        <p>把本日已接入的记录整理为可编辑的规则提纲。事实、计划与待核实事项分开呈现；账单、应用前台和 Steam 最近游玩只作为线索。</p>
        <p class="narrative-coverage">{{analysisSourceCoverage}}</p>
        <p v-if="narrativeLoading" class="muted">正在读取这一天已保存的草稿…</p>
        <p v-if="narrativeStale" class="analysis-stale" role="status">来源资料已有变化，已保存草稿可能过时。可核对来源后手动重新整理。</p>
        <div class="narrative-actions"><button type="button" class="primary" :disabled="narrativeLoading||narrativeCriticalLoading||narrativeSaving" @click="prepareNarrative()">{{narrativeCriticalLoading?'等待当天来源读取…':narrativeBody?'重新整理规则提纲':'整理规则提纲'}}</button><button type="button" :disabled="!narrativeBody||narrativeLoading" @click="copyNarrative">复制草稿</button><button v-if="narrativeReadyForReview" type="button" @click="reviewNarrative">在人工日记中审阅草稿 →</button><button type="button" @click="emit('journal',selected)">前往人工日记 →</button></div>
        <p v-if="narrative&&narrativeDirty" class="muted">当前草稿有未保存编辑；保存日记草稿后，才能将这一版送到人工日记审阅。</p>
        <div v-if="narrativeConfirm" class="narrative-confirm" role="alert"><p>当前编辑尚未保存。重新整理会替换输入框里的内容。</p><button type="button" @click="prepareNarrative(true)">确认替换编辑内容</button><button type="button" @click="narrativeConfirm=false">继续编辑</button></div>
        <label for="day-narrative-body">草稿正文</label><textarea id="day-narrative-body" v-model="narrativeBody" maxlength="20000" :disabled="narrativeLoading||narrativeSaving" placeholder="点击“整理规则提纲”后，从当天资料开始编辑；也可以在这里自己写草稿。"></textarea>
        <div class="narrative-actions"><button type="button" :disabled="!narrativeBody.trim()||narrativeSaving||narrativeLoading" @click="saveNarrative">{{narrativeSaving?'保存中…':'保存日记草稿'}}</button><small>{{narrativeDirty?'有未保存编辑':'已保存内容未修改'}} · {{narrativeLabel}}</small></div>
        <p v-if="narrativeNotice" class="muted" role="status">{{narrativeNotice}}</p><p v-if="narrativeError" class="error-banner" role="alert">{{narrativeError}}</p><small>草稿与人工日记、Obsidian 原文分开保存；不会自动写入正式日记。这里的提纲由固定规则整理，不是 AI 生成。</small>
      </section></details>
      <section v-show="detailTab==='analysis'" class="side-ai day-analysis-panel" aria-label="当天 AI 分析">
      <div class="side-title"><strong>分析这一天</strong><span v-if="analysis">已保存 · 第 {{analysis.revision}} 版</span></div>
      <p>明确点击后，使用当前 AI 通道分析这一天已接入的资料。</p>
      <p v-if="analysisProviderLoading" class="muted">正在读取 AI 通道状态…</p>
      <p v-else-if="analysisProvider" class="side-ai-reason">{{analysisProvider.reason}}<template v-if="analysisProvider.model"> · {{analysisProvider.provider==='openai_compatible'?'API · 兼容通道':'Codex · ChatGPT'}} · {{analysisProvider.model}}</template></p>
      <button v-if="!analysisProviderLoading&&(!analysisProvider?.connected||analysisRecovery?.category==='authentication'||analysisRecovery?.category==='configuration')" type="button" class="side-ai-button" @click="loadAnalysisProvider">刷新连接状态</button>
      <p class="analysis-source-coverage" :class="{loading:analysisCriticalLoading}">{{analysisSourceCoverage}}</p>
      <p v-if="!analysisCriticalLoading" class="muted"><template v-if="analysisHealthRefs.length">本次会携带 {{analysisHealthRefs.length}} 份健康日摘要引用；服务端会在调用分析前再次核验授权与版本。</template><template v-else>本次没有已授权的健康日摘要引用。</template></p>
      <p v-if="analysisMemoryLoading" class="muted">正在核对当前有效记忆…</p>
      <p v-else-if="analysisMemoryError" class="muted">当前记忆暂无法核对：{{analysisMemoryError}} <button type="button" @click="loadAnalysisMemory(selected,analysisGeneration)">重新读取</button></p>
      <details v-else-if="analysisMemory" class="manual-ai-fallback"><summary>本次可用记忆 {{analysisMemory.selected_count}} 条 · 待复核排除 {{analysisMemory.excluded_needs_review}} 条 · 预算省略 {{analysisMemory.omitted_budget_or_limit}} 条</summary><p>仅在你点击“分析这一天”时，将这些已确认的长期记忆随当天资料发送给当前 AI 通道；记忆是背景，不代表当日发生的事。</p><ol v-if="analysisMemory.items?.length"><li v-for="item in analysisMemory.items" :key="item.memory_reference">{{item.claim}}</li></ol></details>
      <label><input v-model="analysisIncludeHistory" type="checkbox" :disabled="analysisLoading||analysisSaving||analysisGenerating" />检索相关历史作为参考（默认开启）</label><small>仅点击生成时执行；历史资料作为背景，不归到这一天发生。</small><button type="button" class="side-ai-button primary" :disabled="analysisProviderLoading||!analysisProvider?.connected||analysisCriticalLoading||analysisLoading||analysisSaving||analysisGenerating||analysisMemoryLoading||!!analysisMemoryError" @click="generateAnalysis">{{analysisGenerating?'正在分析…':analysis?'重新分析':'分析这一天'}}</button>

      <p v-if="analysisLoading" class="muted">读取已保存的分析…</p>
      <p v-else-if="analysis" class="side-ai-saved">{{analysis.source_label}}</p>
      <p v-if="analysisStale" class="analysis-stale" role="status">当天资料或记忆已变化，已保存分析可能过时。请核对后主动重新分析。</p>
      <label for="day-ai-question">追问（可选）</label>
      <textarea id="day-ai-question" v-model="analysisQuestion" :disabled="analysisLoading||analysisSaving||analysisGenerating" maxlength="1000" placeholder="例如：这一天有哪些还不确定的事？"></textarea>
      <label for="day-ai-answer">分析结果，可编辑</label>
      <textarea id="day-ai-answer" v-model="analysisDraft" @paste="analysisPaste" maxlength="20000" :disabled="analysisLoading||analysisSaving||analysisGenerating" placeholder="点击“分析这一天”后，结果会出现在这里。也可在下方手动粘贴。"></textarea>
      <AnalysisHistoryPanel v-if="analysisDraft||analysis" :metadata="analysisMetadata" :history-stale="analysisHistoryStale" :current="analysisGenerationCurrent"/><button type="button" class="side-ai-button" :disabled="analysisLoading||analysisSaving||analysisGenerating||!analysisDraft.trim()" @click="saveAnalysis">{{analysisSaving?'保存中…':'保存分析'}}</button>
      <details class="manual-ai-fallback"><summary>手动复制 / 粘贴（备用）</summary><button type="button" class="side-ai-button" :disabled="analysisLoading||analysisSaving||analysisGenerating" @click="markAnalysisManual">改为手动分析（清除旧生成依据）</button><p>此处仅复制当天资料和问题，不包含长期记忆。完成后把回答粘贴到上方。</p><button type="button" class="side-ai-button" :disabled="analysisCriticalLoading||analysisSaving||analysisGenerating" @click="copyAnalysisContext(true)">复制当天资料与问题</button></details>
      <p v-if="analysisNotice" class="side-ai-status" role="status">{{analysisNotice}}</p>
      <p v-if="analysisError" class="error-banner" role="alert">{{analysisError}}</p>
      <small>保存只写入分析和本次来源摘要，不会修改日记原文或 Obsidian Vault。</small>
    </section>
      </template>
    </main>
    <aside v-if="!detailView" class="day-sidebar">
      <section v-if="!detailView" class="side-calendar overview-calendar" aria-label="选择日期"><div class="side-title"><strong>选择一天</strong><button @click="openPicker">选年月</button></div><div class="side-month"><button aria-label="上个月" @click="shiftPickerMonth(-1)">‹</button><strong>{{pickerMonth.replace('-',' 年 ')}} 月</strong><button aria-label="下个月" @click="shiftPickerMonth(1)">›</button></div><p v-if="pickerLoading" class="calendar-legend" role="status">正在读取这个月的资料覆盖…</p><div class="side-weekdays"><span v-for="w in ['一','二','三','四','五','六','日']" :key="w">{{w}}</span></div><div class="side-days"><span v-for="(cell,index) in pickerCells" :key="index"><button v-if="cell" :class="{active:selected===cell.date,filled:cell.count>0,steam:cell.steamCount>0}" :aria-label="`${cell.date}，${cell.count} 条生活资料${cell.steamCount?`；Steam 最近游玩线索 ${cell.steamCount} 条`:''}`" @click="openDay(cell.date)">{{Number(cell.date.slice(-2))}}</button></span></div><label class="side-date">直接选日期<input type="date" :value="selected" @change="openDay(($event.target as HTMLInputElement).value)"/></label></section>
      <section v-if="!detailView" class="overview-ai" aria-label="已保存的当天分析"><div class="side-title"><strong>这一天的分析</strong><span v-if="analysis">已保存</span></div><p v-if="analysisLoading">正在读取已保存分析…</p><p v-else-if="analysisError">{{analysisError}}</p><template v-else-if="analysis"><div class="overview-ai-body"><MarkdownReader :source="analysis.body" :show-source="false"/></div><small>{{analysis.source_label}}</small></template><p v-else>尚无已保存分析。可进入详细页分析并保存。</p></section>
</aside>
  </div>
  <div v-if="data?.totals.evidence_days===0" class="recent-link"><button v-if="recentEvidenceDate" @click="openDay(recentEvidenceDate)">最近有记录：{{recentEvidenceDate}} →</button><button v-if="recentFinanceDate" @click="openDay(recentFinanceDate)">最近有账单线索：{{recentFinanceDate}} →</button><span v-if="recentEvidenceLoading">查找最近的记录…</span></div>
  <div v-if="pickerOpen" class="picker-overlay" @click.self="pickerOpen=false"><section class="picker-panel" role="dialog" aria-modal="true" aria-label="选择日期" @keydown.esc="pickerOpen=false"><div class="picker-head"><h2>跳到日期</h2><button aria-label="关闭日期选择" @click="pickerOpen=false">×</button></div><div class="picker-navigation"><button aria-label="上一个月" @click="shiftPickerMonth(-1)">←</button><label>年<input v-model.number="pickerYear" type="number" min="1900" max="9998" @change="jumpPickerMonth"/></label><label>月<select v-model.number="pickerMonthNumber" @change="jumpPickerMonth"><option v-for="m in 12" :key="m" :value="m">{{m}} 月</option></select></label><button aria-label="下一个月" @click="shiftPickerMonth(1)">→</button></div><p v-if="pickerLoading" class="calendar-legend" role="status">正在读取这个月的资料覆盖…</p><div class="side-weekdays"><span v-for="w in ['一','二','三','四','五','六','日']" :key="w">{{w}}</span></div><div class="side-days"><span v-for="(cell,index) in pickerCells" :key="index"><button v-if="cell" :class="{active:selected===cell.date,filled:cell.count>0,steam:cell.steamCount>0}" :aria-label="`${cell.date}，${cell.count} 条生活资料${cell.steamCount?`；Steam 最近游玩线索 ${cell.steamCount} 条`:''}`" @click="openDay(cell.date)">{{Number(cell.date.slice(-2))}}</button></span></div><p class="calendar-legend">浅灰日期有已接入资料，底部短线表示 Steam 线索；空白日期也可以打开。</p><label class="side-date">直接跳到日期<input type="date" :value="selected" aria-label="直接选择任意日期" @change="openDay(($event.target as HTMLInputElement).value)"/></label><button class="quiet-button" @click="openDay(today())">回到今天</button></section></div>
  <div v-if="photoViewer" class="day-photo-overlay" role="dialog" aria-modal="true" aria-label="当天照片大图" @click.self="photoViewer=null" @keydown.esc="photoViewer=null"><button type="button" class="photo-close" aria-label="关闭照片" @click="photoViewer=null">×</button><button v-if="photoViewer.images.length>1" type="button" aria-label="上一张照片" @click="stepPhoto(-1)">‹</button><figure><img :src="collectionPhotoUrl(photoViewer.item.id,photoViewer.images[photoViewer.index]!.id)" :alt="photoViewer.images[photoViewer.index]!.filename"/><figcaption>{{photoViewer.item.title}} · {{photoViewer.index+1}} / {{photoViewer.images.length}}</figcaption></figure><button v-if="photoViewer.images.length>1" type="button" aria-label="下一张照片" @click="stepPhoto(1)">›</button></div>
</template>

<style scoped>
/* LifeOS — Single-Day Detail & Calendar Workspace */
.life-hero {
  display: flex;
  justify-content: space-between;
  align-items: flex-end;
  gap: var(--space-5);
  margin: var(--space-2) 0 var(--space-5);
}
.life-hero h2 { margin: 4px 0; font-size: var(--text-3xl); font-weight: 720; letter-spacing: -.04em; color: var(--ink); }
.life-hero p { margin: 0; color: var(--ink-3); font-size: var(--text-sm); }
.muted { color: var(--ink-3); font-size: var(--text-sm); }

/* ── Sticky Period Navigation Bar ────────────────────────── */
.period-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
  max-width: 980px;
  margin: 0 auto var(--space-5);
}
.period-bar .quiet-button,
.period-bar .arrow,
.period-bar .period-label {
  height: 36px;
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-pill);
  background: var(--surface);
  color: var(--ink-2);
  font-size: var(--text-sm);
  font-weight: 580;
  box-shadow: var(--shadow-xs);
}
.period-bar .quiet-button { padding: 0 var(--space-4); }
.period-bar .arrow { width: 36px; padding: 0; font-size: var(--text-lg); }
.period-bar .period-label { padding: 0 var(--space-4); color: var(--ink); font-weight: 650; font-variant-numeric: tabular-nums; }
.period-bar button:hover:not(:disabled) {
  border-color: var(--accent-line);
  background: var(--accent-soft);
  color: var(--accent-ink);
}

/* ── Day Layout & Masthead ───────────────────────────────── */
.day-layout {
  display: grid;
  gap: var(--space-6);
  max-width: 980px;
  margin: 0 auto;
  min-width: 0;
}
.day-layout.overview-layout {
  max-width: var(--content-max);
  grid-template-columns: minmax(0, 1fr) 310px;
  align-items: start;
}
.day-main { min-width: 0; max-width: none; padding: 0; margin: 0; }

.day-heading {
  display: flex;
  align-items: center;
  gap: var(--space-5);
  margin-bottom: var(--space-5);
  padding: var(--space-6) var(--space-6);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-xl);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
}

.day-date-block {
  display: grid;
  place-items: center;
  align-content: center;
  flex: none;
  width: 82px;
  height: 88px;
  border-radius: var(--radius-lg);
  background: var(--brand-ink);
  color: var(--on-brand);
  text-align: center;
  line-height: 1.05;
}
.dd-month { color: var(--on-brand-muted); font-size: var(--text-xs); font-weight: 600; }
.dd-num { margin: 2px 0; color: var(--on-brand); font-size: var(--text-3xl); font-weight: 750; letter-spacing: -.04em; font-variant-numeric: tabular-nums; }
.dd-week { color: var(--accent-line); font-size: var(--text-xs); font-weight: 600; }

.day-heading-text { flex: 1; min-width: 0; }
.day-heading-text h2 {
  margin: 2px 0 0;
  color: var(--ink);
  font-size: var(--text-2xl);
  font-weight: 720;
  letter-spacing: -.03em;
  font-variant-numeric: tabular-nums;
}
.day-heading-text h2 small { margin-left: var(--space-2); color: var(--ink-3); font-size: var(--text-sm); font-weight: 500; }
.day-heading-text > p { margin: 6px 0 0; color: var(--ink-3); font-size: var(--text-sm); }

.day-date-picker {
  margin-top: var(--space-2);
  padding: 5px var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-pill);
  background: var(--bg);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 600;
}
.day-stats {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-4);
  margin: var(--space-3) 0 0;
  padding: 0;
  list-style: none;
}
.day-stats li { display: inline-flex; align-items: baseline; gap: 6px; }
.day-stats strong { color: var(--ink); font-size: var(--text-lg); font-weight: 700; font-variant-numeric: tabular-nums; }
.day-stats span { color: var(--ink-3); font-size: var(--text-xs); }

.day-batch-choice {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-3);
  margin-bottom: var(--space-4);
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface);
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.day-batch-choice label { display: inline-flex; align-items: center; gap: var(--space-2); font-weight: 600; color: var(--ink-2); }
.day-batch-choice select { min-height: 32px; padding: 4px 28px 4px 10px; font-size: var(--text-xs); }
.day-batch-error { margin: 0 0 var(--space-4); color: var(--danger); font-size: var(--text-sm); }

/* ── Action Bar & Sticky Tab Strip ───────────────────────── */
.day-shortcuts {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  margin-bottom: var(--space-4);
}
.day-shortcuts .primary { border-radius: var(--radius-pill); padding-inline: var(--space-5); }

.detail-contents {
  position: sticky;
  top: calc(var(--topbar-h) + var(--space-2));
  z-index: var(--z-sticky);
  display: flex;
  align-items: center;
  gap: 4px;
  overflow-x: auto;
  margin-bottom: var(--space-5);
  padding: 4px;
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-pill);
  background: color-mix(in srgb, var(--surface) 92%, transparent);
  backdrop-filter: blur(12px);
  box-shadow: var(--shadow-xs);
  scrollbar-width: none;
}
.detail-contents button {
  flex: none;
  height: 34px;
  padding: 0 var(--space-4);
  border: 0;
  border-radius: var(--radius-pill);
  background: transparent;
  color: var(--ink-3);
  font-size: var(--text-sm);
  font-weight: 580;
  white-space: nowrap;
}
.detail-contents button:hover { color: var(--ink); background: var(--bg); }
.detail-contents button.active {
  background: var(--brand-ink);
  color: var(--on-brand);
  font-weight: 620;
}

/* ── Content Sections & Cards ────────────────────────────── */
.day-section,
.day-finance-overview,
.day-narrative-draft,
.side-ai {
  margin-top: var(--space-5);
  padding: var(--space-6) var(--space-8);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-xl);
  background: var(--surface);
  box-shadow: var(--shadow-xs);
  min-width: 0;
}

.day-section-heading,
.day-finance-overview > header,
.day-narrative-draft > header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--space-4);
  padding-bottom: var(--space-4);
  border-bottom: 1px solid var(--line-soft);
}
.day-section-heading h3,
.day-finance-overview > header h3,
.day-narrative-draft > header h3 {
  margin: 0;
  color: var(--ink);
  font-size: var(--text-xl);
  font-weight: 700;
  letter-spacing: -.025em;
}
.day-section-heading p { margin: 4px 0 0; color: var(--ink-3); font-size: var(--text-sm); }
.day-section-heading > span,
.day-finance-overview > header > span,
.day-narrative-draft > header > span {
  flex: none;
  padding: 3px 10px;
  border-radius: var(--radius-pill);
  background: var(--surface-3);
  border: 1px solid var(--line-soft);
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 600;
}

.day-record {
  padding: var(--space-5) 0;
  border-top: 1px solid var(--line-soft);
}
.day-record:first-of-type { border-top: 0; }
.day-record-heading {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.day-record h4 { margin: 0; color: var(--ink); font-size: var(--text-lg); font-weight: 650; }
.entry-kind {
  padding: 2px 9px;
  border-radius: var(--radius-pill);
  background: var(--accent-soft);
  color: var(--accent-ink);
  font-size: var(--text-xs);
  font-weight: 600;
}
.event-status { margin: 6px 0 0; color: var(--ink-3); font-size: var(--text-xs); }
.event-source-feedback { margin: 6px 0 0; color: var(--success); font-size: var(--text-xs); }

.record-reading { margin-top: var(--space-3); max-width: 72ch; }
.record-reading.condensed { position: relative; max-height: 280px; overflow: hidden; }
.record-reading.condensed::after {
  content: '';
  position: absolute;
  inset: auto 0 0;
  height: 56px;
  background: linear-gradient(transparent, var(--surface));
  pointer-events: none;
}
.record-expand {
  margin-top: var(--space-2);
  padding: 4px 0;
  border: 0;
  background: transparent;
  color: var(--accent-ink);
  font-size: var(--text-sm);
  font-weight: 620;
}
.record-expand:hover { text-decoration: underline; }

.record-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-top: var(--space-4);
}
.record-actions button,
.record-actions a {
  display: inline-flex;
  align-items: center;
  height: 30px;
  padding: 0 var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-pill);
  background: var(--bg);
  color: var(--ink-2);
  font-size: var(--text-xs);
  font-weight: 600;
}
.record-actions button:hover:not(:disabled),
.record-actions a:hover {
  border-color: var(--accent-line);
  background: var(--accent-soft);
  color: var(--accent-ink);
}

.record-source { margin-top: var(--space-3); color: var(--ink-4); font-size: var(--text-xs); }
.record-source summary { color: var(--ink-3); font-weight: 550; }
.record-source p { margin: 6px 0 0; }
.capture-inline-sources { margin-top: var(--space-3); }
.capture-inline-sources button {
  height: 30px;
  padding: 0 var(--space-3);
  border: 1px solid var(--line);
  border-radius: var(--radius-pill);
  background: var(--surface);
  color: var(--accent-ink);
  font-size: var(--text-xs);
  font-weight: 600;
}

/* ── Event Editor & Source Review ────────────────────────── */
.event-editor {
  margin-bottom: var(--space-5);
  padding: var(--space-6);
  border: 1px solid var(--accent-line);
  border-radius: var(--radius-xl);
  background: var(--surface);
  box-shadow: var(--shadow-sm);
}
.event-editor-heading { display: flex; justify-content: space-between; align-items: flex-start; gap: var(--space-4); margin-bottom: var(--space-4); }
.event-editor-heading h3 { margin: 0; font-size: var(--text-xl); }
.event-editor-heading p { margin: 4px 0 0; color: var(--ink-3); font-size: var(--text-sm); }
.event-fields { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: var(--space-3); }
.event-fields label { display: grid; gap: 6px; font-size: var(--text-xs); font-weight: 600; color: var(--ink-2); }
.event-fields .event-title, .event-fields .event-body { grid-column: 1 / -1; }
.event-editor-note { margin: var(--space-3) 0; color: var(--ink-3); font-size: var(--text-xs); }
.event-editor-actions { display: flex; justify-content: flex-end; gap: var(--space-2); margin-top: var(--space-4); }

.event-source-context,
.event-source-review {
  margin-top: var(--space-3);
  padding: var(--space-4);
  border-radius: var(--radius-md);
  background: var(--bg);
  border: 1px solid var(--line-soft);
  font-size: var(--text-sm);
}
.event-source-review.review-changed, .event-source-review.review-deleted { background: var(--warning-bg); border-color: var(--warning-line); }
.event-source-review-heading { display: flex; justify-content: space-between; align-items: center; gap: var(--space-2); }
.event-source-preview-toggle { margin-top: var(--space-2); height: 30px; padding: 0 var(--space-3); border: 1px solid var(--line); border-radius: var(--radius-pill); background: var(--surface); font-size: var(--text-xs); }
.event-source-comparison { display: grid; gap: var(--space-3); margin-top: var(--space-3); }
.event-source-adopted { display: grid; gap: 6px; font-size: var(--text-xs); }
.event-source-confirm { margin-top: var(--space-3); display: grid; gap: var(--space-2); justify-items: start; }

/* ── Finance, ManicTime, Steam & Manual Activities ───────── */
.day-activity-content { display: grid; gap: var(--space-5); margin-top: var(--space-5); }
.day-activity-content > .day-section,
.day-activity-content > .day-finance-overview { margin-top: 0; }

.finance-note { margin: var(--space-3) 0; color: var(--ink-3); font-size: var(--text-xs); line-height: 1.6; }
.finance-candidate {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: var(--space-3);
  margin-top: var(--space-4);
  padding: var(--space-4);
  border-radius: var(--radius-md);
  background: var(--bg);
}
.finance-candidate strong { color: var(--ink); font-size: var(--text-3xl); font-weight: 740; font-variant-numeric: tabular-nums; }
.finance-candidate span { color: var(--ink-3); font-size: var(--text-sm); font-weight: 600; }
.finance-candidate p { margin: 0; color: var(--ink-3); font-size: var(--text-xs); }

.day-ledger-total {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--space-3);
  margin: var(--space-4) 0;
}
.day-ledger-total > div {
  display: grid;
  gap: 4px;
  padding: var(--space-3) var(--space-4);
  border-radius: var(--radius-md);
  background: var(--bg);
  border: 1px solid var(--line-soft);
}
.day-ledger-total span { color: var(--ink-3); font-size: var(--text-xs); }
.day-ledger-total strong { color: var(--ink); font-size: var(--text-xl); font-weight: 700; font-variant-numeric: tabular-nums; }

.day-ledger-item,
.finance-evidence-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-3);
  padding: var(--space-3) 0;
  border-top: 1px solid var(--line-soft);
  font-size: var(--text-sm);
}
.day-ledger-item small, .finance-evidence-row small, .finance-evidence-row span { display: block; color: var(--ink-3); font-size: var(--text-xs); }
.day-ledger-item b, .finance-evidence-row b { color: var(--ink); font-size: var(--text-md); font-variant-numeric: tabular-nums; }
.day-ledger-item button, .finance-evidence-row button {
  height: 30px;
  padding: 0 var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-pill);
  background: var(--bg);
  color: var(--accent-ink);
  font-size: var(--text-xs);
  font-weight: 600;
}
.finance-evidence-row.excluded { opacity: .68; }

.finance-overview-columns { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: var(--space-5); margin-top: var(--space-4); }
.finance-overview-columns h4 { margin: 0 0 var(--space-2); font-size: var(--text-sm); color: var(--ink-3); }
.finance-overview-columns p { display: flex; justify-content: space-between; gap: var(--space-3); margin: 6px 0; font-size: var(--text-sm); }
.finance-exclusions { margin-top: var(--space-4); padding-top: var(--space-3); border-top: 1px solid var(--line-soft); font-size: var(--text-xs); color: var(--ink-3); }
.finance-exclusions p { display: flex; justify-content: space-between; margin: 6px 0; }

.finance-day-trend { margin-top: var(--space-5); padding-top: var(--space-4); border-top: 1px solid var(--line-soft); }
.trend-title { display: flex; justify-content: space-between; align-items: baseline; margin-bottom: var(--space-2); }
.trend-title h4 { margin: 0; font-size: var(--text-sm); }
.trend-title span, .trend-comparison { color: var(--ink-3); font-size: var(--text-xs); }
.finance-trend-bars { display: flex; align-items: flex-end; gap: var(--space-2); height: 84px; margin: var(--space-3) 0; }
.finance-trend-day { flex: 1; display: flex; flex-direction: column-reverse; align-items: center; gap: 4px; height: 100%; }
.finance-trend-day i { width: 100%; max-width: 28px; border-radius: var(--radius-xs); background: var(--surface-3); }
.finance-trend-day.selected i { background: var(--accent); }
.finance-trend-day span { color: var(--ink-4); font-size: var(--text-xs); font-variant-numeric: tabular-nums; }

.manic-time-apps ol { display: grid; gap: var(--space-2); margin: var(--space-3) 0; padding: 0; list-style: none; }
.manic-time-apps li { display: flex; justify-content: space-between; gap: var(--space-3); padding: 6px var(--space-3); border-radius: var(--radius-sm); background: var(--bg); font-size: var(--text-sm); }
.manic-time-hours { margin-top: var(--space-4); display: grid; gap: 6px; }
.manic-time-hours h4, .manic-time-apps h4 { margin: var(--space-3) 0 var(--space-2); font-size: var(--text-sm); color: var(--ink-3); }
.manic-hour { display: grid; grid-template-columns: 46px minmax(0, 1fr) 76px; align-items: center; gap: var(--space-3); font-size: var(--text-xs); color: var(--ink-3); font-variant-numeric: tabular-nums; }
.manic-hour i { display: block; height: 8px; border-radius: var(--radius-pill); background: var(--surface-3); overflow: hidden; }
.manic-hour b { display: block; height: 100%; border-radius: var(--radius-pill); background: var(--signal-ink); }
.manic-time-caveat, .manic-time-provenance, .steam-caveat { display: block; margin-top: var(--space-3); color: var(--ink-4); font-size: var(--text-xs); }
.manic-time-short { margin-top: var(--space-2); color: var(--ink-3); font-size: var(--text-xs); }

.steam-account ol { display: grid; gap: var(--space-2); margin: var(--space-2) 0; padding: 0; list-style: none; }
.steam-account li { display: flex; justify-content: space-between; gap: var(--space-3); padding: var(--space-2) var(--space-3); border-radius: var(--radius-sm); background: var(--bg); font-size: var(--text-sm); }
.steam-account small { display: block; color: var(--ink-4); font-size: var(--text-xs); }

.manual-activity-summary { margin: var(--space-3) 0; color: var(--ink-3); font-size: var(--text-xs); }
.manual-activity-row { padding: var(--space-4) 0; border-top: 1px solid var(--line-soft); }
.manual-activity-row > header { display: flex; justify-content: space-between; align-items: center; gap: var(--space-3); flex-wrap: wrap; }
.manual-activity-row h4 { margin: 4px 0 0; font-size: var(--text-md); }
.manual-activity-note, .manual-activity-steam { margin: 6px 0 0; color: var(--ink-2); font-size: var(--text-sm); }
.manual-relationship { margin-top: var(--space-3); padding: var(--space-3); border-radius: var(--radius-md); background: var(--bg); font-size: var(--text-xs); }
.manual-overlap-choice { display: flex; flex-wrap: wrap; align-items: center; gap: var(--space-2); margin-top: var(--space-2); }
.manual-overlap-choice button { height: 28px; padding: 0 var(--space-3); border: 1px solid var(--line); border-radius: var(--radius-pill); background: var(--surface); font-size: var(--text-xs); }
.manual-activity-editor { margin-top: var(--space-4); padding-top: var(--space-3); border-top: 1px solid var(--line-soft); }
.manual-activity-editor summary { color: var(--accent-ink); font-size: var(--text-sm); font-weight: 620; }
.manual-activity-form { display: grid; gap: var(--space-3); margin-top: var(--space-3); }
.manual-activity-fields { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: var(--space-3); }
.manual-activity-fields label { display: grid; gap: 5px; font-size: var(--text-xs); font-weight: 600; color: var(--ink-2); }
.manual-activity-note-input { grid-column: 1 / -1; }
.compose-head, .compose-bottom { display: flex; justify-content: space-between; align-items: center; gap: var(--space-3); flex-wrap: wrap; }

.sync-maintenance { padding: var(--space-3) var(--space-4); border: 1px solid var(--line-soft); border-radius: var(--radius-lg); background: var(--surface); font-size: var(--text-xs); color: var(--ink-3); }
.manictime-sync-card { display: flex; justify-content: space-between; gap: var(--space-4); flex-wrap: wrap; margin-top: var(--space-3); }
.manictime-sync-actions { display: flex; align-items: center; gap: var(--space-2); flex-wrap: wrap; }
.manictime-sync-actions button { height: 32px; padding: 0 var(--space-3); border: 1px solid var(--line); border-radius: var(--radius-pill); background: var(--bg); font-size: var(--text-xs); }

.day-empty, .day-empty-link, .day-finance-no-data {
  margin: var(--space-4) 0;
  color: var(--ink-3);
  font-size: var(--text-sm);
}
.day-empty {
  padding: var(--space-8);
  border: 1px dashed var(--line-strong);
  border-radius: var(--radius-xl);
  background: var(--surface);
  text-align: center;
}
.day-empty h3 { margin: 0 0 var(--space-2); font-size: var(--text-lg); }

/* ── Photos, Files, Relations & Analysis ─────────────────── */
.day-photos { display: flex; flex-wrap: wrap; gap: var(--space-2); margin-top: var(--space-3); }
.day-photos button { width: 108px; height: 84px; padding: 0; border: 1px solid var(--line-soft); border-radius: var(--radius-md); overflow: hidden; background: var(--surface-2); cursor: zoom-in; }
.day-photos img { width: 100%; height: 100%; object-fit: cover; }

.day-file-group, .day-relation-row { padding: var(--space-4) 0; border-top: 1px solid var(--line-soft); }
.day-file-group:first-of-type, .day-relation-row:first-of-type { border-top: 0; }
.day-file-group h4, .day-relation-row h4 { margin: 0 0 var(--space-2); font-size: var(--text-md); }
.source-image-button { display: block; margin-top: var(--space-2); padding: 0; border: 1px solid var(--line); border-radius: var(--radius-md); overflow: hidden; background: var(--surface-2); cursor: zoom-in; }
.source-image-button img { display: block; max-width: 320px; max-height: 220px; object-fit: cover; }

.day-narrative-advanced { margin-top: var(--space-5); color: var(--ink-3); font-size: var(--text-sm); }
.day-narrative-advanced > summary { padding: var(--space-3) var(--space-4); border: 1px solid var(--line-soft); border-radius: var(--radius-lg); background: var(--surface); font-weight: 600; }
.narrative-actions { display: flex; flex-wrap: wrap; align-items: center; gap: var(--space-2); margin: var(--space-3) 0; }
.narrative-actions button:not(.primary) { height: 34px; padding: 0 var(--space-3); border: 1px solid var(--line); border-radius: var(--radius-pill); background: var(--bg); font-size: var(--text-xs); }
.day-narrative-draft textarea, .side-ai textarea { width: 100%; min-height: 120px; margin: var(--space-2) 0 var(--space-3); }

.side-ai { display: grid; gap: var(--space-3); }
.side-title { display: flex; justify-content: space-between; align-items: center; gap: var(--space-3); }
.side-title strong { font-size: var(--text-lg); color: var(--ink); }
.side-title span { padding: 2px 9px; border-radius: var(--radius-pill); background: var(--surface-3); color: var(--ink-3); font-size: var(--text-xs); }
.side-ai-button { justify-self: start; height: 36px; padding: 0 var(--space-4); border: 1px solid var(--line); border-radius: var(--radius-pill); background: var(--bg); color: var(--ink); font-size: var(--text-sm); font-weight: 600; }
.side-ai-button.primary { border-color: var(--accent); background: var(--accent); color: var(--on-accent); }
.analysis-stale { padding: var(--space-2) var(--space-3); border-radius: var(--radius-sm); background: var(--warning-bg); color: var(--warning); font-size: var(--text-xs); }
.manual-ai-fallback { padding: var(--space-3); border-radius: var(--radius-md); background: var(--bg); font-size: var(--text-xs); color: var(--ink-3); }

/* ── Overview / Calendar Fallback & Modals ───────────────── */
.day-glance-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: var(--space-4); margin-top: var(--space-4); }
.glance-panel { padding: var(--space-5); border: 1px solid var(--line-soft); border-radius: var(--radius-lg); background: var(--surface); }
.glance-panel header { display: flex; justify-content: space-between; align-items: center; margin-bottom: var(--space-3); }
.glance-panel h3 { margin: 0; font-size: var(--text-md); }
.glance-panel ol { margin: 0; padding: 0; list-style: none; display: grid; gap: var(--space-2); }
.glance-amount { font-size: var(--text-2xl); font-weight: 700; color: var(--ink); }
.overview-lead { color: var(--ink-2); font-size: var(--text-md); line-height: var(--leading-read); }
.day-sidebar { display: grid; gap: var(--space-4); }
.side-calendar, .overview-ai { padding: var(--space-5); border: 1px solid var(--line-soft); border-radius: var(--radius-xl); background: var(--surface); }
.side-month { display: flex; justify-content: space-between; align-items: center; margin: var(--space-3) 0; }
.side-weekdays, .side-days { display: grid; grid-template-columns: repeat(7, minmax(0, 1fr)); gap: 3px; text-align: center; }
.side-weekdays { color: var(--ink-4); font-size: var(--text-xs); margin-bottom: 4px; }
.side-days button { width: 100%; height: 32px; padding: 0; border: 1px solid transparent; border-radius: var(--radius-sm); background: transparent; font-size: var(--text-xs); }
.side-days button.filled { background: var(--surface-3); font-weight: 600; }
.side-days button.active { background: var(--accent); color: var(--on-accent); font-weight: 700; }
.side-date { display: grid; gap: 6px; margin-top: var(--space-3); font-size: var(--text-xs); color: var(--ink-3); }
.calendar-legend { color: var(--ink-4); font-size: var(--text-xs); margin: var(--space-2) 0; }

.year-board { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: var(--space-4); }
.year-month { display: grid; gap: var(--space-2); padding: var(--space-5); border: 1px solid var(--line-soft); border-radius: var(--radius-lg); background: var(--surface); text-align: left; }
.year-month:hover { border-color: var(--accent-line); box-shadow: var(--shadow-sm); }
.month-dots { display: flex; flex-wrap: wrap; gap: 3px; }
.month-dots i { width: 6px; height: 6px; border-radius: var(--radius-pill); background: var(--accent); }
.month-board { display: grid; grid-template-columns: repeat(7, minmax(0, 1fr)); gap: 6px; }
.month-board .weekday { text-align: center; color: var(--ink-4); font-size: var(--text-xs); padding: var(--space-2) 0; }
.month-day, .month-blank { min-height: 96px; border-radius: var(--radius-md); }
.month-day { display: flex; flex-direction: column; align-items: flex-start; gap: 4px; padding: var(--space-2); border: 1px solid var(--line-soft); background: var(--surface); text-align: left; }
.month-day.isToday { border-color: var(--accent); background: var(--accent-soft); }
.cell-date { font-size: var(--text-sm); font-weight: 700; }
.cell-preview { font-size: var(--text-xs); color: var(--ink-2); overflow: hidden; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; }
.cell-empty, .cell-count { font-size: var(--text-xs); color: var(--ink-4); }

.picker-overlay, .day-photo-overlay {
  position: fixed;
  inset: 0;
  z-index: var(--z-lightbox);
  display: grid;
  place-items: center;
  padding: var(--space-5);
  background: var(--overlay);
  backdrop-filter: blur(8px);
}
.picker-panel {
  width: min(400px, 100%);
  padding: var(--space-6);
  border-radius: var(--radius-xl);
  background: var(--surface);
  box-shadow: var(--shadow-pop);
  display: grid;
  gap: var(--space-3);
}
.picker-head, .picker-navigation { display: flex; align-items: center; justify-content: space-between; gap: var(--space-2); }
.picker-head h2 { margin: 0; font-size: var(--text-lg); }
.picker-head button { width: 32px; height: 32px; border: 0; border-radius: var(--radius-pill); background: var(--surface-3); }
.picker-navigation input { width: 80px; }

.day-photo-overlay { display: flex; align-items: center; justify-content: center; gap: var(--space-4); background: color-mix(in srgb, var(--brand-ink-deep) 92%, transparent); color: var(--on-brand); }
.day-photo-overlay figure { display: grid; justify-items: center; gap: var(--space-3); max-width: min(90vw, 1200px); }
.day-photo-overlay img { max-width: 100%; max-height: 82dvh; object-fit: contain; border-radius: var(--radius-md); }
.photo-close { position: absolute; top: 20px; right: 20px; width: 40px; height: 40px; border: 0; border-radius: var(--radius-pill); background: color-mix(in srgb, var(--on-brand) 16%, transparent); color: var(--on-brand); font-size: var(--text-xl); }

.recent-link { display: flex; flex-wrap: wrap; gap: var(--space-3); max-width: 980px; margin: var(--space-4) auto 0; }
.recent-link button { height: 34px; padding: 0 var(--space-4); border: 1px solid var(--accent-line); border-radius: var(--radius-pill); background: var(--accent-soft); color: var(--accent-ink); font-size: var(--text-xs); font-weight: 600; }

@media (max-width: 820px) {
  .day-layout.overview-layout { grid-template-columns: 1fr; }
  .day-heading { padding: var(--space-4); gap: var(--space-4); }
  .day-date-block { width: 66px; height: 72px; border-radius: var(--radius-md); }
  .dd-num { font-size: var(--text-2xl); }
  .day-section, .day-finance-overview, .day-narrative-draft, .side-ai { padding: var(--space-4); border-radius: var(--radius-lg); }
  .day-ledger-total, .finance-overview-columns, .event-fields, .manual-activity-fields, .day-glance-grid { grid-template-columns: 1fr; }
  .year-board { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
</style>
