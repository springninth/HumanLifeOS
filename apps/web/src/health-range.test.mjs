import assert from 'node:assert/strict'
import test from 'node:test'
import {healthChunks,healthRangeValid,readHealthView,healthViewHash} from './health-range.ts'
test('health range chunks are inclusive with no gaps across years',()=>{const chunks=healthChunks('2026-12-01','2027-03-01');assert.deepEqual(chunks,[{from:'2026-12-01',to:'2026-12-31'},{from:'2027-01-01',to:'2027-01-31'},{from:'2027-02-01',to:'2027-03-01'}])})
test('366 days accepted and longer/invalid ranges rejected',()=>{assert.equal(healthRangeValid('2024-01-01','2024-12-31'),true);assert.equal(healthRangeValid('2024-01-01','2025-01-01'),false);assert.deepEqual(healthChunks('2026-02-30','2026-03-01'),[])})
test('old date-only health link and full selected range round-trip',()=>{assert.deepEqual(readHealthView('#health?date=2026-10-27','2026-11-01'),{date:'2026-10-27',from:'2026-10-21',to:'2026-10-27'});assert.deepEqual(readHealthView(healthViewHash('2026-10-25','2026-10-01','2026-10-31'),'2026-11-01'),{date:'2026-10-25',from:'2026-10-01',to:'2026-10-31'})})
