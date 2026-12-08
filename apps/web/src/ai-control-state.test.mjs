import test from 'node:test'
import assert from 'node:assert/strict'
import {aiControlAccess,accountRemaining,aiTaskCanOpen,pauseConfiguration,configurationModelLabel,taskReasonLabel} from './ai-control-state.ts'

test('ordinary settings and task reads never probe metadata or save a model',async()=>{
  const calls=[],api=aiControlAccess(async(path,options)=>{calls.push({path,options});return {}})
  await api.settings();await api.queue(20);await api.runtime()
  assert.equal(calls.length,3)
  assert.ok(calls.every(call=>call.options?.method===undefined))
  assert.equal(calls[2].path,'/ai/runtime?refresh=false')
  await api.runtime(true)
  assert.equal(calls[3].path,'/ai/runtime?refresh=true')
  assert.ok(calls.every(call=>call.options?.method!=='PUT'))
})
test('explicit configuration saves preserve the frozen body, revision and key on a retry',async()=>{
  const calls=[],api=aiControlAccess(async(path,options)=>{calls.push({path,options});if(calls.length===1)throw new Error('unknown save result');return {}})
  const pending={key:'frozen-key',revision:4,action:'configuration',body:{model:'selected-model',effort:'high',paused:false}}
  await assert.rejects(api.save(pending))
  assert.equal(calls.length,1)
  await api.save(pending)
  assert.deepEqual(calls[0],calls[1])
  assert.equal(calls[0].options.headers['If-Match'],'"4"')
  assert.equal(calls[0].options.headers['Idempotency-Key'],'frozen-key')
})
test('pause and resume retain the saved model, never an unsubmitted model draft',()=>{
  const saved={revision:3,model:'saved-model',effort:'medium',paused:false}
  assert.deepEqual(pauseConfiguration(saved,true),{model:'saved-model',effort:'medium',paused:true})
  assert.deepEqual(pauseConfiguration({...saved,paused:true},false),{model:'saved-model',effort:'medium',paused:false})
})
test('unknown account windows are not zero remaining, and usage is converted to remaining percentage',()=>{
  assert.equal(accountRemaining(null),null)
  assert.equal(accountRemaining({used_percent:null}),null)
  assert.equal(accountRemaining({used_percent:NaN}),null)
  assert.equal(accountRemaining({used_percent:23}),77)
  assert.equal(accountRemaining({used_percent:100}),0)
})
test('a queued task without a call snapshot never claims the configured future model actually ran',()=>{
  const task={status:'queued',stored_status:'queued',actual_runtime:null,configured_runtime:{model:'future-model',effort:'high'}}
  assert.equal(configurationModelLabel(task),'尚未留存调用配置')
  assert.doesNotMatch(configurationModelLabel(task),/future-model/)
  assert.equal(configurationModelLabel({...task,status:'succeeded',stored_status:'succeeded'}),'未留存该次配置')
  assert.equal(configurationModelLabel({...task,actual_runtime:{model:'frozen-call-model',effort:'low'}}),'frozen-call-model · low')
})

test('journal task navigation requires the real journal date instead of guessing today',()=>{assert.equal(aiTaskCanOpen({kind:'record_understanding',locator:{source_type:'journal',source_id:'journal'}}),false);assert.equal(aiTaskCanOpen({kind:'record_understanding',locator:{source_type:'journal',source_id:'journal',source_date:'2026-10-25'}}),true)})
test('day writing tasks require an actual calendar date',()=>{assert.equal(aiTaskCanOpen({kind:'day_writing_polish',locator:{date:'2026-11-08'}}),true);assert.equal(aiTaskCanOpen({kind:'day_writing_polish',locator:{date:'2026-02-30'}}),false);assert.equal(aiTaskCanOpen({kind:'day_writing_polish',locator:{}}),false)})

test('policy waits are not reported as execution failures',()=>{
  const fixtures={budget_wait:'预算',authorization_wait:'主动授权',automatic_disabled:'已关闭',retry_cooldown:'冷却',failed:'执行失败'}
  for(const [reason,label] of Object.entries(fixtures)){
    const task={status:'paused',stored_status:'paused',reason,message:'额度暂不可用',error_code:'RATE_LIMITED',next_attempt_at:'2026-10-25T10:00:00Z',automatic_memory:true}
    assert.ok(taskReasonLabel(task).includes(label))
    if(reason!=='failed')assert.doesNotMatch(taskReasonLabel(task),/执行失败/)
  }
  assert.match(taskReasonLabel({status:'succeeded',reason:'budget_wait'}),/已完成/)
})
