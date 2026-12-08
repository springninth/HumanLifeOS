<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { ApiError, mutate, request } from './api'
import type { Item } from './api'
import { enqueueCapture, getCaptureReceipt, syncCaptureQueue } from './capture-queue'
import Icon from './Icon.vue'

type Mode = 'capture'|'event'|'task'|'collection'|'activity'|'finance'
type ComposedPayload = {event:{event_date:string;category:string;title:string;body:string;status:string;project_id:string|null};collection_id?:string;collection?:{title:string;kind:string;notes:string;occurred_on:string};finance?:{event_date:string;title:string;kind:string;amount:number;category:string|null;note:string|null;account_id:string|null}}
type ComposedReceipt = {item:{id:string;event_date:string};collection:{id:string;title:string}|null;finance:{id:string;title:string;event_date:string;kind:string;amount:number}|null;link:{id:string}|null;operation_id:string;committed_change_cursor:number}
type Draft = {content:string;source:string;category:string;title:string;body:string;status:string;notes:string;kind:string;amount:string;financeKind:string;financeCategory:string;financeNote:string;financeAccountId:string;projectId:string;collectionId:string;createdId:string;activityKind:string;activityName:string;activityMinutes:string;activityNote:string;captureQueueId:string;captureSavedId:string;captureSavedRevision:number|null;sourceCaptureId:string;expectedSourceRevision:number|null;eventCollectionMode:'none'|'existing'|'new';eventCollectionTitle:string;eventCollectionKind:string;eventCollectionNotes:string;eventFinanceEnabled:boolean;eventFinanceDate:string;eventFinanceTitle:string;eventFinanceKind:string;eventFinanceAmount:string;eventFinanceCategory:string;eventFinanceNote:string;eventFinanceAccountId:string;eventOperationKey:string;eventFrozenPayload:ComposedPayload|null;eventReceipt:ComposedReceipt|null}
type Category = {code:string;label:string;sort_order:number;archived_at:string|null}
type CollectionOption = {id:string;title:string}
type AccountOption = {id:string;name:string;active:boolean}
const props = withDefaults(defineProps<{date?:string;initialMode?:Mode;projectId?:string;collectionId?:string;collectionTitle?:string;projects?:Item[]}>(), {projects:()=>[]})
const emit = defineEmits<{close:[];changed:[];saved:[value:{kind:Mode;id:string;date:string;composed?:boolean}];queued:[value:{date:string;id:string;saved:boolean}];journal:[date:string];existingEvent:[value:{id:string;date:string}]} >()
const today = () => new Date().toLocaleDateString('sv-SE')
const modes:{id:Mode;label:string;icon:string}[] = [
  {id:'capture',label:'随手记',icon:'edit'},
  {id:'event',label:'事件',icon:'calendar'},
  {id:'task',label:'任务',icon:'check'},
  {id:'finance',label:'记一笔',icon:'wallet'},
  {id:'collection',label:'藏品与足迹',icon:'box'},
  {id:'activity',label:'软件与游戏',icon:'game'},
]
const storageKey = (date:string,kind:Mode) => 'djlife:global-composer:'+date+':'+kind
const initialDate=props.date||today()
const mode=ref<Mode>(props.initialMode||'capture'),dates:Record<Mode,string>={capture:initialDate,event:initialDate,task:initialDate,collection:initialDate,activity:initialDate,finance:initialDate},selectedDate=ref(initialDate)
const content=ref(''),source=ref(''),category=ref('日常事项'),title=ref(''),body=ref(''),status=ref('occurred'),notes=ref(''),kind=ref(''),amount=ref(''),projectChoice=ref(''),collectionChoice=ref(''),createdId=ref('')
const financeKind=ref('expense'),financeCategory=ref(''),financeNote=ref(''),financeAccountId=ref('')
const eventCollectionMode=ref<'none'|'existing'|'new'>(props.collectionId?'existing':'none'),eventCollectionTitle=ref(''),eventCollectionKind=ref(''),eventCollectionNotes=ref('')
const eventFinanceEnabled=ref(false),eventFinanceDate=ref(initialDate),eventFinanceTitle=ref(''),eventFinanceKind=ref('expense'),eventFinanceAmount=ref(''),eventFinanceCategory=ref(''),eventFinanceNote=ref(''),eventFinanceAccountId=ref('')
const eventOperationKey=ref(''),eventFrozenPayload=ref<ComposedPayload|null>(null),eventReceipt=ref<ComposedReceipt|null>(null)
const currencyFormatter=new Intl.NumberFormat('zh-CN',{minimumFractionDigits:2,maximumFractionDigits:2})
const captureQueueId=ref(''),captureSavedId=ref(''),captureSavedRevision=ref<number|null>(null),sourceCaptureId=ref(''),expectedSourceRevision=ref<number|null>(null)
const activityKind=ref('software'),activityName=ref(''),activityMinutes=ref(''),activityNote=ref('')
const categories=ref<Category[]>([]),categoryError=ref(''),busy=ref(false),error=ref(''),notice=ref(''),more=ref(false),dragging=ref(false)
const collectionOptions=ref<CollectionOption[]>([]),collectionError=ref('')
const accountOptions=ref<AccountOption[]>([]),accountError=ref('')
const dialog=ref<HTMLElement|null>(null),mainInput=ref<HTMLElement|null>(null),errorMessage=ref<HTMLElement|null>(null)
const pendingByKey=new Map<string,File[]>()
const uploadKeys=new WeakMap<File,string>()
const pendingImages=ref<File[]>([])
const savedImageCount=ref(0)
const previewUrls=new Map<File,string>()
let restoring=false,finished=false,mounted=false
const key=()=>storageKey(selectedDate.value,mode.value)
function persist(){
  if(restoring||finished)return
  const draft:Draft={content:content.value,source:source.value,category:category.value,title:title.value,body:body.value,status:status.value,notes:notes.value,kind:kind.value,amount:amount.value,financeKind:financeKind.value,financeCategory:financeCategory.value,financeNote:financeNote.value,financeAccountId:financeAccountId.value,projectId:projectChoice.value,collectionId:collectionChoice.value,createdId:createdId.value,activityKind:activityKind.value,activityName:activityName.value,activityMinutes:activityMinutes.value,activityNote:activityNote.value,captureQueueId:captureQueueId.value,captureSavedId:captureSavedId.value,captureSavedRevision:captureSavedRevision.value,sourceCaptureId:sourceCaptureId.value,expectedSourceRevision:expectedSourceRevision.value,eventCollectionMode:eventCollectionMode.value,eventCollectionTitle:eventCollectionTitle.value,eventCollectionKind:eventCollectionKind.value,eventCollectionNotes:eventCollectionNotes.value,eventFinanceEnabled:eventFinanceEnabled.value,eventFinanceDate:eventFinanceDate.value,eventFinanceTitle:eventFinanceTitle.value,eventFinanceKind:eventFinanceKind.value,eventFinanceAmount:eventFinanceAmount.value,eventFinanceCategory:eventFinanceCategory.value,eventFinanceNote:eventFinanceNote.value,eventFinanceAccountId:eventFinanceAccountId.value,eventOperationKey:eventOperationKey.value,eventFrozenPayload:eventFrozenPayload.value,eventReceipt:eventReceipt.value}
  try{localStorage.setItem(key(),JSON.stringify(draft))}
  catch{notice.value='浏览器无法保存本地草稿；关闭前请复制内容。'}
}
function restore(){
  restoring=true
  let draft:Partial<Draft>={}
  try{const parsed:unknown=JSON.parse(localStorage.getItem(key())||'{}');if(parsed&&typeof parsed==='object'&&!Array.isArray(parsed))draft=parsed as Partial<Draft>}catch{/* Ignore invalid local draft. */}
  content.value=typeof draft.content==='string'?draft.content:''
  source.value=typeof draft.source==='string'?draft.source:''
  category.value=typeof draft.category==='string'?draft.category:'日常事项'
  title.value=typeof draft.title==='string'?draft.title:''
  body.value=typeof draft.body==='string'?draft.body:''
  status.value=typeof draft.status==='string'?draft.status:'occurred'
  notes.value=typeof draft.notes==='string'?draft.notes:''
  kind.value=typeof draft.kind==='string'?draft.kind:''
  amount.value=typeof draft.amount==='string'?draft.amount:''
  financeKind.value=['expense','income','transfer','refund'].includes(draft.financeKind||'')?draft.financeKind!:'expense'
  financeCategory.value=typeof draft.financeCategory==='string'?draft.financeCategory:''
  financeNote.value=typeof draft.financeNote==='string'?draft.financeNote:''
  financeAccountId.value=typeof draft.financeAccountId==='string'?draft.financeAccountId:''
  projectChoice.value=typeof draft.projectId==='string'?draft.projectId:(props.projectId||'')
  collectionChoice.value=typeof draft.collectionId==='string'?draft.collectionId:(props.collectionId||'')
  createdId.value=typeof draft.createdId==='string'?draft.createdId:''
  activityKind.value=draft.activityKind==='game'?'game':'software'
  activityName.value=typeof draft.activityName==='string'?draft.activityName:''
  activityMinutes.value=typeof draft.activityMinutes==='string'?draft.activityMinutes:''
  activityNote.value=typeof draft.activityNote==='string'?draft.activityNote:''
  captureQueueId.value=typeof draft.captureQueueId==='string'?draft.captureQueueId:''
  captureSavedId.value=typeof draft.captureSavedId==='string'?draft.captureSavedId:''
  captureSavedRevision.value=typeof draft.captureSavedRevision==='number'?draft.captureSavedRevision:null
  sourceCaptureId.value=typeof draft.sourceCaptureId==='string'?draft.sourceCaptureId:''
  expectedSourceRevision.value=typeof draft.expectedSourceRevision==='number'?draft.expectedSourceRevision:null
  eventCollectionMode.value=draft.eventCollectionMode==='new'||draft.eventCollectionMode==='existing'?draft.eventCollectionMode:(props.collectionId?'existing':'none')
  eventCollectionTitle.value=typeof draft.eventCollectionTitle==='string'?draft.eventCollectionTitle:''
  eventCollectionKind.value=typeof draft.eventCollectionKind==='string'?draft.eventCollectionKind:''
  eventCollectionNotes.value=typeof draft.eventCollectionNotes==='string'?draft.eventCollectionNotes:''
  eventFinanceEnabled.value=draft.eventFinanceEnabled===true
  eventFinanceDate.value=typeof draft.eventFinanceDate==='string'?draft.eventFinanceDate:selectedDate.value
  eventFinanceTitle.value=typeof draft.eventFinanceTitle==='string'?draft.eventFinanceTitle:''
  eventFinanceKind.value=['expense','income','transfer','refund'].includes(draft.eventFinanceKind||'')?draft.eventFinanceKind!:'expense'
  eventFinanceAmount.value=typeof draft.eventFinanceAmount==='string'?draft.eventFinanceAmount:''
  eventFinanceCategory.value=typeof draft.eventFinanceCategory==='string'?draft.eventFinanceCategory:''
  eventFinanceNote.value=typeof draft.eventFinanceNote==='string'?draft.eventFinanceNote:''
  eventFinanceAccountId.value=typeof draft.eventFinanceAccountId==='string'?draft.eventFinanceAccountId:''
  eventOperationKey.value=typeof draft.eventOperationKey==='string'?draft.eventOperationKey:''
  eventFrozenPayload.value=draft.eventFrozenPayload&&typeof draft.eventFrozenPayload==='object'?draft.eventFrozenPayload:null
  eventReceipt.value=draft.eventReceipt?.item?.id?draft.eventReceipt:null
  pendingImages.value=pendingByKey.get(key())||[]
  savedImageCount.value=0
  if(createdId.value)void loadSavedImageCount(createdId.value)
  if(eventReceipt.value?.collection?.id)void loadSavedImageCount(eventReceipt.value.collection.id)
  error.value='';notice.value=''
  restoring=false
}
watch([content,source,category,title,body,status,notes,kind,amount,financeKind,financeCategory,financeNote,financeAccountId,projectChoice,collectionChoice,createdId,activityKind,activityName,activityMinutes,activityNote,captureQueueId,captureSavedId,captureSavedRevision,sourceCaptureId,expectedSourceRevision,eventCollectionMode,eventCollectionTitle,eventCollectionKind,eventCollectionNotes,eventFinanceEnabled,eventFinanceDate,eventFinanceTitle,eventFinanceKind,eventFinanceAmount,eventFinanceCategory,eventFinanceNote,eventFinanceAccountId,eventOperationKey,eventFrozenPayload,eventReceipt],persist,{flush:'sync'})
function selectMode(next:Mode){
  if(busy.value||next===mode.value)return
  persist();mode.value=next;selectedDate.value=dates[next];restore();persist()
  void nextTick(()=>mainInput.value?.focus())
}
function selectDate(event:Event){
  if(busy.value)return
  const value=(event.target as HTMLInputElement).value
  if(value===selectedDate.value)return
  persist();selectedDate.value=value;dates[mode.value]=value;restore();persist()
  notice.value='已切换到该日期的草稿；原日期内容仍保留。'
}
watch(()=>props.date,value=>{if(value&&!busy.value&&value!==selectedDate.value){persist();selectedDate.value=value;dates[mode.value]=value;restore();persist()}})
function validDate(date:string){
  if(!/^\d{4}-\d{2}-\d{2}$/.test(date))return false
  const [year,month,day]=date.split('-').map(Number)
  const parsed=new Date(Date.UTC(year,month-1,day))
  return parsed.getUTCFullYear()===year&&parsed.getUTCMonth()===month-1&&parsed.getUTCDate()===day
}
const activeCategories=computed(()=>categories.value.filter(c=>!c.archived_at))
const contextProjectTitle=computed(()=>props.projects.find(project=>project.id===props.projectId)?.title||'当前项目')
const contextCollectionTitle=computed(()=>props.collectionTitle||collectionOptions.value.find(item=>item.id===props.collectionId)?.title||'当前物品或足迹')
const visibleCollections=computed(()=>{
  if(!collectionChoice.value||collectionOptions.value.some(item=>item.id===collectionChoice.value))return collectionOptions.value
  const title=collectionChoice.value===props.collectionId?contextCollectionTitle.value:'已选物品或足迹（'+collectionChoice.value.slice(0,8)+'…）'
  return [{id:collectionChoice.value,title},...collectionOptions.value]
})
const amountValid=computed(()=>amount.value.trim()===''||/^(?:0|[1-9]\d{0,11})(?:\.\d{1,2})?$/.test(amount.value.trim()))
const financeAmountValid=computed(()=>/^(?:0|[1-9]\d{0,11})(?:\.\d{1,2})?$/.test(amount.value.trim())&&Number(amount.value)>0)
const eventFinanceAmountValid=computed(()=>/^(?:0|[1-9]\d{0,11})(?:\.\d{1,2})?$/.test(eventFinanceAmount.value.trim())&&Number(eventFinanceAmount.value)>0)
const composedEventValid=computed(()=>{
  if(eventReceipt.value||eventFrozenPayload.value)return true
  if(eventCollectionMode.value==='existing'&&!collectionChoice.value)return false
  if(eventCollectionMode.value==='new'&&(!eventCollectionTitle.value.trim()||eventCollectionTitle.value.trim().length>200||!activeCategories.value.some(c=>c.code===eventCollectionKind.value)||eventCollectionNotes.value.length>10000))return false
  if(eventFinanceEnabled.value&&(!validDate(eventFinanceDate.value)||!eventFinanceTitle.value.trim()||eventFinanceTitle.value.trim().length>200||!eventFinanceAmountValid.value||eventFinanceCategory.value.length>80||eventFinanceNote.value.length>4000))return false
  return true
})
const activityDurationSeconds=computed(()=>{
  const minutes=activityMinutes.value.trim()
  if(!minutes)return null
  if(!/^(?:0|[1-9]\d*)(?:\.\d+)?$/.test(minutes))return NaN
  return Math.round(Number(minutes)*60)
})
const activityMinutesValid=computed(()=>activityDurationSeconds.value===null||Number.isFinite(activityDurationSeconds.value)&&activityDurationSeconds.value>=1&&activityDurationSeconds.value<=86400)
const canSave=computed(()=>{
  const dateOk=(mode.value==='task'||mode.value==='collection')?(!selectedDate.value||validDate(selectedDate.value)):validDate(selectedDate.value)
  if(!dateOk)return false
  if(mode.value==='capture')return !!content.value.trim()&&content.value.length<=20000
  if(mode.value==='event')return !!title.value.trim()&&title.value.length<=200&&!!category.value.trim()&&category.value.length<=80&&body.value.length<=20000&&(!!sourceCaptureId.value||composedEventValid.value)
  if(mode.value==='task')return !!title.value.trim()&&title.value.length<=200&&notes.value.length<=10000
  if(mode.value==='activity')return (activityKind.value==='software'||activityKind.value==='game')&&!!activityName.value.trim()&&activityName.value.trim().length<=200&&activityNote.value.length<=4000&&activityMinutesValid.value
  if(mode.value==='finance')return !!title.value.trim()&&title.value.trim().length<=200&&financeAmountValid.value&&financeCategory.value.length<=80&&financeNote.value.length<=4000
  return !!createdId.value||!!title.value.trim()&&title.value.length<=200&&notes.value.length<=10000&&!!kind.value&&activeCategories.value.some(c=>c.code===kind.value)&&amountValid.value
})
async function loadCategories(){
  try{categories.value=(await request<{items:Category[]}>('/collection-categories')).items.sort((a,b)=>a.sort_order-b.sort_order);categoryError.value=''}
  catch(e){categoryError.value='藏品类别无法载入：'+(e as Error).message}
}
async function loadCollections(){
  try{
    collectionOptions.value=(await request<{items:CollectionOption[]}>('/collections')).items
    collectionError.value=''
    const selected=collectionChoice.value
    if(selected&&!collectionOptions.value.some(item=>item.id===selected)){
      try{
        const result=await request<{item:CollectionOption}>('/collections/'+encodeURIComponent(selected))
        if(result.item?.id===selected)collectionOptions.value=[result.item,...collectionOptions.value]
      }catch{/* Keep the inherited title visible; the server validates the link on save. */}
    }
  }catch(e){collectionError.value='物品列表暂时无法载入：'+(e as Error).message}
}
async function loadAccounts(){
  try{accountOptions.value=(await request<{items:AccountOption[]}>('/finance/accounts')).items;accountError.value=''}
  catch(e){accountError.value='账户目录暂不可读：'+(e as Error).message}
}
async function loadSavedImageCount(id:string){
  try{const result=await request<{items:{id:string}[]}>('/collections/'+encodeURIComponent(id)+'/images');if(createdId.value===id||eventReceipt.value?.collection?.id===id)savedImageCount.value=result.items.length}
  catch{/* Upload endpoint still enforces the limit. */}
}
async function importText(event:Event){
  const target=event.target as HTMLInputElement,file=target.files?.[0];if(!file)return
  target.value=''
  if(!/\.(md|txt)$/i.test(file.name)){error.value='请选择 MD 或 TXT 文件。';return}
  if(file.size>100_000){error.value='文件太大，请粘贴需要的正文（最多 20,000 字）。';return}
  const importKey=key()
  try{
    const text=await file.text()
    if(!mounted||finished||busy.value||captureQueueId.value||mode.value!=='capture'||key()!==importKey)return
    if(content.value.length+text.length>20000){error.value='导入后超过 20,000 字，请缩短正文。';return}
    content.value+=(content.value?'\n\n':'')+text
    source.value ||= file.name
    more.value=true
    notice.value='已将文件文字放入输入框；保存时作为随手记正文。'
  }catch(e){if(mounted&&!finished&&mode.value==='capture'&&key()===importKey)error.value='文件读取失败：'+(e as Error).message}
}
function addImages(files:File[]){
  if(busy.value)return
  const accepted:File[]=[]
  for(const file of files){
    if(!['image/jpeg','image/png','image/webp','image/gif'].includes(file.type)||file.size<1||file.size>12*1024*1024){error.value='只接受 1 字节至 12 MiB 的 JPEG、PNG、WebP、GIF 图片。';continue}
    if(savedImageCount.value+pendingImages.value.length+accepted.length>=12){error.value='每个条目最多 12 张图片。';break}
    accepted.push(file)
  }
  if(accepted.length){pendingImages.value=[...pendingImages.value,...accepted];pendingByKey.set(key(),pendingImages.value)}
}
function previewUrl(file:File){let url=previewUrls.get(file);if(!url){url=URL.createObjectURL(file);previewUrls.set(file,url)}return url}
function releasePreview(file:File){const url=previewUrls.get(file);if(url){URL.revokeObjectURL(url);previewUrls.delete(file)}}
function chooseImages(event:Event){const input=event.target as HTMLInputElement;addImages(Array.from(input.files||[]));input.value=''}
function dropImages(event:DragEvent){event.preventDefault();dragging.value=false;addImages(Array.from(event.dataTransfer?.files||[]))}
function removeImage(index:number){if(busy.value)return;const file=pendingImages.value[index];if(file)releasePreview(file);pendingImages.value=pendingImages.value.filter((_,i)=>i!==index);pendingByKey.set(key(),pendingImages.value)}
async function uploadImages(id:string):Promise<boolean>{
  if(!pendingImages.value.length)return true
  const failed:File[]=[],errors:string[]=[]
  for(const file of pendingImages.value){
    const form=new FormData();form.append('file',file)
    let uploadKey=uploadKeys.get(file);if(!uploadKey){uploadKey=crypto.randomUUID();uploadKeys.set(file,uploadKey)}
    try{
      const response=await fetch('/api/v1/collections/'+encodeURIComponent(id)+'/images',{method:'POST',headers:{'Idempotency-Key':uploadKey},body:form,signal:AbortSignal.timeout(30000)})
      let message='上传失败（'+response.status+'）'
      if(!response.ok){try{message=(await response.json()).message||message}catch{/* Status remains usable. */}throw new Error(message)}
      releasePreview(file)
    }catch(e){failed.push(file);errors.push(file.name+'：'+(e as Error).message)}
  }
  pendingImages.value=failed;pendingByKey.set(key(),failed)
  await loadSavedImageCount(id)
  if(errors.length){error.value='记录已保存，'+errors.length+' 张照片未上传：'+errors.join('；')+'。可重试上传，也可先完成，稍后在物品详情补充。';return false}
  return true
}
function finish(id:string){
  const savedMode=mode.value,savedDate=selectedDate.value
  finished=true
  try{localStorage.removeItem(key())}catch{/* Remote save has succeeded. */}
  if(savedMode==='event'&&sourceCaptureId.value){
    try{
      const captureKey=storageKey(savedDate,'capture')
      const draft=JSON.parse(localStorage.getItem(captureKey)||'null') as Partial<Draft>|null
      if(draft?.captureSavedId===sourceCaptureId.value)localStorage.removeItem(captureKey)
    }catch{/* The event was saved. */}
  }
  for(const file of pendingImages.value)releasePreview(file)
  pendingByKey.delete(key());pendingImages.value=[]
  emit('saved',{kind:savedMode,id,date:savedDate});emit('close')
}
function finishCapture(queueId:string,savedId?:string,receiptSaved=false){
  const date=selectedDate.value
  finished=true
  try{localStorage.removeItem(key())}catch{/* The capture is safely queued. */}
  if(savedId)emit('saved',{kind:'capture',id:savedId,date})
  else emit('queued',{date,id:queueId,saved:receiptSaved})
  emit('close')
}
async function queueCurrentCapture(){
  if(captureQueueId.value)return captureQueueId.value
  const pending=await enqueueCapture({content:content.value,occurred_on:selectedDate.value,date_basis:'user_supplied',source_label:source.value.trim()||undefined})
  captureQueueId.value=pending.id
  persist()
  return pending.id
}
async function syncCurrentCapture(queueId:string){
  if(captureSavedId.value&&captureSavedRevision.value!==null)return {id:captureSavedId.value,revision:captureSavedRevision.value}
  const earlierReceipt=await getCaptureReceipt(queueId)
  if(earlierReceipt){captureSavedId.value=earlierReceipt.id;captureSavedRevision.value=earlierReceipt.revision;persist();return {id:earlierReceipt.id,revision:earlierReceipt.revision}}
  const result=await syncCaptureQueue()
  const saved=result.saved.find(entry=>entry.queueId===queueId)
  const item=saved?.item||await getCaptureReceipt(queueId)
  if(!item)return null
  captureSavedId.value=item.id
  captureSavedRevision.value=item.revision
  persist()
  return {id:item.id,revision:item.revision}
}
async function existingEventForSource(sourceId:string){
  const result=await request<{items:{id:string;event_date:string;source_capture_id:string|null}[]}>('/daily-events?source_capture_id='+encodeURIComponent(sourceId))
  return result.items.find(item=>item.source_capture_id===sourceId&&item.id&&validDate(item.event_date))
}
function openExistingEvent(item:{id:string;event_date:string}){
  persist()
  emit('existingEvent',{id:item.id,date:item.event_date})
  emit('close')
}
async function organizeAsEvent(){
  if(busy.value||mode.value!=='capture'||!canSave.value)return
  busy.value=true;error.value='';notice.value=''
  const captureDate=selectedDate.value
  try{
    const eventKey=storageKey(captureDate,'event')
    const existing=localStorage.getItem(eventKey)
    if(existing){
      const draft=JSON.parse(existing) as Partial<Draft>
      if(draft.sourceCaptureId&&draft.sourceCaptureId===captureSavedId.value&&captureSavedId.value){dates.event=captureDate;mode.value='event';restore();notice.value='已打开此前整理的事件草稿。';return}
      if((draft.title||'').trim()||(draft.body||'').trim())throw new Error('这一天已有事件草稿。请先保存或清理该草稿，再整理当前随手记，避免覆盖。')
    }
    const queueId=await queueCurrentCapture()
    const saved=await syncCurrentCapture(queueId)
    if(!saved){notice.value='随手记已保存在本机待同步队列。请连接本机服务后再点“整理成事件”；原文仍在草稿中。';return}
    const existingEvent=await existingEventForSource(saved.id)
    if(existingEvent){openExistingEvent(existingEvent);return}
    // The source is immutable once queued. Keep its complete text in both places.
    const fullText=content.value
    const eventTitle=fullText.split(/\r?\n/).find(line=>line.trim())?.trim().slice(0,200)||''
    persist()
    dates.event=captureDate;mode.value='event';selectedDate.value=captureDate;restore()
    title.value=eventTitle;body.value=fullText;status.value='unknown';sourceCaptureId.value=saved.id;expectedSourceRevision.value=saved.revision
    eventCollectionMode.value='none';eventFinanceEnabled.value=false;eventFrozenPayload.value=null;eventOperationKey.value='';eventReceipt.value=null
    persist()
    notice.value='原随手记已保存到数据库并关联为来源；可以修改事件正文，原文仍会保留。'
    void nextTick(()=>mainInput.value?.focus())
  }catch(e){error.value='暂时无法整理：'+(e as Error).message+(captureQueueId.value&&!captureSavedId.value?'。随手记已保存在本机待同步；连接本机服务后重试。':'。随手记原文已保留。')}
  finally{busy.value=false}
}
function openJournal(){if(busy.value)return;persist();emit('journal',selectedDate.value)}
function composedPayload():ComposedPayload{
  const payload:ComposedPayload={event:{event_date:selectedDate.value,category:category.value.trim(),title:title.value.trim(),body:body.value,status:status.value,project_id:projectChoice.value||null}}
  if(eventCollectionMode.value==='existing')payload.collection_id=collectionChoice.value
  if(eventCollectionMode.value==='new')payload.collection={title:eventCollectionTitle.value.trim(),kind:eventCollectionKind.value,notes:eventCollectionNotes.value,occurred_on:selectedDate.value}
  if(eventFinanceEnabled.value)payload.finance={event_date:eventFinanceDate.value,title:eventFinanceTitle.value.trim(),kind:eventFinanceKind.value,amount:Number(eventFinanceAmount.value.trim()),category:eventFinanceCategory.value.trim()||null,note:eventFinanceNote.value.trim()||null,account_id:eventFinanceAccountId.value||null}
  return payload
}
async function saveComposedEvent(){
  if(eventReceipt.value)return
  if(!eventFrozenPayload.value){
    eventFrozenPayload.value=composedPayload()
    eventOperationKey.value=crypto.randomUUID()
    persist()
  }
  try{
    const result=await mutate('/composed-records','POST',eventFrozenPayload.value,undefined,eventOperationKey.value) as unknown as ComposedReceipt
    eventReceipt.value=result
    eventFrozenPayload.value=null
    persist()
    emit('changed')
    notice.value=result.collection?'这件事已保存。可继续给关联物品添加照片，然后完成。':'这件事已保存，可完成并返回当日。'
    archiveComposedReceipt(result)
    void nextTick(()=>dialog.value?.querySelector<HTMLElement>('.composer-receipt')?.focus())
    if(result.collection?.id)void loadSavedImageCount(result.collection.id)
  }catch(e){
    if(e instanceof ApiError&&e.status>=400&&e.status<500&&e.status!==429){eventFrozenPayload.value=null;eventOperationKey.value='';persist()}
    throw e
  }
}
function archiveComposedReceipt(receipt:ComposedReceipt){
  try{localStorage.setItem('djlife:composed-receipt:'+receipt.item.id,JSON.stringify(receipt))}
  catch{notice.value='记录已保存，但浏览器未能另存回执；关闭后可在当日详情查看。'}
}
function startAnotherEvent(){
  if(busy.value||!eventReceipt.value||pendingImages.value.length)return
  for(const file of pendingImages.value)releasePreview(file)
  pendingImages.value=[];pendingByKey.delete(key())
  title.value='';body.value='';status.value='occurred';category.value='日常事项';eventCollectionMode.value='none';collectionChoice.value=props.collectionId||'';eventCollectionTitle.value='';eventCollectionKind.value='';eventCollectionNotes.value='';eventFinanceEnabled.value=false;eventFinanceDate.value=selectedDate.value;eventFinanceTitle.value='';eventFinanceKind.value='expense';eventFinanceAmount.value='';eventFinanceCategory.value='';eventFinanceNote.value='';eventFinanceAccountId.value='';eventOperationKey.value='';eventFrozenPayload.value=null;eventReceipt.value=null;sourceCaptureId.value='';expectedSourceRevision.value=null
  savedImageCount.value=0;error.value='';notice.value='';persist()
  void nextTick(()=>mainInput.value?.focus())
}
function finishComposedEvent(){
  if(busy.value||!eventReceipt.value)return
  const id=eventReceipt.value.item.id,date=eventReceipt.value.item.event_date
  for(const file of pendingImages.value)releasePreview(file)
  pendingImages.value=[];pendingByKey.delete(key())
  archiveComposedReceipt(eventReceipt.value)
  finished=true
  try{localStorage.removeItem(key())}catch{/* The saved receipt remains visible while this dialog is open. */}
  emit('saved',{kind:'event',id,date,composed:true});emit('close')
}
async function save(){
  if(busy.value)return
  if(!canSave.value){
    if(mode.value==='event'){
      error.value='请检查日期、标题，以及已启用的物品或财务必填项。'
      void nextTick(()=>{
        const fields=Array.from(dialog.value?.querySelectorAll<HTMLInputElement|HTMLSelectElement|HTMLTextAreaElement>('input,select,textarea')||[])
        const invalid=fields.find(field=>!field.disabled&&!field.checkValidity())
        if(invalid){invalid.focus();invalid.reportValidity()}
        else if(eventFinanceEnabled.value&&!eventFinanceAmountValid.value)dialog.value?.querySelector<HTMLInputElement>('[name="composed-finance-amount"]')?.focus()
        else errorMessage.value?.focus()
      })
    }
    return
  }
  busy.value=true;error.value='';notice.value=''
  try{
    if(mode.value==='capture'){
      const queueId=await queueCurrentCapture()
      let savedId:string|undefined
      let receiptSaved=false
      try{
        const result=await syncCaptureQueue()
        savedId=result.saved.find(entry=>entry.queueId===queueId)?.item.id
        if(!savedId)receiptSaved=!!await getCaptureReceipt(queueId)
      }catch{/* The local queue remains available for retry. */}
      finishCapture(queueId,savedId,receiptSaved)
    }
    else if(mode.value==='event'){
      if(sourceCaptureId.value){
        const existing=await existingEventForSource(sourceCaptureId.value);if(existing){openExistingEvent(existing);return}
        const result=await mutate('/daily-events','POST',{event_date:selectedDate.value,category:category.value.trim(),title:title.value.trim(),body:body.value,status:status.value,project_id:projectChoice.value||null,collection_id:collectionChoice.value||null,source_capture_id:sourceCaptureId.value,...(expectedSourceRevision.value!==null?{expected_source_revision:expectedSourceRevision.value}:{})})
        finish(result.item.id)
      }else if(eventReceipt.value){
        if(eventReceipt.value.collection?.id){
          if(await uploadImages(eventReceipt.value.collection.id))notice.value='照片已上传，可完成并返回当日。'
          else void nextTick(()=>errorMessage.value?.focus())
        }
      }else await saveComposedEvent()
    }
    else if(mode.value==='task'){const result=await mutate('/tasks','POST',{title:title.value.trim(),notes:notes.value,status:'todo',planned_date:selectedDate.value||null,project_id:projectChoice.value||null});finish(result.item.id)}
    else if(mode.value==='activity'){
      const result=await mutate('/manual-activities','POST',{date:selectedDate.value,kind:activityKind.value,name:activityName.value.trim(),duration_seconds:activityDurationSeconds.value,note:activityNote.value.trim()||null,start_local:null,end_local:null,steam_account_id:null,steam_app_id:null})
      finish((result as unknown as {id:string}).id)
    }
    else if(mode.value==='finance'){
      const result=await mutate('/finance/manual-records','POST',{event_date:selectedDate.value,title:title.value.trim(),kind:financeKind.value,amount:Number(amount.value.trim()),category:financeCategory.value.trim()||null,note:financeNote.value.trim()||null,account_id:financeAccountId.value||null,collection_id:collectionChoice.value||null})
      finish(result.item.id)
    }
    else{
      let id=createdId.value
      if(!id){
        if(!activeCategories.value.some(c=>c.code===kind.value))throw new Error('类别已归档，请选一个有效类别。')
        const result=await mutate('/collections','POST',{title:title.value.trim(),kind:kind.value,notes:notes.value,occurred_on:selectedDate.value||null,amount:amount.value.trim()?Number(amount.value):null,project_id:projectChoice.value||null,source_document_id:null,parent_id:null})
        id=result.item.id;createdId.value=id;persist()
      }
      if(await uploadImages(id))finish(id)
    }
  }catch(e){error.value=(createdId.value?'条目已创建，':eventReceipt.value?'记录已保存，照片处理失败：':'保存失败，输入内容已保留：')+(e as Error).message;void nextTick(()=>errorMessage.value?.focus())}
  finally{busy.value=false}
}
function finishWithoutImages(){if(busy.value||!createdId.value)return;finish(createdId.value)}
function onKeydown(event:KeyboardEvent){
  if(event.key==='Escape'&&!busy.value){event.preventDefault();emit('close')}
  if((event.ctrlKey||event.metaKey)&&event.key==='Enter'){event.preventDefault();if(!busy.value)void save()}
  if(event.key!=='Tab'||!dialog.value)return
  const focusable=Array.from(dialog.value.querySelectorAll<HTMLElement>('button:not([disabled]),input:not([disabled]),textarea:not([disabled]),select:not([disabled]),summary'))
  const first=focusable[0],last=focusable.at(-1)
  if(event.shiftKey&&document.activeElement===first){event.preventDefault();last?.focus()}
  else if(!event.shiftKey&&document.activeElement===last){event.preventDefault();first?.focus()}
}
onMounted(()=>{mounted=true;restore();void loadCategories();void loadCollections();void loadAccounts();document.addEventListener('keydown',onKeydown);void nextTick(()=>mainInput.value?.focus())})
onUnmounted(()=>{mounted=false;document.removeEventListener('keydown',onKeydown);for(const url of previewUrls.values())URL.revokeObjectURL(url);previewUrls.clear()})
</script>

<template>
  <div class="composer-backdrop" @mousedown.self="!busy&&emit('close')">
    <section ref="dialog" class="composer-dialog" role="dialog" aria-modal="true" aria-labelledby="composer-heading">
      <header class="composer-head">
        <div class="composer-title-wrap">
          <span class="composer-badge" aria-hidden="true"><Icon name="plus" :size="16"/></span>
          <h2 id="composer-heading">记录</h2>
        </div>
        <button type="button" class="composer-close" aria-label="关闭记录窗口" :disabled="busy" @click="emit('close')"><Icon name="close" :size="17"/></button>
      </header>
      <div class="composer-modes-wrap">
        <nav class="composer-modes" aria-label="记录类型">
          <button v-for="choice in modes" :key="choice.id" type="button" :class="{selected:mode===choice.id}" :aria-pressed="mode===choice.id" :disabled="busy" @click="selectMode(choice.id)">
            <Icon :name="choice.icon" :size="14"/>
            <span>{{choice.label}}</span>
          </button>
        </nav>
      </div>
      <div class="composer-body">
        <fieldset class="composer-edit-fields" :disabled="busy">
          <div v-if="mode==='capture'" class="composer-fields">
            <p v-if="projectId||collectionId" class="composer-notice">当前上下文：<span v-if="projectId">项目「{{contextProjectTitle}}」</span><span v-if="projectId&&collectionId"> · </span><span v-if="collectionId">物品或足迹「{{contextCollectionTitle}}」</span>。随手记只保存原文和日期；整理成事件后可选择这些关联，任务可关联项目。</p>
            <label for="composer-content">刚刚发生了什么 / 想到了什么？</label>
            <textarea id="composer-content" ref="mainInput" v-model="content" rows="7" maxlength="20000" :readonly="!!captureQueueId" placeholder="直接写下来…" />
            <p v-if="captureQueueId" class="composer-notice" role="status">{{captureSavedId?'这条随手记已保存到数据库。':'这条随手记已保存在本机待同步；连接本机服务后可继续整理。'}}排队后原文已固定，原稿仍可在这里查看。</p>
            <details class="composer-more" :open="more" @toggle="more=($event.target as HTMLDetailsElement).open">
              <summary><Icon name="chevron" :size="14"/><span>更多选项</span><span class="composer-more-date">{{selectedDate}}</span></summary>
              <div class="composer-more-body">
                <div class="composer-row">
                  <label>发生日期<input :value="selectedDate" type="date" required :disabled="busy||!!captureQueueId" @change="selectDate" /></label>
                  <label>资料名称（可选）<input v-model="source" maxlength="255" :readonly="!!captureQueueId" placeholder="例如：邮件、手写笔记" /></label>
                </div>
                <label class="composer-file">导入 MD/TXT 正文<input type="file" accept=".md,.txt,text/plain,text/markdown" :disabled="busy||!!captureQueueId" @change="importText" /></label>
                <p class="composer-hint">文件文字会进入正文；图片与其他附件稍后支持。</p>
              </div>
            </details>
          </div>
          <div v-else class="composer-fields">
            <label v-if="mode!=='event'||!eventReceipt">{{mode==='task'?'计划日期（可留空）':mode==='collection'?'发生 / 入藏日期（可留空）':'发生日期'}}<input :value="selectedDate" :name="mode==='event'?'event-date':undefined" :autocomplete="mode==='event'?'off':undefined" type="date" :required="mode==='event'||mode==='activity'||mode==='finance'" :disabled="busy||!!createdId&&mode==='collection'||mode==='event'&&!!eventFrozenPayload" @change="selectDate" /></label>
            <template v-if="mode==='event'">
              <div v-if="eventReceipt&&!sourceCaptureId" class="composer-receipt" role="status" aria-live="polite" tabindex="-1">
                <h3>这件事已保存</h3>
                <dl><div><dt>已保存活动</dt><dd>{{title}} · {{eventReceipt.item.event_date}}</dd></div><div v-if="eventReceipt.collection"><dt>已关联物品</dt><dd>{{eventReceipt.collection.title}}</dd></div><div v-if="eventReceipt.finance"><dt>已记录收支</dt><dd>{{eventReceipt.finance.title}} · {{eventReceipt.finance.event_date}} · {{eventReceipt.finance.kind==='expense'?'支出':eventReceipt.finance.kind==='income'?'收入':eventReceipt.finance.kind==='refund'?'退款':'转账'}} ¥{{currencyFormatter.format(Number(eventReceipt.finance.amount))}}</dd></div></dl>
                <p v-if="eventReceipt.collection">事件、物品{{eventReceipt.finance?'和财务记录':''}}已保存。照片单独上传，失败时可在这里重试。</p>
                <p v-else>已保存事件{{eventReceipt.finance?'和财务记录':''}}。</p>
                <p v-if="pendingImages.length">请先上传照片；若暂时不上传，点“暂不上传，返回当日”完成这件事，再新记一件。</p>
              </div>
              <template v-else>
                <p v-if="sourceCaptureId" class="composer-notice" role="status">已关联数据库中的原随手记。这里可改写事件正文；原随手记全文会保留。本次仅保存事件与原有物品关联；独立财务记录请用“记一笔”。</p>
                <p v-if="eventFrozenPayload&&!sourceCaptureId" class="composer-notice" role="status">上次保存结果尚未确认。内容已固定；重试会提交同一请求，不会新增第二件事。</p>
                <div class="composer-row">
                  <label>类别<input v-model="category" name="event-category" autocomplete="off" maxlength="80" required :readonly="!!eventFrozenPayload" placeholder="例如：邮件往来、考核行程" /></label>
                  <label>状态<select v-model="status" name="event-status" autocomplete="off" :disabled="!!eventFrozenPayload"><option value="occurred">已发生</option><option value="planned">计划中</option><option value="changed">有变化</option><option value="cancelled">已取消</option><option value="unknown">待确认</option></select></label>
                </div>
                <label>这件事的标题<input ref="mainInput" v-model="title" name="event-title" autocomplete="off" maxlength="200" required :readonly="!!eventFrozenPayload" placeholder="一句话说明发生了什么" /></label>
                <label>具体内容（可选）<textarea v-model="body" name="event-body" autocomplete="off" rows="5" maxlength="20000" :readonly="!!eventFrozenPayload" placeholder="写下细节、结果或下一步…" /></label>
                <template v-if="sourceCaptureId">
                  <label>关联物品或足迹（可选）<select v-model="collectionChoice"><option value="">无关联</option><option v-for="item in visibleCollections" :key="item.id" :value="item.id">{{item.title}}</option></select></label>
                  <p v-if="collectionError" class="composer-error" role="status">{{collectionError}}；仍可保存不关联物品的事件。</p>
                </template>
                <template v-else>
                  <label>关联物品或足迹（可选）<select v-model="eventCollectionMode" name="event-collection-mode" autocomplete="off" :disabled="!!eventFrozenPayload"><option value="none">不关联物品</option><option value="existing">选择已有物品</option><option value="new">新建物品或足迹</option></select></label>
                  <template v-if="eventCollectionMode==='existing'"><label>已有物品或足迹<select v-model="collectionChoice" name="event-collection-id" autocomplete="off" required :disabled="!!eventFrozenPayload"><option value="">请选择</option><option v-for="item in visibleCollections" :key="item.id" :value="item.id">{{item.title}}</option></select></label><p v-if="collectionError" class="composer-error" role="status">{{collectionError}}</p></template>
                  <div v-if="eventCollectionMode==='new'" class="composer-associated">
                    <div class="composer-row">
                      <label>物品名称<input v-model="eventCollectionTitle" name="event-collection-title" autocomplete="off" maxlength="200" required :readonly="!!eventFrozenPayload" placeholder="例如：新相机" /></label>
                      <label>物品类别<select v-model="eventCollectionKind" name="event-collection-kind" autocomplete="off" required :disabled="!!eventFrozenPayload"><option value="">请选择类别</option><option v-for="item in activeCategories" :key="item.code" :value="item.code">{{item.label}}</option></select></label>
                    </div>
                    <p v-if="categoryError" class="composer-error" role="alert">{{categoryError}}</p>
                    <label>物品说明（可选）<textarea v-model="eventCollectionNotes" name="event-collection-notes" autocomplete="off" rows="2" maxlength="10000" :readonly="!!eventFrozenPayload" /></label>
                    <p class="composer-hint">物品登记金额留空；如需记录支出，请填写下方财务记录。</p>
                  </div>
                  <label class="composer-check"><input v-model="eventFinanceEnabled" name="event-finance-enabled" type="checkbox" :disabled="!!eventFrozenPayload" /><span>同时记一笔财务记录</span></label>
                  <div v-if="eventFinanceEnabled" class="composer-associated">
                    <div class="composer-row">
                      <label>财务日期<input v-model="eventFinanceDate" name="event-finance-date" autocomplete="off" type="date" required :disabled="!!eventFrozenPayload" /></label>
                      <label>类型<select v-model="eventFinanceKind" name="event-finance-kind" autocomplete="off" :disabled="!!eventFrozenPayload"><option value="expense">支出</option><option value="income">收入</option><option value="transfer">转账</option><option value="refund">退款</option></select></label>
                    </div>
                    <div class="composer-row">
                      <label>金额（元）<input v-model="eventFinanceAmount" name="composed-finance-amount" autocomplete="off" type="text" inputmode="decimal" required :readonly="!!eventFrozenPayload" placeholder="例如：35.60" /></label>
                      <label>类别（可选）<input v-model="eventFinanceCategory" name="event-finance-category" autocomplete="off" maxlength="80" :readonly="!!eventFrozenPayload" /></label>
                    </div>
                    <p v-if="eventFinanceAmount&&!eventFinanceAmountValid" class="composer-error" role="alert">金额需大于 0，最多 12 位整数和 2 位小数。</p>
                    <label>财务标题<input v-model="eventFinanceTitle" name="event-finance-title" autocomplete="off" maxlength="200" required :readonly="!!eventFrozenPayload" placeholder="例如：购买新相机" /></label>
                    <label>说明（可选）<textarea v-model="eventFinanceNote" name="event-finance-note" autocomplete="off" rows="2" maxlength="4000" :readonly="!!eventFrozenPayload" /></label>
                    <label>账户（可选）<select v-model="eventFinanceAccountId" name="event-finance-account" autocomplete="off" :disabled="!!eventFrozenPayload"><option value="">不关联账户</option><option v-for="account in accountOptions.filter(item=>item.active)" :key="account.id" :value="account.id">{{account.name}}</option></select></label>
                    <p v-if="accountError" class="composer-error" role="status">{{accountError}}；仍可不关联账户保存。</p>
                  </div>
                </template>
              </template>
              <div v-if="eventReceipt?.collection" class="composer-images" :class="{dragging}" @dragenter.prevent="dragging=true" @dragover.prevent="dragging=true" @dragleave.prevent="dragging=false" @drop="dropImages">
                <label>给关联物品添加照片（最多 12 张，每张不超过 12 MiB）<input name="event-collection-photos" type="file" multiple accept="image/jpeg,image/png,image/webp,image/gif" :disabled="busy" @change="chooseImages" /></label>
                <p class="composer-hint">可选择或拖入 JPEG、PNG、WebP、GIF；照片上传与已保存的记录分开处理。</p>
                <ul v-if="pendingImages.length"><li v-for="(file,index) in pendingImages" :key="index"><img class="composer-thumb" :src="previewUrl(file)" :alt="'待上传照片：'+file.name" width="48" height="48"/><span>{{file.name}} · 待上传</span><button type="button" class="composer-remove-img" :disabled="busy" @click="removeImage(index)">移除</button></li></ul>
              </div>
            </template>
            <template v-else-if="mode==='task'">
              <label>任务标题<input ref="mainInput" v-model="title" maxlength="200" placeholder="要做什么？" /></label>
              <label>备注（可选）<textarea v-model="notes" rows="4" maxlength="10000" placeholder="补充步骤或背景…" /></label>
              <p class="composer-hint">新任务会进入待办；完成状态可在任务详情中更新。</p>
            </template>
            <template v-else-if="mode==='activity'">
              <div class="composer-row">
                <label>类别<select v-model="activityKind"><option value="software">软件</option><option value="game">游戏</option></select></label>
                <label>时长（分钟，可选）<input v-model="activityMinutes" type="text" inputmode="decimal" placeholder="例如：90" /></label>
              </div>
              <p v-if="!activityMinutesValid" class="composer-error">时长请填写 1 秒至 24 小时内的分钟数。</p>
              <label>名称<input ref="mainInput" v-model="activityName" maxlength="200" required placeholder="例如：VS Code、Hades" /></label>
              <label>补充说明（可选）<textarea v-model="activityNote" rows="3" maxlength="4000" placeholder="例如：用于课程作业；和朋友联机" /></label>
              <p class="composer-hint">手动记录会与当天 ManicTime 应用并列显示。同名时需到日详情确认关系后，汇总才会确定是否重复计时；手动游戏记录不代表 Steam 测量。</p>
            </template>
            <template v-else-if="mode==='finance'">
              <p class="composer-hint">手填人民币（CNY）流水单独统计；若同一笔也出现在导入账单中，两处金额不会相加。转账不计消费，退款按发生日扣减净支出。</p>
              <div class="composer-row">
                <label>类型<select v-model="financeKind"><option value="expense">支出</option><option value="income">收入</option><option value="transfer">转账</option><option value="refund">退款</option></select></label>
                <label>金额（元）<input v-model="amount" type="text" inputmode="decimal" required placeholder="例如：35.60" /></label>
              </div>
              <p v-if="amount&&!financeAmountValid" class="composer-error">金额需大于 0，最多 12 位整数和 2 位小数。</p>
              <div class="composer-row">
                <label>这笔是什么<input ref="mainInput" v-model="title" maxlength="200" required placeholder="例如：午餐" /></label>
                <label>类别（可选）<input v-model="financeCategory" maxlength="80" placeholder="例如：餐饮" /></label>
              </div>
              <label>说明（可选）<textarea v-model="financeNote" rows="3" maxlength="4000" /></label>
              <div class="composer-row">
                <label>关联账户（可选）<select v-model="financeAccountId"><option value="">不关联账户</option><option v-for="account in accountOptions.filter(item=>item.active)" :key="account.id" :value="account.id">{{account.name}}</option></select></label>
                <label>关联物品或足迹（可选）<select v-model="collectionChoice"><option value="">不关联物品或足迹</option><option v-for="item in visibleCollections" :key="item.id" :value="item.id">{{item.title}}</option></select></label>
              </div>
              <p v-if="accountError" class="composer-error" role="status">{{accountError}}；仍可不关联账户保存。</p>
              <p v-if="collectionError" class="composer-error" role="status">{{collectionError}}；仍可不关联物品保存。</p>
            </template>
            <template v-else>
              <div class="composer-row">
                <label>名称<input ref="mainInput" v-model="title" maxlength="200" :disabled="!!createdId" placeholder="例如：一台相机、一段旅程" /></label>
                <label>类别<select v-model="kind" :disabled="!!createdId"><option value="">请选择类别</option><option v-for="item in activeCategories" :key="item.code" :value="item.code">{{item.label}}</option></select></label>
              </div>
              <p v-if="categoryError" class="composer-error" role="alert">{{categoryError}}</p>
              <label>说明（可选）<textarea v-model="notes" rows="4" maxlength="10000" :disabled="!!createdId" placeholder="放在哪里、为什么留下…" /></label>
              <label>登记金额（可选，人民币）<input v-model="amount" type="number" min="0" max="999999999999.99" step="0.01" :disabled="!!createdId" /></label>
              <p class="composer-hint">登记金额只描述这件藏品，不会记入账本支出。</p>
              <div class="composer-images" :class="{dragging}" @dragenter.prevent="dragging=true" @dragover.prevent="dragging=true" @dragleave.prevent="dragging=false" @drop="dropImages">
                <label>照片（最多 12 张，每张不超过 12 MiB）<input type="file" multiple accept="image/jpeg,image/png,image/webp,image/gif" :disabled="busy" @change="chooseImages" /></label>
                <p class="composer-hint">可选择或拖入 JPEG、PNG、WebP、GIF；创建条目后逐张上传。</p>
                <ul v-if="pendingImages.length"><li v-for="(file,index) in pendingImages" :key="index"><img class="composer-thumb" :src="previewUrl(file)" :alt="'待上传照片：'+file.name" width="48" height="48"/><span>{{file.name}} · 待上传</span><button type="button" class="composer-remove-img" :disabled="busy" @click="removeImage(index)">移除</button></li></ul>
              </div>
              <p v-if="createdId" class="composer-notice" role="status">条目已创建，不会重复创建。关闭窗口后的照片文件无法恢复，请重新选择照片，或到详情补充。<button type="button" class="composer-btn-secondary" :disabled="busy" @click="finishWithoutImages">不继续照片，打开条目</button></p>
            </template>
            <label v-if="mode!=='activity'&&mode!=='finance'&&!(mode==='event'&&eventReceipt)">关联项目（可选）<select v-model="projectChoice" :name="mode==='event'?'event-project':undefined" :autocomplete="mode==='event'?'off':undefined" :disabled="busy||!!createdId&&mode==='collection'||!!eventFrozenPayload&&mode==='event'"><option value="">无关联</option><option v-for="project in projects" :key="project.id" :value="project.id">{{project.title}}</option></select></label>
          </div>
        </fieldset>
        <p v-if="notice" class="composer-notice" role="status">{{notice}}</p>
        <p v-if="error" ref="errorMessage" class="composer-error" role="alert" tabindex="-1">{{error}}</p>
      </div>
      <div class="composer-foot">
        <footer class="composer-actions">
          <span class="composer-status-text">{{(mode==='collection'||mode==='event'&&!!eventReceipt)&&pendingImages.length?'待上传 '+pendingImages.length+' 张照片。':''}}</span>
          <div class="composer-action-group">
            <button v-if="mode==='capture'" type="button" class="composer-btn-secondary" :disabled="busy" @click="openJournal">写日记</button>
            <button v-if="mode==='capture'" type="button" class="composer-btn-secondary" :disabled="!canSave||busy" @click="organizeAsEvent">整理成事件</button>
            <template v-if="mode==='event'&&eventReceipt">
              <button v-if="eventReceipt.collection&&pendingImages.length" type="button" class="composer-btn-primary" :disabled="busy" @click="save">{{busy?'正在上传…':'上传照片'}}</button>
              <button type="button" :class="eventReceipt.collection&&pendingImages.length?'composer-btn-secondary':'composer-btn-primary'" :disabled="busy" @click="finishComposedEvent">{{pendingImages.length?'暂不上传，返回当日':'完成并返回当日'}}</button>
              <button type="button" class="composer-btn-secondary" :disabled="busy||!!pendingImages.length" @click="startAnotherEvent">再记一件事</button>
            </template>
            <button v-else type="button" class="composer-btn-primary" :disabled="busy||mode!=='event'&&!canSave" @click="save">{{busy?'正在保存…':mode==='event'&&eventFrozenPayload?'按原请求重试':createdId&&mode==='collection'?'重试上传并打开':'保存记录'}}</button>
          </div>
        </footer>
        <small class="composer-shortcut-hint">
          <span><kbd>Ctrl</kbd> / <kbd>⌘</kbd> + <kbd>Enter</kbd> 保存，<kbd>Esc</kbd> 关闭</span>
          <span>文字草稿暂存本机；照片文件关闭窗口或刷新后无法恢复。</span>
        </small>
      </div>
    </section>
  </div>
</template>

<style scoped>
.composer-backdrop {
  position: fixed;
  inset: 0;
  z-index: var(--z-overlay);
  display: grid;
  place-items: center;
  padding: var(--space-4);
  background: var(--overlay);
  -webkit-backdrop-filter: blur(8px);
  backdrop-filter: blur(8px);
  animation: composer-backdrop-in var(--motion-control) var(--motion-ease) both;
}
.composer-dialog {
  display: flex;
  flex-direction: column;
  width: min(640px, 100%);
  max-height: min(88dvh, 840px);
  border: 1px solid var(--line);
  border-radius: var(--radius-xl);
  background: var(--surface);
  box-shadow: var(--shadow-pop);
  color: var(--ink);
  overflow: hidden;
  overscroll-behavior: contain;
  animation: composer-dialog-in var(--motion-panel) var(--motion-ease-spring) both;
}
.composer-head {
  display: flex;
  flex: none;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  padding: var(--space-4) var(--space-5) var(--space-3);
  border-bottom: 1px solid var(--line-soft);
  background: var(--brand-paper);
}
.composer-title-wrap {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}
.composer-badge {
  display: grid;
  place-items: center;
  width: 30px;
  height: 30px;
  border-radius: var(--radius-sm);
  background: var(--accent-soft);
  color: var(--accent-ink);
}
.composer-head h2 {
  margin: 0;
  font-size: var(--text-lg);
  font-weight: 700;
  letter-spacing: -.015em;
  color: var(--ink);
}
.composer-close {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 34px;
  padding: 0;
  border: 1px solid transparent;
  border-radius: var(--radius-pill);
  background: transparent;
  color: var(--ink-3);
  cursor: pointer;
  transition: background-color var(--dur-fast) var(--ease), color var(--dur-fast) var(--ease), border-color var(--dur-fast) var(--ease), transform var(--dur-fast) var(--ease);
}
.composer-close:hover:not(:disabled) {
  border-color: var(--line);
  background: var(--surface);
  color: var(--ink);
}
.composer-close:active:not(:disabled) {
  transform: scale(.94);
}

.composer-modes-wrap {
  flex: none;
  padding: var(--space-3) var(--space-5) var(--space-2);
  border-bottom: 1px solid var(--line-soft);
  background: var(--surface);
}
.composer-modes {
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 4px;
  overflow-x: auto;
  scrollbar-width: none;
  border-radius: var(--radius-md);
  background: var(--surface-3);
}
.composer-modes::-webkit-scrollbar { display: none; }
.composer-modes button {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex: none;
  min-height: 34px;
  padding: 0 var(--space-3);
  border: 0;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--ink-3);
  font: inherit;
  font-size: var(--text-xs);
  font-weight: 550;
  white-space: nowrap;
  cursor: pointer;
  transition:
    background-color var(--motion-control) var(--motion-ease),
    color var(--motion-control) var(--motion-ease),
    box-shadow var(--motion-control) var(--motion-ease),
    transform var(--dur-fast) var(--ease);
}
.composer-modes button:hover:not(:disabled):not(.selected) {
  color: var(--ink);
  background: color-mix(in srgb, var(--surface) 55%, transparent);
}
.composer-modes button:active:not(:disabled) {
  transform: scale(.97);
}
.composer-modes button.selected {
  background: var(--surface);
  color: var(--accent-ink);
  font-weight: 650;
  box-shadow: var(--shadow-sm);
}

.composer-body {
  flex: 1 1 auto;
  min-height: 0;
  overflow-y: auto;
  overscroll-behavior: contain;
  padding: var(--space-4) var(--space-5);
  display: grid;
  gap: var(--space-3);
}
.composer-edit-fields {
  border: 0;
  padding: 0;
  margin: 0;
  min-width: 0;
}
.composer-fields {
  display: grid;
  gap: var(--space-4);
  animation: composer-mode-enter var(--motion-control) var(--motion-ease) both;
}
.composer-row {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-3);
}
.composer-fields label {
  display: grid;
  gap: 6px;
  min-width: 0;
  color: var(--ink-2);
  font-size: var(--text-sm);
  font-weight: 600;
}
.composer-fields textarea,
.composer-fields input:not([type=file]),
.composer-fields select {
  font: inherit;
  font-size: var(--text-md);
  width: 100%;
  box-sizing: border-box;
  border: 1px solid var(--line);
  border-radius: var(--radius-sm);
  padding: var(--space-2) var(--space-3);
  background: var(--surface);
  color: var(--ink);
  transition: border-color var(--dur-fast) var(--ease), box-shadow var(--dur-fast) var(--ease), background-color var(--dur-fast) var(--ease);
}
.composer-fields textarea {
  resize: vertical;
  padding: var(--space-3);
  line-height: var(--leading-read);
}
.composer-fields :is(input, select, textarea):hover:not(:disabled):not(:focus) {
  border-color: var(--line-strong);
}
.composer-fields :is(input, select, textarea):focus {
  border-color: var(--accent);
  box-shadow: var(--ring);
  outline: none;
}

.composer-more {
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-md);
  background: var(--surface-2);
  overflow: hidden;
  transition: border-color var(--motion-control) var(--motion-ease);
}
.composer-more[open] {
  border-color: var(--line);
}
.composer-more > summary {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  padding: var(--space-3) var(--space-4);
  list-style: none;
  color: var(--ink-2);
  font-size: var(--text-sm);
  font-weight: 600;
  cursor: pointer;
  user-select: none;
  transition: background-color var(--dur-fast) var(--ease), color var(--dur-fast) var(--ease);
}
.composer-more > summary::-webkit-details-marker { display: none; }
.composer-more > summary:hover {
  background: var(--surface-3);
  color: var(--ink);
}
.composer-more > summary svg {
  color: var(--ink-3);
  transition: transform var(--motion-control) var(--motion-ease);
}
.composer-more[open] > summary svg {
  transform: rotate(90deg);
  color: var(--accent-ink);
}
.composer-more-date {
  margin-left: auto;
  padding: 2px var(--space-2);
  border-radius: var(--radius-pill);
  background: var(--surface);
  border: 1px solid var(--line-soft);
  color: var(--ink-3);
  font-size: var(--text-xs);
  font-weight: 500;
  font-variant-numeric: tabular-nums;
}
.composer-more-body {
  display: grid;
  gap: var(--space-3);
  padding: var(--space-3) var(--space-4) var(--space-4);
  border-top: 1px solid var(--line-soft);
  animation: composer-reveal var(--motion-control) var(--motion-ease) both;
}

.composer-hint {
  margin: 0;
  color: var(--ink-3);
  font-size: var(--text-xs);
  line-height: var(--leading-ui);
}
.composer-notice {
  margin: 0;
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--signal-line);
  border-radius: var(--radius-md);
  background: var(--signal-soft);
  color: var(--signal-ink);
  font-size: var(--text-xs);
  line-height: var(--leading-ui);
}
.composer-error {
  margin: 0;
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--danger-line);
  border-radius: var(--radius-md);
  background: var(--danger-bg);
  color: var(--danger);
  font-size: var(--text-xs);
  line-height: var(--leading-ui);
}

.composer-associated {
  display: grid;
  gap: var(--space-3);
  padding: var(--space-4);
  border: 1px solid var(--line-soft);
  border-left: 3px solid var(--accent-line);
  border-radius: var(--radius-md);
  background: var(--surface-2);
  animation: composer-reveal var(--motion-control) var(--motion-ease) both;
}
.composer-fields .composer-check {
  display: inline-flex;
  align-items: center;
  gap: var(--space-2);
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-sm);
  background: var(--surface-2);
  cursor: pointer;
  max-width: max-content;
  transition: border-color var(--dur-fast) var(--ease), background-color var(--dur-fast) var(--ease);
}
.composer-fields .composer-check:hover {
  border-color: var(--line-strong);
  background: var(--surface-3);
}
.composer-check input {
  width: auto !important;
  accent-color: var(--accent);
}

.composer-images {
  display: grid;
  gap: var(--space-2);
  padding: var(--space-4);
  border: 1.5px dashed var(--line-strong);
  border-radius: var(--radius-md);
  background: var(--surface-2);
  transition:
    border-color var(--motion-control) var(--motion-ease),
    background-color var(--motion-control) var(--motion-ease),
    box-shadow var(--motion-control) var(--motion-ease),
    transform var(--motion-control) var(--motion-ease);
}
.composer-images:hover {
  border-color: var(--accent-line);
}
.composer-images.dragging {
  border-color: var(--accent);
  background: var(--accent-soft);
  box-shadow: var(--ring);
  transform: scale(1.005);
}
.composer-images ul {
  display: grid;
  gap: var(--space-2);
  margin: var(--space-1) 0 0;
  padding: 0;
  list-style: none;
}
.composer-images li {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  padding: var(--space-2);
  border: 1px solid var(--line-soft);
  border-radius: var(--radius-sm);
  background: var(--surface);
  font-size: var(--text-xs);
  color: var(--ink-2);
}
.composer-images li span {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.composer-thumb {
  width: 44px;
  height: 44px;
  flex: none;
  object-fit: cover;
  border-radius: var(--radius-xs);
  border: 1px solid var(--line-soft);
}
.composer-remove-img {
  min-height: 28px;
  padding: 0 var(--space-2);
  border: 1px solid var(--line);
  border-radius: var(--radius-xs);
  background: var(--surface);
  color: var(--ink-3);
  font-size: var(--text-xs);
  cursor: pointer;
}
.composer-remove-img:hover:not(:disabled) {
  border-color: var(--danger-line);
  background: var(--danger-bg);
  color: var(--danger);
}

.composer-receipt {
  border: 1px solid var(--signal-line);
  border-radius: var(--radius-md);
  padding: var(--space-4);
  background: var(--signal-soft);
  animation: composer-reveal var(--motion-control) var(--motion-ease) both;
}
.composer-receipt h3 {
  margin: 0 0 var(--space-2);
  font-size: var(--text-md);
  color: var(--signal-ink);
}
.composer-receipt p {
  margin: var(--space-2) 0 0;
  font-size: var(--text-sm);
  color: var(--ink-2);
}
.composer-receipt dl {
  margin: var(--space-3) 0;
  display: grid;
  gap: var(--space-2);
  padding: var(--space-3);
  border-radius: var(--radius-sm);
  background: var(--surface);
  border: 1px solid var(--line-soft);
}
.composer-receipt dl div {
  display: grid;
  gap: 2px;
}
.composer-receipt dt {
  font-size: var(--text-xs);
  color: var(--ink-3);
}
.composer-receipt dd {
  margin: 0;
  overflow-wrap: anywhere;
  font-size: var(--text-sm);
  font-weight: 550;
  color: var(--ink);
}

.composer-foot {
  flex: none;
  display: grid;
  gap: var(--space-2);
  padding: var(--space-3) var(--space-5) var(--space-4);
  border-top: 1px solid var(--line-soft);
  background: var(--brand-paper);
}
.composer-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-3);
}
.composer-status-text {
  color: var(--ink-3);
  font-size: var(--text-xs);
}
.composer-action-group {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
  margin-left: auto;
}
.composer-btn-primary,
.composer-btn-secondary {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-height: 38px;
  padding: 0 var(--space-4);
  border-radius: var(--radius-sm);
  font: inherit;
  font-size: var(--text-sm);
  font-weight: 600;
  cursor: pointer;
  transition:
    background-color var(--dur-fast) var(--ease),
    border-color var(--dur-fast) var(--ease),
    color var(--dur-fast) var(--ease),
    box-shadow var(--dur-fast) var(--ease),
    transform var(--dur-fast) var(--ease);
}
.composer-btn-primary {
  border: 1px solid var(--accent);
  background: var(--accent);
  color: var(--on-accent);
  box-shadow: var(--shadow-xs);
}
.composer-btn-primary:hover:not(:disabled) {
  background: var(--accent-hover);
  border-color: var(--accent-hover);
  box-shadow: var(--shadow-sm);
}
.composer-btn-primary:active:not(:disabled) {
  background: var(--accent-press);
  transform: scale(.98);
}
.composer-btn-secondary {
  border: 1px solid var(--line);
  background: var(--surface);
  color: var(--ink-2);
}
.composer-btn-secondary:hover:not(:disabled) {
  border-color: var(--line-strong);
  background: var(--surface-2);
  color: var(--ink);
}
.composer-btn-secondary:active:not(:disabled) {
  transform: scale(.98);
}
.composer-actions button:disabled,
.composer-modes button:disabled {
  opacity: .5;
  cursor: not-allowed;
}

.composer-shortcut-hint {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-2);
  color: var(--ink-3);
  font-size: var(--text-xs);
  line-height: 1.5;
}
.composer-shortcut-hint kbd {
  display: inline-block;
  padding: 1px 6px;
  border: 1px solid var(--line);
  border-bottom-width: 2px;
  border-radius: var(--radius-xs);
  background: var(--surface);
  color: var(--ink-2);
  font-family: var(--font-mono);
  font-size: var(--text-xs);
}

.composer-fields :is(input, select, textarea):focus-visible,
.composer-actions button:focus-visible,
.composer-modes button:focus-visible,
.composer-close:focus-visible,
.composer-more > summary:focus-visible {
  outline: 2px solid var(--accent);
  outline-offset: 2px;
}

@keyframes composer-backdrop-in {
  from { opacity: 0; }
  to { opacity: 1; }
}
@keyframes composer-dialog-in {
  from { opacity: 0; transform: translateY(14px) scale(.97); }
  to { opacity: 1; transform: translateY(0) scale(1); }
}
@keyframes composer-mode-enter {
  from { opacity: 0; transform: translateY(4px); }
  to { opacity: 1; transform: translateY(0); }
}
@keyframes composer-reveal {
  from { opacity: 0; transform: translateY(-4px); }
  to { opacity: 1; transform: translateY(0); }
}

@media (max-width: 560px) {
  .composer-backdrop {
    padding: var(--space-2);
    align-items: end;
  }
  .composer-dialog {
    max-height: 92dvh;
    border-radius: var(--radius-lg);
  }
  .composer-head,
  .composer-modes-wrap,
  .composer-body,
  .composer-foot {
    padding-inline: var(--space-4);
  }
  .composer-row {
    grid-template-columns: 1fr;
  }
  .composer-actions {
    flex-direction: column;
    align-items: stretch;
  }
  .composer-action-group {
    width: 100%;
    margin-left: 0;
  }
  .composer-action-group button {
    flex: 1 1 auto;
  }
}

@media (prefers-reduced-motion: reduce) {
  .composer-backdrop,
  .composer-dialog,
  .composer-fields,
  .composer-more-body,
  .composer-associated,
  .composer-receipt {
    animation: none;
  }
  .composer-close,
  .composer-modes button,
  .composer-more > summary svg,
  .composer-images,
  .composer-btn-primary,
  .composer-btn-secondary {
    transition: none;
  }
  .composer-images.dragging,
  .composer-btn-primary:active:not(:disabled),
  .composer-btn-secondary:active:not(:disabled),
  .composer-modes button:active:not(:disabled),
  .composer-close:active:not(:disabled) {
    transform: none;
  }
}
</style>
