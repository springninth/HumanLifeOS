import test from 'node:test'
import assert from 'node:assert/strict'
import {groupDayExperienceLinks} from './dayExperienceLinks.ts'

const day = '2026-10-10'
const relation = (overrides = {}) => ({
  source_type: 'record_link', id: 'link-1', revision: 2,
  left_id: 'event-1', event_title: '周末看展', event_date: day,
  event_status: 'occurred', event_available: true,
  right_id: 'finance-1', finance_title: '展览门票', finance_date: day,
  finance_kind: 'expense', finance_amount: 38.5, finance_available: true,
  ...overrides,
})

test('one event groups several distinct finance records without counting repeated evidence twice', () => {
  const first = relation()
  const second = relation({id: 'link-2', right_id: 'finance-2', finance_title: '回程车票'})
  const result = groupDayExperienceLinks([first, first, second, relation({id: 'link-1', revision: 3})], day)
  assert.equal(result.length, 1)
  assert.equal(result[0].eventTitle, '周末看展')
  assert.deepEqual(result[0].links.map(link => link.financeTitle), ['展览门票', '回程车票'])
  assert.deepEqual(result[0].links.map(link => link.revision), [2, 2])
})

test('a cross-date link appears on both days with its actual finance date', () => {
  const crossDate = relation({finance_date: '2026-10-11'})
  for (const selectedDay of [day, '2026-10-11']) {
    const [group] = groupDayExperienceLinks([crossDate], selectedDay)
    assert.equal(group.eventDate, day)
    assert.equal(group.links[0].financeDate, '2026-10-11')
  }
  assert.deepEqual(groupDayExperienceLinks([crossDate], '2026-10-12'), [])
})

test('deleted endpoints retain readable titles but expose no effective money from deleted finance', () => {
  const [group] = groupDayExperienceLinks([relation({event_available: false, finance_available: false, finance_amount: 38.5, finance_kind: 'expense'})], day)
  assert.equal(group.eventAvailable, false)
  assert.equal(group.eventTitle, '周末看展')
  assert.equal(group.links[0].financeAvailable, false)
  assert.equal(group.links[0].financeTitle, '展览门票')
  assert.equal(group.links[0].financeAmount, null)
  assert.equal(group.links[0].financeKind, null)
})

test('unrelated and malformed evidence is omitted without stopping valid relations', () => {
  const items = [null, 1, {source_type: 'daily_event'}, relation({id: ''}),
    relation({revision: null}), relation({finance_date: null}),
    relation({finance_available: 'true'}), relation({id: 'valid'})]
  const [group] = groupDayExperienceLinks(items, day)
  assert.deepEqual(group.links.map(link => link.id), ['valid'])
})
