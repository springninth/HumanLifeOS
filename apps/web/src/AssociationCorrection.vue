<script setup lang="ts">
import {computed,onBeforeUnmount,onMounted,ref} from 'vue'
import {ApiError} from './api'
import AssociationTargetPreview from './AssociationTargetPreview.vue'
import {associationOptions,correctAssociation,readAssociation,type AssociationCorrectionRequest,type AssociationRead,associationTargetLabel,associationTargetDetails} from './record-associations'
import type {AssociationUnderstandingTarget} from './record-understanding'
const props=defineProps<{id:string;status:string;sourceRevision:number;disabled?:boolean}>()
const emit=defineEmits<{changed:[];busy:[value:boolean];editing:[]}>()
const mode=ref<'revoke'|'rebind'|null>(null),current=ref<AssociationRead|null>(null),loading=ref(false),saving=ref(false),searching=ref(false)
const query=ref(''),options=ref<AssociationUnderstandingTarget[]>([]),chosen=ref<AssociationUnderstandingTarget|null>(null),nextCursor=ref<string|null>(null),hasMore=ref(false),total=ref(0)
const unavailableOmitted=ref(0)
const error=ref(''),searchError=ref(''),notice=ref(''),frozen=ref<AssociationCorrectionRequest|null>(null)
const storageKey='djlife:association-correction:'+props.id
let alive=true,searchGeneration=0
const shown=computed(()=>['pending','accepted','revoked'].includes(props.status)||!!frozen.value)
const targetLabel=(target:AssociationUnderstandingTarget|null|undefined)=>target?(associationTargetLabel(target)+'：')+(target.title||'未命名记录'):'原目标未提供'
const canChoose=(target:AssociationUnderstandingTarget)=>target.available&&target.version_current!==false&&target.status!=='archived'
async function readCurrent(){
  loading.value=true;error.value=''
  try{
    const result=await readAssociation(props.id)
    if(!alive)return false
    if(result.item.id!==props.id)throw new Error('关联身份未核对，请重新读取。')
    current.value=result
    return true
  }catch(cause){if(alive)error.value=(cause as Error).message;return false}
  finally{if(alive)loading.value=false}
}
async function open(action:'revoke'|'rebind'){
  if(props.disabled||saving.value)return
  mode.value=frozen.value?.action||action;notice.value='';emit('editing')
  if(!await readCurrent())return
  if(mode.value==='rebind'&&!frozen.value&&current.value?.item.can_rebind)await search()
}
async function search(cursor?:string){
  if(frozen.value||saving.value)return
  const generation=++searchGeneration
  searching.value=true;searchError.value=''
  if(!cursor){chosen.value=null;options.value=[];nextCursor.value=null;hasMore.value=false}
  try{
    const result=await associationOptions(query.value.trim(),cursor,current.value?.item.fact_slot==='finance'?['finance_manual_record','finance_ledger_event']:current.value?.item.fact_slot==='collection'?['collection']:['project','task'])
    if(!alive||generation!==searchGeneration)return
    options.value=result.items;nextCursor.value=result.next_cursor;hasMore.value=result.has_more;total.value=result.total;unavailableOmitted.value=result.unavailable_omitted||0
  }catch(cause){if(alive&&generation===searchGeneration){searchError.value=cause instanceof ApiError&&cause.status===409?'搜索结果已变化，请重新搜索后选择。':(cause as Error).message;nextCursor.value=null;hasMore.value=false}}
  finally{if(alive&&generation===searchGeneration)searching.value=false}
}
function writeFrozen(value:AssociationCorrectionRequest){
  localStorage.setItem(storageKey,JSON.stringify(value))
  frozen.value=value
}
function clearFrozen(){localStorage.removeItem(storageKey);frozen.value=null}
async function save(){
  if(props.disabled||saving.value||!mode.value)return
  if(!frozen.value&&(!current.value||(mode.value==='revoke'?!current.value.item.can_revoke:!current.value.item.can_rebind||!chosen.value||!canChoose(chosen.value))))return
  saving.value=true;error.value='';notice.value='';emit('busy',true)
  let committed=false
  try{
    if(!frozen.value){
      const target=chosen.value
      const value:AssociationCorrectionRequest={id:props.id,key:crypto.randomUUID(),revision:current.value!.item.revision,action:mode.value,body:mode.value==='revoke'?{}:{source_revision:props.sourceRevision,target:{type:target!.type,id:target!.id,version:target!.version,project_version:target!.project_version??null}},...(target?{target}:{})}
      writeFrozen(value)
    }
    const pending=frozen.value!
    const result=await correctAssociation(pending)
    if(!alive)return
    const expected=pending.action==='revoke'?'revoked':'accepted'
    if(result.item.id!==props.id||result.item.status!==expected||result.receipt?.candidate_id!==props.id||result.receipt.status!==expected||!Number.isInteger(result.item.revision)||result.item.revision<pending.revision)throw new Error('更正回执未核对完整，原请求保留，请按原请求重试。')
    const receiptTarget=result.receipt.target
    if((result.item.fact_slot??null)!==(result.receipt.fact_slot??null))throw new Error('引用类别回执不一致，原请求保留。')
    if(!receiptTarget||receiptTarget.id!==result.item.target.id||receiptTarget.type!==result.item.target.type||receiptTarget.version!==result.item.target.version||result.receipt.quote_start!==result.item.quote_start||result.receipt.quote_end!==result.item.quote_end)throw new Error('关联证据回执不一致，原请求保留，请重试核对。')
    if(pending.action==='rebind'&&(result.item.target.id!==pending.target?.id||result.item.target.type!==pending.target?.type||result.item.target.version!==pending.target?.version||result.item.binding_origin!=='manual'||result.receipt.source.revision!==pending.body.source_revision))throw new Error('新目标回执不一致，原请求保留，请重试核对。')
    committed=true;current.value=result;clearFrozen();chosen.value=null
    const refreshed=await readCurrent()
    if(!alive)return
    notice.value=refreshed?(current.value?.item.status==='revoked'?'关联已取消，原文与目标记录都保留。':'已读取当前关联；人工选择已记录，没有修改原文或任务状态。'):'操作已提交，当前状态暂未读回，请重新读取。'
    if(refreshed)mode.value=null
    emit('changed')
  }catch(cause){if(alive)error.value=(committed?'操作已提交，本机重试状态清理未完成：':'')+(cause as Error).message}
  finally{if(alive){saving.value=false;emit('busy',false)}}
}
async function reconsider(){
  if(saving.value||!await readCurrent())return
  try{clearFrozen();chosen.value=null;mode.value=null;notice.value='已读取当前关系并放弃本机旧重试请求；已成功的服务端操作不会因此撤销。';emit('changed')}
  catch(cause){error.value='本机请求未能清理：'+(cause as Error).message}
}
onMounted(()=>{
  try{
    const raw=localStorage.getItem(storageKey)
    if(raw){const pending=JSON.parse(raw) as AssociationCorrectionRequest;if(pending.id!==props.id||!pending.key||!['revoke','rebind'].includes(pending.action))throw new Error('本机更正请求身份不完整，请保留后重新核对。');frozen.value=pending;mode.value=pending.action;chosen.value=pending.target||null;emit('editing');void readCurrent()}
  }catch(cause){error.value=(cause as Error).message}
})
onBeforeUnmount(()=>{alive=false;searchGeneration++;if(saving.value)emit('busy',false)})
</script>

<template>
  <div v-if="shown" class="association-correction">
    <div v-if="!mode" class="correction-actions"><button v-if="status==='accepted'" type="button" :disabled="disabled||saving" @click="open('revoke')">取消关联</button><button type="button" :disabled="disabled||saving" @click="open('rebind')">{{status==='revoked'?'重新选择已有目标':'选错了，改到其他已有记录'}}</button></div>
    <section v-show="!!mode" class="correction-editor" aria-label="人工更正关联">
      <header><strong>{{mode==='revoke'?'取消这条关联':'更正关联目标'}}</strong><button type="button" :disabled="saving" @click="mode=null">收起</button></header>
      <p v-if="loading">正在读取当前关系…</p>
      <template v-if="current">
        <blockquote>{{current.item.quote}}</blockquote><p>原目标：{{targetLabel(current.item.target)}}</p>
        <AssociationTargetPreview :target="current.item.target"/><p v-if="!current.item.target.available" class="correction-warning">原目标已归档、删除或暂不可用；取消关联不会删除任何事实。</p>
        <p v-if="mode==='revoke'">只撤销这段原文与目标的关系，原文与目标记录均保留。旧版本来源也可以取消。</p>
        <p v-if="mode==='rebind'&&!current.item.can_rebind" class="correction-warning">原文依据已变化、不可用或本关系不可更正。可以核对原记录；已确认的旧关系仍可取消。</p>
        <form v-if="mode==='rebind'&&current.item.can_rebind" class="correction-search" @submit.prevent="search()"><label>查找同类已有记录<input v-model="query" :disabled="!!frozen||saving" maxlength="200" placeholder="输入中文名称或关键词"/></label><button type="submit" :disabled="!!frozen||saving||searching">{{searching?'搜索中…':'搜索'}}</button></form>
        <p v-if="searchError" class="correction-error" role="alert">{{searchError}}</p>
        <div v-if="mode==='rebind'&&current.item.can_rebind&&!frozen" class="correction-options"><button v-for="target in options" :key="target.type+target.id" type="button" :disabled="saving||!canChoose(target)" :class="{selected:chosen?.id===target.id&&chosen?.type===target.type}" :aria-pressed="chosen?.id===target.id&&chosen?.type===target.type" @click="chosen=target"><strong>{{targetLabel(target)}}</strong><small v-if="target.type!=='project'&&target.type!=='task'">{{associationTargetDetails(target)}}</small><small v-if="target.project_title">所属项目：{{target.project_title}}</small><small v-if="!canChoose(target)">已归档、版本变化或暂不可用，请换一项。</small></button><p v-if="!searching&&!options.length&&!searchError">本页没有可选记录，可换关键词或继续下一页。</p><small v-if="unavailableOmitted">本页另有 {{unavailableOmitted}} 条记录因归档或所属项目不可用而未列入；总匹配数包含这些记录。</small><button v-if="hasMore&&nextCursor" type="button" :disabled="searching" @click="search(nextCursor)">下一页 · 共 {{total}} 条匹配</button></div>
        <p v-if="chosen||frozen?.target" class="correction-choice">新目标：{{targetLabel(frozen?.target||chosen)}}。保存后替代旧目标关联，不改变任何目标内容、任务状态或账目金额。</p>
      </template>
      <AssociationTargetPreview v-if="chosen||frozen?.target" :target="(frozen?.target||chosen)!"/>
      <p v-if="frozen">原请求已保存在本机；重试沿用同一请求，不重复创建关联。</p>
      <div class="correction-actions"><button type="button" :disabled="disabled||saving||loading||(!frozen&&(!current||(mode==='revoke'?!current.item.can_revoke:!current.item.can_rebind||!chosen)))" @click="save">{{saving?'保存中…':frozen?'按原请求重试':mode==='revoke'?'确认取消关联':'确认改到新目标'}}</button><button v-if="frozen" type="button" :disabled="saving||loading" @click="reconsider">重新核对并放弃旧重试</button><button v-else-if="error" type="button" :disabled="loading" @click="readCurrent">重新读取关系</button></div>
    </section>
    <p v-if="error" class="correction-error" role="alert">{{error}}</p><p v-if="notice" role="status">{{notice}}</p>
  </div>
</template>

<style scoped>
.association-correction{display:grid;gap:var(--space-2);font-size:var(--text-sm);color:var(--ink-2)}
.correction-actions{display:flex;flex-wrap:wrap;gap:var(--space-2)}
.association-correction button{font:inherit;font-size:var(--text-xs);padding:var(--space-2);border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface);color:var(--accent);cursor:pointer}
.association-correction button:disabled{opacity:.5;cursor:default}
.correction-editor{display:grid;gap:var(--space-3);padding:var(--space-3);border:1px solid var(--line);border-radius:var(--radius-md);background:var(--surface-2)}
.correction-editor header{display:flex;justify-content:space-between;gap:var(--space-2);align-items:center}
.association-correction p{margin:0;line-height:var(--leading-ui)}
.correction-editor blockquote{margin:0;padding-left:var(--space-3);border-left:2px solid var(--line-strong);white-space:pre-wrap;overflow-wrap:anywhere;line-height:var(--leading-read)}
.correction-search{display:flex;align-items:end;gap:var(--space-2)}
.correction-search label{flex:1;min-width:0;display:grid;gap:var(--space-1);font-size:var(--text-xs)}
.correction-search input{width:100%;min-width:0;box-sizing:border-box;padding:var(--space-2);border:1px solid var(--line);border-radius:var(--radius-sm);font:inherit;background:var(--surface);color:var(--ink)}
.correction-options{display:grid;gap:var(--space-2)}
.correction-options button{text-align:left;display:grid;gap:var(--space-1);color:var(--ink-2)}
.correction-options button.selected{border-color:var(--accent);background:var(--accent-soft)}
.correction-options small{font-size:var(--text-xs);color:var(--ink-3)}
.correction-warning{color:var(--warning)}
.correction-error{color:var(--danger)}
.correction-choice{font-weight:600}
.association-correction :focus-visible{outline:2px solid var(--accent);outline-offset:2px}
</style>
