import test from 'node:test'
import assert from 'node:assert/strict'
import {addDays,span,previousPeriod,bounds,domainFor,groupStart} from './time-range.ts'
test('inclusive previous period crosses year with equal length',()=>{assert.deepEqual(previousPeriod('2026-01-01','2026-01-07'),{from:'2025-12-25',to:'2025-12-31'});assert.equal(span('2024-02-28','2024-03-01'),3)})
test('domain and bounded ranges cannot exceed 731 days',()=>{assert.equal(bounds('2024-01-01','2026-01-01'),false);const d=domainFor('2026-01-01','2026-01-30');assert.equal(span(d.from,d.to),90);assert.equal(addDays('2024-03-01',-1),'2024-02-29')})
test('week starts on Monday across month and year boundaries',()=>{assert.equal(groupStart('2026-01-01','week'),'2025-12-29');assert.equal(groupStart('2024-02-29','month'),'2024-02-01')})
