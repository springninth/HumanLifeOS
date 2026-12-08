import {ApiError} from './api'
export type AiRecovery={category:'rate_limit'|'authentication'|'network'|'timeout'|'configuration'|'invalid_output'|'source_changed'|'unknown';retryable:boolean;next_action:'retry_after_limit_reset'|'sign_in_again'|'check_network_then_retry'|'retry_manually'|'fix_configuration_then_retry'|'review_output_then_retry'|'save_current_source'|'check_runtime_then_retry';requires_new_grant:boolean;same_source_revision_allowed:boolean}
export function recoveryForError(cause:unknown):AiRecovery|null{
  if(!(cause instanceof ApiError))return null
  if(cause.details?.recovery)return cause.details?.recovery
  const code=cause.code||'',category:AiRecovery['category']=code==='CODEX_RATE_LIMITED'?'rate_limit':code==='CODEX_NOT_CONNECTED'?'authentication':code==='CODEX_NETWORK_UNAVAILABLE'||cause.status===0?'network':['CODEX_TIMEOUT','CODEX_INTERRUPTED','WORKER_LEASE_EXPIRED'].includes(code)?'timeout':['CODEX_SCHEMA_INVALID','CODEX_CONFIGURATION_UNSUPPORTED','CODEX_MODEL_UNSUPPORTED','CODEX_RUNTIME_PERMISSION','CODEX_UNAVAILABLE','CODEX_EVENT_FORMAT_UNSUPPORTED'].includes(code)?'configuration':['CODEX_INVALID_OUTPUT','CODEX_OUTPUT_TOO_LARGE','CODEX_TOOL_OUTPUT_REJECTED','CODEX_EVENT_ERROR'].includes(code)?'invalid_output':['SOURCE_CHANGED','SOURCE_REVISION_MISMATCH','REVISION_MISMATCH'].includes(code)?'source_changed':'unknown'
  const next_action:AiRecovery['next_action']=category==='rate_limit'?'retry_after_limit_reset':category==='authentication'?'sign_in_again':category==='network'?'check_network_then_retry':category==='timeout'?'retry_manually':category==='configuration'?'fix_configuration_then_retry':category==='invalid_output'?'review_output_then_retry':category==='source_changed'?'save_current_source':'check_runtime_then_retry'
  return{category,retryable:category!=='source_changed',next_action,requires_new_grant:true,same_source_revision_allowed:category!=='source_changed'}
}
export function recoveryNextAction(recovery:AiRecovery|null|undefined){return !recovery?'':({retry_after_limit_reset:'额度或请求频率恢复后，再主动重试；不用为了重试修改原文。',sign_in_again:'请在运行服务的系统用户下重新登录 Codex，再刷新连接状态并主动重试。',check_network_then_retry:'检查网络与本机服务，恢复后再主动重试。',retry_manually:'执行已超时或中断，检查状态后可主动再试。',fix_configuration_then_retry:'修复 CLI、模型或运行权限配置后，再主动重试。',review_output_then_retry:'本次输出未通过核验，未将其写为事实；核对后可主动再试。',save_current_source:'来源已变化或不可用，请保存并核对当前版本，不能重试旧证据。',check_runtime_then_retry:'检查本机运行环境和连接，问题恢复后再主动重试。'}[recovery.next_action])}
export const needsPersistentStatusCheck=(cause:unknown)=>!(cause instanceof ApiError)||[0,408,504].includes(cause.status)
export function draftRecoveryText(cause:unknown){
  const preserved='之前的正文、保存结果、问题与选项仍保留。'
  if(needsPersistentStatusCheck(cause)&&!(cause instanceof ApiError&&cause.code==='CODEX_TIMEOUT'))return '本次同步生成未收到确定结果，不能认定模型没有执行。这里没有可恢复的后台草稿任务；不会自动重发，请先检查连接，再决定是否主动重新生成。'+preserved
  return [(cause as Error).message,recoveryNextAction(recoveryForError(cause)),preserved].filter(Boolean).join(' ')
}
