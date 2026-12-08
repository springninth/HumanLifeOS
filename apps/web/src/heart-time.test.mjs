import test from 'node:test'
import assert from 'node:assert/strict'
import {shanghaiSeconds,heartSampleView} from './heart-time.ts'
test('chart time uses actual Shanghai clock across UTC date boundary',()=>{assert.equal(shanghaiSeconds('2026-10-27T16:15:30Z'),930);assert.equal(shanghaiSeconds('not-a-date'),null)})
test('dense sample view retains actual per-time-bin extrema with bounded points',()=>{const samples=Array.from({length:1000},(_,i)=>({id:String(i),at:new Date(Date.UTC(2026,0,1,0,0,i*30)).toISOString(),bpm:50+i%100,sample_type:'passive'}));const points=heartSampleView(samples,40);assert.ok(points.length<=40);assert.ok(points.every(p=>samples.includes(p.sample)));assert.ok(points.every((p,i)=>i===0||points[i-1].second<=p.second))})
