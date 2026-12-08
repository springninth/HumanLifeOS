import assert from 'node:assert/strict'
import test from 'node:test'
import {memoryCandidateCanConfirm,memoryKindLabel,confirmationBundleComplete} from './record-understanding-rules.ts'
const memoryId='a0190ff2-6554-4992-a566-b7ea7343b188',candidateId='975e161a-d538-4ab6-915f-570ed053bdc7'
const memory={id:candidateId,revision:1,status:'pending',quote:'以后建议优先给中文方案。',claim:'回答我的问题时，优先使用中文方案。',kind:'preference',basis:'explicit',confirmable:true,stale:false,existing_memory:null}
const accept={candidate_id:candidateId,revision:1,action:'accept'}
const receipt={candidate_id:candidateId,status:'accepted',target:{type:'memory',id:memoryId,revision:1,available:true},created:true}
const acceptedState={candidates:[],receipts:[],memory_candidates:[{...memory,status:'accepted'}],memory_receipts:[receipt]}

test('explicit future help requests and staged self-reports are independent of business occurred/date rules',()=>{
  assert.equal(memoryCandidateCanConfirm(memory),true)
  assert.equal(memoryKindLabel(memory.kind),'偏好 / 帮助方式')
  assert.equal(memoryCandidateCanConfirm({...memory,kind:'fact',quote:'过去两个月逐渐喜欢策略游戏。'}),true)
})
test('a single purchase cannot authorize inferred preference, nor stale or conflicting manual evidence',()=>{
  assert.equal(memoryCandidateCanConfirm({...memory,basis:'inferred',quote:'今天买了一款游戏。'}),false)
  assert.equal(memoryCandidateCanConfirm({...memory,stale:true}),false)
  assert.equal(memoryCandidateCanConfirm({...memory,existing_memory:{id:memoryId,status:'active',source_review_state:'needs_review'}}),false)
  assert.equal(memoryCandidateCanConfirm(memory,' '),false)
})
test('retired same claim follows backend confirmable for a new memory, never silently revives the old one',()=>{
  const existing_memory={id:memoryId,status:'retired',source_review_state:'needs_review',available:false}
  assert.equal(memoryCandidateCanConfirm({...memory,existing_memory,confirmable:true}),true)
  assert.equal(memoryCandidateCanConfirm({...memory,existing_memory,confirmable:false}),false)
  assert.equal(existing_memory.status,'retired')
  assert.equal(memoryCandidateCanConfirm({...memory,existing_memory:{...existing_memory,status:'active'},confirmable:true}),false)
})
test('memory-only accepted receipt completes an empty business selection batch',()=>{
  assert.equal(confirmationBundleComplete(acceptedState,{source_revision:1,selections:[],memory_selections:[accept]}),true)
  assert.equal(confirmationBundleComplete({...acceptedState,memory_receipts:[]},{source_revision:1,selections:[],memory_selections:[accept]}),false)
  assert.equal(confirmationBundleComplete({...acceptedState,memory_receipts:[{...receipt,target:{...receipt.target,id:'invalid'}}]},{source_revision:1,selections:[],memory_selections:[accept]}),false)
})
test('mixed receipt must prove business and memory, and can reuse an existing memory without creation',()=>{
  const eventId='4a886c95-fbbc-46cb-bd9a-c91e15f300e1'
  const business={id:'event-candidate',revision:2,status:'accepted',proposal:{event:{title:'活动'},finance:null,collection:null},existing_targets:[]}
  const state={...acceptedState,candidates:[business],receipts:[{candidate_id:business.id,targets:[{type:'event',id:eventId,available:true}]}],memory_receipts:[{...receipt,created:false}]}
  const body={source_revision:1,selections:[{candidate_id:business.id,revision:1}],memory_selections:[accept]}
  assert.equal(confirmationBundleComplete(state,body),true)
  assert.equal(confirmationBundleComplete({...state,receipts:[]},body),false)
})
test('rejection proves persistent rejected state and creates no memory target',()=>{
  const body={source_revision:1,selections:[],memory_selections:[{...accept,action:'reject'}]}
  const state={candidates:[],receipts:[],memory_candidates:[{...memory,status:'rejected'}],memory_receipts:[{candidate_id:candidateId,status:'rejected',target:null,created:false}]}
  assert.equal(confirmationBundleComplete(state,body),true)
  assert.equal(confirmationBundleComplete({...state,memory_receipts:[]},body),true)
  assert.equal(confirmationBundleComplete({...state,memory_candidates:[memory]},body),false)
  assert.equal(confirmationBundleComplete({...state,memory_receipts:[receipt]},body),false)
})
test('old business-only frozen request stays compatible; no empty batch is reported complete',()=>{
  assert.equal(confirmationBundleComplete(acceptedState,{source_revision:1,selections:[]}),false)
  const state={candidates:[{id:'old',status:'accepted',proposal:{event:null,finance:null,collection:null},existing_targets:[]}],receipts:[{candidate_id:'old',targets:[{type:'collection',id:memoryId,available:true}]}]}
  assert.equal(confirmationBundleComplete(state,{source_revision:1,selections:[{candidate_id:'old',revision:1}]}),true)
})
