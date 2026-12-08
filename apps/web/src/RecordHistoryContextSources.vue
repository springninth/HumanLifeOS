<script setup lang="ts">
import {computed,ref} from 'vue'
import EvidenceReaderPanel from './EvidenceReaderPanel.vue'
import {knowledgeTypeLabel} from './knowledge-display'
import type {EvidenceItem} from './knowledge-access'
import type {HistoryEntry} from './record-history-context'
import {historyContextView} from './record-history-context'

const props=defineProps<{view:ReturnType<typeof historyContextView>}>()
const phases=computed(()=>[
  {key:'used' as const,label:'已回看',summary:props.view.used},
  {key:'prepared' as const,label:'准备回看',summary:props.view.prepared}
].filter(phase=>phase.summary.scopes>0))
const opened=ref<{key:string;evidence:EvidenceItem}|null>(null)
const itemKey=(phase:string,item:HistoryEntry)=>[phase,item.reference.type,item.reference.id,item.reference.version].join(':')
function open(phase:string,item:HistoryEntry){const reference=item.reference;opened.value={key:itemKey(phase,item),evidence:{...reference,reference,title:item.title||'历史记录',excerpt:item.excerpt,date:item.date,date_basis:item.date_basis,available:true,evidence_class:'source_text',source_review_state:'unknown'}}}
</script>

<template>
  <div class="history-context">
    <p role="status"><template v-if="view.used.scopes">已回看 {{view.used.sources}} 份历史 · {{view.used.days}} 天</template><template v-if="view.prepared.scopes"><template v-if="view.used.scopes">；</template>准备回看 {{view.prepared.sources}} 份历史 · {{view.prepared.days}} 天</template></p>
    <details><summary>{{view.used.scopes?'查看本轮历史来源':'查看准备的历史来源'}}</summary>
      <section v-for="phase in phases" :key="phase.key" class="history-phase" :aria-label="phase.label+'的历史来源'"><h3>{{phase.label}}<span v-if="view.chunked"> · {{phase.summary.scopes}} 段</span></h3><p v-if="!phase.summary.sources" class="empty">这次没有纳入可读的历史来源。</p>
        <div v-for="group in phase.summary.groups" :key="group.date||'unknown'" class="history-date"><h4>{{group.date||'日期未注明'}}</h4><article v-for="item in group.items" :key="itemKey(phase.key,item)" class="history-source"><div><strong>{{item.title||knowledgeTypeLabel(item.reference.type)}}</strong><small>{{knowledgeTypeLabel(item.reference.type)}}<template v-if="view.chunked"> · {{item.scopes.join('、')}}</template></small><p v-if="item.excerpt">{{item.excerpt}}</p></div><button type="button" @click="open(phase.key,item)">打开来源</button><EvidenceReaderPanel v-if="opened?.key===itemKey(phase.key,item)" :evidence="opened.evidence" hide-original-location @close="opened=null"/></article></div>
      </section>
    </details>
  </div>
</template>

<style scoped>
.history-context{display:grid;gap:var(--space-2);min-width:0}
.history-context>p{margin:0;color:var(--ink-2);font-size:var(--text-md);line-height:var(--leading-ui)}
.history-context summary{cursor:pointer;color:var(--accent);font-size:var(--text-sm)}
.history-phase{padding-top:var(--space-3)}
.history-phase+.history-phase{border-top:1px solid var(--line-soft);margin-top:var(--space-3)}
.history-phase h3{margin:0;font-size:var(--text-md)}
.history-phase h3 span{font-weight:400;color:var(--ink-3)}
.history-phase .empty{margin:var(--space-2) 0;color:var(--ink-3);font-size:var(--text-sm)}
.history-date{padding-top:var(--space-3)}
.history-date h4{margin:0 0 var(--space-1);color:var(--ink-3);font-size:var(--text-sm);font-weight:500}
.history-source{display:grid;grid-template-columns:minmax(0,1fr) auto;gap:var(--space-2);padding-block:var(--space-2);border-top:1px solid var(--line-soft)}
.history-source>div{display:grid;gap:var(--space-1);min-width:0}
.history-source strong{font-size:var(--text-md);overflow-wrap:anywhere}
.history-source small{color:var(--ink-3);font-size:var(--text-xs)}
.history-source p{display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden;overflow-wrap:anywhere;margin:0;color:var(--ink-2);font-size:var(--text-sm);line-height:var(--leading-ui)}
.history-source button{align-self:start;padding:var(--space-2) var(--space-3);border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface);color:var(--accent);font:inherit;font-size:var(--text-sm);cursor:pointer}
.history-source button:focus-visible{outline:2px solid var(--accent);outline-offset:2px}
.history-source :deep(.evidence-reader-panel){grid-column:1/-1}
@media(max-width:680px){.history-source{grid-template-columns:1fr}.history-source button{justify-self:start}}
</style>
