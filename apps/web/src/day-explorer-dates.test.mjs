import test from 'node:test'
import assert from 'node:assert/strict'
import {addDays,dayCount,boundedRange,monthRange,moveMonth,monthGrid} from './day-explorer-dates.ts'
test('selection crosses years and is inclusive',()=>{assert.deepEqual(boundedRange('2026-12-30','2027-01-02'),{from:'2026-12-30',to:'2027-01-02'});assert.equal(dayCount('2026-12-30','2027-01-02'),4)})
test('range bounding works in both directions',()=>{assert.deepEqual(boundedRange('2026-03-15','2026-05-01'),{from:'2026-03-15',to:'2026-04-14'});assert.deepEqual(boundedRange('2026-03-15','2026-01-01'),{from:'2026-02-13',to:'2026-03-15'})})
test('month and leap boundaries are exact',()=>{assert.deepEqual(monthRange('2024-02-22'),{from:'2024-02-01',to:'2024-02-29'});assert.equal(moveMonth('2024-01-31',1),'2024-02-29');assert.equal(addDays('2026-01-01',-1),'2025-12-31')})

test('month grid begins Monday and contains only real days',()=>{const oct=monthGrid('2026-10-12');assert.deepEqual(oct.slice(0,4),[null,null,null,'2026-10-01']);assert.equal(oct.at(-1),'2026-10-31');assert.equal(oct.filter(Boolean).length,31);const feb=monthGrid('2024-02-01');assert.deepEqual(feb.slice(0,4),[null,null,null,'2024-02-01']);assert.equal(feb.filter(Boolean).length,29)})
