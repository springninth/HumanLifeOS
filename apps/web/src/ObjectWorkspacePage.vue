<script setup lang="ts">
import {computed, nextTick, onUnmounted, ref, watch} from 'vue'
import {ApiError, mutate, request} from './api'
import type {Item} from './api'
import Icon from './Icon.vue'
import MarkdownReader from './MarkdownReader.vue'
import CollectionContext from './CollectionContext.vue'
import {associationOriginLabel} from './association-origin'
import AssociationCorrection from './AssociationCorrection.vue'
import SourceAssociationsPanel from './SourceAssociationsPanel.vue'
import EvidenceRelationPanel from './EvidenceRelationPanel.vue'
import EvidenceReaderPanel from './EvidenceReaderPanel.vue'
import type {EvidenceItem} from './knowledge-access'
import {editorHash,validObjectId,validRouteDate} from './route'
import {evidenceDisplay} from './evidence-display'
import type {UnderstandingSourceAssociation} from './record-understanding'

type Kind='collection'|'task'|'project'
type ObjectItem=Item&{kind?:string;kind_label?:string|null;amount?:number|null;parent_id?:string|null;source_document_id?:string|null}
type ImageItem={id:string;filename:string;content_type:string;bytes:number;created_at:string}
type ProjectEventItem={id:string;title?:string;event_date?:string|null;category?:string;status?:string}
type ProjectCollectionItem={id:string;title?:string;kind?:string;kind_label?:string|null;occurred_on?:string|null}
const props=defineProps<{kind:Kind;id:string;cursor:number}>()
const emit=defineEmits<{back:[];openObject:[kind:Kind,id:string];edit:[kind:Kind,item:Item];openEvent:[id:string];openFinance:[date:string,id:string];changed:[]}>()
const item=ref<ObjectItem|null>(null),project=ref<Item|null>(null),tasks=ref<Item[]>([]),images=ref<ImageItem[]>([])
const events=ref<ProjectEventItem[]>([]),collections=ref<ProjectCollectionItem[]>([])
const taskEvidence=ref<EvidenceItem|null>(null)
const sourceAssociations=ref<UnderstandingSourceAssociation[]>([])
const sourceAssociationsTotal=ref(0),sourceAssociationsHasMore=ref(false)
const completePopoverOpen=ref(false),completeEndDate=ref(''),projectBusy=ref(false),projectActionError=ref('')
const taskFilter=ref<'open'|'done'|'all'>('open'),newTaskTitle=ref(''),newTaskDate=ref(''),taskBusy=ref(false),taskActionError=ref('')
const today=()=>new Date().toLocaleDateString('sv-SE')
function associationSourceHref(association:UnderstandingSourceAssociation){
  const source=association.source
  if(!source.available||!validObjectId(source.id)||(source.type==='journal'&&!validRouteDate(source.date||'')))return undefined
  return editorHash(source.type,source.date||'',source.type==='capture'?source.id:undefined,location.hash)+'&understanding=1'
}
const associationSourceTitle=(association:UnderstandingSourceAssociation)=>evidenceDisplay(null,association.source.title||'','生活记录').title
const loading=ref(true),error=ref(''),imageError=ref(''),lightbox=ref<number|null>(null),fit=ref(true),zoom=ref(100),naturalWidth=ref(0),previewError=ref(false)
let requestSequence=0
let imageReturnFocus:HTMLElement|null=null,previousBodyOverflow=''
const lightboxCloseButton=ref<HTMLButtonElement|null>(null)
const doneCount=computed(()=>tasks.value.filter(task=>task.status==='done').length)
const openCount=computed(()=>tasks.value.filter(task=>task.status!=='done').length)
const taskPercent=computed(()=>tasks.value.length?Math.round(doneCount.value/tasks.value.length*100):0)
const filteredProjectTasks=computed(()=>{
  const base=tasks.value.filter(task=>{
    if(taskFilter.value==='open')return task.status!=='done'
    if(taskFilter.value==='done')return task.status==='done'
    return true
  })
  return base.slice().sort((a,b)=>{
    const doneDiff=Number(a.status==='done')-Number(b.status==='done')
    if(doneDiff!==0)return doneDiff
    return (a.planned_date||'9999-12-31').localeCompare(b.planned_date||'9999-12-31')||(a.created_at||'').localeCompare(b.created_at||'')
  })
})
const sortedSourceAssociations=computed(()=>[...sourceAssociations.value].sort((a,b)=>(b.source.date||'').localeCompare(a.source.date||'')))
function daysInclusive(start:string,end:string){
  const a=Date.parse(start+'T00:00:00Z'),b=Date.parse(end+'T00:00:00Z')
  if(Number.isNaN(a)||Number.isNaN(b)||b<a)return null
  return Math.floor((b-a)/86400000)+1
}
const projectSpanLabel=computed(()=>{
  if(props.kind!=='project'||!item.value)return ''
  const start=item.value.start_date||'',end=item.value.end_date||''
  if(start&&end){
    const days=daysInclusive(start,end)
    return days!==null?`${start} → ${end} · 共 ${days} 天`:`${start} → ${end}`
  }
  if(start){
    if(item.value.status==='completed')return `${start} 开始 · 已结束`
    if(item.value.status==='paused')return `${start} 开始 · 已暂停`
    if(item.value.status==='archived')return `${start} 开始 · 已归档`
    const days=daysInclusive(start,today())
    return days!==null?`${start} 开始 · 已进行 ${days} 天`:`${start} 开始 · 进行中`
  }
  if(end)return `截至 ${end}`
  return item.value.created_at?`创建于 ${item.value.created_at.slice(0,10)}`:''
})
const writeRecordHref=computed(()=>editorHash('capture',today(),undefined,location.hash))
const currentImage=computed(()=>lightbox.value===null?null:images.value[lightbox.value]||null)
const kindLabel=(value?:string,label?:string|null)=>label||({device:'设备',place:'地点',trip:'旅程',event:'事件',other:'其他'}[value||'']||value||'未分类')
const statusLabel=(value?:string)=>({active:'进行中',paused:'已暂停',completed:'已结束',archived:'已归档',todo:'待开始',doing:'进行中',done:'已完成'}[value||'']||value||'未指定')
const objectLabel=(value:Kind)=>({collection:'物品与足迹',task:'任务',project:'项目'}[value])
const imageUrl=(image:ImageItem)=>`/api/v1/collections/${encodeURIComponent(props.id)}/images/${encodeURIComponent(image.id)}/content`
const time=(value:string)=>new Date(value).toLocaleString('zh-CN')
async function load(silent=false){
  const n=++requestSequence
  if(!silent){
    item.value=null;project.value=null;tasks.value=[];events.value=[];collections.value=[];images.value=[];sourceAssociations.value=[];sourceAssociationsTotal.value=0;sourceAssociationsHasMore.value=false;error.value='';imageError.value='';loading.value=true;closeImage()
  }
  try{
    const result=await request<{item:ObjectItem;project?:Item|null;tasks?:Item[];events?:ProjectEventItem[];collections?:ProjectCollectionItem[];source_associations?:UnderstandingSourceAssociation[];source_associations_total?:number;source_associations_has_more?:boolean}>(`/${props.kind==='collection'?'collections':props.kind==='task'?'tasks':'projects'}/${encodeURIComponent(props.id)}`)
    if(n!==requestSequence)return
    item.value=result.item;project.value=result.project||null;tasks.value=result.tasks||[];events.value=result.events||[];collections.value=result.collections||[];sourceAssociations.value=result.source_associations||[];sourceAssociationsTotal.value=result.source_associations_total??sourceAssociations.value.length;sourceAssociationsHasMore.value=result.source_associations_has_more||false;loading.value=false
    if(props.kind==='collection'){
      try{const response=await request<{items:ImageItem[]}>(`/collections/${encodeURIComponent(props.id)}/images`);if(n===requestSequence)images.value=response.items}
      catch(e){if(n===requestSequence)imageError.value='照片暂时无法读取：'+(e as Error).message}
    }
  }catch(e){if(n===requestSequence&&!silent){loading.value=false;error.value=e instanceof ApiError&&e.status===404?'这条记录已不存在，或当前无法访问。':(e as Error).message||'对象读取失败。'}}
}
function openCompleteBar(){
  if(!item.value)return
  projectActionError.value=''
  completeEndDate.value=item.value.end_date||today()
  completePopoverOpen.value=!completePopoverOpen.value
}
async function confirmCompleteProject(){
  if(!item.value||projectBusy.value)return
  projectBusy.value=true;projectActionError.value=''
  try{
    const res=await mutate('/projects/'+encodeURIComponent(item.value.id),'PATCH',{title:item.value.title||'',description:item.value.description||'',status:'completed',start_date:item.value.start_date||null,end_date:completeEndDate.value||null},item.value.revision)
    item.value=res.item
    completePopoverOpen.value=false
    emit('changed')
    void load(true)
  }catch(e){projectActionError.value=(e as Error).message||'操作未完成，请重试。'}
  finally{projectBusy.value=false}
}
async function reopenProject(){
  if(!item.value||projectBusy.value)return
  projectBusy.value=true;projectActionError.value=''
  try{
    const res=await mutate('/projects/'+encodeURIComponent(item.value.id),'PATCH',{title:item.value.title||'',description:item.value.description||'',status:'active',start_date:item.value.start_date||null,end_date:null},item.value.revision)
    item.value=res.item
    emit('changed')
    void load(true)
  }catch(e){projectActionError.value=(e as Error).message||'操作未完成，请重试。'}
  finally{projectBusy.value=false}
}
async function addProjectTask(){
  if(!item.value||!newTaskTitle.value.trim()||taskBusy.value)return
  taskBusy.value=true;taskActionError.value=''
  try{
    const res=await mutate('/tasks','POST',{title:newTaskTitle.value.trim(),notes:'',project_id:item.value.id,status:'todo',planned_date:newTaskDate.value||null})
    tasks.value=[res.item,...tasks.value]
    newTaskTitle.value='';newTaskDate.value=''
    if(taskFilter.value==='done')taskFilter.value='open'
    emit('changed')
  }catch(e){taskActionError.value=(e as Error).message||'任务添加失败，请重试。'}
  finally{taskBusy.value=false}
}
async function toggleProjectTask(task:Item){
  if(taskBusy.value)return
  taskBusy.value=true;taskActionError.value=''
  const nextStatus=task.status==='done'?'todo':'done'
  try{
    const res=await mutate('/tasks/'+encodeURIComponent(task.id),'PATCH',{title:task.title||'',notes:task.notes||'',status:nextStatus,project_id:task.project_id??item.value?.id??null,planned_date:task.planned_date||null},task.revision)
    const idx=tasks.value.findIndex(entry=>entry.id===task.id)
    if(idx>=0)tasks.value[idx]=res.item
    emit('changed')
  }catch(e){taskActionError.value=(e as Error).message||'任务状态更新失败，请重试。';void load(true)}
  finally{taskBusy.value=false}
}
function onAssociationChanged(){
  emit('changed')
  void load(true)
}
function openImage(index:number){imageReturnFocus=document.activeElement instanceof HTMLElement?document.activeElement:null;previousBodyOverflow=document.body.style.overflow;document.body.style.overflow='hidden';lightbox.value=index;fit.value=true;zoom.value=100;naturalWidth.value=0;previewError.value=false;window.addEventListener('keydown',onImageKeydown);void nextTick(()=>lightboxCloseButton.value?.focus())}
function closeImage(){const wasOpen=lightbox.value!==null;lightbox.value=null;window.removeEventListener('keydown',onImageKeydown);if(wasOpen){document.body.style.overflow=previousBodyOverflow;void nextTick(()=>imageReturnFocus?.isConnected&&imageReturnFocus.focus())}}
function stepImage(step:number){if(!images.value.length||lightbox.value===null)return;lightbox.value=(lightbox.value+step+images.value.length)%images.value.length;fit.value=true;zoom.value=100;naturalWidth.value=0;previewError.value=false}
function onImageKeydown(event:KeyboardEvent){if(lightbox.value===null)return;if(event.key==='Escape'){event.preventDefault();closeImage()}else if(event.key==='ArrowLeft')stepImage(-1);else if(event.key==='ArrowRight')stepImage(1)}
function onImageLoad(event:Event){naturalWidth.value=(event.target as HTMLImageElement).naturalWidth}
watch(()=>[props.kind,props.id,props.cursor],([nextKind,nextId],prev)=>{
  taskEvidence.value=null
  const [prevKind,prevId]=prev??[]
  const sameObject=nextKind===prevKind&&nextId===prevId&&!!item.value
  if(!sameObject){
    completePopoverOpen.value=false;projectActionError.value='';taskActionError.value=''
    newTaskTitle.value='';newTaskDate.value=''
  }
  void load(sameObject)
},{immediate:true})
onUnmounted(()=>{requestSequence++;window.removeEventListener('keydown',onImageKeydown);if(lightbox.value!==null)document.body.style.overflow=previousBodyOverflow})
</script>

<template>
  <main class="object-workspace">
    <div class="object-toolbar"><button type="button" class="object-back" @click="emit('back')">← 返回</button><span>{{objectLabel(kind)}}</span><button v-if="item&&!(kind==='collection'&&item.deleted_at)" type="button" class="object-edit" @click="emit('edit',kind,item)">编辑{{kind==='collection'?'条目':kind==='task'?'任务':'项目'}}</button></div>
    <div v-if="loading" class="object-empty" role="status">正在读取{{objectLabel(kind)}}…</div>
    <div v-else-if="error" class="object-empty" role="alert"><h1>暂时无法打开</h1><p>{{error}}</p><button type="button" @click="load()">重试读取</button></div>
    <template v-else-if="item">
      <header class="object-heading" :class="{'project-hero':kind==='project'}">
        <div class="object-overline">{{objectLabel(kind)}} <span v-if="kind==='collection'&&item.deleted_at" class="object-deleted">回收站</span></div>
        <h1>{{item.title||'未命名记录'}}</h1>
        <div class="object-facts">
          <span v-if="kind==='collection'">{{kindLabel(item.kind,item.kind_label)}}</span>
          <span v-else :class="['pill',item.status]">{{statusLabel(item.status)}}</span>
          <span v-if="kind==='project'&&projectSpanLabel" class="project-fact-pill"><Icon name="calendar" :size="13"/>{{projectSpanLabel}}</span>
          <span v-if="kind==='project'" class="project-fact-pill">{{doneCount}} / {{tasks.length}} 任务 · {{sourceAssociationsTotal}} 条关联日记</span>
          <span v-if="kind==='collection'&&item.occurred_on">{{item.occurred_on}}</span>
          <span v-if="kind==='task'&&item.planned_date">计划 {{item.planned_date}}</span>
          <span v-if="kind==='task'&&item.completed_at">完成 {{time(item.completed_at)}}</span>
          <span v-if="kind==='collection'&&item.amount!=null">登记金额 ¥{{Number(item.amount).toFixed(2)}}</span>
        </div>
        <div v-if="kind==='project'" class="project-hero-bar">
          <div class="project-hero-actions">
            <button v-if="item.status!=='completed'" type="button" class="secondary" :disabled="projectBusy" :aria-expanded="completePopoverOpen" @click="openCompleteBar"><Icon name="check" :size="15"/>标记已结束</button>
            <button v-else type="button" class="secondary" :disabled="projectBusy" @click="reopenProject"><Icon name="refresh" :size="15"/>重新开启</button>
            <a class="primary project-write-link" :href="writeRecordHref"><Icon name="edit" :size="15"/>写一条项目记录</a>
          </div>
          <div v-if="completePopoverOpen&&item.status!=='completed'" class="project-complete-bar" role="region" aria-label="确认结束项目">
            <label>结束日期<input v-model="completeEndDate" type="date" aria-label="结束日期"/></label>
            <button type="button" class="primary" :disabled="projectBusy" @click="confirmCompleteProject">{{projectBusy?'保存中…':'确认结束'}}</button>
            <button type="button" class="text-button" :disabled="projectBusy" @click="completePopoverOpen=false">取消</button>
          </div>
          <p v-if="projectActionError" class="object-warning" role="alert">{{projectActionError}}</p>
        </div>
      </header>

      <div class="object-layout" :class="{'is-project':kind==='project'}">
        <article class="object-primary">
          <template v-if="kind==='project'">
            <section class="project-description-block">
              <h2>项目说明</h2>
              <MarkdownReader v-if="item.description" :source="item.description" empty="尚无项目说明。" :show-source="false"/>
              <p v-else class="object-muted project-empty-desc">尚无项目说明，可点击右上角「编辑项目」补充背景与目标。</p>
            </section>
            <section class="object-source-associations project-progress-stream" aria-label="关联这项记录的原文">
              <div class="project-stream-head">
                <h2>关联记录与进展</h2>
                <span v-if="sourceAssociationsTotal" class="project-stream-count">{{sourceAssociationsTotal}} 条记录</span>
              </div>
              <p v-if="!sortedSourceAssociations.length" class="object-muted">在日记或记录中提到该项目时，AI 会自动识别并串联到这里。</p>
              <p v-if="sourceAssociationsHasMore" class="object-muted">当前显示最近 {{sortedSourceAssociations.length}} / {{sourceAssociationsTotal}} 条关联，更早的关联未在此列表展开。</p>
              <div v-if="sortedSourceAssociations.length" class="project-timeline">
                <article v-for="association in sortedSourceAssociations" :key="association.candidate_id" class="project-timeline-item">
                  <span class="project-timeline-dot" aria-hidden="true"></span>
                  <div class="project-timeline-body">
                    <header>
                      <span class="project-date-badge">{{association.source.date||'未指定日期'}}</span>
                      <h3>{{associationSourceTitle(association)}}</h3>
                      <span :class="{'source-stale':association.source.stale}">{{association.source.stale?'旧版来源依据':'当前来源'}}</span>
                    </header>
                    <p class="object-source-date">{{associationOriginLabel(association)}} · {{association.source.type==='capture'?'生活记录':'人工日记'}} · 依据第 {{association.source.revision}} 版</p>
                    <blockquote>{{association.quote}}</blockquote>
                    <p v-if="association.source.stale" class="object-muted">原文已修改或不可用，保留的是确认时的片段；打开后请与当前版本对照。</p>
                    <p v-if="association.target.version_current===false" class="object-muted">项目内容也已有变化，关联仍保留确认时的目标版本。</p>
                    <div class="project-timeline-links">
                      <a v-if="associationSourceHref(association)" :href="associationSourceHref(association)">打开原记录与整理结果</a>
                      <p v-else class="object-muted">{{association.source.available?'这份日记未提供有效日期，暂不能定位编辑器。':'原记录已删除或暂不可用，确认片段仍保留。'}}</p>
                    </div>
                    <AssociationCorrection :id="association.candidate_id" :status="association.status||'accepted'" :source-revision="association.source.revision" @changed="onAssociationChanged"/>
                  </div>
                </article>
              </div>
            </section>
            <section v-if="events.length||collections.length" class="project-linked-entities" aria-label="关联事件与物品">
              <h2>关联事件与物品</h2>
              <div class="project-entity-chips">
                <button v-for="ev in events" :key="'ev:'+ev.id" type="button" class="project-entity-chip" @click="emit('openEvent',ev.id)">
                  <span class="entity-chip-tag">事件</span>
                  <strong>{{ev.title||'未命名事件'}}</strong>
                  <small v-if="ev.event_date">{{ev.event_date}}</small>
                </button>
                <button v-for="col in collections" :key="'col:'+col.id" type="button" class="project-entity-chip" @click="emit('openObject','collection',col.id)">
                  <span class="entity-chip-tag">{{kindLabel(col.kind,col.kind_label)}}</span>
                  <strong>{{col.title||'未命名物品'}}</strong>
                  <small v-if="col.occurred_on">{{col.occurred_on}}</small>
                </button>
              </div>
            </section>
          </template>

          <template v-else>
            <h2>{{kind==='task'?'任务说明':'记录内容'}}</h2>
            <MarkdownReader :source="item.notes||''" :empty="kind==='task'?'尚无任务说明。':'尚无附加说明。'" :show-source="false"/>
            <section v-if="kind!=='collection'" class="object-source-associations" aria-label="关联这项记录的原文">
              <h2>关联记录与进展</h2><p v-if="!sourceAssociations.length" class="object-muted">暂无已关联的生活记录。可在记录的识别结果中选择此任务。</p><p v-if="sourceAssociationsHasMore" class="object-muted">当前显示最近 {{sourceAssociations.length}} / {{sourceAssociationsTotal}} 条关联，更早的关联未在此列表展开。</p>
              <article v-for="association in sourceAssociations" :key="association.candidate_id">
                <header><h3>{{associationSourceTitle(association)}}</h3><span :class="{'source-stale':association.source.stale}">{{association.source.stale?'旧版来源依据':'当前来源'}}</span></header>
                <p class="object-source-date">{{associationOriginLabel(association)}} · {{association.source.date||'未指定日期'}} · {{association.source.type==='capture'?'生活记录':'人工日记'}} · 依据第 {{association.source.revision}} 版</p>
                <blockquote>{{association.quote}}</blockquote>
                <p v-if="association.source.stale" class="object-muted">原文已修改或不可用，保留的是确认时的片段；打开后请与当前版本对照。</p>
                <p v-if="association.target.version_current===false" class="object-muted">任务内容也已有变化，关联仍保留确认时的目标版本。</p>
                <a v-if="associationSourceHref(association)" :href="associationSourceHref(association)">打开原记录与整理结果</a><p v-else class="object-muted">{{association.source.available?'这份日记未提供有效日期，暂不能定位编辑器。':'原记录已删除或暂不可用，确认片段仍保留。'}}</p>
                <AssociationCorrection :id="association.candidate_id" :status="association.status||'accepted'" :source-revision="association.source.revision" @changed="onAssociationChanged"/>
              </article>
            </section>
            <section v-if="kind==='collection'&&(images.length||imageError)" class="object-photos"><h2>照片 <small v-if="images.length">{{images.length}}</small></h2><p v-if="imageError" role="alert" class="object-warning">{{imageError}}</p><div class="object-gallery"><button v-for="(photo,index) in images" :key="photo.id" type="button" :aria-label="'放大查看'+photo.filename" @click="openImage(index)"><img :src="imageUrl(photo)" :alt="photo.filename" loading="lazy"/><span>{{photo.filename}}</span></button></div></section>
            <section v-if="kind==='task'" aria-label="待办关联原记录"><h2>关联原记录</h2><EvidenceRelationPanel :anchor="{type:'task',id:item.id,version:String(item.revision)}" @open="taskEvidence=$event"/><EvidenceReaderPanel v-if="taskEvidence" :evidence="taskEvidence" hide-original-location @close="taskEvidence=null"/></section>
            <SourceAssociationsPanel v-if="kind==='collection'" type="collection" :id="item.id" :cursor="cursor"/><CollectionContext v-if="kind==='collection'&&!item.deleted_at" :key="item.id" :id="item.id" :cursor="cursor" @event="id=>emit('openEvent',id)" @finance="(date,id)=>emit('openFinance',date,id)"/>
          </template>
        </article>

        <aside class="object-related">
          <template v-if="kind==='project'">
            <section class="project-task-panel" aria-label="项目任务">
              <div class="project-task-head">
                <h2>项目任务</h2>
                <span class="project-task-ratio">{{doneCount}} / {{tasks.length}}</span>
              </div>
              <div v-if="tasks.length" class="project-progress-track" role="progressbar" :aria-label="(item.title||'项目')+'任务完成度'" :aria-valuenow="taskPercent" aria-valuemin="0" aria-valuemax="100">
                <span :style="{width:taskPercent+'%'}"></span>
              </div>
              <div class="project-task-segments" role="group" aria-label="任务筛选">
                <button type="button" :class="{active:taskFilter==='open'}" :aria-pressed="taskFilter==='open'" @click="taskFilter='open'">未完成<small>{{openCount}}</small></button>
                <button type="button" :class="{active:taskFilter==='done'}" :aria-pressed="taskFilter==='done'" @click="taskFilter='done'">已完成<small>{{doneCount}}</small></button>
                <button type="button" :class="{active:taskFilter==='all'}" :aria-pressed="taskFilter==='all'" @click="taskFilter='all'">全部<small>{{tasks.length}}</small></button>
              </div>
              <form class="project-task-add" @submit.prevent="addProjectTask">
                <input v-model="newTaskTitle" placeholder="输入新任务…" aria-label="输入新任务" maxlength="200" :disabled="taskBusy"/>
                <div class="project-task-add-row">
                  <input v-model="newTaskDate" type="date" aria-label="计划日期（可选）" :disabled="taskBusy"/>
                  <button type="submit" class="primary" :disabled="taskBusy||!newTaskTitle.trim()">添加</button>
                </div>
              </form>
              <p v-if="taskActionError" class="object-warning" role="alert">{{taskActionError}}</p>
              <div v-if="!tasks.length" class="object-muted project-task-empty">这个项目还没有任务，在上方添加一个下一步吧。</div>
              <div v-else-if="!filteredProjectTasks.length" class="object-muted project-task-empty">
                <p>{{taskFilter==='open'?'所有任务都已完成。':'还没有已完成的任务。'}}</p>
                <button v-if="taskFilter==='open'&&doneCount" type="button" class="text-button" @click="taskFilter='done'">查看已完成（{{doneCount}}）</button>
              </div>
              <div v-else class="project-task-list">
                <div v-for="task in filteredProjectTasks" :key="task.id" class="project-task-item">
                  <button type="button" :class="['project-task-check',{checked:task.status==='done'}]" :disabled="taskBusy" :aria-label="(task.status==='done'?'重新打开：':'完成：')+task.title" @click="toggleProjectTask(task)">
                    <Icon v-if="task.status==='done'" name="check" :size="13"/>
                  </button>
                  <button type="button" class="project-task-title" @click="emit('openObject','task',task.id)">
                    <strong :class="{struck:task.status==='done'}">{{task.title||'未命名任务'}}</strong>
                    <small v-if="task.planned_date">计划 {{task.planned_date}}</small>
                  </button>
                </div>
              </div>
            </section>
          </template>
          <template v-else>
            <h2>关联</h2>
            <button v-if="project" type="button" class="object-relation" @click="emit('openObject','project',project.id)"><small>所属项目</small><strong>{{project.title||'未命名项目'}} →</strong></button>
            <p v-else-if="item.project_id" class="object-muted">关联项目暂时无法读取。</p>
            <p v-else class="object-muted">暂无关联项目。</p>
          </template>
          <details class="object-technical"><summary>记录信息</summary><dl><dt>ID</dt><dd>{{item.id}}</dd><dt>版本</dt><dd>{{item.revision}}</dd><dt>创建</dt><dd>{{time(item.created_at)}}</dd><dt>更新</dt><dd>{{time(item.updated_at)}}</dd></dl></details>
        </aside>
      </div>
    </template>
    <div v-if="currentImage" class="object-lightbox" role="dialog" aria-modal="true" :aria-label="'照片大图：'+currentImage.filename" @click.self="closeImage"><div class="object-lightbox-bar"><button type="button" @click="fit=true">适应</button><button type="button" @click="fit=false;zoom=100">100%</button><button type="button" :disabled="fit||zoom<=100" @click="zoom=Math.max(100,zoom-50)">缩小</button><button type="button" :disabled="zoom>=400" @click="fit=false;zoom=Math.min(400,zoom+50)">放大</button><span v-if="!fit">{{zoom}}%</span><button ref="lightboxCloseButton" type="button" class="object-lightbox-close" aria-label="关闭大图" @click="closeImage">关闭 ✕</button></div><div class="object-lightbox-stage"><p v-if="previewError" role="alert">照片暂时无法读取。</p><img v-else :key="currentImage.id" :src="imageUrl(currentImage)" :alt="currentImage.filename" :style="{width:fit||!naturalWidth?'auto':Math.round(naturalWidth*zoom/100)+'px',maxWidth:fit?'100%':'none',maxHeight:fit?'82vh':'none'}" @load="onImageLoad" @error="previewError=true"/></div><div class="object-lightbox-footer"><button v-if="images.length>1" type="button" aria-label="上一张" @click="stepImage(-1)">←</button><span>{{currentImage.filename}} · {{lightbox!+1}} / {{images.length}}</span><button v-if="images.length>1" type="button" aria-label="下一张" @click="stepImage(1)">→</button></div></div>
  </main>
</template>

<style scoped>
.object-workspace{width:100%;box-sizing:border-box;min-height:65vh;padding:0 0 64px;color:var(--ink)}
.object-toolbar{display:flex;align-items:center;gap:14px;border-bottom:1px solid var(--line);padding:12px 0;color:var(--ink-3);font-size:var(--text-sm)}
.object-toolbar button{border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface);padding:8px 12px;color:var(--ink);cursor:pointer}
.object-toolbar .object-edit{margin-left:auto;background:var(--accent);color:var(--on-accent);border-color:var(--accent)}
.object-heading{padding:36px 0 26px;max-width:1100px}
.object-heading.project-hero{max-width:none;padding:28px 0 24px;margin-bottom:24px;border-bottom:1px solid var(--line-soft)}
.object-overline{color:var(--ink-2);font-size:var(--text-sm)}
.object-heading h1{font-size:clamp(var(--text-3xl),4vw,var(--text-45));line-height:1.2;margin:8px 0 18px;overflow-wrap:anywhere}
.object-facts{display:flex;gap:9px;flex-wrap:wrap;align-items:center}
.object-facts>span,.object-deleted{border-radius:var(--radius-pill);background:var(--surface-3);color:var(--ink-2);padding:5px 12px;font-size:var(--text-xs)}
.object-facts .pill.active{background:var(--accent-soft);color:var(--accent-ink)}
.object-facts .pill.paused{background:var(--warning-bg);color:var(--warning)}
.object-facts .pill.completed{background:var(--success-bg);color:var(--success)}
.object-facts .pill.archived{background:var(--surface-3);color:var(--ink-3)}
.project-fact-pill{display:inline-flex;align-items:center;gap:5px;font-variant-numeric:tabular-nums}
.object-deleted{background:var(--warning-bg);color:var(--ink-2)}
.project-hero-bar{margin-top:var(--space-4);display:grid;gap:var(--space-3)}
.project-hero-actions{display:flex;flex-wrap:wrap;align-items:center;gap:var(--space-2)}
.project-write-link{display:inline-flex;align-items:center;gap:6px;text-decoration:none}
.project-complete-bar{display:flex;flex-wrap:wrap;align-items:center;gap:var(--space-3);padding:var(--space-3) var(--space-4);border:1px solid var(--signal-line);border-radius:var(--radius-md);background:var(--signal-soft);max-width:520px}
.project-complete-bar label{display:inline-flex;align-items:center;gap:var(--space-2);font-size:var(--text-sm);color:var(--ink-2);font-weight:550}
.project-complete-bar input[type=date]{width:auto;min-height:34px;padding:4px var(--space-2);border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface);color:var(--ink);font-size:var(--text-sm)}
.object-layout{display:grid;grid-template-columns:minmax(0,1fr) minmax(220px,280px);gap:clamp(24px,4vw,60px);align-items:start}
.object-layout.is-project{grid-template-columns:minmax(0,1.4fr) minmax(300px,400px);gap:clamp(24px,3.5vw,48px)}
.object-primary{min-width:0;font-size:var(--text-read);line-height:1.8}
.object-primary h2,.object-related h2{font-size:var(--text-19);margin:0 0 15px}
.object-primary :deep(.markdown-content){overflow-wrap:anywhere}
.project-description-block{margin-bottom:var(--space-5)}
.project-empty-desc{margin:0;font-size:var(--text-sm)}
.object-related{border-left:1px solid var(--line);padding-left:24px;font-size:var(--text-sm)}
.object-relation{display:block;text-align:left;width:100%;border:1px solid var(--line);background:var(--surface);border-radius:var(--radius-md);padding:14px;color:var(--ink);cursor:pointer}
.object-relation small,.object-relation strong{display:block}
.object-relation small{color:var(--ink-3)}
.object-muted{color:var(--ink-3)}
.object-technical{border-top:1px solid var(--line);margin-top:26px;padding-top:14px;color:var(--ink-2)}
.object-technical summary{cursor:pointer}
.object-technical dl{display:grid;grid-template-columns:52px minmax(0,1fr);gap:5px 8px;overflow-wrap:anywhere}
.object-technical dd{margin:0}
.object-tasks,.object-photos{border-top:1px solid var(--line);margin-top:30px;padding-top:24px}
.object-tasks h2 small,.object-photos h2 small{color:var(--ink-3);font-size:var(--text-xs);font-weight:400}
.object-row{display:flex;width:100%;justify-content:space-between;gap:15px;padding:15px 0;border:0;border-top:1px solid var(--line);background:transparent;text-align:left;color:var(--ink);cursor:pointer}
.object-row strong,.object-row small{display:block}
.object-row small{font-size:var(--text-xs);color:var(--ink-3)}
.object-gallery{display:grid;grid-template-columns:repeat(auto-fill,minmax(170px,1fr));gap:14px}
.object-gallery button{border:0;padding:0;background:var(--surface-3);border-radius:var(--radius-md);overflow:hidden;text-align:left;color:var(--ink-2);cursor:pointer}
.object-gallery img{width:100%;height:160px;object-fit:cover;display:block}
.object-gallery span{display:block;padding:7px 10px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.object-warning{color:var(--danger);font-size:var(--text-sm);margin:var(--space-2) 0 0}
.object-empty{padding:50px 0;color:var(--ink-2)}
.object-empty button{border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface);padding:8px 12px;color:var(--ink)}
.object-lightbox{position:fixed;inset:0;z-index:130;background:var(--overlay);color:var(--on-dark);display:flex;flex-direction:column}
.object-lightbox-bar,.object-lightbox-footer{display:flex;align-items:center;justify-content:center;flex-wrap:wrap;gap:8px;padding:12px}
.object-lightbox button{border:1px solid var(--line-strong);background:var(--accent);color:var(--on-dark);border-radius:var(--radius-sm);padding:7px 10px;cursor:pointer}
.object-lightbox button:disabled{opacity:.4;cursor:default}
.object-lightbox-close{margin-left:auto}
.object-lightbox-stage{flex:1;min-height:0;overflow:auto;display:block;text-align:center}
.object-lightbox-stage img{display:block;margin:auto;object-fit:contain}
.object-lightbox-footer span{overflow-wrap:anywhere;text-align:center}
.object-source-associations{margin-top:var(--space-6);padding-top:var(--space-5);border-top:1px solid var(--line)}
.project-progress-stream{margin-top:var(--space-4)}
.project-stream-head{display:flex;align-items:baseline;justify-content:space-between;gap:var(--space-3);margin-bottom:var(--space-3)}
.project-stream-head h2{margin:0}
.project-stream-count{padding:2px var(--space-2);border-radius:var(--radius-pill);background:var(--surface-3);color:var(--ink-3);font-size:var(--text-xs);font-weight:600;font-variant-numeric:tabular-nums}
.project-timeline{display:grid;gap:var(--space-4);margin-top:var(--space-3)}
.project-timeline-item{display:grid;grid-template-columns:14px minmax(0,1fr);gap:var(--space-3);position:relative}
.project-timeline-item::before{content:'';position:absolute;left:6px;top:18px;bottom:-16px;width:1px;background:var(--line)}
.project-timeline-item:last-child::before{display:none}
.project-timeline-dot{width:13px;height:13px;margin-top:6px;border-radius:var(--radius-pill);background:var(--signal-soft);border:2px solid var(--signal-ink);box-sizing:border-box}
.project-timeline-body{padding:var(--space-4);border:1px solid var(--line);border-radius:var(--radius-md);background:var(--surface);box-shadow:var(--shadow-xs)}
.project-timeline-body header{display:flex;align-items:center;flex-wrap:wrap;gap:var(--space-2)}
.project-date-badge{padding:2px var(--space-2);border-radius:var(--radius-xs);background:var(--accent-soft);color:var(--accent-ink);font-size:var(--text-xs);font-weight:600;font-variant-numeric:tabular-nums}
.project-timeline-links{margin-bottom:var(--space-2)}
.object-source-associations article:not(.project-timeline-item){padding:var(--space-4) 0;border-bottom:1px solid var(--line-soft)}
.object-source-associations header{display:flex;align-items:baseline;flex-wrap:wrap;gap:var(--space-2)}
.object-source-associations h3{margin:0;font-size:var(--text-lg);color:var(--ink)}
.object-source-associations header span:not(.project-date-badge),.object-source-date{font-size:var(--text-xs);color:var(--ink-3)}
.object-source-associations .source-stale{color:var(--warning)}
.object-source-associations blockquote{margin:var(--space-3) 0;padding-left:var(--space-3);border-left:2px solid var(--line-strong);white-space:pre-wrap;overflow-wrap:anywhere;font-size:var(--text-read);line-height:var(--leading-read)}
.object-source-associations a{font-size:var(--text-sm);color:var(--accent)}
.project-linked-entities{margin-top:var(--space-6);padding-top:var(--space-5);border-top:1px solid var(--line)}
.project-entity-chips{display:flex;flex-wrap:wrap;gap:var(--space-2)}
.project-entity-chip{display:inline-flex;align-items:center;gap:var(--space-2);padding:var(--space-2) var(--space-3);border:1px solid var(--line);border-radius:var(--radius-md);background:var(--surface);color:var(--ink);font-size:var(--text-sm);cursor:pointer;transition:border-color var(--motion-control) var(--motion-ease),background-color var(--motion-control) var(--motion-ease)}
.project-entity-chip:hover{border-color:var(--accent-line);background:var(--surface-2)}
.entity-chip-tag{padding:1px 7px;border-radius:var(--radius-pill);background:var(--signal-soft);color:var(--signal-ink);font-size:var(--text-xs);font-weight:600}
.project-entity-chip small{color:var(--ink-3);font-size:var(--text-xs);font-variant-numeric:tabular-nums}
.project-task-panel{display:grid;gap:var(--space-3);padding:var(--space-4);border:1px solid var(--line);border-radius:var(--radius-lg);background:var(--brand-paper)}
.project-task-head{display:flex;align-items:baseline;justify-content:space-between;gap:var(--space-2)}
.project-task-head h2{margin:0}
.project-task-ratio{font-size:var(--text-xs);color:var(--ink-3);font-weight:600;font-variant-numeric:tabular-nums}
.project-progress-track{display:block;width:100%;height:6px;border-radius:var(--radius-pill);background:var(--surface-3);overflow:hidden}
.project-progress-track>span{display:block;height:100%;border-radius:inherit;background:var(--signal-ink);transition:width var(--motion-panel) var(--motion-ease)}
.project-task-segments{display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:var(--space-1);padding:3px;border-radius:var(--radius-sm);background:var(--surface-3)}
.project-task-segments button{display:inline-flex;align-items:center;justify-content:center;gap:4px;min-height:32px;padding:4px var(--space-2);border:0;border-radius:var(--radius-xs);background:transparent;color:var(--ink-3);font-size:var(--text-xs);cursor:pointer}
.project-task-segments button.active{background:var(--surface);color:var(--ink);font-weight:650;box-shadow:var(--shadow-xs)}
.project-task-segments small{font-size:var(--text-xs);color:var(--ink-3);font-variant-numeric:tabular-nums}
.project-task-add{display:grid;gap:var(--space-2)}
.project-task-add input{width:100%;box-sizing:border-box;padding:8px 10px;border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface);color:var(--ink);font-size:var(--text-sm)}
.project-task-add-row{display:grid;grid-template-columns:minmax(0,1fr) auto;gap:var(--space-2);align-items:center}
.project-task-add-row .primary{min-height:36px;padding:0 var(--space-3)}
.project-task-empty{font-size:var(--text-xs);line-height:1.7;padding:var(--space-2) 0}
.project-task-empty p{margin:0 0 var(--space-1)}
.project-task-list{display:grid;gap:var(--space-1)}
.project-task-item{display:flex;align-items:flex-start;gap:var(--space-2);padding:var(--space-2);border-radius:var(--radius-sm);background:var(--surface);border:1px solid var(--line-soft);transition:border-color var(--motion-fast) var(--motion-ease)}
.project-task-item:hover{border-color:var(--line-strong)}
.project-task-check{flex:none;width:22px;height:22px;margin-top:2px;padding:0;border:1px solid var(--line-strong);border-radius:var(--radius-pill);background:var(--surface);color:var(--signal-ink);display:grid;place-items:center;cursor:pointer;transition:background-color var(--motion-fast) var(--motion-ease),border-color var(--motion-fast) var(--motion-ease)}
.project-task-check.checked{background:var(--signal-soft);border-color:var(--signal-line)}
.project-task-title{flex:1;min-width:0;border:0;background:transparent;padding:0;text-align:left;color:var(--ink);cursor:pointer;display:grid;gap:2px}
.project-task-title strong{font-size:var(--text-sm);font-weight:600;line-height:1.45;overflow-wrap:anywhere}
.project-task-title strong.struck{color:var(--ink-4);text-decoration:line-through}
.project-task-title:hover strong:not(.struck){color:var(--accent-ink)}
.project-task-title small{font-size:var(--text-xs);color:var(--ink-3);font-variant-numeric:tabular-nums}
@media(max-width:960px){.object-layout.is-project{grid-template-columns:1fr}.object-layout.is-project .object-related{border-left:0;border-top:1px solid var(--line);padding:20px 0 0}}
@media(max-width:740px){.object-layout{grid-template-columns:1fr}.object-related{border-left:0;border-top:1px solid var(--line);padding:20px 0 0}.object-heading{padding-top:24px}.object-toolbar{flex-wrap:wrap}.object-lightbox-bar{justify-content:flex-start}}
@media(prefers-reduced-motion:reduce){.project-progress-track>span,.project-entity-chip,.project-task-item,.project-task-check{transition:none}}
</style>
