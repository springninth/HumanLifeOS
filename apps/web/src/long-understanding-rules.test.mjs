import assert from 'node:assert/strict'
import test from 'node:test'
import {understandingBatchAllows,understandingBatchValid,understandingEvidenceReady} from './record-understanding-rules.ts'

test('confirmation limits count only this batch and preserve remaining choices',()=>{
  assert.equal(understandingBatchAllows('record',11,4),true)
  assert.equal(understandingBatchAllows('record',12,0),false)
  assert.equal(understandingBatchAllows('memory',0,4),false)
  assert.equal(understandingBatchAllows('memory',12,3),true)
  assert.equal(understandingBatchValid(12,4),true)
  assert.equal(understandingBatchValid(24,0),false)
  assert.equal(understandingBatchValid(0,5),false)
  assert.equal(understandingBatchValid(0,0),false)
  assert.equal(understandingBatchValid(0,1),true)
})

test('a paused partial job permits successful evidence, never failed or missing chunks',()=>{
  const state={job:{status:'paused',coverage:'partial'},chunks:[{id:'success',status:'succeeded'},{id:'failed',status:'failed'},{id:'stale',status:'stale'}]}
  assert.equal(understandingEvidenceReady(state,{chunk_id:'success'}),true)
  assert.equal(understandingEvidenceReady(state,{chunk_id:'failed'}),false)
  assert.equal(understandingEvidenceReady(state,{chunk_id:'stale'}),false)
  assert.equal(understandingEvidenceReady(state,{chunk_id:'missing'}),false)
  assert.equal(understandingEvidenceReady(null,{chunk_id:'success'}),false)
  assert.equal(understandingEvidenceReady(state,{chunk_id:null}),true)
  assert.equal(understandingEvidenceReady(null,{}),true)
})
