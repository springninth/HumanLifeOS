import test from 'node:test'
import assert from 'node:assert/strict'
import {associationOriginLabel} from './association-origin.ts'
test('automatic acceptance is distinct from model proposals confirmed by a person',()=>{
  assert.equal(associationOriginLabel({acceptance_origin:'automatic',binding_origin:'model'}),'AI自动关联')
  assert.equal(associationOriginLabel({acceptance_origin:'human',binding_origin:'model'}),'本人确认')
})
test('manual corrections take precedence over the original acceptance mechanism',()=>{
  assert.equal(associationOriginLabel({acceptance_origin:'automatic',binding_origin:'manual'}),'人工更正')
  assert.equal(associationOriginLabel({acceptance_origin:'human',binding_origin:'manual'}),'人工更正')
})
test('legacy accepted links never acquire an automatic label from a model origin alone',()=>{
  assert.equal(associationOriginLabel({binding_origin:'model'}),'本人确认')
  assert.equal(associationOriginLabel({acceptance_origin:null}),'本人确认')
  assert.equal(associationOriginLabel({}),'本人确认')
})
