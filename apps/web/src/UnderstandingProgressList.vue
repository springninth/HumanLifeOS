<script setup lang="ts">
import {onBeforeUnmount,onMounted,ref,watch} from 'vue'
import {ApiError,request} from './api'
import {recoveryNextAction} from './ai-recovery'
import type {UnderstandingProgressFilter,UnderstandingProgressItem,UnderstandingProgressPage} from './record-understanding'

const props=defineProps<{cursor:number}>()
const emit=defineEmits<{open:[type:'capture'|'journal'|'source',id:string,date:string|null,purpose?:'record'|'memory_history',jobId?:string|null]}>()
const filters:{id:UnderstandingProgressFilter;label:string}[]=[{id:'needs_action',label:'需要处理'},{id:'active',label:'正在进行'},{id:'completed',label:'已完成'},{id:'all',label:'全部'}]
const params=new URLSearchParams(location.hash.split('?')[1]||'')
const filter=ref<UnderstandingProgressFilter>(filters.some(item=>item.id===params.get('progress_filter'))?params.get('progress_filter') as UnderstandingProgressFilter:'needs_action')
const rawOffset=params.get('progress_offset')||''
const offset=ref(/^\d+$/.test(rawOffset)&&Number(rawOffset)<=1000000?Number(rawOffset):0)
const asOf=ref(params.get('progress_as_of')||'')
const result=ref<UnderstandingProgressPage|null>(null),loading=ref(false),error=ref(''),notice=ref('')
let alive=true,generation=0,poll:ReturnType<typeof setTimeout>|null=null
function stopPoll(){if(poll)clearTimeout(poll);poll=null}
function remember(){
  if(!location.hash.startsWith('#review'))return
  const query=new URLSearchParams(location.hash.split('?')[1]||'')
  query.set('kind','understanding');query.set('view','progress');query.set('progress_filter',filter.value)
  if(offset.value)query.set('progress_offset',String(offset.value));else query.delete('progress_offset')
  if(asOf.value)query.set('progress_as_of',asOf.value);else query.delete('progress_as_of')
  query.delete('as_of');query.delete('offset')
  history.replaceState(history.state,'','#review?'+query.toString())
}
function schedule(){
  stopPoll()
  if(alive&&!document.hidden&&offset.value===0&&(result.value?.counts.active||0)>0&&!error.value)poll=setTimeout(()=>void load(true),10000)
}
async function load(quiet=false,recovered=false){
  stopPoll();const current=++generation
  if(!quiet)loading.value=true
  error.value='';remember()
  try{
    const query=new URLSearchParams({filter:filter.value,offset:String(offset.value),limit:'20'})
    if(offset.value>0&&asOf.value)query.set('as_of',asOf.value)
    const data=await request<UnderstandingProgressPage>('/review-inbox/progress?'+query.toString())
    if(!alive||current!==generation)return
    result.value=data;asOf.value=data.as_of;remember()
  }catch(cause){
    if(!alive||current!==generation)return
    result.value=null
    if(cause instanceof ApiError&&cause.code==='REVIEW_INBOX_CHANGED'&&asOf.value&&!recovered){
      offset.value=0;asOf.value='';notice.value='整理进度已更新，已回到第一页。';await load(false,true);return
    }
    error.value=(cause as Error).message
  }finally{if(alive&&current===generation){loading.value=false;schedule()}}
}
function refresh(){offset.value=0;asOf.value='';notice.value='';void load()}
function selectFilter(value:UnderstandingProgressFilter){if(filter.value===value)return;filter.value=value;refresh()}
function turnPage(next:boolean){offset.value=next?result.value?.next_offset??offset.value:Math.max(0,offset.value-(result.value?.limit||20));notice.value='';void load()}
function visibilityChanged(){stopPoll();if(!document.hidden&&offset.value===0&&(result.value?.counts.active||0)>0)void load(true)}
const title=(item:UnderstandingProgressItem)=>item.source_title||item.source.title||'生活记录'
const hasPreview=(item:UnderstandingProgressItem)=>!!item.source_excerpt.trim()&&item.source_excerpt.replace(/\s+/g,' ').trim()!==title(item).replace(/\s+/g,' ').trim()
function progressText(item:UnderstandingProgressItem){
  const progress=item.job.progress
  return progress?`已理解 ${progress.succeeded_chunks} / ${progress.total_chunks} 段`:
    item.job.task_group==='completed'?'这版正文已理解':item.job.task_group==='active'?(item.job.status==='queued'?'等待后台整理':'正在理解这版正文'):'这版正文尚未完成理解'
}
function statusText(item:UnderstandingProgressItem){
  const job=item.job
  if(job.lease_state==='expired')return '上次任务状态未按时更新；原文与成功片段保留，可打开原记录主动恢复。'
  if(job.pause_reason==='authorization_required')return '长文等待主动授权，尚未继续调用模型。'
  if(job.pause_reason==='budget_exhausted')return '本轮预算已用完；成功片段保留，继续时只处理未完成段。'
  if(job.pause_reason==='cancelled')return '任务已取消；如仍需要，可在原记录主动继续。'
  if(job.task_group==='completed')return item.pending_counts.total?`还有 ${item.pending_counts.total} 条建议待核对，理解完成不代表已登记。`:'没有待核对建议；可能未产生可登记建议，或建议已处理。'
  if(job.task_group==='active')return job.status==='queued'?'任务已排队，可继续写作或稍后查看。':'正在后台理解，离开页面不会重复提交。'
  return recoveryNextAction(job.recovery)||job.message||'本轮尚未完成，请打开原记录查看恢复方式。'
}
function actionText(item:UnderstandingProgressItem){return item.job.task_group==='active'?'查看理解进度':item.job.task_group==='completed'?'查看整理结果':'打开记录处理'}
watch(()=>props.cursor,()=>{if(offset.value===0)void load(true);else notice.value='有新变化，可刷新回第一页查看最新进度。'})
onMounted(()=>{void load();document.addEventListener('visibilitychange',visibilityChanged)})
onBeforeUnmount(()=>{alive=false;generation++;stopPoll();document.removeEventListener('visibilitychange',visibilityChanged)})
defineExpose({refresh})
</script>

<template>
  <section class="understanding-progress" aria-label="正文整理进度">
    <div class="progress-filters" role="group" aria-label="整理任务状态"><button v-for="entry in filters" :key="entry.id" type="button" :class="{active:filter===entry.id}" :aria-pressed="filter===entry.id" @click="selectFilter(entry.id)">{{entry.label}}<span v-if="result">{{result.counts[entry.id]}}</span></button></div>
    <p class="progress-note">只显示已启动、原文仍为当前版本的整理任务；未开启自动理解或尚未启动的记录不算失败。继续或重试需在原记录中主动授权。</p>
    <p v-if="notice" class="progress-note" role="status">{{notice}}</p>
    <p v-if="error" class="error-banner" role="alert">读取进度失败：{{error}} <button type="button" class="text-button" @click="refresh">重新读取</button></p>
    <div class="progress-list" :aria-busy="loading"><header><strong>{{filters.find(item=>item.id===filter)?.label}}</strong><span v-if="result">{{result.total}} 篇记录</span></header>
      <p v-if="loading" class="empty" role="status">正在读取整理进度…</p><p v-else-if="!error&&!result?.items.length" class="empty">当前范围没有整理任务。保存的原文仍保留，可在记录内主动开始理解。</p>
      <article v-for="item in loading?[]:result?.items||[]" :key="item.source.type+':'+item.source.id+':'+item.job.id" class="progress-row">
        <div class="progress-content"><div class="progress-meta"><span>{{item.source.type==='journal'?'日记':'随手记录'}}</span><time v-if="item.source_date">{{item.source_date}}</time><span v-else>未指定日期</span><span>{{progressText(item)}}</span></div><h2>{{title(item)}}</h2><p v-if="hasPreview(item)" class="progress-preview">{{item.source_excerpt}}</p><p class="progress-status">{{statusText(item)}}</p><p v-if="item.pending_counts.total" class="progress-meta">待核对：业务与可选待办 {{item.pending_counts.record}}<template v-if="item.optional_task_count">（待办 {{item.optional_task_count}}）</template> · 记忆 {{item.pending_counts.memory}} · 关联 {{item.pending_counts.association}}<span v-if="item.attention_counts.snoozed||item.attention_counts.dismissed">（含稍后处理或暂不关注）</span></p></div>
        <button type="button" class="secondary" @click="emit('open',item.source.type,item.source.id,item.source_date,item.locator?.purpose,item.locator?.job_id)">{{actionText(item)}}</button>
      </article>
    </div>
    <nav v-if="result&&(offset>0||result.has_more)" class="progress-pagination" aria-label="整理进度分页"><button type="button" class="secondary" :disabled="loading||offset===0" @click="turnPage(false)">上一页</button><span>{{offset+1}}–{{Math.min(offset+result.limit,result.total)}} / {{result.total}} 篇</span><button type="button" class="secondary" :disabled="loading||!result.has_more" @click="turnPage(true)">下一页</button></nav>
  </section>
</template>

<style scoped>
.progress-filters{display:flex;gap:var(--space-1);overflow:auto;border-bottom:1px solid var(--line);background:var(--surface-2)}.progress-filters button{flex:none;padding:var(--space-3);border:0;border-bottom:2px solid transparent;background:transparent;font-size:var(--text-sm);color:var(--ink-2)}.progress-filters button.active{border-bottom-color:var(--ink);color:var(--ink);font-weight:600}.progress-filters span{margin-left:var(--space-2);font-size:var(--text-xs);color:var(--ink-3)}.progress-note{color:var(--ink-3);font-size:var(--text-sm);line-height:var(--leading-ui);margin:var(--space-3) 0}.progress-list{background:var(--surface);border:1px solid var(--line);border-radius:var(--radius-md)}.progress-list header,.progress-row{display:flex;align-items:center;justify-content:space-between;gap:var(--space-5);padding:var(--space-4) var(--space-5)}.progress-list header{font-size:var(--text-sm);color:var(--ink-2);background:var(--surface-2);border-radius:var(--radius-md) var(--radius-md) 0 0}.progress-row{border-top:1px solid var(--line-soft)}.progress-content{min-width:0;flex:1}.progress-meta{display:flex;flex-wrap:wrap;align-items:center;gap:var(--space-3);color:var(--ink-3);font-size:var(--text-xs);line-height:var(--leading-ui);margin:0 0 var(--space-2)}.progress-row h2{font-size:var(--text-lg);line-height:var(--leading-ui);overflow-wrap:anywhere}.progress-preview{color:var(--ink-2);font-size:var(--text-sm);line-height:var(--leading-ui);display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden;overflow-wrap:anywhere;margin:var(--space-2) 0}.progress-status{color:var(--ink-2);font-size:var(--text-sm);line-height:var(--leading-ui);margin:var(--space-2) 0}.progress-row>button{flex:none}.progress-pagination{display:flex;justify-content:center;align-items:center;gap:var(--space-4);margin-top:var(--space-4);font-size:var(--text-xs);color:var(--ink-3)}@media(max-width:680px){.progress-row{align-items:flex-start;flex-direction:column;gap:var(--space-3);padding:var(--space-4)}.progress-row>button{align-self:flex-end}.progress-list header{padding:var(--space-4)}.progress-pagination{gap:var(--space-2);flex-wrap:wrap}}
</style>
