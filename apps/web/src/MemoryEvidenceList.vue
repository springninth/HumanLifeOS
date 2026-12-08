<script setup lang="ts">
import {computed,onBeforeUnmount,ref,watch} from 'vue'
import {readMemoryEvidence,memoryEvidenceStateLabel,type MemoryEvidenceItem,type MemoryEvidenceSummary} from './memory-evidence'
import {evidenceDisplay} from './evidence-display'
import {knowledgeTypeLabel} from './knowledge-display'
import EvidenceReaderPanel from './EvidenceReaderPanel.vue'
import type {EvidenceItem,EvidenceReference} from './knowledge-access'
const props=defineProps<{memoryId:string;revision:number;summary:MemoryEvidenceSummary;contextSource?:EvidenceReference|null}>()
const emit=defineEmits<{open:[item:EvidenceItem];refreshed:[]}>()
const expanded=ref(false),loading=ref(false),error=ref(''),notice=ref(''),items=ref<MemoryEvidenceItem[]>([]),total=ref(0),nextOffset=ref<number|null>(null),hasMore=ref(false),loadedRevision=ref<number|null>(null)
const opened=ref<{id:string;evidence:EvidenceItem}|null>(null)
let generation=0,alive=true
const heading=computed(()=>`查看依据：${props.summary.current} 份有效 · ${props.summary.needs_review} 份需复核 · ${props.summary.unavailable} 份不可用`)
const title=(item:MemoryEvidenceItem)=>evidenceDisplay(null,item.source_title||'',knowledgeTypeLabel(item.source_reference.type)).title
const contextUses=(item:MemoryEvidenceItem)=>props.contextSource?.type===item.source_reference.type&&props.contextSource.id===item.source_reference.id&&props.contextSource.version===item.source_reference.version
async function load(offset=0){
  const current=++generation
  loading.value=true;error.value=''
  if(!offset){items.value=[];nextOffset.value=null;hasMore.value=false;opened.value=null}
  try{
    const result=await readMemoryEvidence(props.memoryId,offset)
    if(!alive||current!==generation)return
    if(result.memory_id!==props.memoryId)throw new Error('依据身份未核对，请重新读取。')
    if(offset&&loadedRevision.value!==null&&loadedRevision.value!==result.memory_revision){notice.value='记忆版本已有变化，已从头读取当前依据。';await load();return}
    if(result.memory_revision!==props.revision)notice.value='记忆版本已有变化，正在同步原句与依据数量。'
    loadedRevision.value=result.memory_revision
    items.value=offset?Array.from(new Map([...items.value,...result.items].map(item=>[item.id,item])).values()):result.items
    total.value=result.total;nextOffset.value=result.next_offset;hasMore.value=result.has_more
    emit('refreshed')
  }catch(cause){if(alive&&current===generation)error.value=(cause as Error).message}
  finally{if(alive&&current===generation)loading.value=false}
}
function toggle(event:Event){expanded.value=(event.target as HTMLDetailsElement).open;if(expanded.value&&loadedRevision.value===null&&!loading.value)void load()}
function open(item:MemoryEvidenceItem){
  const reference=item.source_reference
  opened.value={id:item.id,evidence:{...reference,reference,title:title(item),excerpt:item.quote||'',date:item.source_date,date_basis:item.source_date?'source_date':null,available:!['missing','deleted'].includes(item.source_review_state),evidence_class:'source_text',source_review_state:item.source_review_state}}
}
watch(()=>[props.memoryId,props.revision] as const,()=>{
  if(loadedRevision.value===props.revision){notice.value='';return}
  generation++;loading.value=false;error.value='';items.value=[];loadedRevision.value=null;nextOffset.value=null;hasMore.value=false;notice.value='';opened.value=null
  if(expanded.value)void load()
})
onBeforeUnmount(()=>{alive=false;generation++})
</script>

<template>
  <details class="memory-evidence" @toggle="toggle">
    <summary>{{heading}}</summary>
    <section v-if="expanded" aria-label="这句话的原文依据">
      <div class="evidence-controls"><small>共 {{summary.total}} 份依据，来自 {{summary.sources}} 个来源版本。状态按读取时核对，新增依据后可刷新。</small><button type="button" :disabled="loading" @click="load()">刷新依据</button></div>
      <p v-if="notice" role="status">{{notice}}</p><p v-if="error" class="evidence-error" role="alert">{{error}} <button type="button" :disabled="loading" @click="load()">重新读取</button></p>
      <template v-for="item in items" :key="item.id"><article class="evidence-row">
        <header><strong>{{title(item)}}</strong><span :class="{'needs-review':item.source_review_state!=='current'}">{{memoryEvidenceStateLabel(item.source_review_state)}}</span></header>
        <p>{{item.source_date||'未指定日期'}} · {{knowledgeTypeLabel(item.source_reference.type)}} · {{item.origin==='primary'?'原主来源':item.origin==='automatic'?'自动补充的依据':'后来人工确认的依据'}}</p>
        <blockquote v-if="item.quote">{{item.quote}}</blockquote><p v-else>这份依据未留存具体片段，可阅读对应记录。</p>
        <small v-if="contextUses(item)">当前可信背景使用这份有效来源。</small>
        <button type="button" :aria-expanded="opened?.id===item.id" @click="open(item)">阅读保存时的原文</button>
      </article>
      <EvidenceReaderPanel v-if="opened&&opened.id===item.id" :evidence="opened.evidence" :label="knowledgeTypeLabel(item.source_reference.type)" @close="opened=null" @open="emit('open',$event)" /></template>
      <p v-if="loading" role="status">正在核对原文依据…</p><p v-else-if="!items.length&&!error">目前没有可读取的依据条目。</p>
      <div class="evidence-controls"><small v-if="items.length">已显示 {{items.length}} / {{total}} 份依据。</small><button v-if="hasMore&&nextOffset!==null" type="button" :disabled="loading" @click="load(nextOffset)">下一页依据</button></div>
    </section>
  </details>
</template>

<style scoped>
.memory-evidence{margin-top:var(--space-2);color:var(--ink-2);font-size:var(--text-sm)}
.memory-evidence summary{cursor:pointer;line-height:var(--leading-ui)}
.memory-evidence section{display:grid;gap:var(--space-3);padding-top:var(--space-3)}
.evidence-controls{display:flex;align-items:baseline;justify-content:space-between;flex-wrap:wrap;gap:var(--space-2)}
.memory-evidence small{font-size:var(--text-xs);color:var(--ink-3);line-height:var(--leading-ui)}
.memory-evidence button{border:0;border-radius:var(--radius-sm);padding:var(--space-1) var(--space-2);background:transparent;color:var(--accent);font:inherit;font-size:var(--text-sm);cursor:pointer;text-align:left}
.memory-evidence button:disabled{opacity:.5;cursor:default}
.evidence-row{display:grid;gap:var(--space-2);padding:var(--space-3) 0;border-top:1px solid var(--line-soft)}
.evidence-row header{display:flex;align-items:baseline;flex-wrap:wrap;gap:var(--space-2)}
.evidence-row strong{font-size:var(--text-md);color:var(--ink)}
.evidence-row span{font-size:var(--text-xs);color:var(--ink-3)}
.evidence-row .needs-review{color:var(--warning)}
.memory-evidence p{margin:0;font-size:var(--text-sm);line-height:var(--leading-ui)}
.memory-evidence blockquote{margin:0;padding-left:var(--space-3);border-left:2px solid var(--line-strong);white-space:pre-wrap;overflow-wrap:anywhere;font-size:var(--text-read);line-height:var(--leading-read)}
.memory-evidence .evidence-error{color:var(--danger)}
.memory-evidence :focus-visible{outline:2px solid var(--accent);outline-offset:2px}
</style>
