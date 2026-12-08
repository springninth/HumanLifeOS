import test from 'node:test'
import assert from 'node:assert/strict'
import { previousPeriod, spending, change, applicationRanking } from './period-metrics.ts'

const item = (id, kind, amount, event_date = '2024-03-01', category = '餐饮') => ({ id, kind, amount, event_date, category, title: id })

test('previous period uses inclusive UTC calendar days across leap days and year boundaries', () => {
  assert.deepEqual(previousPeriod('2024-02-29', '2024-03-01'), { from: '2024-02-27', to: '2024-02-28', days: 2 })
  assert.deepEqual(previousPeriod('2025-01-01', '2025-01-03'), { from: '2024-12-29', to: '2024-12-31', days: 3 })
  assert.deepEqual(previousPeriod('0001-01-02', '0001-01-02'), { from: '0001-01-01', to: '0001-01-01', days: 1 })
  assert.equal(previousPeriod('0001-01-01', '0001-01-01'), null)
  assert.equal(previousPeriod('2024-02-30', '2024-03-01'), null)
  assert.equal(previousPeriod('2023-02-29', '2023-03-01'), null)
  assert.equal(previousPeriod('2024-03-02', '2024-03-01'), null)
  assert.equal(previousPeriod('2024-01-01', '2026-01-01'), null)
  assert.equal(previousPeriod('0000-01-01', '0000-01-02'), null)
})

test('spending counts valid settled items in integer cents and excludes transfers, duplicates and invalid amounts', () => {
  const items = [
    item('meal', 'expense', '12.34'),
    item('refund', 'refund', 2.34, '2024-03-02'),
    item('coffee', 'expense', 0.29, '2024-03-02', ''),
    item('transfer', 'own_transfer', 100),
    item('duplicate', 'duplicate', 12.34),
    item('bad', 'expense', 'invalid'),
    item('fractional-cent', 'refund', '0.001'),
    item('non-decimal', 'expense', '0x10'),
  ]
  assert.deepEqual(spending(items), {
    gross: 1263, refund: 234, net: 1029, recordCount: 3, recordedDays: 2, invalidAmountCount: 3,
    categories: [
      { category: '餐饮', gross: 1234, refund: 234, net: 1000, count: 2, items: [items[0], items[1]] },
      { category: '未分类', gross: 29, refund: 0, net: 29, count: 1, items: [items[2]] },
    ],
  })
})

test('change requires both sources and avoids a percentage with a zero baseline', () => {
  assert.deepEqual(change(120, 100, false, true), { delta: null, percent: null })
  assert.deepEqual(change(120, 100, true, false), { delta: null, percent: null })
  assert.deepEqual(change(120, 0, true, true), { delta: 120, percent: null })
  assert.deepEqual(change(80, 100, true, true), { delta: -20, percent: -20 })
})

test('application ranking shares all foreground seconds as denominator', () => {
  const trend = { recorded_days: 1, total_seconds: 100, daily: [{ date: '2024-03-01', total_seconds: 100 }], applications: [
    { common_id: 42, name: 'Game', seconds: 20 },
    { common_id: 'browser', name: 'Browser', seconds: 60 },
  ] }
  assert.deepEqual(applicationRanking(trend), [
    { common_id: 'browser', name: 'Browser', seconds: 60, share: 0.6 },
    { common_id: '42', name: 'Game', seconds: 20, share: 0.2 },
  ])
  assert.deepEqual(applicationRanking(null), [])
  assert.equal(applicationRanking({ ...trend, total_seconds: 0 })[0].share, 0)
})
