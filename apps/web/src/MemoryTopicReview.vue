<script setup lang="ts">
import {computed,nextTick,onBeforeUnmount,ref,watch} from 'vue'
import {knowledgeQuery,type EvidenceItem,type EvidencePage} from './knowledge-access'
import {knowledgeTypeLabel,dateBasisLabel} from './knowledge-display'
import EvidenceReaderPanel from './EvidenceReaderPanel.vue'
const props=defineProps<{topic:string}>()
const emit=defineEmits<{open:[item:EvidenceItem];close:[]}>()
const items=ref<EvidenceItem[]>([]),page=ref<EvidencePage|null>(null),loading=ref(false),error=ref('')
let generation=0,alive=true
const selected=ref<EvidenceItem|null>(null),heading=ref<HTMLElement|null>(null)
const sourceLabel=(type:string)=>type==='memory'?'已形成的认识':type==='source_file'?'文件登记元数据':knowledgeTypeLabel(type)
const groups=computed(()=>{
  const periods=new Map<string,EvidenceItem[]>()
  for(const item of items.value){const period=item.date&&/^\d{4}-\d{2}-\d{2}$/.test(item.date)?item.date.slice(0,7):'未注明日期';const group=periods.get(period)||[];group.push(item);periods.set(period,group)}
  return [...periods.entries()].sort(([a],[b])=>a==='未注明日期'?1:b==='未注明日期'?-1:b.localeCompare(a))
})
async function load(more=false){
  if(more&&(!page.value?.next_cursor||loading.value))return
  const current=++generation,topic=props.topic,cursor=more?page.value?.next_cursor:undefined
  loading.value=true;error.value=''
  if(!more){items.value=[];page.value=null}
  try{const result=await knowledgeQuery({q:topic,match:'literal',include_undated:true,include_unavailable:false,limit:20,budget_chars:12000,...(cursor?{cursor}:{})})
    if(alive&&current===generation){items.value=more?[...items.value,...result.items]:result.items;page.value=result}}
  catch(cause){if(alive&&current===generation)error.value=(cause as Error).message}
  finally{if(alive&&current===generation)loading.value=false}
}
watch(()=>props.topic,()=>{selected.value=null;void load();void nextTick(()=>heading.value?.focus())},{immediate:true})
onBeforeUnmount(()=>{alive=false;generation++})
</script>
<template>
  <section class="topic-review" aria-label="主题回看">
    <div v-show="!selected" class="topic-results"><header><div><h2 ref="heading" tabindex="-1">主题：{{topic}}</h2><p>按资料日期排列关键词匹配项，摘要为资料预览；结果不代表完整历史。</p></div><button type="button" class="text-button" @click="emit('close')">返回近况</button></header>
    <p v-if="page" class="topic-coverage">匹配 {{page.total}} 条 · 已载入 {{items.length}} 条<span v-if="page.omitted_budget"> · 部分摘要受长度限制，继续读取可查看更多</span></p>
    <p v-if="error" role="alert" class="topic-error">主题资料读取失败：{{error}} <button type="button" class="text-button" @click="load(false)">重新查询</button></p>
    <p v-else-if="loading&&!page">正在查找资料…</p>
    <p v-else-if="page&&!items.length">没有找到匹配资料。可尝试其他关键词或使用全局搜索。</p>
    <section v-for="[period,records] in groups" :key="period" class="topic-period">
      <h3>{{period}}</h3>
      <article v-for="item in records" :key="item.reference.type+':'+item.reference.id+':'+item.reference.version" class="topic-record">
        <div><span>{{sourceLabel(item.type)}} · {{item.date||'未注明日期'}}<template v-if="item.date"> · {{dateBasisLabel(item.date_basis)}}</template></span><strong>{{item.title||'未命名资料'}}</strong><p v-if="item.excerpt">{{item.excerpt}}</p></div>
        <button type="button" class="text-button" @click="selected=item">{{item.type==='memory'?'查看认识':item.type==='source_file'?'查看登记':'阅读资料'}}</button>
      </article>
    </section>
    <button v-if="page?.has_more" type="button" class="secondary" :disabled="loading" @click="load(true)">{{loading?'读取中…':'继续读取匹配资料'}}</button></div>
    <EvidenceReaderPanel v-if="selected" :evidence="selected" @close="selected=null" @open="emit('open',$event)"/>
  </section>
</template>
<style scoped>
.topic-review{display:grid;gap:var(--space-4);padding:var(--space-5);border:1px solid var(--line-soft);border-radius:var(--radius-md);background:var(--surface)}
.topic-results{display:grid;gap:var(--space-4)}
.topic-review header{display:flex;align-items:start;justify-content:space-between;gap:var(--space-3)}
.topic-review h2,.topic-review h3,.topic-review p{margin:0}
.topic-review h2{font-size:var(--text-lg)}.topic-review h3{font-size:var(--text-sm);color:var(--ink-2)}
.topic-review header p,.topic-coverage,.topic-review>p{margin-top:var(--space-2);font-size:var(--text-sm);line-height:1.6;color:var(--ink-3)}
.topic-review .topic-error{color:var(--danger)}
.topic-period{display:grid;gap:var(--space-2)}
.topic-record{display:flex;justify-content:space-between;align-items:start;gap:var(--space-3);padding:var(--space-3) 0;border-top:1px solid var(--line-soft)}
.topic-record div{display:grid;gap:var(--space-2);min-width:0}.topic-record span{font-size:var(--text-xs);color:var(--ink-3)}.topic-record strong,.topic-record p{overflow-wrap:anywhere;line-height:1.6}.topic-record p{font-size:var(--text-sm);color:var(--ink-2);white-space:pre-wrap}
.topic-results>.secondary{justify-self:start}
@media(max-width:760px){.topic-review header,.topic-record{flex-wrap:wrap}.topic-record button{padding-left:0}}
</style>
