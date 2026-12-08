import assert from 'node:assert/strict'
import test from 'node:test'
import {automaticMemoryAccess,policyDraft,memoryNeedsManualDecision,automaticProgressText} from './automatic-memory-policy.ts'
import {memoryCandidateCanConfirm,memoryCandidateCanReplace} from './record-understanding-rules.ts'

const settings={auto_enabled:true,auto_memory_enabled:false,memory_daily_attempt_limit:8,memory_record_daily_attempt_limit:2,memory_retry_cooldown_seconds:300,provider:'codex_chatgpt',model:'configured-model'}
test('new policy defaults permit eight attempts per record; explicit server limits take precedence',()=>{
  assert.equal(policyDraft({auto_enabled:false,provider:'',model:''}).memory_record_daily_attempt_limit,8)
  assert.equal(policyDraft(settings).memory_record_daily_attempt_limit,2)
})
test('automatic waiting states explain daily budget or planned retry, and disabled results never claim automatic completion',()=>{
  const value={enabled:true,state:'waiting_budget',next_attempt_at:null,effects:{created:0,reinforced:0,refined:0,exceptions:0}}
  assert.match(automaticProgressText(value),/下个可用预算日/)
  assert.match(automaticProgressText({...value,state:'waiting_retry',next_attempt_at:'2026-10-25T01:00:00Z'}),/下次计划检查/)
  assert.doesNotMatch(automaticProgressText({...value,enabled:false,state:'completed'}),/本版自动积累已完成/)
})
test('reading existing automatic-candidate settings and editing a draft never authorizes automatic memory',async()=>{
  const calls=[],access=automaticMemoryAccess(async(path,options)=>{calls.push({path,options});return settings})
  const loaded=await access.read(),draft=policyDraft(loaded)
  assert.equal(draft.auto_memory_enabled,false)
  draft.auto_memory_enabled=true
  assert.equal(calls.length,1)
  assert.equal(calls[0].options,undefined)
  assert.equal(loaded.auto_memory_enabled,false)
  await access.save(draft,'explicit-user-save')
  assert.equal(calls[1].options.method,'PUT')
  assert.equal(calls[1].options.headers['Idempotency-Key'],'explicit-user-save')
  assert.equal(JSON.parse(calls[1].options.body).auto_memory_enabled,true)
  assert.equal('auto_enabled' in JSON.parse(calls[1].options.body),false)
})
test('a failed explicit save can be retried with the exact frozen payload and key, without another implicit write',async()=>{
  const calls=[],access=automaticMemoryAccess(async(path,options)=>{calls.push({path,options});if(calls.length===1)throw new Error('unknown network result');return settings})
  const draft={...policyDraft(settings),auto_memory_enabled:true}
  await assert.rejects(access.save(draft,'frozen-policy-key'))
  assert.equal(calls.length,1)
  await access.save(draft,'frozen-policy-key')
  assert.deepEqual(calls[0],calls[1])
})
test('invalid resource limits cannot send an authorization',()=>{
  let requests=0
  const access=automaticMemoryAccess(async()=>{requests++;return settings})
  assert.throws(()=>access.save({...policyDraft(settings),memory_daily_attempt_limit:1,memory_record_daily_attempt_limit:2},'invalid'))
  assert.equal(requests,0)
})
test('ordinary automatic create, reinforce and refine results need no manual selection; only pending exceptions remain actionable',()=>{
  for(const effect of ['create','reinforce','refine'])assert.equal(memoryNeedsManualDecision({status:'accepted',automation:{effect}}),false)
  assert.equal(memoryNeedsManualDecision({status:'pending',automation:{action:'conflict',exception_reason:'重大认识冲突'}}),true)
  assert.equal(memoryNeedsManualDecision({status:'rejected'}),false)
})
test('inferred exceptions require explicit new-server eligibility; legacy inferences and insufficient evidence stay blocked',()=>{
  const candidate={status:'pending',basis:'inferred',claim:'我偏好策略类游戏',confirmable:true,stale:false,existing_memory:null,automation:{action:'conflict',independent_sources:2,required_sources:2},replace_confirmable:true,change_proposal:{replaces:{id:'memory',version:'2',claim:'我偏好动作类游戏'}}}
  assert.equal(memoryCandidateCanConfirm(candidate),true)
  assert.equal(memoryCandidateCanReplace(candidate),true)
  assert.equal(memoryCandidateCanConfirm({...candidate,automation:undefined}),false)
  assert.equal(memoryCandidateCanReplace({...candidate,automation:undefined}),false)
  assert.equal(memoryCandidateCanConfirm({...candidate,confirmable:false,automation:{independent_sources:1,required_sources:2}}),false)
  assert.equal(memoryCandidateCanReplace({...candidate,confirmable:false}),false)
  assert.equal(memoryCandidateCanConfirm({...candidate,stale:true}),false)
})

test('history scope is saved with the original policy authorization and unknown dates stay included',async()=>{
  const calls=[],access=automaticMemoryAccess(async(path,options)=>{calls.push({path,options});return settings})
  const history_memory={enabled:true,types:['capture','journal','source'],from:null,to:null,include_undated:true}
  const draft=policyDraft({...settings,history_memory})
  draft.history_memory.types.pop()
  assert.equal(history_memory.types.length,3)
  await access.save({...draft,history_memory},'history-key')
  const body=JSON.parse(calls[0].options.body)
  assert.equal(calls[0].path,'/record-understanding/settings')
  assert.equal(body.auto_memory_enabled,false)
  assert.deepEqual(body.history_memory,history_memory)
  assert.equal(calls.length,1)
})
test('legacy frozen policy payloads do not gain a history authorization field',async()=>{
  let body
  const access=automaticMemoryAccess(async(path,options)=>{body=JSON.parse(options.body);return settings})
  await access.save(policyDraft(settings),'legacy-frozen-key')
  assert.equal('history_memory' in body,false)
})
test('empty enabled history scope and inverted date range cannot authorize a request',()=>{
  let calls=0
  const access=automaticMemoryAccess(async()=>{calls++;return settings})
  assert.throws(()=>access.save({...policyDraft(settings),history_memory:{enabled:true,types:[],from:null,to:null,include_undated:true}},'empty'))
  assert.throws(()=>access.save({...policyDraft(settings),history_memory:{enabled:true,types:['source'],from:'2026-10-25',to:'2026-10-01',include_undated:true}},'dates'))
  assert.equal(calls,0)
})
