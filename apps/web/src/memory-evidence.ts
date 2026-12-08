import {request} from './api'
import type {EvidenceReference} from './knowledge-access'
import type {MemoryObserved} from './memory-evolution'

export type MemoryEvidenceSummary={total:number;current:number;needs_review:number;unavailable:number;sources:number}
export type MemoryEvolutionSummary=MemoryObserved&{id:string;claim:string;status:string;revision:number}
export type MemoryReplacementRelation={transition_direction?:'successor'|'predecessor';operation_origin?:'automatic'|'human';old_memory?:MemoryEvolutionSummary;new_memory?:MemoryEvolutionSummary;candidate_id:string;relationship:'replaces'|'replaced_by';reference:EvidenceReference}
export type MemoryReplacementCoverage={total:number;returned:number;has_more:boolean;limit:number}
export type MemoryEvidenceItem={id:string;origin:'primary'|'understanding_confirmed'|'automatic';source_reference:EvidenceReference;source_title:string;source_date:string|null;quote:string|null;quote_start:number|null;quote_end:number|null;source_review_state:string}
export type MemoryEvidencePage={memory_id:string;memory_revision:number;items:MemoryEvidenceItem[];total:number;has_more:boolean;next_offset:number|null}
export const readMemoryEvidence=(id:string,offset=0)=>request<MemoryEvidencePage>('/memories/'+encodeURIComponent(id)+'/evidence?'+new URLSearchParams({offset:String(offset),limit:'20'}))
export const memoryEvidenceStateLabel=(state:string)=>({current:'有效依据',changed:'来源已修改，需复核',missing:'来源不可用',deleted:'来源已删除',hash_changed:'来源内容已变化，需复核',quote_changed:'原文片段已变化，需复核',upstream_changed:'上游依据已变化，需复核',claim_changed:'记忆内容已变化，需复核'} as Record<string,string>)[state]||'依据状态待核对'
