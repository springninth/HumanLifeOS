<script setup lang="ts">
import {onBeforeUnmount,ref,watch} from 'vue'
import {associationOriginLabel} from './association-origin'
import AssociationCorrection from './AssociationCorrection.vue'
import EvidenceReaderPanel from './EvidenceReaderPanel.vue'
import {associationSources,type AssociationSources} from './record-associations'
import {evidenceDisplay} from './evidence-display'
import {editorHash,validRouteDate} from './route'
import type {AssociationTargetType,UnderstandingSourceAssociation} from './record-understanding'
import type {EvidenceItem} from './knowledge-access'
const props=defineProps<{type:AssociationTargetType;id:string;cursor:number}>()
const expanded=ref(false),loading=ref(false),error=ref(''),result=ref<AssociationSources|null>(null),opened=ref<EvidenceItem|null>(null)
let generation=0,alive=true
const title=(item:UnderstandingSourceAssociation)=>evidenceDisplay(null,item.source.title||'','生活记录').title
function href(item:UnderstandingSourceAssociation){const source=item.source;return source.available&&(source.type==='capture'||validRouteDate(source.date||''))?editorHash(source.type,source.date||'',source.type==='capture'?source.id:undefined,location.hash)+'&understanding=1':undefined}
function read(item:UnderstandingSourceAssociation){const source=item.source,reference={type:source.type,id:source.id,version:String(source.revision)};opened.value={...reference,reference,title:title(item),excerpt:item.quote,date:source.date,date_basis:null,available:source.available,evidence_class:'source_text',source_review_state:source.stale?'changed':'current'}}
async function load(){const current=++generation;loading.value=true;error.value='';opened.value=null;try{const response=await associationSources(props.type,props.id);if(alive&&current===generation)result.value=response}catch(cause){if(alive&&current===generation)error.value=(cause as Error).message}finally{if(alive&&current===generation)loading.value=false}}
function toggle(event:Event){expanded.value=(event.target as HTMLDetailsElement).open;if(expanded.value&&!result.value&&!loading.value)void load()}
watch(()=>[props.type,props.id,props.cursor],()=>{generation++;loading.value=false;result.value=null;opened.value=null;if(expanded.value)void load()})
onBeforeUnmount(()=>{alive=false;generation++})
</script>
<template>
  <details class="source-associations" @toggle="toggle"><summary>引用这条记录的原文依据<template v-if="result">（{{result.source_associations_total}} 条）</template></summary><div v-if="expanded"><p>这里只保留正文引用关系；取消或改绑不会删除账目、物品，也不自动改变物品成本。</p><p v-if="loading" role="status">正在读取原文依据…</p><p v-if="error" role="alert">{{error}} <button type="button" :disabled="loading" @click="load">重试读取</button></p><p v-if="result&&!loading&&!result.source_associations.length">尚无已保存的正文引用。</p><article v-for="item in result?.source_associations||[]" :key="item.candidate_id"><strong>{{title(item)}}</strong><p>{{associationOriginLabel(item)}} · {{item.source.date||'未指定日期'}} · {{item.source.stale?'旧版原文，需对照复核':'当前原文'}} · 来源第 {{item.source.revision}} 版</p><blockquote>{{item.quote}}</blockquote><p v-if="item.target.version_current===false">目标内容已变，关系保留的是确认时的版本。</p><button type="button" @click="read(item)">阅读确认时的原文</button> <a v-if="href(item)" :href="href(item)">在原位置打开当前记录</a><AssociationCorrection :id="item.candidate_id" :status="item.status||'accepted'" :source-revision="item.source.revision" @changed="load" /></article><p v-if="result?.source_associations_has_more">当前只显示最近 {{result.source_associations.length}} / {{result.source_associations_total}} 条，更早依据未在此展开。</p><EvidenceReaderPanel v-if="opened" :evidence="opened" hide-original-location @close="opened=null" /><button v-if="result" type="button" :disabled="loading" @click="load">刷新原文依据</button></div></details>
</template>
<style scoped>
.source-associations{font-size:var(--text-sm);line-height:var(--leading-ui);margin-block:var(--space-3);min-width:0}.source-associations summary{cursor:pointer}.source-associations article{padding-block:var(--space-3);border-top:1px solid var(--line-soft)}.source-associations blockquote{margin:var(--space-2) 0;padding-left:var(--space-3);border-left:2px solid var(--line);white-space:pre-wrap;overflow-wrap:anywhere;font-size:var(--text-read)}.source-associations button,.source-associations a{font-size:var(--text-sm);color:var(--accent)}
</style>
