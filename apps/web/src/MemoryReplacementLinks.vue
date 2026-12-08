<script setup lang="ts">
import {ref} from 'vue'
import EvidenceReaderPanel from './EvidenceReaderPanel.vue'
import {memoryEvidenceDateLabel,memoryUpdateOrigin} from './memory-evolution'
import type {EvidenceItem} from './knowledge-access'
import type {MemoryReplacementRelation,MemoryReplacementCoverage} from './memory-evidence'
defineProps<{relations:MemoryReplacementRelation[];coverage?:MemoryReplacementCoverage}>()
const emit=defineEmits<{open:[item:EvidenceItem]}>()
const opened=ref<EvidenceItem|null>(null)
function read(relation:MemoryReplacementRelation){
  const reference=relation.reference
  opened.value={...reference,reference,title:relation.relationship==='replaces'?'关系保存的较早认识':'关系保存的较后认识',excerpt:'',date:null,date_basis:null,available:true,evidence_class:'',source_review_state:'unknown'}
}
</script>
<template>
  <details v-if="relations.length" class="memory-evolution"><summary>以前 → 后来的认识（{{coverage?.total??relations.length}} 项更新）</summary><p>旧句与当时依据保留；摘要来自当前条目，阅读按钮对应关系保存的固定版本。日期只表示依据，不代表状态从这天开始。</p><article v-for="relation in relations" :key="relation.candidate_id+relation.relationship"><strong>{{memoryUpdateOrigin(relation.operation_origin)}}</strong><template v-if="relation.old_memory&&relation.new_memory"><p>以前：{{relation.old_memory.claim}}<small>{{memoryEvidenceDateLabel(relation.old_memory)}}</small></p><p>→ {{relation.new_memory.status==='active'?'当前条目':'后来的认识'}}：{{relation.new_memory.claim}}<small>{{memoryEvidenceDateLabel(relation.new_memory)}}</small></p><small v-if="relation.transition_direction==='predecessor'">较早资料补入历史，较新的当前认识没有被倒改。</small></template><button type="button" class="text-button" @click="read(relation)">{{relation.relationship==='replaces'?'阅读较早认识的保存版本':'阅读较后认识的保存版本'}}</button></article><p v-if="coverage?.has_more">这里只列出最近 {{coverage.returned}} / {{coverage.total}} 项关系，未展示全部历史。</p><EvidenceReaderPanel v-if="opened" :evidence="opened" @close="opened=null" @open="emit('open',$event)" /></details>
</template>
<style scoped>.memory-evolution{margin-top:var(--space-2);font-size:var(--text-sm);line-height:var(--leading-ui);color:var(--ink-2)}.memory-evolution summary{cursor:pointer}.memory-evolution article{padding:var(--space-3) 0;border-top:1px solid var(--line-soft)}.memory-evolution article p{margin:var(--space-2) 0;overflow-wrap:anywhere}.memory-evolution small{display:block;font-size:var(--text-xs);color:var(--ink-3);line-height:var(--leading-ui)}</style>
