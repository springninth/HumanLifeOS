<script setup lang="ts">
import {computed,onBeforeUnmount,ref,watch} from 'vue'
import {semanticStatus,semanticControl,type SemanticStatus} from './knowledge-access'
import {knowledgeTypeLabel} from './knowledge-display'
const props=defineProps<{active:boolean}>()
const status=ref<SemanticStatus|null>(null),loading=ref(false),saving=ref(false),error=ref('')
const pending=ref<{body:{enabled:boolean;rebuild?:boolean};key:string}|null>(null)
try{const stored=localStorage.getItem('djlife:semantic-control');if(stored){const value=JSON.parse(stored);if(typeof value.key==='string'&&typeof value.body?.enabled==='boolean')pending.value=value}}catch{}
let alive=true,generation=0,timer:ReturnType<typeof setTimeout>|null=null
const label=computed(()=>!status.value?'状态待读取':({disabled:'尚未开启',indexing:'正在同步',ready:'可用',partial:'部分资料可用',failed:'暂不可用'}[status.value.state]))
function clear(){if(timer)clearTimeout(timer);timer=null}
function schedule(){clear();if(alive&&props.active&&status.value?.enabled)timer=setTimeout(()=>void load(),10000)}
async function load(){
  if(loading.value||saving.value)return
  const n=generation;loading.value=true
  try{const result=await semanticStatus();if(alive&&n===generation){status.value=result;if(!pending.value)error.value=''}}
  catch(cause){if(alive&&n===generation)error.value=(cause as Error).message}
  finally{if(alive&&n===generation){loading.value=false;schedule()}}
}
async function control(enabled:boolean,rebuild=false){
  if(saving.value||loading.value)return
  if(!pending.value)pending.value={body:{enabled,...(rebuild?{rebuild:true}:{})},key:crypto.randomUUID()}
  const request=pending.value;saving.value=true;error.value='';clear()
  try{localStorage.setItem('djlife:semantic-control',JSON.stringify(request))}catch{error.value='浏览器未能保存操作请求，刷新前请先核对状态。'}
  try{const result=await semanticControl(request.body,request.key);if(alive){status.value=result;pending.value=null;try{localStorage.removeItem('djlife:semantic-control')}catch{}}}
  catch(cause){if(alive)error.value='操作结果尚未核对，可按原请求重试：'+(cause as Error).message}
  finally{if(alive){saving.value=false;schedule()}}
}
watch(()=>props.active,active=>{generation++;loading.value=false;clear();if(active)void load()},{immediate:true})
onBeforeUnmount(()=>{alive=false;generation++;clear()})
</script>
<template>
  <details class="evidence-semantic-status"><summary>本机按意思查找：{{label}}</summary><p>开启后在本机为已接入资料建立可重建的搜索索引，并在后台更新。不使用 GPT token，不外传正文，不改变原记录。</p><p v-if="status&&!status.last_scan_at">尚未完成首次扫描；当前计数不能说明正式资料为空。</p><p v-if="status?.last_scan_at">已索引 {{status.counts.indexed}} / {{status.counts.documents}} 份当前资料；{{status.counts.pending}} 份待同步，{{status.counts.failed}} 份失败。最近扫描：{{status.last_scan_at}}。</p><p v-if="status&&!status.runtime.configured">本机模型或运行环境尚未就绪，按意思找与综合查找暂不可用；仍可按原词浏览。</p><p v-if="status?.message">{{status.message}}</p><p v-if="error" role="alert">{{error}}</p><p><button v-if="pending" type="button" :disabled="saving||loading" @click="control(pending.body.enabled,!!pending.body.rebuild)">按原请求重试操作</button><template v-else-if="status"><button type="button" :disabled="saving||loading" @click="control(!status.enabled)">{{saving?'正在保存…':status.enabled?'关闭后台索引':'开启本机索引'}}</button> <button v-if="status.enabled" type="button" :disabled="saving||loading" @click="control(true,true)">重建索引 / 重试失败资料</button></template> <button type="button" :disabled="saving||loading" @click="load">{{loading?'正在读取…':'刷新状态'}}</button></p><small>语义索引覆盖已登记的当前版本；不搜索未接入目录、未保留的历史版本或图片 OCR。观测只使用结构汇总。重建仅清理派生索引，原文、记忆和事实保留。</small><details v-if="status?.by_type.length"><summary>各来源覆盖</summary><p v-for="item in status.by_type" :key="item.type">{{knowledgeTypeLabel(item.type)}}：{{item.indexed}} / {{item.documents}} 份已索引，{{item.pending}} 份待同步，{{item.failed}} 份失败。</p></details>
  </details>
</template>
<style scoped>
.evidence-semantic-status{font-size:var(--text-sm);line-height:var(--leading-ui);color:var(--ink-2);padding-block:var(--space-3);border-bottom:1px solid var(--line)}
.evidence-semantic-status summary{cursor:pointer}.evidence-semantic-status p{margin-block:var(--space-2)}.evidence-semantic-status small{font-size:var(--text-xs)}
</style>
