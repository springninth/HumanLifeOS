import test from 'node:test'
import assert from 'node:assert/strict'
import { referenceTargetHref } from './inline-reference-route.ts'

const projectId = '11111111-1111-4111-8111-111111111111'
const taskId = '22222222-2222-4222-8222-222222222222'
const financeId = '33333333-3333-4333-8333-333333333333'

test('direct project and task targets route to their own object pages', () => {
  assert.equal(referenceTargetHref({ type: 'project', id: projectId, available: true }), `#/objects/project/${projectId}`)
  assert.equal(referenceTargetHref({ type: 'task', id: taskId, available: true }), `#/objects/task/${taskId}`)
})

test('finance target types retain their own destination and unavailable items are not linked', () => {
  assert.equal(referenceTargetHref({ type: 'finance_manual_record', id: financeId, available: true, item: { event_date: '2026-10-28' } }), `#finance?tab=transactions&date=2026-10-28&record=${financeId}`)
  assert.equal(referenceTargetHref({ type: 'finance_ledger_event', id: financeId, available: true }), '#finance?tab=organize')
  assert.equal(referenceTargetHref({ type: 'task', id: taskId, available: false }), null)
})
