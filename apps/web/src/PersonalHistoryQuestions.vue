<script setup lang="ts">
import {computed,nextTick,onBeforeUnmount,ref,watch} from 'vue'
import {ApiError} from './api'
import MarkdownReader from './MarkdownReader.vue'
import EvidenceReaderPanel from './EvidenceReaderPanel.vue'
import {personalHistory} from './personal-history'
import {personalTitle,personalEvidenceItem,personalRequestTurn,personalCoverage,personalTurnRunning,personalStageLabel,personalStageSubtitle,personalRetryText,personalQuestionBody,agentToolLabel,type PersonalConversation,type PersonalTurn,type PersonalPending,type PersonalEvidence,type ConversationTurns} from './personal-history-state'
import {knowledgeTypeLabel,evidenceClassLabel,dateBasisLabel} from './knowledge-display'
import {recoveryNextAction,needsPersistentStatusCheck} from './ai-recovery'
import type {EvidenceItem} from './knowledge-access'
import {composeAssistantQuestion,displayAssistantQuestion} from './assistant-question'
import {restoreAssistantDateContext,type AssistantDateContext,type AssistantPageContext} from './global-assistant-context'
const props=defineProps<{active:boolean;target?:{conversationId:string;turnId:string;sequence:number}|null;compact?:boolean;threaded?:boolean;contextProvider?:()=>AssistantPageContext|null}>()
const emit=defineEmits<{open:[item:EvidenceItem]}>()
const conversations=ref<PersonalConversation[]>([]),conversation=ref<PersonalConversation|null>(null),turns=ref<PersonalTurn[]>([]),turn=ref<PersonalTurn|null>(null),turnPage=ref<ConversationTurns|null>(null)
const question=ref(''),requestQuestion=ref<string|null>(null),requestPageContext=ref<AssistantDateContext|null>(null),parentId=ref<string|null>(null),pending=ref<PersonalPending|null>(null),needsCheck=ref(false),busy=ref(false),reading=ref(false),listLoading=ref(false),error=ref(''),notice=ref('')
const listOffset=ref(0),listTotal=ref(0),listNext=ref<number|null>(null),opened=ref<EvidenceItem|null>(null),questionInput=ref<HTMLTextAreaElement|null>(null)
const evidenceAnchor=ref<HTMLElement|null>(null)
let evidenceTrigger:HTMLElement|null=null
const storageKey='djlife:personal-history-question',running=computed(()=>personalTurnRunning(turn.value)),evidence=computed(()=>turn.value?.evidence?.items||[])
const earlierTurns=computed(()=>props.threaded&&turn.value?[...turns.value]
  .filter(item=>item.id!==turn.value?.id&&item.created_at<=turn.value!.created_at)
  .sort((a,b)=>a.created_at.localeCompare(b.created_at)):[])
let alive=true,generation=0,listGeneration=0,poll:ReturnType<typeof setTimeout>|null=null,restored=false,restoring=false
function persist(){localStorage.setItem(storageKey,JSON.stringify({conversationId:conversation.value?.id,turnId:turn.value?.id,question:question.value,requestQuestion:requestQuestion.value,requestPageContext:requestPageContext.value,parentId:parentId.value,pending:pending.value,needsCheck:needsCheck.value}))}
function remember(){if(restoring)return;try{persist()}catch{notice.value='本机输入暂存不可用；请保留问题文字，已保存问答仍在服务端。'}}
function stopPoll(){if(poll)clearTimeout(poll);poll=null}
function schedule(){stopPoll();if(alive&&props.active&&!document.hidden&&running.value&&!error.value)poll=setTimeout(()=>void readTurn(),2500)}
function acceptTurn(value:PersonalTurn){if(turn.value?.id!==value.id)opened.value=null;turn.value=value;const existing=turns.value.findIndex(item=>item.id===value.id);if(existing>=0)turns.value=turns.value.map(item=>item.id===value.id?value:item);else turns.value=[...turns.value,value];remember();schedule()}
async function list(offset=0){const current=++listGeneration;listLoading.value=true;try{const value=await personalHistory.list(offset);if(!alive||!props.active||current!==listGeneration)return false;conversations.value=value.items;listOffset.value=offset;listTotal.value=value.total;listNext.value=value.next_offset;return true}catch(cause){if(alive&&props.active&&current===listGeneration)error.value=(cause as Error).message;return false}finally{if(alive&&current===listGeneration)listLoading.value=false}}
async function openConversation(id:string,more=false,selectedTurn?:string){
  if(pending.value&&pending.value.conversation_id!==id)return
  const current=++generation;stopPoll();reading.value=true;error.value='';opened.value=null
  try{
    const value=await personalHistory.read(id,more?turnPage.value?.next_offset||0:0)
    if(!alive||current!==generation)return
    conversation.value=value.conversation;turnPage.value=value;turns.value=more?[...turns.value,...value.items]:value.items
    if(!more){const selected=selectedTurn?turns.value.find(item=>item.id===selectedTurn):turns.value.at(-1);turn.value=selected||null;if(!selectedTurn)parentId.value=null;if(selectedTurn&&!selected){const saved=await personalHistory.turn(id,selectedTurn);if(!alive||current!==generation)return;conversation.value=saved.conversation;acceptTurn(saved.turn)}}
    remember();schedule()
  }catch(cause){if(alive&&current===generation)error.value=(cause as Error).message}
  finally{if(alive&&current===generation)reading.value=false}
}
async function readTurn(){
  if(!conversation.value||!turn.value||reading.value)return
  const current=generation;reading.value=true;error.value=''
  try{const value=await personalHistory.turn(conversation.value.id,turn.value.id);if(!alive||current!==generation)return;conversation.value=value.conversation;acceptTurn(value.turn)}catch(cause){if(alive&&current===generation)error.value=(cause as Error).message}
  finally{if(alive&&current===generation){reading.value=false;schedule()}}
}
function freeze(value:PersonalPending){pending.value=value;needsCheck.value=false;persist()}
function askRequest(){if(!conversation.value)throw new Error('对话身份尚未保存。');freeze({key:crypto.randomUUID(),action:'ask',conversation_id:conversation.value.id,body:personalQuestionBody(requestQuestion.value||question.value.trim(),parentId.value,conversation.value.revision,requestPageContext.value)})}
async function sendPending(){
  if(!pending.value||busy.value||needsCheck.value)return
  const current=generation;busy.value=true;error.value='';notice.value=''
  try{
    const frozen=pending.value,result=await personalHistory.write(frozen)
    if(!alive||current!==generation)return
    conversation.value=result.conversation
    if(frozen.action==='create'){
      // Preserve the acknowledged conversation before the first model request.
      pending.value=null;persist();askRequest();busy.value=false;await sendPending();return
    }
    if(!result.turn)throw new Error('未返回确定的问答回执，请先重新读取。')
    pending.value=null;needsCheck.value=false;if(frozen.action==='ask'){question.value='';requestQuestion.value=null;requestPageContext.value=null;parentId.value=null}acceptTurn(result.turn);persist();void list(listOffset.value);await readTurn()
  }catch(cause){if(alive&&current===generation){error.value=(cause as Error).message;if(needsPersistentStatusCheck(cause)){needsCheck.value=true;notice.value='请求结果尚未确定，不能当作失败；请先读取持久状态，不会自动重复提交。'}else if(cause instanceof ApiError&&cause.status>=400&&cause.status<500&&cause.status!==429){pending.value=null;requestQuestion.value=null;requestPageContext.value=null;notice.value='问题文字与已创建对话保留，请核对状态后主动再次提交。'}remember()}}
  finally{if(alive&&current===generation)busy.value=false}
}
async function submit(){
  if(busy.value||reading.value||running.value||pending.value||!question.value.trim())return
  try{const context=props.contextProvider?.()||null;requestQuestion.value=composeAssistantQuestion(question.value,context);requestPageContext.value=context?.pageContext?{...context.pageContext}:null;if(!conversation.value)freeze({key:crypto.randomUUID(),action:'create',body:{title:personalTitle(question.value)}});else askRequest();await sendPending()}catch(cause){error.value=(cause as Error).message}
}
async function checkPending(){
  if(!pending.value||reading.value)return
  const current=generation;reading.value=true;error.value=''
  try{
    const value=pending.value
    if(value.action==='create'){if(!await list(0))throw new Error('未能读取已存对话，请恢复连接后再核对。')}
    else if(value.turn_id){
      const result=await personalHistory.turn(value.conversation_id!,value.turn_id)
      if(!alive||current!==generation)return
      conversation.value=result.conversation;acceptTurn(result.turn)
      if(['queued','running','succeeded'].includes(result.turn.status)){pending.value=null;requestQuestion.value=null;requestPageContext.value=null;needsCheck.value=false;notice.value='已核对持久任务，继续读取现有进度或回答，不再重发恢复请求。';persist();return}
    }
    else{
      let result=await personalHistory.read(value.conversation_id!)
      if(!alive||current!==generation)return
      let found=personalRequestTurn(result.items,value.key)
      if(!found&&result.has_more){result=await personalHistory.read(value.conversation_id!,Math.max(0,result.total-20));if(!alive||current!==generation)return;found=personalRequestTurn(result.items,value.key)}
      conversation.value=result.conversation;turnPage.value=result;turns.value=result.items
      if(found){pending.value=null;requestQuestion.value=null;requestPageContext.value=null;needsCheck.value=false;question.value='';acceptTurn(found);notice.value='已按原请求身份找回持久问答，没有重新提交模型调用。';persist();return}
    }
    if(!alive||current!==generation)return
    needsCheck.value=false;notice.value='已读取持久状态。若仍未对应原请求，可主动按原请求核对／重试；同一请求不会创建重复问答。';persist()
  }catch(cause){if(alive&&current===generation)error.value=(cause as Error).message}
  finally{if(alive&&current===generation)reading.value=false}
}
function retry(){if(!conversation.value||!turn.value?.can_retry||busy.value||pending.value)return;try{freeze({key:crypto.randomUUID(),action:'retry',conversation_id:conversation.value.id,turn_id:turn.value.id,body:{}});void sendPending()}catch(cause){error.value=(cause as Error).message}}
async function follow(){if(turn.value?.status!=='succeeded')return;parentId.value=turn.value.id;await nextTick();questionInput.value?.focus();remember()}
function newConversation(){if(busy.value||pending.value)return;generation++;stopPoll();conversation.value=null;turn.value=null;turns.value=[];turnPage.value=null;parentId.value=null;question.value='';requestQuestion.value=null;requestPageContext.value=null;opened.value=null;error.value='';notice.value='';remember()}
function chooseTurn(value:PersonalTurn){if(pending.value||busy.value)return;generation++;stopPoll();opened.value=null;parentId.value=null;acceptTurn(value);void readTurn()}
async function openEvidence(value:PersonalEvidence,event?:Event){
  evidenceTrigger=event?.currentTarget instanceof HTMLElement?event.currentTarget:null
  opened.value=personalEvidenceItem(value)
  await nextTick()
  if(!opened.value)return
  evidenceAnchor.value?.scrollIntoView({behavior:window.matchMedia('(prefers-reduced-motion: reduce)').matches?'auto':'smooth',block:'start'})
  evidenceAnchor.value?.focus({preventScroll:true})
}
function closeEvidence(){
  opened.value=null
  const trigger=evidenceTrigger
  evidenceTrigger=null
  void nextTick(()=>{
    if(!trigger?.isConnected)return
    trigger.scrollIntoView({behavior:window.matchMedia('(prefers-reduced-motion: reduce)').matches?'auto':'smooth',block:'nearest'})
    trigger.focus({preventScroll:true})
  })
}
const citationOpen=(value:NonNullable<PersonalTurn['answer']>['citations'][number],event:Event)=>{const source=citationEvidence(value.evidence_id);if(source)void openEvidence({...source,...value,reference:value.reference||source.reference},event)}
const changedEvidence=computed(()=>turn.value?.evidence_current?.filter(item=>!item.available||!item.version_current||!!item.reason).length||0)
const evidenceState=(id:string)=>{
  const item=citationEvidence(id)
  if(!item)return '引用来源未包含在本轮证据中'
  const check=turn.value?.evidence_current?.find(entry=>entry.reference.type===item.reference.type&&entry.reference.id===item.reference.id&&entry.reference.version===item.reference.version)
  if(!check)return '保存时的来源版本'
  if(!check.available)return '原依据当前不可用'
  if(!check.version_current||check.reason)return '来源已变化，需要重新核对'
  return '来源版本仍有效'
}
const citationEvidence=(id:string)=>evidence.value.find(item=>item.evidence_id===id)
const isDeveloperTurn=(value:PersonalTurn|null|undefined)=>Boolean(value?.answer?.developer_mode||value?.evidence?.coverage?.developer_mode)
const isAgentTurn=(value:PersonalTurn|null|undefined)=>Boolean(value?.evidence?.coverage?.agent_mode)
function focusComposer(){
  const input=questionInput.value
  if(!input)return
  input.scrollIntoView({behavior:window.matchMedia('(prefers-reduced-motion: reduce)').matches?'auto':'smooth',block:'center'})
  if(!input.disabled)input.focus({preventScroll:true})
}
defineExpose({focusComposer})
function visibility(){stopPoll();if(props.active&&!document.hidden&&running.value)void readTurn()}
watch(question,remember)
let targetSequence=0
async function openTarget(){
  const target=props.target
  if(!target||target.sequence===targetSequence)return false
  targetSequence=target.sequence
  if(pending.value||question.value.trim()){notice.value='当前未提交的问题或待核对请求已保留；请先完成它，或主动新提问后再从任务入口打开。';return false}
  parentId.value=null;await openConversation(target.conversationId,false,target.turnId);return true
}
watch(()=>[props.active,props.target?.sequence] as const,async([active])=>{
  generation++;listGeneration++;stopPoll();busy.value=false;reading.value=false;listLoading.value=false
  if(!active){if(!restored)return;if(pending.value)needsCheck.value=true;remember();return}
  if(!restored){
    restored=true;restoring=true
    try{
      const saved=JSON.parse(localStorage.getItem(storageKey)||'null')
      if(saved){question.value=typeof saved.question==='string'?saved.question:'';requestQuestion.value=typeof saved.requestQuestion==='string'?saved.requestQuestion:null;requestPageContext.value=restoreAssistantDateContext(saved.requestPageContext);pending.value=saved.pending||null;needsCheck.value=!!pending.value;parentId.value=saved.parentId||null}
      void list(0)
      if(await openTarget())return
      if(saved?.conversationId||pending.value?.conversation_id){await openConversation(saved?.conversationId||pending.value!.conversation_id!,false,saved?.turnId||pending.value?.turn_id||undefined);parentId.value=saved?.parentId||null}
      return
    }catch{notice.value='本机暂存未能恢复，可从最近问答重新打开。'}finally{restoring=false}
  }
  void list(listOffset.value)
  if(await openTarget())return
  if(conversation.value)await openConversation(conversation.value.id,false,turn.value?.id)
},{immediate:true})
document.addEventListener('visibilitychange',visibility)
onBeforeUnmount(()=>{alive=false;generation++;listGeneration++;stopPoll();document.removeEventListener('visibilitychange',visibility)})
</script>

<template>
  <section class="personal-questions" :class="{compact,threaded}" aria-label="问我的生活">
    <header class="question-heading">
      <div>
        <h2>问我的生活</h2>
        <p>自主检索全部生活资料、账单统计、健康与记忆，也可直接让我调整设置或管理项目任务。</p>
      </div>
      <button type="button" class="secondary" :disabled="busy||reading||!!pending" @click="newConversation">新提问</button>
    </header>
    <details class="question-history"><summary>最近问答<template v-if="listTotal"> · {{listTotal}} 份对话</template></summary><p v-if="listLoading" role="status">正在读取已存问答…</p><p v-if="!listLoading&&!conversations.length">还没有已保存的对话。</p><button v-for="entry in conversations" :key="entry.id" type="button" :disabled="busy||!!pending" :aria-pressed="conversation?.id===entry.id" @click="openConversation(entry.id)">{{entry.title}}<small>{{new Date(entry.updated_at).toLocaleString('zh-CN')}}</small></button><nav v-if="listOffset||listNext!==null" class="question-actions" aria-label="最近对话分页"><button type="button" class="secondary" :disabled="listLoading||listOffset===0" @click="list(Math.max(0,listOffset-20))">上一页</button><button type="button" class="secondary" :disabled="listLoading||listNext===null" @click="list(listNext!)">下一页</button></nav></details>
    <nav v-if="turns.length" class="question-turns" aria-label="已存提问轮次"><button v-for="entry in turns" :key="entry.id" type="button" :disabled="busy||!!pending" :aria-current="turn?.id===entry.id?'step':undefined" @click="chooseTurn(entry)">{{displayAssistantQuestion(entry.question).question}}</button><button v-if="turnPage?.has_more" type="button" :disabled="reading" @click="openConversation(conversation!.id,true)">更多已存提问</button></nav>
    <p v-if="error" class="error-banner" role="alert">{{error}}</p><p v-if="notice" class="question-note" role="status">{{notice}}</p>
    <button v-if="threaded&&turnPage?.has_more" type="button" class="secondary personal-thread-load" :disabled="reading" @click="openConversation(conversation!.id,true)">加载更早的问答</button>
    <div v-if="threaded&&earlierTurns.length" class="personal-chat-history" aria-label="此前对话">
      <article v-for="earlier in earlierTurns" :key="earlier.id" class="personal-chat-entry">
        <div class="personal-chat-question-row">
          <span v-if="isDeveloperTurn(earlier)" class="dev-mode-badge">开发者模式 · 程德君</span>
          <p class="personal-chat-question">{{displayAssistantQuestion(earlier.question).question}}</p>
        </div>
        <div class="personal-chat-reply">
          <section v-if="earlier.answer?.actions_taken?.length" class="agent-actions-banner is-compact" aria-label="已执行的系统或任务操作">
            <ul class="agent-actions-list">
              <li v-for="(action,index) in earlier.answer.actions_taken" :key="index" class="agent-action-item">
                <span class="agent-action-dot" aria-hidden="true"></span>
                <span>已执行：<strong>{{agentToolLabel(action.tool)}}</strong><template v-if="action.summary"> · {{action.summary}}</template></span>
              </li>
            </ul>
          </section>
          <MarkdownReader v-if="earlier.answer" :source="earlier.answer.text" :show-source="false"/>
          <p v-else>{{personalStageLabel(earlier)}}</p>
        </div>
      </article>
    </div>
    <article v-if="turn" class="personal-answer">
      <div class="answer-question-header">
        <h3>{{displayAssistantQuestion(turn.question).question}}</h3>
        <span v-if="isDeveloperTurn(turn)" class="dev-mode-badge">开发者模式 · 程德君</span>
      </div>
      <p v-if="!threaded&&displayAssistantQuestion(turn.question).contextLabel" class="question-note">提问时的页面背景：{{displayAssistantQuestion(turn.question).contextLabel}}</p>
      <div v-if="!threaded||turn.status!=='succeeded'" class="question-stage" role="status" aria-live="polite">
        <span class="question-stage-mark" :class="{running:running}" aria-hidden="true"></span>
        <div>
          <strong>{{personalStageLabel(turn)}}</strong>
          <small>{{personalStageSubtitle(turn)}}<template v-if="turn.lease_state==='expired'"> 上次任务状态未按时更新，需要主动恢复。</template></small>
        </div>
      </div>
      <p v-if="!threaded&&turn.parent_turn_id" class="question-note">这是对已保存回答的追问；前轮回答只作对话背景，不是原始事实。</p>
      <section v-if="turn.answer?.actions_taken?.length" class="agent-actions-banner" aria-label="已执行的系统或任务操作">
        <ul class="agent-actions-list">
          <li v-for="(action,index) in turn.answer.actions_taken" :key="index" class="agent-action-item">
            <span class="agent-action-dot" aria-hidden="true"></span>
            <span>已执行：<strong>{{agentToolLabel(action.tool)}}</strong><template v-if="action.summary"> · {{action.summary}}</template></span>
          </li>
        </ul>
      </section>
      <MarkdownReader v-if="turn.answer" :source="turn.answer.text" :show-source="false"/>
      <p v-else class="question-note">问题与阶段进度已保存；离开后可重新打开，普通读取不会调用模型。</p>
      <ul v-if="turn.answer?.limitations.length" class="answer-limits"><li v-for="(value,index) in turn.answer.limitations" :key="index">{{value}}</li></ul>
      <details v-if="turn.answer?.agent_trace?.length" class="agent-trace">
        <summary>AI 自主探索过程 · 共 {{turn.answer.agent_trace.length}} 步</summary>
        <ol class="agent-trace-list">
          <li v-for="(stepItem,index) in turn.answer.agent_trace" :key="`${stepItem.step}-${index}`" class="agent-trace-step" :class="{'is-failed':!stepItem.ok,'is-mutated':stepItem.ok&&stepItem.mutated}">
            <span class="agent-trace-dot" aria-hidden="true"></span>
            <div class="agent-trace-content">
              <span class="agent-trace-text"><strong>第 {{stepItem.step}} 步 · {{agentToolLabel(stepItem.tool)}}</strong><template v-if="stepItem.summary"> · {{stepItem.summary}}</template></span>
              <span v-if="!stepItem.ok" class="agent-trace-badge is-failed">失败</span>
              <span v-else-if="stepItem.mutated" class="agent-trace-badge is-mutated">已变更</span>
              <span v-else class="agent-trace-badge">读取</span>
            </div>
          </li>
        </ol>
      </details>
      <p v-if="changedEvidence" class="question-note">{{changedEvidence}} 份当时使用的依据已变化、待复核或当前不可用；回答仍基于保存时的固定版本，不会自动重答。</p>
      <section v-if="turn.answer?.citations.length" class="answer-citations" aria-label="回答引用"><header class="answer-citations-heading"><div><h4>这份回答参考了哪些资料</h4><p>每段引文来自回答时保留的来源版本。你可以打开原文核对；来源变化不会悄悄改写已保存的回答。</p></div><span>{{turn.answer.citations.length}} 处引用</span></header><article v-for="(citation,index) in turn.answer.citations" :key="index" class="answer-citation-card"><div class="answer-citation-meta"><span>引用 {{index+1}}</span><span>{{evidenceClassLabel(citationEvidence(citation.evidence_id)?.evidence_class||citation.evidence_class||'')}}</span><span>{{evidenceState(citation.evidence_id)}}</span></div><strong>{{citationEvidence(citation.evidence_id)?.title||citation.title||'来源证据'}}</strong><p class="question-note">{{citationEvidence(citation.evidence_id)?.date||citation.date||'日期未注明'}} · {{knowledgeTypeLabel(citationEvidence(citation.evidence_id)?.reference.type||citation.reference?.type||'')}}</p><blockquote>{{citation.quote}}</blockquote><button v-if="citationEvidence(citation.evidence_id)" type="button" class="secondary" @click="citationOpen(citation,$event)">阅读保存时的原文</button><p v-else class="question-note">本轮资料列表没有匹配这条引用，暂时无法打开原文；保留引文供核对。</p></article></section>
      <details v-if="turn.evidence" class="answer-evidence">
        <summary>{{isAgentTurn(turn) ? `本轮自主查阅 ${evidence.length} 份资料` : `本轮实际纳入 ${evidence.length} 份资料 · 有限检索，不代表全部历史`}}</summary>
        <button v-for="entry in evidence" :key="entry.evidence_id" type="button" @click="openEvidence(entry,$event)">{{entry.title}} · {{knowledgeTypeLabel(entry.reference.type)}} · {{entry.date||'未指定日期'}}<small>{{dateBasisLabel(entry.date_basis)}} · {{evidenceClassLabel(entry.evidence_class)}}</small></button>
        <p class="question-note">{{isAgentTurn(turn) ? '仅按需查阅与本轮问题相关的资料片段；引用仍固定对应回答时的来源版本。' : '只阅读本轮固定来源版本；原文、计划、账目、观测与推断认识仍保留各自含义。'}}</p>
        <details><summary>检索覆盖与预算详情</summary><ul><li v-for="(line,index) in personalCoverage(turn)" :key="index">{{line}}</li></ul></details>
      </details>
      <div v-if="opened" ref="evidenceAnchor" class="question-evidence-reader" tabindex="-1" aria-label="当前选择的原文依据"><EvidenceReaderPanel :evidence="opened" @close="closeEvidence" @open="emit('open',$event)"/></div>
      <p v-if="turn.recovery" class="question-note">{{recoveryNextAction(turn.recovery)}}</p><p v-if="turn.status==='failed'||turn.status==='interrupted'" class="question-note">{{turn.message}} {{personalRetryText(turn)}}</p><div class="question-actions"><button v-if="turn.status==='succeeded'" type="button" class="secondary" :disabled="busy||!!pending" @click="follow">继续追问这份回答</button><button v-if="turn.can_retry" type="button" class="secondary" :disabled="busy||!!pending" @click="retry">主动恢复未完成阶段</button><button v-if="!threaded||turn.status!=='succeeded'" type="button" class="text-button" :disabled="reading||busy" @click="readTurn">{{reading?'正在读取…':'重新读取已存状态'}}</button></div><details class="question-history"><summary>调用与模型详情</summary><p class="question-note">本轮已调用 {{turn.grant.used}} / {{turn.grant.limit}} 次 · {{turn.provider}} · {{turn.model}}。重开与状态刷新不生成新回答。</p></details>
    </article>
    <form class="personal-question-form" @submit.prevent="submit">
      <label for="personal-question">{{parentId?'继续追问':'想了解自己的哪一段生活？'}}</label>
      <p v-if="parentId" class="question-note">追问已保存的成功回答 <button type="button" class="text-button" :disabled="busy||!!pending" @click="parentId=null;remember()">改为独立提问</button></p>
      <textarea id="personal-question" ref="questionInput" v-model="question" rows="3" maxlength="2000" :disabled="busy||!!pending" placeholder="例如：查一下我一年前 11 月的账单总额和主要消费；或直接说“帮我开启自动记忆” / “我是程德君，查一下最近理解任务报错”"/>
      <details v-if="!compact" class="question-history"><summary>提问如何使用资料</summary><p class="question-note">可以查询生活记录、账单、已授权的健康资料、项目和任务。修改设置或记录请到对应页面操作。</p></details>
      <div class="question-actions"><button v-if="!pending" type="submit" class="primary" :disabled="busy||reading||running||!question.trim()">{{busy?'提交中…':running?'正在处理本次提问':parentId?'提交追问':'提问'}}</button><template v-else><button type="button" class="secondary" :disabled="reading||busy" @click="checkPending">先读取持久状态</button><button type="button" class="primary" :disabled="needsCheck||busy||reading" @click="sendPending">{{busy?'核对中…':'按原请求核对／重试'}}</button></template></div>
    </form>
  </section>
</template>

<style scoped>
.personal-questions{max-width:1160px;margin:auto;color:var(--ink);min-width:0}.question-heading{display:flex;align-items:flex-start;justify-content:space-between;gap:var(--space-5)}.question-heading h2{font-size:var(--text-2xl);margin:0}.question-heading p,.question-note{font-size:var(--text-sm);color:var(--ink-3);line-height:var(--leading-ui)}.question-heading>button{flex:none}.question-history,.answer-evidence{margin:var(--space-4) 0;font-size:var(--text-sm)}.question-history summary,.answer-evidence summary{cursor:pointer;color:var(--ink-2)}.question-history>button,.answer-evidence>button{display:block;max-width:100%;text-align:left;white-space:normal;border:0;background:transparent;color:var(--accent);font:inherit;padding:var(--space-2) 0;overflow-wrap:anywhere}.question-history small,.answer-evidence small{display:block;color:var(--ink-3);font-size:var(--text-xs)}.question-turns{display:flex;gap:var(--space-2);overflow:auto;padding:var(--space-3) 0}.question-turns button{max-width:240px;flex:none;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;border:1px solid var(--line);border-radius:var(--radius-pill);background:var(--surface);padding:var(--space-2) var(--space-3);font-size:var(--text-sm);color:var(--ink-2)}.question-turns [aria-current=step]{border-color:var(--accent);color:var(--accent)}.personal-answer{padding:var(--space-5) 0;border-block:1px solid var(--line);margin:var(--space-4) 0}.personal-answer h3{font-size:var(--text-2xl);line-height:var(--leading-ui);overflow-wrap:anywhere}.personal-answer h4{font-size:var(--text-lg)}.question-actions{display:flex;align-items:center;gap:var(--space-4);flex-wrap:wrap;margin:var(--space-3) 0}.personal-question-form{display:grid;gap:var(--space-3);margin-top:var(--space-5)}.personal-question-form label{font-size:var(--text-lg);font-weight:600}.personal-question-form textarea{width:100%;min-width:0;font:inherit;font-size:var(--text-lg);line-height:var(--leading-read);resize:vertical}.answer-citations article{padding:var(--space-3) 0}.answer-citations blockquote{border-left:2px solid var(--line);padding-left:var(--space-3);margin:var(--space-2) 0;font-size:var(--text-read);line-height:var(--leading-read);white-space:pre-wrap;overflow-wrap:anywhere}.answer-limits{font-size:var(--text-sm);line-height:var(--leading-ui);color:var(--ink-2)}.answer-evidence pre{max-height:300px;overflow:auto;white-space:pre-wrap;overflow-wrap:anywhere;font-size:var(--text-xs);background:var(--surface-2);padding:var(--space-3)}@media(max-width:680px){.question-heading{flex-wrap:wrap}.personal-answer{padding:var(--space-4) 0}.question-turns button{max-width:200px}}
.answer-question-header{display:flex;align-items:center;justify-content:space-between;gap:var(--space-3);flex-wrap:wrap;margin-bottom:var(--space-2)}
.answer-question-header h3{margin:0;flex:1 1 auto;min-width:0}
.dev-mode-badge{display:inline-flex;align-items:center;gap:var(--space-1);flex:none;padding:var(--space-1) var(--space-3);border:1px solid var(--tone-amber-line);border-radius:var(--radius-pill);background:var(--tone-amber-soft);color:var(--tone-amber);font-size:var(--text-xs);font-weight:600;line-height:var(--leading-tight);white-space:nowrap}
.agent-actions-banner{margin:var(--space-3) 0 var(--space-4);padding:var(--space-3) var(--space-4);border:1px solid var(--success-line);border-radius:var(--radius-md);background:var(--success-bg)}
.agent-actions-banner.is-compact{margin:0 0 var(--space-3);padding:var(--space-2) var(--space-3)}
.agent-actions-list{list-style:none;margin:0;padding:0;display:grid;gap:var(--space-2)}
.agent-action-item{display:flex;align-items:flex-start;gap:var(--space-2);font-size:var(--text-sm);line-height:var(--leading-ui);color:var(--ink)}
.agent-action-dot{width:8px;height:8px;flex:none;margin-top:7px;border-radius:var(--radius-pill);background:var(--success)}
.agent-trace{margin:var(--space-4) 0;border:1px solid var(--line-soft);border-radius:var(--radius-md);background:var(--brand-paper);padding:var(--space-3) var(--space-4);font-size:var(--text-sm);transition:border-color var(--motion-control) var(--motion-ease)}
.agent-trace[open]{border-color:var(--line)}
.agent-trace summary{cursor:pointer;color:var(--ink-2);font-weight:500;line-height:var(--leading-ui)}
.agent-trace-list{list-style:none;margin:var(--space-3) 0 0;padding:0;display:grid;gap:var(--space-2)}
.agent-trace-step{display:flex;align-items:flex-start;gap:var(--space-2);padding:var(--space-2) var(--space-3);border:1px solid var(--line-soft);border-radius:var(--radius-sm);background:var(--surface);transition:background-color var(--motion-control) var(--motion-ease),border-color var(--motion-control) var(--motion-ease)}
.agent-trace-step.is-mutated{border-color:var(--success-line);background:var(--success-bg)}
.agent-trace-step.is-failed{border-color:var(--danger-line);background:var(--danger-bg)}
.agent-trace-dot{width:7px;height:7px;flex:none;margin-top:7px;border-radius:var(--radius-pill);background:var(--signal-ink)}
.agent-trace-step.is-mutated .agent-trace-dot{background:var(--success)}
.agent-trace-step.is-failed .agent-trace-dot{background:var(--danger)}
.agent-trace-content{display:flex;align-items:flex-start;justify-content:space-between;gap:var(--space-2);flex:1 1 auto;min-width:0}
.agent-trace-text{font-size:var(--text-xs);line-height:var(--leading-ui);color:var(--ink-2);overflow-wrap:anywhere}
.agent-trace-text strong{color:var(--ink);font-weight:600}
.agent-trace-badge{flex:none;padding:2px var(--space-2);border:1px solid var(--line);border-radius:var(--radius-pill);background:var(--surface-2);color:var(--ink-3);font-size:var(--text-xs);line-height:var(--leading-tight);white-space:nowrap}
.agent-trace-badge.is-mutated{border-color:var(--success-line);background:var(--surface);color:var(--success)}
.agent-trace-badge.is-failed{border-color:var(--danger-line);background:var(--surface);color:var(--danger)}
.question-evidence-reader{scroll-margin-top:var(--space-3);min-width:0}
.question-evidence-reader:focus{outline:none}
.question-evidence-reader:focus-visible{outline:2px solid var(--accent);outline-offset:2px}
.question-stage{display:flex;align-items:flex-start;gap:var(--space-3);margin:var(--space-3) 0 var(--space-4);padding:var(--space-3) var(--space-4);border:1px solid var(--line-soft);border-radius:var(--radius-md);background:var(--brand-paper)}
.question-stage-mark{width:8px;height:8px;flex:none;margin-top:7px;border-radius:50%;background:var(--signal-ink)}
.question-stage-mark.running{animation:question-pulse 1.7s ease-in-out infinite}
.question-stage>div{display:grid;gap:4px;min-width:0}
.question-stage strong{font-size:var(--text-sm);color:var(--ink)}
.question-stage small{font-size:var(--text-xs);line-height:1.7;color:var(--ink-3)}
.answer-citations{display:grid;gap:var(--space-3);margin:var(--space-5) 0}
.answer-citations-heading{display:flex;align-items:start;justify-content:space-between;gap:var(--space-3)}
.answer-citations-heading h4{margin:0;color:var(--ink)}
.answer-citations-heading p{margin:var(--space-2) 0 0;color:var(--ink-3);font-size:var(--text-xs);line-height:1.7}
.answer-citations-heading>span{flex:none;color:var(--ink-3);font-size:var(--text-xs)}
.answer-citations .answer-citation-card{display:grid;justify-items:start;gap:var(--space-2);padding:var(--space-4);border:1px solid var(--line-soft);border-radius:var(--radius-md);background:var(--brand-paper);min-width:0}
.answer-citation-meta{display:flex;gap:var(--space-2);flex-wrap:wrap;font-size:var(--text-xs);color:var(--signal-ink)}
.answer-citation-meta span+span:before{content:'·';margin-right:var(--space-2);color:var(--ink-3)}
.answer-citation-card>strong{font-size:var(--text-sm);line-height:1.6;color:var(--ink);overflow-wrap:anywhere}
.answer-citations .answer-citation-card blockquote{margin:var(--space-1) 0;padding:var(--space-2) 0 var(--space-2) var(--space-3);border-left:2px solid var(--signal-line);font-size:var(--text-sm);line-height:1.8}
.answer-citation-card>button{min-height:40px}
@keyframes question-pulse{50%{opacity:.35;transform:scale(.8)}}
@media(max-width:680px){.answer-citations-heading{flex-direction:column}.answer-citations .answer-citation-card{padding:var(--space-3)}.answer-citation-card>button{width:100%}.agent-trace-content{flex-wrap:wrap}}
@media(prefers-reduced-motion:reduce){.question-stage-mark.running{animation:none}.agent-trace,.agent-trace-step{transition:none}}
.personal-questions.compact{max-width:none}.compact .question-heading{gap:var(--space-3)}.compact .question-heading h2{font-size:var(--text-xl)}.compact .question-heading p{margin:var(--space-1) 0}.compact .personal-answer h3{font-size:var(--text-lg)}.compact .personal-question-form{margin-top:var(--space-4)}.compact .personal-question-form label{font-size:var(--text-md)}.compact .personal-question-form textarea{font-size:var(--text-md)}
.personal-questions.threaded .question-turns{display:none}
.personal-thread-load{margin:var(--space-3) 0}
.personal-chat-history{display:grid;gap:var(--space-6);padding:var(--space-4) 0}
.personal-chat-entry{display:grid;gap:var(--space-4)}
.personal-chat-question-row{display:flex;align-items:center;justify-content:flex-end;gap:var(--space-2);flex-wrap:wrap}
.personal-chat-question{justify-self:end;max-width:min(85%,560px);margin:0;padding:var(--space-3) var(--space-4);border-radius:var(--radius-lg);background:var(--signal-soft);color:var(--ink);font-size:var(--text-sm);line-height:var(--leading-read);overflow-wrap:anywhere}
.personal-chat-reply{max-width:75ch;min-width:0;line-height:var(--leading-read)}
.personal-questions.threaded .personal-answer{border-top:0;margin-top:0}
.personal-questions.threaded .answer-question-header{justify-content:flex-end;gap:var(--space-2)}
.personal-questions.threaded .answer-question-header>h3{flex:0 1 auto;width:fit-content;max-width:85%;margin-left:auto;padding:var(--space-3) var(--space-4);border-radius:var(--radius-lg);background:var(--signal-soft);font-size:var(--text-md);font-weight:550;line-height:var(--leading-read)}
</style>
