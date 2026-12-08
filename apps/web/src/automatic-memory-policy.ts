import {memoryEvolutionEffect,type MemoryObservationRange} from './memory-evolution.ts'
export type HistoryMemoryScope={enabled:boolean;types:('capture'|'journal'|'source')[];from:string|null;to:string|null;include_undated:boolean}
export type AutomaticMemoryPolicy={auto_memory_enabled:boolean;memory_daily_attempt_limit:number;memory_record_daily_attempt_limit:number;memory_retry_cooldown_seconds:number;history_memory?:HistoryMemoryScope}
export type AutomaticMemorySettings=Partial<AutomaticMemoryPolicy>&{auto_enabled:boolean;memory_policy_revision?:number;memory_usage?:{date:string;attempts:number;remaining:number};provider:string;model:string}
export type AutomaticMemoryProgress={enabled:boolean;policy_revision:number;state:'processing'|'waiting_budget'|'waiting_retry'|'disabled'|'completed';next_attempt_at:string|null;attempts_today:number;daily_limit:number;per_record_daily_limit:number;effects:{created:number;reinforced:number;refined:number;exceptions:number}}
export type MemoryAutomation={topic?:string;temporal_scope?:string;required_sources?:number;independent_sources?:number;observation_range?:MemoryObservationRange|null;action?:'create'|'reinforce'|'refine'|'evolve'|'conflict';effect?:'create'|'reinforce'|'refine'|'successor'|'predecessor';exception_reason?:string|null;reliability?:'high'|'medium'|'low';significance?:'ordinary'|'major';reason?:string}
type PolicyTransport=<T>(path:string,options?:{method?:string;body?:string;headers?:Record<string,string>})=>Promise<T>
export function policyDraft(settings:AutomaticMemorySettings):AutomaticMemoryPolicy{return {auto_memory_enabled:settings.auto_memory_enabled===true,memory_daily_attempt_limit:settings.memory_daily_attempt_limit??8,memory_record_daily_attempt_limit:settings.memory_record_daily_attempt_limit??Math.min(settings.memory_daily_attempt_limit??8,8),memory_retry_cooldown_seconds:settings.memory_retry_cooldown_seconds??300,...(settings.history_memory?{history_memory:{...settings.history_memory,types:[...settings.history_memory.types],from:settings.history_memory.from||null,to:settings.history_memory.to||null}}:{})}}
export function policyProblem(value:AutomaticMemoryPolicy){
  if(!Number.isInteger(value.memory_daily_attempt_limit)||value.memory_daily_attempt_limit<1||value.memory_daily_attempt_limit>100)return '每日最大尝试应为 1–100 次。'
  if(!Number.isInteger(value.memory_record_daily_attempt_limit)||value.memory_record_daily_attempt_limit<1||value.memory_record_daily_attempt_limit>20||value.memory_record_daily_attempt_limit>value.memory_daily_attempt_limit)return '每条记录每日最大尝试应为 1–20 次，且不超过每日总上限。'
  if(!Number.isInteger(value.memory_retry_cooldown_seconds)||value.memory_retry_cooldown_seconds<60||value.memory_retry_cooldown_seconds>86400)return '重试间隔应为 60–86400 秒。'
  if(value.history_memory?.enabled&&!value.history_memory.types.length)return '请选择至少一种已有文字资料。'
  if(value.history_memory?.from&&value.history_memory?.to&&value.history_memory.from>value.history_memory.to)return '资料日期起点不能晚于终点。'
  return ''
}
/** Reading and editing a draft never grants authority; only an explicit save writes policy. */
export function automaticMemoryAccess(transport:PolicyTransport){return {
  read:()=>transport<AutomaticMemorySettings>('/record-understanding/settings'),
  save:(input:AutomaticMemoryPolicy,key:string)=>{
    const body=policyDraft(input as AutomaticMemorySettings),problem=policyProblem(body)
    if(problem)throw new Error(problem)
    return transport<AutomaticMemorySettings>('/record-understanding/settings',{method:'PUT',body:JSON.stringify(body),headers:{'Idempotency-Key':key}})
  }
}}
export const memoryNeedsManualDecision=(item:{status:string})=>item.status==='pending'
export const automaticEffectLabel=(value:MemoryAutomation|null|undefined)=>memoryEvolutionEffect(value?.effect)||({create:'自动形成',reinforce:'自动补强依据',refine:'自动更新认识'} as Record<string,string>)[value?.effect||'']||'自动积累'
export function automaticProgressText(value:AutomaticMemoryProgress){
  const effects=value.effects,summary=`自动形成 ${effects.created} 条、补强 ${effects.reinforced} 条、更新 ${effects.refined} 条认识；${effects.exceptions} 项例外待决定。`
  const state=!value.enabled?'自动积累当前未启用，已形成认识与原结果保留。':({processing:'正在按已授权策略积累认识。',waiting_budget:'本日或本记录日预算已到上限，未完成部分等待下个可用预算日继续。',waiting_retry:'暂时等待恢复条件与重试间隔，不会超出已授权日上限。',disabled:'自动积累已关闭，原文、已形成认识与历史保留。',completed:'本版自动积累已完成。'} as Record<string,string>)[value.state]
  const next=value.next_attempt_at?new Date(value.next_attempt_at):null
  const nextLabel=next&&!Number.isNaN(next.getTime())?' 下次计划检查：'+next.toLocaleString('zh-CN')+'。':''
  return summary+' '+state+nextLabel
}
