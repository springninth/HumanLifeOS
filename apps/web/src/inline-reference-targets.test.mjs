import assert from 'node:assert/strict'
import test from 'node:test'
import { draftReferenceTargets, operationTargets } from './inline-reference-targets.ts'

const ref_id = '4a886c95-fbbc-46cb-bd9a-c91e15f300e1'
const financeId = 'a0190ff2-6554-4992-a566-b7ea7343b188'
const collectionId = '975e161a-d538-4ab6-915f-570ed053bdc7'
const newFinance = { mode: 'create', input: { event_date: '2026-10-13', title: '隔离验证', kind: 'expense', amount: 35.6, category: null, note: null } }
const newCollection = { mode: 'create', input: { title: '隔离验证物品', kind: 'game', notes: '', occurred_on: '2026-10-13' } }
const existingFinance = { mode: 'existing', target_type: 'finance_manual_record', target_id: financeId }
const existingCollection = { mode: 'existing', target_id: collectionId }

test('new finance + existing collection has no incomplete saved target list; preview retains collection', () => {
  const operation = { ref_id, finance: newFinance, collection: existingCollection }
  assert.deepEqual(draftReferenceTargets(operation), [])
  assert.deepEqual(operationTargets(operation), [{ type: 'collection', id: collectionId }])
})
test('existing finance + new collection has no incomplete saved target list; preview retains finance', () => {
  const operation = { ref_id, finance: existingFinance, collection: newCollection }
  assert.deepEqual(draftReferenceTargets(operation), [])
  assert.deepEqual(operationTargets(operation), [{ type: 'finance_manual_record', id: financeId }])
})
test('two existing objects retain complete targets and remain references rather than creations', () => {
  const operation = { ref_id, finance: existingFinance, collection: existingCollection }
  assert.deepEqual(draftReferenceTargets(operation), [{ type: 'finance_manual_record', id: financeId }, { type: 'collection', id: collectionId }])
  assert.equal(operation.finance.mode, 'existing')
  assert.equal(operation.collection.mode, 'existing')
})
test('two new objects stay unresolved until the shared save receipt', () => {
  assert.deepEqual(draftReferenceTargets({ ref_id, finance: newFinance, collection: newCollection }), [])
})
