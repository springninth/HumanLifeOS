import test from 'node:test'
import assert from 'node:assert/strict'
import { analyticsHash, readAnalyticsRoute, validAnalyticsBatch, validAnalyticsDate } from './analytics-route.ts'

const batch = 'f04e7114-5d94-42e2-a955-5aa82aab3dc7'

test('analytics range, batch and day survive a URL round trip', () => {
  const route = { from: '2024-08-01', to: '2024-08-31', batch, selectedDay: '2024-08-26' }
  assert.deepEqual(readAnalyticsRoute(analyticsHash(route)), route)
  assert.deepEqual(readAnalyticsRoute(analyticsHash({ ...route, selectedDay: '2024-09-01' })), { ...route, selectedDay: '' })
})

test('analytics route rejects impossible dates and removes invalid optional fields', () => {
  assert.equal(validAnalyticsDate('2026-02-30'), false)
  assert.equal(validAnalyticsDate('2024-02-29'), true)
  assert.equal(validAnalyticsBatch(batch), true)
  assert.equal(readAnalyticsRoute(`#analytics?from=2024-08-01&to=2024-08-31&batch=${batch.toUpperCase()}`)?.batch, batch)
  assert.equal(validAnalyticsBatch('injected'), false)
  assert.equal(readAnalyticsRoute('#analytics?from=2026-02-30&to=2026-03-01'), null)
  assert.equal(readAnalyticsRoute('#analytics?from=2026-03-02&to=2026-03-01'), null)
  assert.deepEqual(readAnalyticsRoute('#analytics?from=2024-08-01&to=2024-08-31&batch=bad&day=2024-09-01'), { from: '2024-08-01', to: '2024-08-31', batch: '', selectedDay: '' })
})
