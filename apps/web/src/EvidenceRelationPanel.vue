<script setup lang="ts">
import {onBeforeUnmount,ref,watch} from 'vue'
import {memoryUpdateOrigin} from './memory-evolution'
import {associationOriginLabel} from './association-origin'
import {ApiError} from './api'
import {knowledgeRelations,type EvidenceReference,type EvidenceItem,type KnowledgeRelation,type RelationPage,type RelationSnapshot} from './knowledge-access'
import {knowledgeTypeLabel,versionLabel} from './knowledge-display'
const props=defineProps<{anchor:EvidenceReference;disabled?:boolean;restore?:RelationSnapshot}>()
const emit=defineEmits<{open:[item:EvidenceItem]}>()
const anchor=ref(props.anchor),page=ref<RelationPage|null>(null),items=ref<KnowledgeRelation[]>([]),loading=ref(false),error=ref(''),stale=ref(false),currentLookup=ref(false),includeUnavailable=ref(false)
let generation=0,alive=true
const neighbor=(edge:KnowledgeRelation)=>edge.direction==='in'?edge.source:edge.target
function relationship(edge:KnowledgeRelation){if(edge.relationship==='replaces_memory')return memoryUpdateOrigin(edge.operation_origin)+' · 认识演化';if(['automatic_association','confirmed_association'].includes(edge.relationship))return associationOriginLabel({...edge,acceptance_origin:edge.acceptance_origin||(edge.relationship==='automatic_association'?'automatic':null)})+' · '+(edge.direction==='in'?'原文引用':'已有记录引用');return ({collection_membership:'物品归属 / 收纳关系',project_membership:'明确的项目归属',registered_collection_link:'登记的物品关联',source_provenance:'登记的来源依据',inline_reference:'正文中的显式引用',created_from_understanding:'从原文确认登记的事实',accepted_collection_evidence:'已确认的物品来源依据',registered_source_file:'登记的原件来源',confirmed_memory_evidence:'已确认记忆的依据',replaces_memory:'本人确认的认识更新',confirmed_association:edge.direction==='in'?'原文中确认的引用':'确认引用的已有记录',same_experience:'明确关联的同一经历',context_evidence:'当前记忆依据',primary_evidence:'原主依据',supplemental_evidence:'后来确认的依据',replacement:'确认后的认识更新',project:'所属项目',editor_reference:'正文中的显式引用',understanding_record:'原文整理后登记的事实'} as Record<string,string>)[edge.relationship]||(edge.direction==='in'?'明确指向本记录':'本记录明确关联')}
function snapshot():RelationSnapshot{return {anchor:anchor.value,page:page.value,items:[...items.value],currentLookup:currentLookup.value,includeUnavailable:includeUnavailable.value}}
async function load(more=false){
  if(loading.value)return
  const current=++generation;loading.value=true;error.value='';stale.value=false
  try{
    const result=await knowledgeRelations({anchor:anchor.value,direction:'both',include_unavailable:includeUnavailable.value,limit:20,...(more&&page.value?.next_cursor?{cursor:page.value.next_cursor}:{})})
    if(!alive||current!==generation)return
    page.value=result;items.value=more?[...items.value,...result.items]:result.items
  }catch(cause){if(alive&&current===generation){error.value=(cause as Error).message;stale.value=cause instanceof ApiError&&cause.code==='KNOWLEDGE_CURSOR_STALE'}}
  finally{if(alive&&current===generation)loading.value=false}
}
function refresh(){page.value=null;items.value=[];void load()}
function readCurrentRelations(){const current=page.value?.current_anchor;if(!current)return;anchor.value=current.reference;currentLookup.value=true;refresh()}
function open(edge:KnowledgeRelation){
  const target=neighbor(edge)
  if(props.disabled||!target.available||target.archive_state==='outside_archive'||!target.reference.version)return
  const reference={...target.reference}
  emit('open',{...reference,reference,title:target.title,excerpt:'',date:target.date,date_basis:target.date_basis,available:target.available,evidence_class:'',source_review_state:target.source_review_state,current_available:target.current_available})
}
watch(()=>[props.anchor.type,props.anchor.id,props.anchor.version] as const,()=>{
  generation++;loading.value=false;error.value='';stale.value=false
  const saved=props.restore
  if(saved){anchor.value=saved.anchor;page.value=saved.page;items.value=[...saved.items];currentLookup.value=saved.currentLookup;includeUnavailable.value=saved.includeUnavailable;if(!saved.page)void load()}
  else{anchor.value=props.anchor;page.value=null;items.value=[];currentLookup.value=false;includeUnavailable.value=false;void load()}
},{immediate:true})
onBeforeUnmount(()=>{alive=false;generation++})
defineExpose({snapshot})
</script>

<template>
  <section class="evidence-relations" aria-label="显式关联资料"><header><h4>显式关联</h4><span v-if="page?.state==='current'">已显示 {{items.length}} / {{page.total}} 条关系</span></header>
    <p class="relation-note">仅展示已保存的一跳关系，不推断偏好、物品成本或其他事实。</p>
    <p v-if="currentLookup" class="relation-note">正在查看当前版本的关联；上方仍是原先选定版本的正文。</p>
    <p v-if="page?.state==='history_unavailable'" class="relation-note">这份历史版本的完整关系未留存，不能用当前关联冒充当时的关系。<button v-if="page.current_anchor" type="button" :disabled="loading" @click="readCurrentRelations">查看当前关联</button></p>
    <label class="relation-note"><input v-model="includeUnavailable" type="checkbox" :disabled="loading" @change="refresh"> 包括当前不可读取的关联</label>
    <p v-if="loading" class="relation-note" role="status">正在读取显式关联…</p>
    <p v-if="error" class="relation-error" role="alert">{{stale?'关联已变化，请重新读取，旧页不会继续拼接。':error}} <button type="button" :disabled="loading" @click="refresh">重新读取关联</button></p>
    <p v-if="page?.state==='current'&&!items.length&&!loading&&!error" class="relation-note">当前范围没有已保存的显式关联。</p>
    <article v-for="edge in items" :key="edge.id" class="relation-row"><div class="relation-meta"><span>{{relationship(edge)}}</span><span>{{knowledgeTypeLabel(neighbor(edge).reference.type)}}</span><time>{{neighbor(edge).date||'未指定日期'}}</time></div><h5>{{neighbor(edge).title||'关联资料'}}</h5><p class="relation-note">{{neighbor(edge).version_basis==='recorded'?'关系保存的版本':'本次读取绑定的当前版本'}} · {{versionLabel(neighbor(edge).reference.version)}}<template v-if="neighbor(edge).version_basis==='current_lookup'">，不代表关系建立时的版本</template><template v-if="!neighbor(edge).version_current">；当前对象已变化</template></p><blockquote v-if="edge.quote">{{edge.quote}}</blockquote><small v-if="edge.quote_truncated">这里只显示部分原文证据，完整片段请阅读固定版本。</small><small v-if="edge.source_current===false">这段依据来自旧版原文，请与当前记录对照。</small><small v-if="!neighbor(edge).current_available">当前对象已删除、归档或不可用；已保留的版本仍以读取结果为准。</small><button type="button" :disabled="disabled||!neighbor(edge).available||!neighbor(edge).reference.version||neighbor(edge).archive_state==='outside_archive'" @click="open(edge)">阅读这份版本</button><small v-if="!neighbor(edge).available||neighbor(edge).archive_state==='outside_archive'">此版本未留存、暂不可读或不在资料包内；不会替换为当前版本。</small></article>
    <p v-if="page?.coverage.excluded_unavailable" class="relation-note">另有 {{page.coverage.excluded_unavailable}} 条关联因版本不可读取而未显示。</p>
    <div class="relation-actions"><button v-if="page?.has_more&&!stale" type="button" :disabled="loading" @click="load(true)">{{loading?'读取中…':'更多关联'}}</button><button v-if="page" type="button" :disabled="loading" @click="refresh">刷新关联</button></div>
  </section>
</template>

<style scoped>
.evidence-relations{border-top:1px solid var(--line);margin-top:var(--space-6);padding-top:var(--space-4);min-width:0}.evidence-relations header{display:flex;align-items:center;justify-content:space-between;gap:var(--space-3);flex-wrap:wrap}.evidence-relations h4{font-size:var(--text-lg);color:var(--ink);margin:0}.evidence-relations header span,.relation-meta,small{font-size:var(--text-xs);color:var(--ink-3)}.relation-note{font-size:var(--text-sm);line-height:var(--leading-ui);color:var(--ink-2);margin:var(--space-2) 0}.relation-note input{margin-right:var(--space-2)}.relation-row{border-top:1px solid var(--line-soft);padding:var(--space-3) 0;display:grid;gap:var(--space-2)}.relation-meta{display:flex;flex-wrap:wrap;gap:var(--space-3)}.relation-row h5{font-size:var(--text-md);line-height:var(--leading-ui);margin:0;color:var(--ink);overflow-wrap:anywhere}.relation-row blockquote{margin:0;padding-left:var(--space-3);border-left:2px solid var(--line);font-size:var(--text-read);line-height:var(--leading-read);white-space:pre-wrap;overflow-wrap:anywhere}.relation-row button{justify-self:start}.relation-row small{line-height:var(--leading-ui)}.relation-actions{display:flex;flex-wrap:wrap;gap:var(--space-3);margin-top:var(--space-3)}.relation-error{color:var(--danger);font-size:var(--text-sm);line-height:var(--leading-ui)}
</style>
