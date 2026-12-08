import test from 'node:test'
import assert from 'node:assert/strict'
import {personalHistoryAccess,personalRequestTurn,personalRetryText,personalEvidenceItem,personalCoverage,personalQuestionBody} from './personal-history-state.ts'

test('ordinary reopen, history pagination and stage polling use only reads',async()=>{
  const calls=[],api=personalHistoryAccess(async(path,options)=>{calls.push({path,options});return {}})
  await api.list(20);await api.read('saved-conversation',40);await api.turn('saved-conversation','saved-turn')
  assert.equal(calls.length,3)
  assert.ok(calls.every(call=>!call.options))
  assert.match(calls[0].path,/offset=20/)
  assert.match(calls[1].path,/offset=40/)
})
test('a failed first question reuses the acknowledged conversation and frozen request instead of creating another conversation',async()=>{
  const calls=[],conversation={id:'acknowledged',revision:1}
  const api=personalHistoryAccess(async(path,options)=>{calls.push({path,options});if(path.endsWith('/conversations'))return {conversation};if(calls.length===2)throw new Error('unknown POST result');return {conversation,turn:{id:'persisted-turn'}}})
  const created=await api.write({action:'create',key:'create-key',body:{title:'我的问题'}})
  const pending={action:'ask',key:'ask-key',conversation_id:created.conversation.id,body:{question:'我的问题',parent_turn_id:null,expected_conversation_revision:created.conversation.revision}}
  await assert.rejects(api.write(pending))
  assert.equal(created.conversation.id,'acknowledged')
  assert.equal(calls.length,2)
  await api.write(pending)
  assert.deepEqual(calls[1],calls[2])
  assert.equal(calls.filter(call=>call.path==='/knowledge/conversations').length,1)
})
test('ask request freezes selected dates with the question across retries, while removed context is omitted',async()=>{
 const calls=[],api=personalHistoryAccess(async(path,options)=>{calls.push({path,options});throw new Error('unknown POST result')})
 const context={from:'2026-10-22',to:'2026-10-28',page:'day'}
 const pending={action:'ask',key:'same-ask',conversation_id:'saved',body:personalQuestionBody('本周总结',null,2,context)}
 context.from='2026-10-01'
 await assert.rejects(api.write(pending));await assert.rejects(api.write(pending))
 assert.deepEqual(calls[0],calls[1])
 assert.deepEqual(JSON.parse(calls[0].options.body).page_context,{from:'2026-10-22',to:'2026-10-28',page:'day'})
 assert.equal(personalQuestionBody('不带页面背景',null,2,null).page_context,undefined)
})
test('uncertain request recovery matches the persisted request key, never similar question text',()=>{
  const turns=[{id:'old',request_key:'old-key',question:'同一个问题'},{id:'actual',request_key:'frozen-key',question:'同一个问题'}]
  assert.equal(personalRequestTurn(turns,'frozen-key').id,'actual')
  assert.equal(personalRequestTurn(turns,'unknown-key'),undefined)
})
test('manual retry addresses the existing turn; its explanation distinguishes saved plan from saved evidence',async()=>{
  const calls=[],api=personalHistoryAccess(async(path,options)=>{calls.push({path,options});return {}})
  await api.write({action:'retry',key:'retry-key',conversation_id:'conversation',turn_id:'failed-turn',body:{}})
  assert.match(calls[0].path,/failed-turn\/retry$/)
  assert.equal(calls[0].options.headers['Idempotency-Key'],'retry-key')
  assert.equal(calls[0].options.body,'{}')
  assert.match(personalRetryText({plan:null,evidence:null}),/最多调用两次/)
  assert.match(personalRetryText({plan:{},evidence:null}),/从取证继续/)
  assert.match(personalRetryText({plan:{},evidence:{}}),/查找计划与证据已保存/)
})
test('citation reading retains the exact evidence version and quote span; a missing span never invents a position',()=>{
  const source={reference:{type:'capture',id:'source',version:'3'},title:'当时原文',date:null,date_basis:'unknown',evidence_class:'source_text',scope:'text_span',actual_span:{start:12000,end:12020}}
  assert.deepEqual(personalEvidenceItem(source).reference,{...source.reference,start:12000,end:12020})
  assert.equal(personalEvidenceItem(source).date,null)
  assert.deepEqual(personalEvidenceItem({...source,actual_span:undefined}).reference,source.reference)
})
test('coverage is explained without exposing hash, guard or engineering JSON',()=>{
  const lines=personalCoverage({plan:{queries:[{q:'读书',from:null,to:null,version_intent:'current'}],relation_hops:1},evidence:{items:[{}],coverage:{partial:true,queries:[{effective_match:'bounded_lexical',guard:'private-guard'}],omissions:[{reason:'budget',id:'private-id'}],context_hash:'private-hash'}}})
  assert.match(lines.join('\n'),/词面检索/)
  assert.match(lines.join('\n'),/预算/)
  assert.doesNotMatch(lines.join('\n'),/private-|context_hash|guard/)
})
