<script setup lang="ts">
import {computed,ref} from 'vue'
import EvidenceReaderPanel from './EvidenceReaderPanel.vue'
import {associationTargetLabel,associationTargetDetails} from './record-associations'
import type {AssociationUnderstandingTarget} from './record-understanding'
import type {EvidenceItem} from './knowledge-access'
const props=defineProps<{target:AssociationUnderstandingTarget}>()
const expanded=ref(false)
const evidence=computed<EvidenceItem>(()=>{const target=props.target,reference={type:target.type,id:target.id,version:target.version};return{...reference,reference,title:target.title,excerpt:'',date:target.date||null,date_basis:null,available:target.available,evidence_class:'structured_fact',source_review_state:'unknown'}})
</script>
<template>
  <div><small>{{associationTargetLabel(target)}} · {{associationTargetDetails(target)}}</small><p v-if="target.version_current===false">目标已有新版本；这里读取的是建议或确认时保存的版本。</p><button type="button" :aria-expanded="expanded" @click="expanded=!expanded">{{expanded?'收起目标原记录':'阅读目标原记录（保存版本）'}}</button><EvidenceReaderPanel v-if="expanded" :key="target.type+target.id+target.version" :evidence="evidence" hide-original-location @close="expanded=false" /></div>
</template>
