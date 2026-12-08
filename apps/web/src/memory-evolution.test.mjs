import test from 'node:test'
import assert from 'node:assert/strict'
import {memoryObservedLabel,memoryObservationRangeLabel,memoryEvidenceDateLabel,memoryEvolutionEffect,memoryEvolutionResult,memoryUpdateOrigin} from './memory-evolution.ts'
test('observed dates describe source record chronology without inferring when a preference began',()=>{
  assert.equal(memoryObservedLabel({observed_on:'2026-10-01',observed_basis:'source_date'}),'记录日期依据：2026-10-01')
  assert.equal(memoryObservedLabel({observed_on:'2026-10-01',observed_basis:'unknown'}),'记录日期依据未明确')
  assert.equal(memoryObservedLabel({}),'记录日期依据未明确')
})
test('older historical material never claims to replace a newer current understanding',()=>{
  assert.match(memoryEvolutionResult('predecessor'),/当前认识保持不变/)
  assert.match(memoryEvolutionResult('successor'),/旧句与当时依据保留/)
  assert.equal(memoryEvolutionEffect('refine'),null)
})
test('legacy replacement relations retain their human-confirmed attribution',()=>{
  assert.equal(memoryUpdateOrigin(),'本人确认更新')
  assert.equal(memoryUpdateOrigin('automatic'),'AI自动更新')
})
test('phase synthesis displays contributing dates and independent records, not the latest observation as a start date',()=>{
  const phase={observed_on:'2026-10-12',observed_basis:'source_date',observation_range:{from:'2026-10-01',to:'2026-10-12',independent_sources:3,dated_days:2,basis:'source_dates'}}
  assert.equal(memoryObservationRangeLabel(phase),'综合依据 2026/10/1—10/12 · 3 份记录')
  assert.equal(memoryEvidenceDateLabel(phase),memoryObservationRangeLabel(phase))
})
test('each side of an evolution keeps its own evidence range',()=>{
  const earlier={observation_range:{from:'2026-09-01',to:'2026-09-07',independent_sources:2,dated_days:2,basis:'source_dates'}}
  const later={observation_range:{from:'2026-10-01',to:'2026-10-12',independent_sources:3,dated_days:2,basis:'source_dates'}}
  assert.notEqual(memoryEvidenceDateLabel(earlier),memoryEvidenceDateLabel(later))
  assert.match(memoryEvidenceDateLabel(earlier),/2026\/9\/1—9\/7/)
  assert.match(memoryEvidenceDateLabel(later),/2026\/10\/1—10\/12/)
})
test('cross-year evidence range retains both years',()=>{
  const phase={observation_range:{from:'2025-12-30',to:'2026-01-03',independent_sources:2,dated_days:2,basis:'source_dates'}}
  assert.equal(memoryObservationRangeLabel(phase),'综合依据 2025/12/30—2026/1/3 · 2 份记录')
})
test('old memory without a range preserves its single observation date',()=>{
  assert.equal(memoryObservationRangeLabel({observed_on:'2026-10-12',observed_basis:'source_date'}),null)
  assert.equal(memoryEvidenceDateLabel({observed_on:'2026-10-12',observed_basis:'source_date'}),'记录日期依据：2026-10-12')
})
