import test from 'node:test'
import assert from 'node:assert/strict'
import {observationContextView} from './record-observation-context.ts'

const context=(state,items)=>({state,source_date:'2026-10-28',from:'2026-10-22',to:'2026-10-28',items,coverage:{window_days:7,candidates:{health_day:1,manictime:1},included:{health_day:1,manictime:1},omitted_budget:0,unavailable:{health_day:null,manictime:null},partial:false},budget_chars:8000})
const item=(type,date)=>({reference:{type,id:`${type}:${date}`,version:'1'},date,excerpt:'固定摘要'})

test('old jobs without a snapshot have no observation display',()=>{
 assert.deepEqual(observationContextView(null,[]).scopes,[])
})

test('prepared chunks never inflate actual used day counts',()=>{
 const used=context('used',[item('health_day','2026-10-28'),item('manictime','2026-10-28')])
 const prepared=context('prepared',[item('health_day','2026-10-27')])
 const view=observationContextView(null,[{index:0,observation_context:used},{index:1,observation_context:prepared}])
 assert.deepEqual(view.used,{health:1,computer:1,scopes:1})
 assert.deepEqual(view.prepared,{health:1,computer:0,scopes:1})
 assert.equal(view.chunked,true)
})

test('repeated source days across completed chunks count once',()=>{
 const first=context('used',[item('health_day','2026-10-28')])
 const second=context('used',[item('health_day','2026-10-28'),item('health_day','2026-10-27')])
 const view=observationContextView(null,[{index:0,observation_context:first},{index:1,observation_context:second}])
 assert.deepEqual(view.used,{health:2,computer:0,scopes:2})
 assert.deepEqual(view.commonWindow,{from:'2026-10-22',to:'2026-10-28'})
})
