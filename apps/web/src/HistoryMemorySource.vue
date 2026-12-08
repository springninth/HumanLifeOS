<script setup lang="ts">
import {ref,watch,onBeforeUnmount} from 'vue'
import {readUnderstanding,type UnderstandingState} from './record-understanding'
import type {HistoryMemoryLocator} from './history-memory'
import type {EvidenceItem} from './knowledge-access'
import EvidenceReaderPanel from './EvidenceReaderPanel.vue'
import RecordUnderstandingPanel from './RecordUnderstandingPanel.vue'
const props=defineProps<{target:HistoryMemoryLocator}>(),emit=defineEmits<{close:[];changed:[]}>()
const state=ref<UnderstandingState|null>(null),evidence=ref<EvidenceItem|null>(null),error=ref('')
let generation=0,alive=true
watch(()=>props.target,async target=>{const current=++generation;state.value=null;evidence.value=null;error.value='';try{const result=await readUnderstanding(target.source_type,target.source_id,target.purpose,target.job_id||undefined);if(!alive||generation!==current)return;state.value=result;const source=result.source,reference=source.reference||{type:source.type,id:source.id,version:String(source.revision)};evidence.value={...reference,reference,title:source.title,excerpt:'',date:source.date,date_basis:source.date_basis??null,available:true,evidence_class:'source_text',source_review_state:'current'}}catch(cause){if(alive&&generation===current)error.value=(cause as Error).message}},{immediate:true})
onBeforeUnmount(()=>{alive=false;generation++})
</script>
<template><section aria-label="历史资料与认识结果"><button class="text-button" type="button" @click="emit('close')">返回原视图</button><p>原文只读；这里只积累认识，不追补旧账目、物品或任务。</p><p v-if="error" role="alert">{{error}}</p><p v-else-if="!state">正在读取历史任务…</p><RecordUnderstandingPanel v-if="state" :key="target.source_type+target.source_id+(target.job_id||'')" :source-type="target.source_type" :source-id="target.source_id" :source-revision="state.source.revision" :purpose="target.purpose" memory-only :job-id="target.job_id||undefined" :date="state.source.date||''" :unsaved="false" @changed="emit('changed')"/><EvidenceReaderPanel v-if="evidence" :evidence="evidence" hide-original-location @close="emit('close')"/></section></template>
