import {request} from './api'
export type KnowledgeArchiveOptions={include_archived:boolean;include_deleted:boolean;include_history:boolean;include_assets:boolean;include_originals:boolean}
export type VaultLinkCounts={parsed:number;local:number;included:number;missing:number;changed:number;unavailable:number;excluded:number;ambiguous:number;rejected:number;unsupported:number;external:number;anchors:number;historical_unretained:number}
export type KnowledgeArchiveJob={
  id:string;status:'queued'|'running'|'ready'|'failed'|'interrupted';options:KnowledgeArchiveOptions;created_at:string;started_at:string|null;finished_at:string|null
  progress:{phase:string;records:number;history:number;assets:number;issues:number}
  manifest:null|{format:string;schema_version:number;snapshot:{isolation:string;as_of:string;started_at:string};counts:{records:number;history:number;assets:number;issues:number};coverage:{database:string;history:string;external_files:string;unsupported:unknown[]};asset_status_counts?:{included:number;missing:number;changed:number;unavailable:number;excluded:number};vault_link_counts?:VaultLinkCounts}
  error_code:string|null;message:string|null;download_url:string|null;bytes:number|null;sha256:string|null
}
export type ArchivePending={key:string;action:'create'|'retry';jobId?:string;body:KnowledgeArchiveOptions|Record<string,never>}
export const listKnowledgeArchives=()=>request<{items:KnowledgeArchiveJob[]}>('/knowledge-archives?limit=20')
export const readKnowledgeArchive=(id:string)=>request<{item:KnowledgeArchiveJob}>('/knowledge-archives/'+encodeURIComponent(id))
export const submitKnowledgeArchive=(pending:ArchivePending)=>request<{item:KnowledgeArchiveJob}>('/knowledge-archives'+(pending.action==='retry'?'/'+encodeURIComponent(pending.jobId||'')+'/retry':''),{method:'POST',body:JSON.stringify(pending.body),headers:{'Idempotency-Key':pending.key},timeoutMs:30000})
