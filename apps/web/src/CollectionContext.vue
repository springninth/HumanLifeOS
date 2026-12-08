<script setup lang="ts">
import {onUnmounted, reactive, watch} from 'vue'
import {request} from './api'
import MarkdownReader from './MarkdownReader.vue'

type EventItem={id:string;event_date:string;title:string;category:string;body:string;status:string;revision:number}
type RelatedEvent={id:string;title:string;event_date:string}
type FinanceItem={id:string;event_date:string;title:string;kind:string;amount:number;category:string|null;note:string|null;revision:number;directly_linked:boolean;related_events:RelatedEvent[]}
type Kind='events'|'finance'
type Page<T>={kind:Kind;items:T[];total:number;offset:number;limit:number}
type Section<T>={items:T[];total:number;nextOffset:number;loading:boolean;error:string;loaded:boolean;generation:number}

const props=defineProps<{id:string;cursor:number}>()
const emit=defineEmits<{event:[id:string];finance:[date:string,id:string]}>()
const events=reactive<Section<EventItem>>({items:[],total:0,nextOffset:0,loading:false,error:'',loaded:false,generation:0})
const finance=reactive<Section<FinanceItem>>({items:[],total:0,nextOffset:0,loading:false,error:'',loaded:false,generation:0})
const eventStatuses:Record<string,string>={occurred:'已发生',planned:'计划中',changed:'有变更',cancelled:'已取消',unknown:'待核实'}
const financeKinds:Record<string,string>={expense:'支出',income:'收入',transfer:'转账',refund:'退款'}
const money=(amount:number)=>'¥'+Number(amount).toFixed(2)

function reset<T>(section:Section<T>){
  section.generation++
  section.items=[];section.total=0;section.nextOffset=0
  section.loading=false;section.error='';section.loaded=false
}
async function load<T extends {id:string}>(kind:Kind,section:Section<T>){
  if(section.loading)return
  const id=props.id,cursor=props.cursor,offset=section.nextOffset,n=++section.generation
  section.loading=true;section.error=''
  try{
    const result=await request<Page<T>>(`/collections/${encodeURIComponent(id)}/context?kind=${kind}&offset=${offset}&limit=20`)
    if(n!==section.generation||id!==props.id||cursor!==props.cursor)return
    const existing=new Set(section.items.map(item=>item.id))
    for(const entry of result.items){if(!existing.has(entry.id)){section.items.push(entry);existing.add(entry.id)}}
    section.total=result.total
    section.nextOffset=result.items.length?result.offset+result.items.length:result.total
    section.loaded=true
  }catch(e){
    if(n===section.generation&&id===props.id&&cursor===props.cursor)section.error=(e as Error).message||'暂时无法读取。'
  }finally{
    if(n===section.generation)section.loading=false
  }
}
function reload(){reset(events);reset(finance);void load('events',events);void load('finance',finance)}
watch(()=>[props.id,props.cursor],reload,{immediate:true})
onUnmounted(()=>{events.generation++;finance.generation++})
</script>

<template>
  <div class="collection-context">
    <section class="context-section" aria-label="相关活动">
      <header class="context-heading"><h2>相关活动 <small v-if="events.loaded">{{events.total}}</small></h2><p>与这件物品或足迹明确关联的生活事件。</p></header>
      <p v-if="events.loading&&!events.loaded" class="context-state" role="status">正在读取相关活动…</p>
      <p v-if="events.loaded&&!events.items.length&&!events.error" class="context-state">暂无相关活动。编辑已有生活事件时，在“关联物品或足迹”中选择这条记录即可关联。</p>
      <article v-for="entry in events.items" :key="entry.id" class="event-entry">
        <div class="event-date">{{entry.event_date}}</div>
        <div class="event-content"><button type="button" class="entry-title" :disabled="events.loading||!!events.error" @click="emit('event',entry.id)">{{entry.title||'未命名事件'}} <span aria-hidden="true">→</span></button><p class="entry-meta">{{entry.category||'未分类'}} · {{eventStatuses[entry.status]||entry.status||'待核实'}}</p><MarkdownReader v-if="entry.body" :source="entry.body" :show-source="false"/></div>
      </article>
      <p v-if="events.error" class="context-error" role="alert">相关活动暂不可读：{{events.error}} <button type="button" @click="load('events',events)">重试</button></p>
      <p v-else-if="events.loading&&events.loaded" class="context-state" role="status">正在读取更多活动…</p>
      <button v-else-if="events.loaded&&events.nextOffset<events.total" type="button" class="more-button" @click="load('events',events)">加载更多活动</button>
    </section>

    <section class="context-section" aria-label="相关收支">
      <header class="context-heading"><h2>相关收支 <small v-if="finance.loaded">{{finance.total}}</small></h2><p>仅列出明确关联的手填流水；每笔只显示一次，不计算物品总花费。</p></header>
      <p v-if="finance.loading&&!finance.loaded" class="context-state" role="status">正在读取相关收支…</p>
      <p v-if="finance.loaded&&!finance.items.length&&!finance.error" class="context-state">暂无相关收支。编辑已有手填流水时可直接选择这条物品；也可在流水的“关联事项”中关联已属于这条物品的生活事件。</p>
      <article v-for="entry in finance.items" :key="entry.id" class="finance-entry">
        <div class="finance-main"><button type="button" class="entry-title" :disabled="finance.loading||!!finance.error" @click="emit('finance',entry.event_date,entry.id)">{{entry.title||'未命名流水'}} <span aria-hidden="true">→</span></button><p class="entry-meta">{{entry.event_date}} · {{financeKinds[entry.kind]||entry.kind||'未分类'}}<template v-if="entry.category"> · {{entry.category}}</template></p><p v-if="entry.note" class="finance-note">{{entry.note}}</p><p class="relation-note">{{entry.directly_linked?'直接关联这件物品或足迹':'经下列生活事件关联'}}</p><div v-if="entry.related_events?.length" class="related-events"><button v-for="related in entry.related_events" :key="related.id" type="button" :disabled="finance.loading||!!finance.error" @click="emit('event',related.id)">{{related.title||'未命名事件'}} <span>{{related.event_date}}</span></button></div></div>
        <strong class="finance-amount">{{money(entry.amount)}}</strong>
      </article>
      <p v-if="finance.error" class="context-error" role="alert">相关收支暂不可读：{{finance.error}} <button type="button" @click="load('finance',finance)">重试</button></p>
      <p v-else-if="finance.loading&&finance.loaded" class="context-state" role="status">正在读取更多收支…</p>
      <button v-else-if="finance.loaded&&finance.nextOffset<finance.total" type="button" class="more-button" @click="load('finance',finance)">加载更多收支</button>
    </section>
  </div>
</template>

<style scoped>
.collection-context{margin-top:34px;color:var(--ink)}.context-section{border-top:1px solid var(--line);padding:24px 0 28px}.context-heading h2{font-size:var(--text-19);margin:0 0 4px}.context-heading small{margin-left:5px;color:var(--ink-3);font-size:var(--text-xs);font-weight:400}.context-heading p,.context-state{margin:0 0 15px;color:var(--ink-2);font-size:var(--text-sm);line-height:1.7}.context-state{padding:9px 0}.event-entry,.finance-entry{border-top:1px solid var(--line);padding:17px 0}.event-entry{display:grid;grid-template-columns:100px minmax(0,1fr);gap:16px}.event-date{padding-top:3px;color:var(--ink-2);font-size:var(--text-sm);font-variant-numeric:tabular-nums}.event-content,.finance-main{min-width:0}.entry-title{border:0;padding:0;background:transparent;text-align:left;color:var(--ink);font:inherit;font-size:var(--text-lg);font-weight:650;line-height:1.45;cursor:pointer;overflow-wrap:anywhere}.entry-title span{font-weight:400}.entry-title:hover,.related-events button:hover{text-decoration:underline}.entry-title:disabled,.related-events button:disabled{opacity:.65;cursor:default;text-decoration:none}.entry-title:focus-visible,.related-events button:focus-visible,.context-error button:focus-visible,.more-button:focus-visible{outline:2px solid var(--line-strong);outline-offset:4px}.entry-meta{margin:4px 0 9px;color:var(--ink-2);font-size:var(--text-xs);line-height:1.5}.event-content :deep(.markdown-content){font-size:var(--text-md);line-height:1.75;overflow-wrap:anywhere}.event-content :deep(.markdown-reader > :first-child){margin-top:0}.event-content :deep(.markdown-reader > :last-child){margin-bottom:0}.finance-entry{display:grid;grid-template-columns:minmax(0,1fr) auto;gap:18px;align-items:start}.finance-amount{padding-top:1px;white-space:nowrap;font-size:var(--text-xl);color:var(--ink);font-variant-numeric:tabular-nums}.finance-note{margin:5px 0;color:var(--ink-2);font-size:var(--text-sm);white-space:pre-wrap;overflow-wrap:anywhere}.relation-note{margin:7px 0 0;color:var(--ink-2);font-size:var(--text-xs)}.related-events{display:flex;flex-wrap:wrap;gap:5px 14px;margin-top:4px}.related-events button{border:0;padding:2px 0;background:transparent;color:var(--ink);font:inherit;font-size:var(--text-xs);text-align:left;cursor:pointer}.related-events span{color:var(--ink-3);font-variant-numeric:tabular-nums}.context-error{margin:14px 0;color:var(--danger);font-size:var(--text-sm)}.context-error button,.more-button{border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface);padding:7px 11px;color:var(--ink);font:inherit;font-size:var(--text-sm);cursor:pointer}.context-error button{margin-left:5px}@media(max-width:600px){.event-entry{grid-template-columns:1fr;gap:3px}.finance-entry{gap:10px}.finance-amount{font-size:var(--text-read)}}
</style>
