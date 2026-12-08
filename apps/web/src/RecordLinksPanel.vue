<script setup lang="ts">
import {computed, onUnmounted, ref, watch} from 'vue'
import {ApiError, mutate, request} from './api'

type RecordType='event'|'finance_manual_record'
type Link={id:string;revision:number;target_type:RecordType;target_id:string;target_title:string;target_date:string|null;target_available:boolean;target_status?:string|null;target_amount?:number|null;target_kind?:string|null;target_note?:string|null}
type Option={id:string;title:string;event_date:string;amount?:number|null;kind?:string|null;status?:string|null;note?:string|null}
const props=withDefaults(defineProps<{type:RecordType;id:string;cursor:number;allowAdd?:boolean}>(),{allowAdd:true})
const emit=defineEmits<{changed:[];openEvent:[id:string];openFinance:[date:string,id:string]}>()
const links=ref<Link[]>([]),loading=ref(false),loaded=ref(false),loadError=ref(''),error=ref(''),notice=ref(''),busy=ref(false)
const pickerOpen=ref(false),query=ref(''),options=ref<Option[]>([]),selectedId=ref(''),searching=ref(false),searched=ref(false),searchError=ref(''),confirmId=ref('')
let objectGeneration=0,loadGeneration=0,searchGeneration=0
const otherType=computed<RecordType>(()=>props.type==='event'?'finance_manual_record':'event')
const isEvent=computed(()=>props.type==='event')
const heading=computed(()=>isEvent.value?'这件事的账目':'关联事项')
const targetName=computed(()=>isEvent.value?'手填流水':'事项')
const selected=computed(()=>options.value.find(item=>item.id===selectedId.value))
const kindLabels:Record<string,string>={expense:'支出',income:'收入',transfer:'转账',refund:'退款'}
const statusLabels:Record<string,string>={occurred:'已发生',planned:'计划中',changed:'有变更',cancelled:'已取消',unknown:'待核实'}
const kindLabel=(kind?:string|null)=>kindLabels[kind||'']||'账目'
const statusLabel=(status?:string|null)=>statusLabels[status||'']||'待核实'
const money=(amount?:number|null)=>amount===null||amount===undefined?'金额暂不可读':'¥'+Number(amount).toFixed(2)
const alreadyLinked=(id:string)=>links.value.some(item=>item.target_id===id)
function current(generation:number,type:RecordType,id:string){return generation===objectGeneration&&props.type===type&&props.id===id}
async function load(){
  const n=++loadGeneration,g=objectGeneration,type=props.type,id=props.id,cursor=props.cursor
  loading.value=true;loadError.value=''
  try{
    const result=await request<{items:Link[];scope:string}>(`/record-links?type=${type}&id=${encodeURIComponent(id)}`)
    if(n!==loadGeneration||!current(g,type,id)||cursor!==props.cursor)return
    links.value=result.items;loaded.value=true
  }catch(e){if(n===loadGeneration&&current(g,type,id)&&cursor===props.cursor)loadError.value=(e as Error).message}
  finally{if(n===loadGeneration&&current(g,type,id))loading.value=false}
}
watch(()=>[props.type,props.id] as const,()=>{
  objectGeneration++;loadGeneration++;searchGeneration++
  links.value=[];loaded.value=false;loading.value=false;loadError.value='';error.value='';notice.value='';busy.value=false
  pickerOpen.value=false;query.value='';options.value=[];selectedId.value='';searching.value=false;searched.value=false;searchError.value='';confirmId.value=''
  if(props.id)void load()
},{immediate:true})
watch(()=>props.cursor,()=>{
  searchGeneration++;searching.value=false
  if(props.id)void load()
})
watch(query,()=>{searchGeneration++;searching.value=false;searched.value=false;options.value=[];selectedId.value='';searchError.value=''})
onUnmounted(()=>{objectGeneration++;loadGeneration++;searchGeneration++})
async function search(){
  const q=query.value.trim()
  if(busy.value||!q)return
  if(q.length>100){searchError.value='标题搜索最多输入 100 字。';return}
  const n=++searchGeneration,g=objectGeneration,type=props.type,id=props.id,cursor=props.cursor,target=otherType.value
  searching.value=true;searchError.value='';searched.value=false;options.value=[];selectedId.value=''
  try{
    const result=await request<{items:Option[]}>(`/record-links/options?type=${target}&q=${encodeURIComponent(q)}&limit=20`)
    if(n!==searchGeneration||!current(g,type,id)||cursor!==props.cursor||query.value.trim()!==q)return
    options.value=result.items;searched.value=true
  }catch(e){if(n===searchGeneration&&current(g,type,id)&&cursor===props.cursor)searchError.value=(e as Error).message}
  finally{if(n===searchGeneration&&current(g,type,id))searching.value=false}
}
async function add(){
  const option=selected.value
  if(!option||busy.value||alreadyLinked(option.id)||!props.allowAdd)return
  const g=objectGeneration,type=props.type,id=props.id,target=otherType.value
  busy.value=true;error.value='';notice.value=''
  try{
    await mutate('/record-links','POST',{left_type:type,left_id:id,right_type:target,right_id:option.id})
    if(!current(g,type,id))return
    notice.value='已关联，之后可以从这里往返查看。账目金额没有改变。';confirmId.value='';emit('changed');void load()
  }catch(e){if(current(g,type,id))error.value=e instanceof ApiError&&e.status===412?'关联已经发生变化。你的搜索和选择仍保留，请先刷新当前关联，再核对。':'关联未完成，搜索和选择仍保留：'+(e as Error).message}
  finally{if(current(g,type,id))busy.value=false}
}
async function unlink(link:Link){
  if(busy.value||confirmId.value!==link.id)return
  const g=objectGeneration,type=props.type,id=props.id
  busy.value=true;error.value='';notice.value=''
  try{
    await mutate('/record-links/'+encodeURIComponent(link.id),'DELETE',{},link.revision)
    if(!current(g,type,id))return
    notice.value='已解除关联，事项和账目都保留，金额没有改变。';confirmId.value='';emit('changed');void load()
  }catch(e){if(current(g,type,id))error.value=e instanceof ApiError&&e.status===412?'这条关联已经发生变化。请先刷新当前关联，核对后再解除。':'解除未完成：'+(e as Error).message}
  finally{if(current(g,type,id))busy.value=false}
}
function open(link:Link){
  if(!link.target_available||busy.value)return
  if(link.target_type==='event')emit('openEvent',link.target_id)
  else if(link.target_date)emit('openFinance',link.target_date,link.target_id)
}
</script>

<template>
  <section class="record-links" :aria-label="heading">
    <div class="heading"><h2>{{heading}}</h2><button v-if="allowAdd" type="button" :disabled="busy" :aria-expanded="pickerOpen" @click="pickerOpen=!pickerOpen">{{pickerOpen?'收起关联选择':'关联已有'+targetName}}</button></div>
    <p class="help">把同一件事与已有账目连起来；关联不会修改金额，也不会重复计入财务汇总。</p>
    <p v-if="loading" class="help" role="status">正在读取关联…</p>
    <p v-if="loadError" class="error" role="alert">关联暂不可读：{{loadError}} <button type="button" :disabled="busy" @click="load">重试</button></p>
    <p v-else-if="loaded&&!loading&&!links.length" class="help">{{isEvent?'这件事还没有关联手填流水。':'这笔流水还没有关联事项。'}}</p>
    <ul v-if="links.length" class="link-list">
      <li v-for="link in links" :key="link.id">
        <div class="link-content"><strong>{{link.target_title||'原记录标题暂不可读'}}</strong><p>{{link.target_date||'日期暂不可读'}} · <template v-if="isEvent">{{kindLabel(link.target_kind)}} · {{money(link.target_amount)}}</template><template v-else>{{statusLabel(link.target_status)}}</template></p><p v-if="link.target_note" class="note">{{link.target_note}}</p><p v-if="!link.target_available" class="unavailable">原记录已移除或暂不可用，仍可解除这条关联。</p></div>
        <div class="actions"><button v-if="link.target_available&&(link.target_type==='event'||link.target_date)" type="button" :disabled="busy" @click="open(link)">{{isEvent?'查看这笔流水':'打开事项'}} →</button><button type="button" :disabled="busy" @click="confirmId=confirmId===link.id?'':link.id">解除关联</button></div>
        <div v-if="confirmId===link.id" class="confirm" role="alert"><p>解除这条关联？事项和账目都保留，金额不会改变。</p><div class="actions"><button type="button" :disabled="busy" @click="unlink(link)">确认解除</button><button type="button" :disabled="busy" @click="confirmId=''">取消</button></div></div>
      </li>
    </ul>
    <div v-if="pickerOpen&&allowAdd" class="picker">
      <form class="search" @submit.prevent="search"><label>按{{targetName}}标题搜索<input v-model="query" maxlength="100" :disabled="busy" :placeholder="isEvent?'例如：买书、聚餐':'例如：旅行、体检'" /></label><button type="submit" :disabled="busy||searching||!query.trim()">{{searching?'搜索中…':'搜索'}}</button></form>
      <p v-if="!searched&&!searching&&!searchError" class="help">输入标题中的文字并点击搜索，最多显示 20 条。也可换个关键词查找。</p>
      <p v-if="searchError" class="error" role="alert">搜索未完成：{{searchError}}</p>
      <p v-if="searched&&!options.length" class="help" role="status">没有找到标题包含“{{query.trim()}}”的{{targetName}}。请换个关键词。</p>
      <p v-else-if="searched" class="help" role="status">找到 {{options.length}} 条{{options.length===20?'（最多显示 20 条）':''}}，请选择要关联的记录。</p>
      <div class="options"><label v-for="option in options" :key="option.id" class="option"><input v-model="selectedId" type="radio" :name="'record-link-'+type+'-'+id" :value="option.id" :disabled="busy||alreadyLinked(option.id)"/><span><strong>{{option.title}}</strong><small>{{option.event_date}} · <template v-if="isEvent">{{kindLabel(option.kind)}} · {{money(option.amount)}}</template><template v-else>{{statusLabel(option.status)}}</template><template v-if="alreadyLinked(option.id)"> · 已关联</template></small><small v-if="option.note" class="note">{{option.note}}</small></span></label></div>
      <button v-if="options.length" class="primary" type="button" :disabled="busy||!selected||alreadyLinked(selected.id)" @click="add">{{busy?'处理中…':'关联所选'+targetName}}</button>
    </div>
    <p v-if="notice" class="success" role="status">{{notice}}</p>
    <p v-if="error" class="error" role="alert">{{error}} <button type="button" :disabled="busy" @click="load">刷新当前关联</button></p>
  </section>
</template>

<style scoped>
.record-links{min-width:0;padding:24px 0;border-top:1px solid var(--line);color:var(--ink)}.heading{display:flex;justify-content:space-between;align-items:center;gap:16px;flex-wrap:wrap}.heading h2{font-size:var(--text-19);margin:0}.record-links button{border:1px solid var(--line-strong);border-radius:var(--radius-sm);padding:7px 11px;color:var(--ink-2);background:var(--surface);cursor:pointer;font:inherit;font-size:var(--text-xs)}.record-links button:disabled{opacity:.55;cursor:default}.help,.link-content p,.confirm p{font-size:var(--text-xs);line-height:1.6;color:var(--ink-2);margin:7px 0}.link-list{list-style:none;padding:0;margin:14px 0}.link-list li{display:flex;justify-content:space-between;gap:12px;flex-wrap:wrap;padding:13px 0;border-bottom:1px solid var(--line)}.link-content{min-width:0;flex:1 1 220px}.link-content strong,.option strong{font-size:var(--text-md);overflow-wrap:anywhere}.actions{display:flex;gap:8px;align-items:center;flex-wrap:wrap}.note{white-space:pre-wrap;overflow-wrap:anywhere}.unavailable{color:var(--ink-2)!important}.confirm{width:100%;padding:12px;background:var(--warning-bg);border-radius:var(--radius-sm)}.picker{margin-top:14px;padding:15px;border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--success-bg)}.search{display:flex;align-items:flex-end;gap:10px}.search label{display:grid;gap:6px;flex:1;min-width:0;font-size:var(--text-xs)}.search input{box-sizing:border-box;min-width:0;width:100%;padding:9px;border:1px solid var(--line-strong);border-radius:var(--radius-sm);background:var(--surface);color:inherit;font:inherit}.options{display:grid;gap:8px;margin:10px 0}.option{display:flex;gap:9px;padding:10px;border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface);min-width:0}.option>span{min-width:0}.option small{display:block;font-size:var(--text-xs);line-height:1.6;color:var(--ink-2);margin-top:3px}.option input{align-self:flex-start;margin-top:3px;flex:none}.record-links .primary{background:var(--accent);border-color:var(--line-strong);color:var(--on-accent)}.error{font-size:var(--text-xs);line-height:1.7;color:var(--danger)}.success{font-size:var(--text-xs);line-height:1.7;color:var(--ink-2)}@media(max-width:650px){.search{align-items:stretch;flex-direction:column}.search button{align-self:flex-start}.link-list li{display:block}.actions{margin-top:8px}}
</style>
