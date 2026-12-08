<script setup lang="ts">
import EvidenceLibrary from './EvidenceLibrary.vue'
import type { EvidenceItem } from './knowledge-access'
const props=defineProps<{initialQuery:string;initialTypes?:string[];initialFrom?:string;initialTo?:string}>()
const emit=defineEmits<{query:[value:string];filter:[types:string[],from:string,to:string];openDay:[date:string];openHealthDay:[date:string];openCapture:[id:string];openProject:[id:string];openTask:[id:string];openCollection:[id:string];openEvent:[id:string];openSource:[id:string];openFinance:[groupId:string,batchId:string];openMemory:[id:string];openManualFinance:[date:string,id:string]}>()
function open(item:EvidenceItem){
  switch(item.type){
    case 'capture':emit('openCapture',item.id);break
    case 'journal':if(item.date)emit('openDay',item.date);break
    case 'daily_event':emit('openEvent',item.id);break
    case 'project':emit('openProject',item.id);break
    case 'task':emit('openTask',item.id);break
    case 'source':emit('openSource',item.id);break
    case 'collection':emit('openCollection',item.id);break
    case 'memory':emit('openMemory',item.id);break
    case 'health_day':if(item.date)emit('openHealthDay',item.date);break
    case 'finance_manual_record':if(item.date)emit('openManualFinance',item.date,item.id);break
    case 'finance_ledger_event':{const fields=item.fields||item.source_locator||{},group=String(fields.group_id||''),batch=String(fields.batch_id||'');if(group&&batch)emit('openFinance',group,batch);else if(item.date)emit('openDay',item.date);break}
    default:if(item.date)emit('openDay',item.date)
  }
}
function onFilter(types:string[],from:string,to:string){emit('filter',types,from,to)}
</script>
<template><section class="global-search"><h1>搜索我的生活资料</h1><EvidenceLibrary :initial-query="props.initialQuery" :initial-types="props.initialTypes" :initial-from="props.initialFrom" :initial-to="props.initialTo" @filter="onFilter" @query="emit('query',$event)" @open="open" /></section></template>
<style scoped>.global-search{max-width:1160px;margin:0 auto;padding:12px 0;color:var(--ink)}.global-search h1{font-size:var(--text-3xl);line-height:1.4;margin:0 0 24px;font-weight:600}</style>
