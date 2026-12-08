import test from 'node:test'
import assert from 'node:assert/strict'
import {historyContextView} from './record-history-context.ts'

const entry=(id,date,version='1')=>({reference:{type:'capture',id,version},date,date_basis:date?'source_date':null,title:`记录 ${id}`,excerpt:`摘录 ${id}`})
const context=(state,items,partial=false)=>({state,items,coverage:{partial,included_sources:items.length,dated_days:new Set(items.map(item=>item.date).filter(Boolean)).size,candidate_sources:items.length,omitted_budget:0}})

test('old jobs without snapshots show no history coverage',()=>{
 const view=historyContextView(null,[])
 assert.equal(view.scopes.length,0)
 assert.equal(view.used.sources,0)
})

test('prepared context stays separate from actual historical review',()=>{
 const view=historyContextView(context('prepared',[entry('a','2026-10-28')]))
 assert.deepEqual([view.used.sources,view.prepared.sources,view.prepared.days],[0,1,1])
})

test('long record deduplicates fixed references and reads dated history forward, unknown last',()=>{
 const view=historyContextView(null,[
  {index:0,history_context:context('used',[entry('a','2026-10-27'),entry('b',null)])},
  {index:1,history_context:context('used',[entry('a','2026-10-27'),entry('c','2026-10-28')])}
 ])
 assert.deepEqual([view.used.sources,view.used.days,view.used.scopes],[3,2,2])
 assert.deepEqual(view.used.groups.map(group=>group.date),['2026-10-27','2026-10-28',null])
 assert.deepEqual(view.used.groups[0].items[0].scopes,['第 1 段','第 2 段'])
})

test('prepared repetition does not alter used count; versions stay distinct',()=>{
 const view=historyContextView(null,[
  {index:0,history_context:context('used',[entry('a','2026-10-28','1'),entry('a','2026-10-28','2')])},
  {index:1,history_context:context('prepared',[entry('a','2026-10-28','2')],true)}
 ])
 assert.deepEqual([view.used.sources,view.used.days,view.prepared.sources],[2,1,1])
 assert.equal(view.prepared.scopes,1)
})
