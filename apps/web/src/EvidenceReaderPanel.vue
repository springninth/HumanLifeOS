<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { ApiError } from './api'
import MarkdownReader from './MarkdownReader.vue'
import RichDocumentReader from './RichDocumentReader.vue'
import EvidenceRelationPanel from './EvidenceRelationPanel.vue'
import { withoutRepeatedHeading } from './evidence-display'
import {memoryEvidenceDateLabel,memoryObservationRangeLabel} from './memory-evolution'
import { knowledgeRead, type EvidenceItem, type EvidenceRead, type RelationSnapshot } from './knowledge-access'
import { dateBasisLabel, evidenceAttention, evidenceClassLabel, readableFields, knowledgeTypeLabel, observationRows, sourceFileLink, editorAssetLink, sourceReviewLabel } from './knowledge-display'
const props=defineProps<{ evidence: EvidenceItem; label?: string;hideOriginalLocation?:boolean }>()
const emit=defineEmits<{ close:[]; open:[item:EvidenceItem] }>()
const evidence=ref<EvidenceItem>(props.evidence),readerElement=ref<HTMLElement|null>(null)
type ReaderFrame={evidence:EvidenceItem;item:EvidenceRead|null;text:string;displayStart:number;fragment:boolean;lastRead:{start:number;current:boolean;reset:boolean;fragment:boolean};error:string;versionUnavailable:boolean;scrollY:number;relations?:RelationSnapshot}
const frames=ref<ReaderFrame[]>([]),relationPanel=ref<InstanceType<typeof EvidenceRelationPanel>|null>(null),relationRestore=ref<RelationSnapshot>()
const item=ref<EvidenceRead|null>(null),text=ref(''),loading=ref(false),error=ref(''),versionUnavailable=ref(false)
const displayStart=ref(0),fragmentMode=ref(false),lastRead=ref({start:0,current:false,reset:false,fragment:false})
let generation=0,alive=true
const hitStart=computed(()=>{const hit=evidence.value.match,reference=evidence.value.reference;if(reference?.type!==evidence.value.type||reference.id!==evidence.value.id||reference.version!==evidence.value.version)return null;if(Number.isInteger(reference.start)&&Number.isInteger(reference.end)&&reference.start!>=0&&reference.end!>reference.start!)return reference.start!;return hit&&hit.method!=='literal'&&hit.scope==='text_span'&&Number.isInteger(hit.start)&&Number.isInteger(hit.end)&&hit.start!>=0&&hit.end!>hit.start!?hit.start!:null})
const fields=computed(()=>{
  const values=item.value?.fields||{}
  const status=values.status
  return readableFields(evidence.value.type==='memory'&&status==='retired'?{...values,status:'以前的认识'}:evidence.value.type==='memory'&&status==='active'?{...values,status:'当前认识'}:values)
})
const rich=computed(()=>!fragmentMode.value&&item.value?.content_doc?.type==='doc')
const bodyDisplay=computed(()=>withoutRepeatedHeading(fragmentMode.value?null:item.value?.content_doc,text.value,item.value?.title||evidence.value.title))
const observations=computed(()=>observationRows(item.value?.observations||[]))
const sourceFiles=computed(()=>{
  const values=[...(item.value?.related_references||[]),...(item.value?.assets||[]),...(evidence.value.type==='source_file'&&item.value?[item.value.fields]:[])]
  const files=new Map<string,{url:string;name:string}>()
  for(const value of values){const url=sourceFileLink(value);if(!url)continue;const file=value as Record<string,unknown>;files.set(url,{url,name:String(file.relative_path||(evidence.value.type==='source_file'?item.value?.title:'')||'原始来源文件').split(/[\\/]/).at(-1)||'原始来源文件'})}
  return [...files.values()]
})
const assets=computed(()=>(item.value?.assets||[]).filter(value=>!sourceFileLink(value)&&!!editorAssetLink(value)).map(value=>{const asset=value as Record<string,unknown>;return{url:editorAssetLink(value)!,name:String(asset.name||'正文附件')}}))
const structured=computed(()=>['finance_manual_record','finance_ledger_event','collection','project','task','manual_activity','manictime','manictime_app','steam','health_day','memory','source_file'].includes(evidence.value.type))
const readableText=computed(()=>['collection','project','task','memory','manual_activity','finance_manual_record'].includes(evidence.value.type))
const attention=computed(()=>{
  if(evidence.value.type==='memory'&&!item.value)return ''
  if(evidence.value.type==='memory'&&item.value?.fields.status==='retired')return '以前的认识，保留供回看。'
  return item.value?.current_available===false&&item.value.available?'这份历史版本可阅读；当前对象已删除、归档或不可用。':evidenceAttention(item.value||evidence.value)
})
async function read(start=0,current=false,reset=false,fragment=fragmentMode.value){
  if(loading.value)return
  if(current)relationRestore.value=undefined
  const n=generation
  loading.value=true;error.value='';lastRead.value={start,current,reset,fragment}
  try{
    const reference=item.value?{type:item.value.type,id:item.value.id,version:item.value.version}:evidence.value.reference||{type:evidence.value.type,id:evidence.value.id,version:evidence.value.version}
    const result=await knowledgeRead(reference,start,current)
    if(!alive||n!==generation)return
    if(!current&&result.item.version!==reference.version)throw new Error('返回版本与所选证据不一致，没有替换成最新资料。')
    if(result.item.start!==start)throw new Error('正文分段位置不一致，请重新读取这份资料。')
    if(reset||!item.value||start===0){text.value=result.item.text;displayStart.value=start;fragmentMode.value=fragment}else text.value+=result.item.text
    item.value=result.item;versionUnavailable.value=false
  }catch(cause){if(alive&&n===generation){error.value=(cause as Error).message;versionUnavailable.value=cause instanceof ApiError&&cause.code==='KNOWLEDGE_VERSION_UNAVAILABLE'}}
  finally{if(alive&&n===generation)loading.value=false}
}
function resetReader(){generation++;item.value=null;text.value='';loading.value=false;error.value='';versionUnavailable.value=false;displayStart.value=0;fragmentMode.value=hitStart.value!==null;void read(hitStart.value??0,false,true,hitStart.value!==null)}
async function openRelated(target:EvidenceItem){
  if(loading.value)return
  frames.value.push({evidence:evidence.value,item:item.value,text:text.value,displayStart:displayStart.value,fragment:fragmentMode.value,lastRead:{...lastRead.value},error:error.value,versionUnavailable:versionUnavailable.value,scrollY:window.scrollY,relations:relationPanel.value?.snapshot()})
  relationRestore.value=undefined;evidence.value=target;resetReader();await nextTick();readerElement.value?.focus({preventScroll:true});readerElement.value?.scrollIntoView({block:'start'})
}
async function back(){
  const frame=frames.value.pop();if(!frame)return
  generation++;loading.value=false;relationRestore.value=frame.relations;evidence.value=frame.evidence;item.value=frame.item;text.value=frame.text;displayStart.value=frame.displayStart;fragmentMode.value=frame.fragment;lastRead.value=frame.lastRead;error.value=frame.error;versionUnavailable.value=frame.versionUnavailable
  await nextTick();readerElement.value?.focus({preventScroll:true});window.scrollTo({top:frame.scrollY})
}
function close(){generation++;frames.value=[];emit('close')}
watch(()=>[props.evidence.type,props.evidence.id,props.evidence.version,props.evidence.reference?.start,props.evidence.reference?.end,props.evidence.match?.start,props.evidence.match?.end] as const,()=>{frames.value=[];relationRestore.value=undefined;evidence.value=props.evidence;resetReader()},{immediate:true})
onBeforeUnmount(()=>{alive=false;generation+=1})
</script>

<template>
  <section ref="readerElement" tabindex="-1" class="evidence-reader-panel" aria-label="来源证据阅读">
    <nav v-if="frames.length" class="evidence-reader-navigation" aria-label="关联资料阅读路径"><button type="button" @click="back">返回：{{frames[frames.length-1]?.evidence.title}}</button><span>正在阅读显式关联的资料；原选择的证据版本保留。</span></nav>
    <header class="evidence-reader-heading"><div><span>{{knowledgeTypeLabel(evidence.type,label)}} · {{evidenceClassLabel(item?.evidence_class||evidence.evidence_class)}}</span><h3>{{item?.title||evidence.title}}</h3><p v-if="evidence.type==='memory'">{{memoryEvidenceDateLabel(item||evidence)}}</p><p v-else>{{(item?item.date:evidence.date)||'日期未注明'}} · {{dateBasisLabel(item?item.date_basis:evidence.date_basis)}}</p></div><button type="button" @click="close">收起</button></header>
    <p v-if="attention" class="evidence-reader-warning">{{attention}}</p>
    <p v-if="item&&item.version!==evidence.version" class="evidence-reader-warning">当前阅读的是最新版本 {{item.version}}；先前选择的证据仍是版本 {{evidence.version}}，证据包不会偷偷换版。</p>
    <p v-if="error" class="evidence-reader-warning" role="alert">{{error}} <button type="button" :disabled="loading" @click="read(lastRead.start,lastRead.current,lastRead.reset,lastRead.fragment)">重试所选版本</button><button v-if="versionUnavailable" type="button" :disabled="loading" @click="read(0,true,true,false)">明确读取当前版本</button></p>
    <p v-if="loading&&!item" role="status">正在读取所选版本的资料…</p>
    <template v-if="item">
      <p v-if="hitStart!==null&&item.version===evidence.version" class="evidence-reader-note">{{fragmentMode?'从命中位置开始阅读，前面仍有正文；当前不是全文。':'正在从开头阅读这份固定版本。'}} <button v-if="!fragmentMode" type="button" :disabled="loading" @click="read(hitStart,false,true,true)">读命中位置</button> <button v-else type="button" :disabled="loading" @click="read(0,false,true,false)">从开头读完整正文</button></p>
      <p v-if="fragmentMode" class="evidence-reader-note">当前显示原文 {{displayStart+1}}–{{displayStart+text.length}} / {{item.total_chars}} 字符；可继续读取后文，或从开头读前文。</p>
      <p v-if="evidence.type==='manictime'||evidence.type==='manictime_app'" class="evidence-reader-note">这是应用在前台的观测，不等于专注、工作或游戏时长。</p><p v-if="evidence.type==='steam'" class="evidence-reader-note">这是已保留的游戏快照；累计时长和最近游玩线索不能当作完整每日历史。</p><p v-if="evidence.type==='health_day'" class="evidence-reader-note">这是按授权范围生成的设备健康日摘要，不是诊断；心率仅显示样本汇总，不含逐点样本，睡眠按设备记录日期（醒来日期）归属，未记录指标不会补零。</p><p v-if="evidence.type==='memory'" class="evidence-reader-note">这是已保存的认识，阅读时同时检查依据是否仍有效。</p><p v-if="evidence.type==='memory'&&memoryObservationRangeLabel(item)" class="evidence-reader-note">阶段综合 · {{memoryObservationRangeLabel(item)}}；日期是参与综合的记录日期，不是状态开始日。</p><p v-if="evidence.type.startsWith('finance_')" class="evidence-reader-note">这是当前记录本身；手填与导入流水未经对账，不在这里直接相加。</p>
      <p v-if="evidence.type==='source_file'" class="evidence-reader-note">这里只阅读文件登记元数据，尚无文件全文或 OCR 检索。文件创建日期不是生活事件发生日；原件在点击读取 / 下载时核验。</p>
      <dl v-if="structured&&fields.length" class="evidence-structured-fields"><template v-for="field in fields" :key="field.key"><dt>{{field.label}}</dt><dd>{{field.value}}</dd></template></dl>
      <div v-if="observations.length" class="evidence-observations"><table><caption>已保留的前台观测 · {{observations.length}} 条</caption><thead><tr><th>应用</th><th>时段</th><th>前台时长</th></tr></thead><tbody><tr v-for="(observation,index) in observations" :key="index"><td>{{observation.application}}</td><td>{{observation.hour}}</td><td>{{observation.duration}}</td></tr></tbody></table></div>
      <p v-if="item.observations_truncated" class="evidence-reader-note">应用摘要列出 {{observations.length}} / {{item.observations_total}} 项；其余观测仍在原始字段文本中，可继续分段读取。</p>
      <RichDocumentReader v-if="rich" :doc="bodyDisplay.doc" />
      <MarkdownReader v-else-if="!structured||readableText" :source="bodyDisplay.markdown" empty="这份资料没有补充正文。" :show-source="false" />
      <section v-if="sourceFiles.length||assets.length" class="evidence-file-links" aria-label="读取关联原件与附件"><h4>原件与附件</h4><a v-for="file in sourceFiles" :key="file.url" :href="file.url" download>读取 / 下载原件：{{file.name}}</a><a v-for="asset in assets" :key="asset.url" :href="asset.url" :download="asset.name">下载正文附件：{{asset.name}}</a><small>原件入口会核对当前文件；文件已变化或不可读取时会明确报错。</small></section>
      <details v-if="rich||structured" class="evidence-original"><summary>{{rich?'查看原始正文与分段读取':'查看原始字段文本'}}</summary><pre>{{text||'没有原始文本。'}}</pre><div v-if="item.next_start!==null" class="evidence-reader-continuation"><span>{{fragmentMode?'本段已读取':'已读取'}} {{text.length.toLocaleString()}} / {{item.total_chars.toLocaleString()}} 字符</span><button type="button" :disabled="loading" @click="read(item.next_start)">{{loading?'读取中…':'继续读取正文'}}</button></div></details>
      <div v-if="!rich&&(!structured||readableText)&&item.next_start!==null" class="evidence-reader-continuation"><span>{{fragmentMode?'本段已读取':'已读取'}} {{text.length.toLocaleString()}} / {{item.total_chars.toLocaleString()}} 字符；下面还有正文。</span><button type="button" :disabled="loading" @click="read(item.next_start)">{{loading?'读取中…':'继续读取正文'}}</button></div>
      <EvidenceRelationPanel ref="relationPanel" :anchor="{type:item.type,id:item.id,version:item.version}" :disabled="loading" :restore="relationRestore" @open="openRelated" />
      <details class="evidence-provenance"><summary>来源、版本与关联资料</summary><dl><dt>所选版本</dt><dd>{{evidence.version}}</dd><dt>阅读版本</dt><dd>{{item.version}}</dd><dt>依据状态</dt><dd>{{sourceReviewLabel(item.source_review_state)}}</dd><dt>完整正文</dt><dd>{{item.total_chars.toLocaleString()}} 字符</dd></dl><pre v-if="item.source_locator">{{JSON.stringify(item.source_locator,null,2)}}</pre><p v-if="item.content_hash">内容指纹：{{item.content_hash}}</p><details v-if="item.related_references?.length"><summary>关联来源 · {{item.related_references.length}} 项</summary><pre>{{JSON.stringify(item.related_references,null,2)}}</pre></details><details v-if="item.assets?.length"><summary>图片与附件 · {{item.assets.length}} 项</summary><pre>{{JSON.stringify(item.assets,null,2)}}</pre></details><details><summary>完整结构字段</summary><pre>{{JSON.stringify(item.fields,null,2)}}</pre></details></details>
      <button v-if="!hideOriginalLocation&&evidence.type!=='source_file'" type="button" class="evidence-original-location" @click="emit('open',{...evidence,...item,reference:evidence.reference})">在当前原位置打开</button>
    </template>
  </section>
</template>

<style scoped>
.evidence-observations{max-height:480px;overflow:auto;margin:18px 0}.evidence-observations table{width:100%;border-collapse:collapse;font-size:var(--text-xs);line-height:1.7}.evidence-observations caption{text-align:left;color:var(--ink-2);margin-bottom:8px}.evidence-observations th,.evidence-observations td{text-align:left;border-bottom:1px solid var(--line);padding:8px 10px;overflow-wrap:anywhere}.evidence-observations th{color:var(--ink-2);font-weight:500}.evidence-file-links{display:grid;gap:8px;margin:20px 0}.evidence-file-links h4{font-size:var(--text-md);margin:0;color:var(--ink)}.evidence-file-links a{color:var(--ink-2);font-size:var(--text-sm);overflow-wrap:anywhere}.evidence-file-links small{font-size:var(--text-xs);color:var(--ink-2)}
.evidence-reader-panel{margin:14px 0;padding:22px 24px;background:var(--surface);border-left:3px solid var(--line-strong);color:var(--ink);min-width:0}.evidence-reader-heading{display:flex;justify-content:space-between;align-items:flex-start;gap:16px;margin-bottom:18px}.evidence-reader-heading span,.evidence-reader-heading p{font-size:var(--text-xs);color:var(--ink-2)}.evidence-reader-heading h3{font-size:var(--text-23);line-height:1.45;margin:7px 0;color:var(--ink);overflow-wrap:anywhere}.evidence-reader-heading p{margin:0}.evidence-reader-panel button{font:inherit;font-size:var(--text-xs);border:1px solid var(--line);border-radius:var(--radius-xs);padding:7px 11px;background:var(--surface);color:var(--ink-2);cursor:pointer;white-space:nowrap}.evidence-reader-panel button:disabled{opacity:.5;cursor:default}.evidence-reader-warning{font-size:var(--text-xs);color:var(--warning);line-height:1.7}.evidence-reader-note{font-size:var(--text-xs);color:var(--ink-2);line-height:1.7}.evidence-structured-fields{display:grid;grid-template-columns:140px minmax(0,1fr);gap:9px 16px;margin:18px 0;font-size:var(--text-md);line-height:1.75}.evidence-structured-fields dt{color:var(--ink-2)}.evidence-structured-fields dd{margin:0;white-space:pre-wrap;overflow-wrap:anywhere}.evidence-original,.evidence-provenance{font-size:var(--text-xs);margin-top:18px;color:var(--ink-2);line-height:1.7}.evidence-reader-panel summary{cursor:pointer}.evidence-reader-panel pre{white-space:pre-wrap;overflow-wrap:anywhere;max-height:420px;overflow:auto;font:inherit;background:var(--surface-2);padding:12px}.evidence-provenance dl{display:grid;grid-template-columns:100px 1fr;gap:7px}.evidence-provenance dd{margin:0}.evidence-provenance p{overflow-wrap:anywhere}.evidence-reader-continuation{display:flex;align-items:center;justify-content:space-between;gap:12px;padding-top:15px;font-size:var(--text-xs);color:var(--ink-2)}.evidence-original-location{margin-top:18px}.evidence-reader-panel :focus-visible{outline:2px solid var(--line-strong);outline-offset:2px}@media(max-width:620px){.evidence-reader-panel{padding:17px 14px}.evidence-reader-heading h3{font-size:var(--text-2xl)}.evidence-structured-fields{grid-template-columns:100px minmax(0,1fr)}.evidence-reader-continuation{align-items:flex-start;flex-direction:column}}
.evidence-reader-navigation{display:flex;align-items:center;gap:var(--space-3);flex-wrap:wrap;margin-bottom:var(--space-4)}.evidence-reader-navigation span{color:var(--ink-3);font-size:var(--text-xs)}.evidence-reader-navigation button{max-width:100%;white-space:normal;text-align:left}
</style>
