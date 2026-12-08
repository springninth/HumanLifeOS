import test from 'node:test'
import assert from 'node:assert/strict'
import {rangeHistoryMode} from './statistics-history.ts'
test('only an actually changed primary range creates an entry',()=>{const base={from:'2026-01-01',to:'2026-01-30'};assert.equal(rangeHistoryMode(base,{...base}),'replace');assert.equal(rangeHistoryMode(base,{...base,from:'2026-01-02'}),'push');assert.equal(rangeHistoryMode(base,{...base,to:'2026-02-01'}),'push')})
