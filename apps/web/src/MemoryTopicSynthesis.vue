<script setup lang="ts">
import {computed,onBeforeUnmount,onMounted,ref} from 'vue'
import {request} from './api'
import {personalHistory} from './personal-history'
import {personalStageLabel,personalTurnRunning,type PersonalPending,type PersonalTurn} from './personal-history-state'
const props=defineProps<{topic:string}>()
const emit=defineEmits<{saved:[]}>()
type Saved={topic:string;conversationId?:string;turnId?:string;pending?:PersonalPending|null}
type Memory={id:string;claim:string;status:string}
const storageKey='djlife:memory-topic-synthesis'
const saved=ref<Saved|null>(null),turn=ref<PersonalTurn|null>(null),memory=ref<Memory|null>(null),busy=ref(false),error=ref(''),notice=ref('')
let alive=true,timer:ReturnType<typeof setTimeout>|null=null,generation=0
const validTopic=computed(()=>props.topic.length>0&&props.topic.length<=120&&!/[\u0000-\u001f\u007f]/.test(props.topic))
const running=computed(()=>personalTurnRunning(turn.value))
function persist(value:Saved){localStorage.setItem(storageKey,JSON.stringify(value));saved.value=value}
function stop(){if(timer)clearTimeout(timer);timer=null}
function schedule(){stop();if(alive&&!document.hidden&&running.value&&!error.value)timer=setTimeout(()=>void refresh(),2500)}
async function readMemory(id:string){try{const result=await request<{item:Memory}>('/memories/'+encodeURIComponent(id));if(alive&&turn.value?.answer?.memory_id===id){memory.value=result.item;emit('saved')}}catch(cause){if(alive)error.value='认识已保存，但读取失败：'+(cause as Error).message}}
function accept(value:PersonalTurn){turn.value=value;memory.value=null;if(value.status==='succeeded'&&value.answer?.memory_id)void readMemory(value.answer.memory_id);schedule()}
async function refresh(){
  const current=++generation,entry=saved.value;if(!entry?.conversationId||!entry.turnId||busy.value)return
  busy.value=true;error.value=''
  try{const result=await personalHistory.turn(entry.conversationId,entry.turnId);if(alive&&current===generation)accept(result.turn)}
  catch(cause){if(alive&&current===generation)error.value='状态读取失败：'+(cause as Error).message}
  finally{if(alive&&current===generation){busy.value=false;schedule()}}
}
async function sendPending(){
  const entry=saved.value;if(!entry?.pending||busy.value)return
  busy.value=true;error.value='';notice.value=''
  try{
    const result=await personalHistory.write(entry.pending)
    if(!alive)return
    if(entry.pending.action==='create'){
      const conversationId=result.conversation.id
      const body={question:`请综合我关于「${entry.topic}」的历史资料，整理并保存对我的认识。`,parent_turn_id:null,expected_conversation_revision:result.conversation.revision,memory_topic:entry.topic}
      persist({topic:entry.topic,conversationId,pending:{key:crypto.randomUUID(),action:'ask',conversation_id:conversationId,body}})
      busy.value=false;await sendPending();return
    }
    if(!result.turn)throw new Error('服务未返回任务身份')
    persist({topic:entry.topic,conversationId:result.conversation.id,turnId:result.turn.id,pending:null})
    accept(result.turn)
  }catch(cause){if(alive)error.value='提交状态未确定：'+(cause as Error).message+'。请检查并继续，系统会沿用原请求身份。'}
  finally{if(alive){busy.value=false;schedule()}}
}
function start(){
  if(!validTopic.value||busy.value||running.value||saved.value?.pending)return
  try{stop();generation++;turn.value=null;memory.value=null;error.value='';const topic=props.topic;persist({topic,pending:{key:crypto.randomUUID(),action:'create',body:{title:('主题认识：'+topic).slice(0,120)}}});void sendPending()}
  catch{error.value='无法在本机保存请求身份，未发送整理请求。'}
}
function retry(){
  if(!saved.value?.conversationId||!saved.value.turnId||!turn.value?.can_retry||busy.value)return
  try{persist({...saved.value,pending:{key:crypto.randomUUID(),action:'retry',conversation_id:saved.value.conversationId,turn_id:saved.value.turnId,body:{}}});void sendPending()}
  catch{error.value='无法保存恢复请求身份，未发送请求。'}
}
function visibility(){if(!document.hidden&&running.value)void refresh()}
onMounted(()=>{try{const value=JSON.parse(localStorage.getItem(storageKey)||'null') as Saved|null;if(value?.topic&&(value.pending||value.conversationId&&value.turnId)){saved.value=value;if(value.pending)notice.value='上次提交状态待核对；点击检查并继续会使用同一请求身份。';else void refresh()}}catch{notice.value='无法读取本机任务状态。'}document.addEventListener('visibilitychange',visibility)})
onBeforeUnmount(()=>{alive=false;generation++;stop();document.removeEventListener('visibilitychange',visibility)})
</script>
<template>
  <section class="topic-synthesis" aria-label="整理主题认识">
    <div class="topic-synthesis-action"><div><h2>整理成我的认识</h2><p>输入主题后，AI 会查找相关资料并整理，成功后保存到我的认识。</p></div><button type="button" class="primary" :disabled="!validTopic||busy||running||!!saved?.pending" @click="start">AI 整理并保存认识</button></div>
    <p v-if="topic.length>120" class="topic-message">主题最多 120 字。</p>
    <div v-if="saved" class="topic-status" role="status"><strong>主题：{{saved.topic}}</strong><span v-if="saved.pending">提交状态待核对</span><span v-else-if="turn">{{turn.status==='succeeded'?'整理完成':turn.status==='failed'||turn.status==='interrupted'?'整理未完成':personalStageLabel(turn)}}</span><span v-else>读取任务状态…</span></div>
    <p v-if="notice" class="topic-message">{{notice}}</p><p v-if="error" class="topic-error" role="alert">{{error}}</p>
    <p v-if="turn?.message&&(turn.status==='failed'||turn.status==='interrupted')" class="topic-error">{{turn.message}}</p>
    <div v-if="memory" class="saved-memory"><span>已保存到我的认识</span><p>{{memory.claim}}</p><a :href="'#memory?focus='+encodeURIComponent(memory.id)">查看认识与依据</a></div>
    <p v-else-if="turn?.status==='succeeded'&&!turn.answer?.memory_id" class="topic-error">任务已结束，但未返回保存的认识，请查看任务状态。</p>
    <div class="topic-actions"><button v-if="saved?.pending" type="button" class="secondary" :disabled="busy" @click="sendPending">检查并继续</button><button v-else-if="turn?.can_retry" type="button" class="secondary" :disabled="busy" @click="retry">重试整理</button><button v-if="saved?.turnId&&!saved.pending" type="button" class="text-button" :disabled="busy" @click="refresh">刷新状态</button></div>
  </section>
</template>
<style scoped>
.topic-synthesis{display:grid;gap:var(--space-3);padding:var(--space-4);border:1px solid var(--line);border-radius:var(--radius-md);background:var(--surface-2)}
.topic-synthesis-action{display:flex;align-items:center;justify-content:space-between;gap:var(--space-4);flex-wrap:wrap}.topic-synthesis h2,.topic-synthesis p{margin:0}.topic-synthesis h2{font-size:var(--text-lg)}.topic-synthesis-action p,.topic-message{margin-top:var(--space-2);font-size:var(--text-sm);line-height:1.6;color:var(--ink-3)}
.topic-synthesis .primary,.topic-synthesis .secondary{min-height:38px;padding:var(--space-2) var(--space-3)}.topic-status,.topic-actions{display:flex;gap:var(--space-3);align-items:center;flex-wrap:wrap;font-size:var(--text-sm)}.topic-status span{color:var(--ink-3)}.topic-error{color:var(--danger);font-size:var(--text-sm)}.saved-memory{display:grid;gap:var(--space-2);padding:var(--space-3);background:var(--surface);border-radius:var(--radius-sm);line-height:1.7}.saved-memory span{font-size:var(--text-xs);color:var(--ink-3)}.saved-memory p{white-space:pre-wrap;overflow-wrap:anywhere}.saved-memory a{color:var(--accent-ink)}
</style>
