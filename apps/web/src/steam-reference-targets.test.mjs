import assert from 'node:assert/strict'
import test from 'node:test'
import { referenceTargets } from './rich-document.ts'

test('Steam target keeps numeric snapshot id and app id as one identity', () => {
  assert.deepEqual(referenceTargets([{ type: 'steam', id: '2:550001' }]), [{ type: 'steam', id: '2:550001' }])
})

test('Steam targets reject malformed snapshot ids, app ids, and ordinary UUID ids', () => {
  assert.deepEqual(referenceTargets([
    { type: 'steam', id: '02:550001' },
    { type: 'steam', id: '2:0550001' },
    { type: 'steam', id: '0:550001' },
    { type: 'steam', id: '2:0' },
    { type: 'steam', id: '9223372036854775808:550001' },
    { type: 'steam', id: '2:2147483648' },
    { type: 'steam', id: 'd290f1ee-6c54-4b01-90e6-d701748f0851:550001' },
  ]), [])
})

test('Steam validation does not relax UUID validation for other target types', () => {
  assert.deepEqual(referenceTargets([
    { type: 'project', id: 'd290f1ee-6c54-4b01-90e6-d701748f0851' },
    { type: 'project', id: '2:550001' },
  ]), [{ type: 'project', id: 'd290f1ee-6c54-4b01-90e6-d701748f0851' }])
})
