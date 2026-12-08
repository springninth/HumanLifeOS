import type {EvidenceItem,EvidenceReference} from './knowledge-access'
import type {AiRecovery} from './ai-recovery'
import type {AssistantDateContext} from './global-assistant-context'
export type PersonalConversation={id:string;title:string;revision:number;created_at:string;updated_at:string}
export type PersonalEvidence={evidence_id:string;reference:EvidenceReference;title:string;date:string|null;date_basis:string|null;evidence_class:string;scope:string;text:string;actual_span?:{start:number;end:number}}
export type PersonalTurn={request_key:string;id:string;conversation_id:string;parent_turn_id:string|null;question:string;revision:number;status:'queued'|'running'|'failed'|'interrupted'|'succeeded';stored_status:string;stage:'plan'|'evidence'|'answer'|'complete';lease_state:'none'|'active'|'expired';attempts:{plan:number;answer:number;scope:string};grant:{limit:number;remaining:number;used:number};provider:string;model:string;plan:null|{queries:{q:string;types:string[];from:string|null;to:string|null;match:string;version_intent:string}[];relation_hops:number;reason:string};evidence:null|{items:PersonalEvidence[];coverage:Record<string,unknown>&{agent_mode?:boolean;developer_mode?:boolean};context_hash:string};answer:null|{text:string;memory_id?:string|null;citations:({evidence_id:string;quote:string}&Partial<PersonalEvidence>)[];limitations:string[];developer_mode?:boolean;agent_trace?:{step:number;tool:string;summary:string;ok:boolean;mutated?:boolean}[];actions_taken?:{tool:string;summary:string}[]};error_code:string|null;message:string|null;recovery:AiRecovery|null;can_retry:boolean;created_at:string;updated_at:string;evidence_current?:{reference:EvidenceReference;available:boolean;current_version:string|null;version_current:boolean;reason:string|null}[]}
export type ConversationPage={items:PersonalConversation[];total:number;has_more:boolean;next_offset:number|null}
export type ConversationTurns={conversation:PersonalConversation;items:PersonalTurn[];total:number;has_more:boolean;next_offset:number|null}
export type PersonalTurnResult={conversation:PersonalConversation;turn:PersonalTurn}
export type PersonalQuestionBody={question:string;parent_turn_id:string|null;expected_conversation_revision:number;memory_topic?:string;page_context?:AssistantDateContext}
export function personalQuestionBody(question:string,parentTurnId:string|null,revision:number,pageContext:AssistantDateContext|null):PersonalQuestionBody{
  return {question,parent_turn_id:parentTurnId,expected_conversation_revision:revision,...(pageContext?{page_context:{...pageContext}}:{})}
}
export type PersonalPending={key:string;action:'create'|'ask'|'retry';conversation_id?:string;turn_id?:string;body:Record<string,never>|{title:string}|PersonalQuestionBody}
type Transport=<T>(path:string,options?:{method?:string;body?:string;headers?:Record<string,string>;timeoutMs?:number})=>Promise<T>
export function personalHistoryAccess(transport:Transport){
  const path=(id:string)=>'/knowledge/conversations/'+encodeURIComponent(id)
  return {
    list:(offset=0)=>transport<ConversationPage>('/knowledge/conversations?'+new URLSearchParams({offset:String(offset),limit:'20'})),
    read:(id:string,offset=0)=>transport<ConversationTurns>(path(id)+'?'+new URLSearchParams({offset:String(offset),limit:'20'})),
    turn:(id:string,turnId:string)=>transport<PersonalTurnResult>(path(id)+'/turns/'+encodeURIComponent(turnId)),
    write:(pending:PersonalPending)=>{
      const url=pending.action==='create'?'/knowledge/conversations':pending.action==='ask'?path(pending.conversation_id!)+'/turns':path(pending.conversation_id!)+'/turns/'+encodeURIComponent(pending.turn_id!)+'/retry'
      return transport<{conversation:PersonalConversation;turn?:PersonalTurn}>(url,{method:'POST',body:JSON.stringify(pending.body),headers:{'Idempotency-Key':pending.key},timeoutMs:30000})
    }
  }
}
export const personalTurnRunning=(turn:PersonalTurn|null)=>!!turn&&['queued','running'].includes(turn.status)
export const personalStageLabel=(turn:PersonalTurn)=>turn.status==='succeeded'?'回答已保存':turn.status==='queued'?'已排队':({plan:'正在决定查什么',evidence:'正在读取相关证据',answer:'正在根据实际资料回答',complete:'回答已保存'}[turn.stage])
export function personalStageSubtitle(turn:PersonalTurn):string{
  if(turn.status==='running'&&turn.message?.startsWith('第 '))return turn.message
  if(personalTurnRunning(turn))return '问题已保存，正在按阶段查找与整理；可以离开，稍后返回本轮问答。'
  if(turn.status==='succeeded')return turn.evidence?.coverage?.agent_mode?'这份回答已保存，依据来自本轮自主查阅的资料。':'这份回答已保存。依据来自本轮实际读取的资料，不代表全库检索。'
  return '已保存当前任务状态，必要时可以按下方提示核对或恢复。'
}
const AGENT_TOOL_LABELS:Record<string,string>={
  inspect_data_coverage:'盘点资料库覆盖范围',
  query_finance:'查询账单明细',
  aggregate_finance:'计算财务统计',
  browse_by_date:'按日期浏览记录',
  search_records:'检索生活记录',
  read_record:'阅读完整原文',
  query_health_and_activity:'查询健康与电脑活动',
  query_projects_and_tasks:'查看项目与任务',
  read_memories:'读取长期记忆',
  get_system_config:'读取系统配置',
  update_system_config:'修改系统配置',
  manage_work_item:'创建/更新项目任务',
  dev_inspect_diagnostics:'开发者系统诊断',
  dev_query_readonly_sql:'开发者只读 SQL 排查',
}
export function agentToolLabel(tool:string):string{
  return AGENT_TOOL_LABELS[tool]||tool
}
export const personalRetryText=(turn:PersonalTurn)=>!turn.plan?'查找计划尚未成功；主动重试最多调用两次模型，只执行未完成阶段。':!turn.evidence?'查找计划已保留；从取证继续，取证本身不调用模型，回答最多再调用一次。':'查找计划与证据已保存；只继续未完成的回答阶段，最多再调用一次模型。'
export const personalRequestTurn=(items:PersonalTurn[],key:string)=>items.find(item=>item.request_key===key)
export function personalTitle(question:string){let title=question.trim().slice(0,100);if(/[\uD800-\uDBFF]$/.test(title))title=title.slice(0,-1);return title}

export function personalCoverage(turn:PersonalTurn):string[]{
  const lines:string[]=[],coverage=turn.evidence?.coverage
  if(turn.plan){for(const query of turn.plan.queries)lines.push(`查找「${query.q||'相关生活资料'}」${query.from||query.to?'，日期 '+(query.from||'不限')+' 至 '+(query.to||'不限'):''}${query.version_intent==='historical'?'，尝试定位可得历史版本':''}`);lines.push(`最多沿显式关联继续 ${turn.plan.relation_hops} 层；实际纳入 ${turn.evidence?.items.length||0} 份资料。`)}
  if(!coverage)return lines
  if(coverage.partial===true)lines.push('本次仅覆盖有限相关资料，不代表全部人生历史。')
  const queries=Array.isArray(coverage.queries)?coverage.queries:[]
  if(queries.some(value=>value&&typeof value==='object'&&JSON.stringify(value).includes('bounded_lexical')))lines.push('部分综合检索未能使用，已使用有限词面检索补充；不是完整语义覆盖。')
  const omissions=Array.isArray(coverage.omissions)?coverage.omissions:[]
  const reasons=omissions.map(value=>typeof value==='string'?value:value&&typeof value==='object'?String((value as Record<string,unknown>).reason||''):'')
  if(reasons.some(reason=>/budget|truncat/i.test(reason)))lines.push('部分资料因本轮预算省略或截短，引用仅对应实际纳入的片段。')
  if(reasons.some(reason=>/histor|version/i.test(reason)))lines.push('部分旧版本或历史关联未留存，未用当前资料替代。')
  if(omissions.length)lines.push(`另有 ${omissions.length} 项取证限制或省略，不能据此判断生活中没有发生。`)
  return lines
}

export function personalEvidenceItem(value:PersonalEvidence):EvidenceItem{
  const span=value.actual_span,reference={...value.reference,...(span&&Number.isInteger(span.start)&&Number.isInteger(span.end)&&span.start>=0&&span.end>span.start?{start:span.start,end:span.end}:{})}
  return {...reference,reference,title:value.title,excerpt:'',date:value.date,date_basis:value.date_basis,available:true,evidence_class:value.evidence_class,source_review_state:'unknown'}
}
