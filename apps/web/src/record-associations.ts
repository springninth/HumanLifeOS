import {request} from './api'
import type {AssociationUnderstandingCandidate,AssociationUnderstandingReceipt,AssociationUnderstandingTarget,AssociationTargetType,UnderstandingSourceAssociation} from './record-understanding'

export type AssociationRead={item:AssociationUnderstandingCandidate;receipt:AssociationUnderstandingReceipt|null}
export type AssociationOptions={items:AssociationUnderstandingTarget[];as_of:string;next_cursor:string|null;has_more:boolean;total:number;unavailable_omitted?:number}
export type AssociationCorrectionBody={source_revision:number;target:{type:AssociationTargetType;id:string;version:string;project_version:string|null}}|Record<string,never>
export type AssociationCorrectionRequest={id:string;key:string;revision:number;action:'revoke'|'rebind';body:AssociationCorrectionBody;target?:AssociationUnderstandingTarget}
const path=(id:string)=>'/record-associations/'+encodeURIComponent(id)
export const readAssociation=(id:string)=>request<AssociationRead>(path(id))
export const associationOptions=(q:string,cursor?:string,types:AssociationTargetType[]=['project','task'])=>request<AssociationOptions>('/record-associations/options?'+new URLSearchParams({q,types:types.join(','),limit:'20',...(cursor?{cursor}:{})}))
export const correctAssociation=(pending:AssociationCorrectionRequest)=>request<AssociationRead>(path(pending.id)+'/'+pending.action,{method:'POST',body:JSON.stringify(pending.body),headers:{'Idempotency-Key':pending.key,'If-Match':`"${pending.revision}"`},timeoutMs:30000})

export const associationTargetLabel=(target:AssociationUnderstandingTarget)=>({project:'项目',task:'任务',finance_manual_record:'手填账目',finance_ledger_event:'正式流水',collection:'物品'}[target.type])
export function associationTargetDetails(target:AssociationUnderstandingTarget){
  const kind=target.type.startsWith('finance_')?({expense:'支出',income:'收入',refund:'退款',transfer:'转账',own_transfer:'本人互转',duplicate:'同次购买排除'} as Record<string,string>)[target.kind||'']||'收支':({game:'游戏',device:'设备',book:'书籍',photo:'照片',ticket:'票据',trip:'行程',other:'其他物品'} as Record<string,string>)[target.kind||'']||target.kind||''
  return [target.date||'日期未指定',kind,target.amount!=null?'¥'+Number(target.amount).toFixed(2):'',target.category||''].filter(Boolean).join(' · ')
}
export type AssociationSources={source_associations:UnderstandingSourceAssociation[];source_associations_total:number;source_associations_has_more:boolean;source_associations_limit:number}
export const associationSources=(type:AssociationTargetType,id:string)=>request<AssociationSources>('/record-associations/sources?'+new URLSearchParams({type,id}))
