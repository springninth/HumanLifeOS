import {validRouteDate} from './route.ts'
export type AIProvider='codex_chatgpt'|'openai_compatible'|'antigravity_cli'
export type AIConfiguration={revision:number;model:string;effort:string|null;paused:boolean;provider?:AIProvider}
export type AIConfigurationInput=Pick<AIConfiguration,'model'|'effort'|'paused'|'provider'>
export type AIModelOption={slug:string;display_name:string;default_effort:string|null;supported_efforts:string[];is_default:boolean}
export type AIQuotaWindow={used_percent:number|null;window_minutes:number|null;resets_at:number|string|null}
export type AIRuntime={connection:{state:'connected'|'disconnected'|'unknown';source:string;as_of:string|null;error_code:string|null};catalog:{state:'available'|'unknown';source:string;as_of:string|null;error_code:string|null;models:AIModelOption[];authorization_guaranteed:false};limits:{state:'available'|'unknown';source:string;as_of:string|null;error_code:string|null;buckets:{id:string;primary:AIQuotaWindow|null;secondary:AIQuotaWindow|null}[];exhausted:boolean;waiting_for_refresh:boolean};cache:{ttl_seconds:number;as_of:string|null}}
export type AISettingsResult={item:AIConfiguration;runtime:AIRuntime;operation_id?:string}
export type AIQueuedTask={id:string;kind:'record_understanding'|'history_answer'|'day_writing_polish';status:string;stored_status:string;stage:string;reason:string;error_code?:string|null;message?:string|null;next_attempt_at?:string|null;automatic_memory?:boolean;title:string;created_at:string;locator:{date?:string;source_type?:'capture'|'journal'|'source';purpose?:'record'|'memory_history';job_id?:string|null;source_id?:string;source_date?:string|null;conversation_id?:string;turn_id?:string};actual_runtime:null|{model:string;effort:string|null;settings_revision:number};configured_runtime:{model:string;effort:string|null;settings_revision:number}}
export type AIQueuePage={items:AIQueuedTask[];total:number;has_more:boolean;next_offset:number|null;counts:{queued:number;running:number;waiting:number};paused:boolean;scope:string}
export type AIControlPending={key:string;revision:number;body:AIConfigurationInput;action:'configuration'|'pause'|'resume'}
type ControlTransport=<T>(path:string,options?:{method?:string;body?:string;headers?:Record<string,string>;timeoutMs?:number})=>Promise<T>
export function aiControlAccess(transport:ControlTransport){return {
  settings:()=>transport<AISettingsResult>('/ai/settings'),
  apiConfig:()=>transport<{base_url:string;api_key_configured:boolean}>('/ai/api-config'),
  saveApiConfig:(base_url:string,api_key:string)=>transport<{base_url:string;api_key_configured:boolean}>('/ai/api-config',{method:'PUT',body:JSON.stringify({base_url,...(api_key?{api_key}:{})})}),
  models:(base_url:string,api_key:string)=>transport<{models:{id:string}[];note?:string}>('/ai/models',{method:'POST',body:JSON.stringify({base_url,...(api_key?{api_key}:{})}),timeoutMs:60000}),
  runtime:(refresh=false)=>transport<AIRuntime>('/ai/runtime?refresh='+String(refresh),{timeoutMs:60000}),
  antigravityRuntime:(refresh=false)=>transport<AIRuntime>('/ai/antigravity/runtime?refresh='+String(refresh),{timeoutMs:60000}),
  queue:(offset=0)=>transport<AIQueuePage>('/ai/queue?'+new URLSearchParams({offset:String(offset),limit:'20'})),
  save:(pending:AIControlPending)=>transport<AISettingsResult>('/ai/settings',{method:'PUT',body:JSON.stringify(pending.body),headers:{'Idempotency-Key':pending.key,'If-Match':`"${pending.revision}"`}})
}}
export const accountRemaining=(window:AIQuotaWindow|null)=>window&&typeof window.used_percent==='number'&&Number.isFinite(window.used_percent)?Math.max(0,Math.min(100,100-window.used_percent)):null
export const taskReasonLabel=(task:AIQueuedTask)=>task.status==='succeeded'?'已完成，结果已保存':task.status==='cancelled'?'已取消，已有结果与历史保留':({queued:'等待后台执行',running:'正在执行',paused:'后台已暂停，原任务保留',quota_wait:'等待账户额度有效刷新确认恢复',budget_wait:'等待本次或每日预算恢复，已有结果保留',authorization_wait:'等待在原记录主动授权继续，成功片段保留',automatic_disabled:'自动整理已关闭，已有结果保留',retry_cooldown:'上次尝试未完成，等待冷却后按原授权继续',lease_expired:'任务状态未按时更新，需回原入口核对',failed:'执行失败，可回原入口主动恢复',interrupted:'执行中断，回原入口主动恢复'} as Record<string,string>)[task.reason]||'回原入口核对状态'
export function pauseConfiguration(current:AIConfiguration,paused:boolean):AIConfigurationInput{return {model:current.model,effort:current.effort,paused,...(current.provider?{provider:current.provider}:{})}}
export const configurationModelLabel=(task:AIQueuedTask)=>task.actual_runtime?`${task.actual_runtime.model}${task.actual_runtime.effort?' · '+task.actual_runtime.effort:''}`:task.status==='queued'&&task.stored_status==='queued'?'尚未留存调用配置':'未留存该次配置'

export const aiTaskCanOpen=(task:AIQueuedTask)=>task.kind==='day_writing_polish'?validRouteDate(task.locator.date||''):task.kind==='history_answer'?!!(task.locator.conversation_id&&task.locator.turn_id):!!(task.locator.source_id&&task.locator.source_type&&(task.locator.purpose==='memory_history'||task.locator.source_type==='capture'||/^\d{4}-\d{2}-\d{2}$/.test(task.locator.source_date||'')))
