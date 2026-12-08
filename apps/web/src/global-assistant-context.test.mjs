import test from 'node:test'
import assert from 'node:assert/strict'
import {assistantPageContext,restoreAssistantDateContext} from './global-assistant-context.ts'
test('day and editor use explicit date without reading draft or return route',()=>{
 assert.equal(assistantPageContext('#/day/2026-10-28?view=detail').label,'我的每一天 · 2026-10-28')
 assert.deepEqual(assistantPageContext('#/day/2026-10-28?view=detail').pageContext,{from:'2026-10-28',to:'2026-10-28',page:'day'})
 assert.equal(assistantPageContext('#/write?date=2026-10-28&from=%23health%3Fdate%3D2020-01-01').label,'生活记录 · 2026-10-28')
 assert.deepEqual(assistantPageContext('#/write?date=2026-10-28&from=%23health%3Fdate%3D2020-01-01').pageContext,{from:'2026-10-28',to:'2026-10-28',page:'write'})
})

test('day selection sends the explicit bounded date range, including a replaceState hash',()=>{
 const value=assistantPageContext('#/day/2026-10-28?view=overview&from=2026-10-22&to=2026-10-28&mode=multi')
 assert.equal(value.label,'我的每一天 · 2026-10-22 至 2026-10-28')
 assert.deepEqual(value.pageContext,{from:'2026-10-22',to:'2026-10-28',page:'day'})
 assert.deepEqual(assistantPageContext('#/day/2026-10-28?view=detail&from=2026-10-22&to=2026-10-28').pageContext,{from:'2026-10-28',to:'2026-10-28',page:'day'})
})
test('range preserves actual selection and does not restrict history search',()=>{
 const value=assistantPageContext('#analytics?from=2026-01-01&to=2026-10-28&batch=private-id')
 assert.equal(value.label,'统计 · 2026-01-01 至 2026-10-28')
 assert.deepEqual(value.pageContext,{from:'2026-01-01',to:'2026-10-28',page:'analytics'})
 assert.match(value.questionPrefix,/不是全部证据范围/)
 assert.ok(!value.questionPrefix.includes('private-id'))
 assert.deepEqual(assistantPageContext('#health?date=2026-10-28').pageContext,{from:'2026-10-28',to:'2026-10-28',page:'health'})
 assert.deepEqual(assistantPageContext('#finance?from=2026-10-22&to=2026-10-28').pageContext,{from:'2026-10-22',to:'2026-10-28',page:'finance'})
})
test('invalid or reversed dates cannot fabricate selected context',()=>{
 assert.equal(assistantPageContext('#health?date=2026-02-30').label,'健康')
 assert.equal(assistantPageContext('#analytics?from=2026-10-30&to=2026-10-01').label,'统计')
 assert.equal(assistantPageContext('#analytics?from=2026-10-30&to=2026-10-01').pageContext,undefined)
 assert.equal(assistantPageContext('#/day/2026-10-28?view=overview&from=2026-01-01&to=2026-10-28').pageContext.from,'2026-10-28')
 assert.equal(assistantPageContext('#analytics?from=2020-01-01&to=2026-10-28').pageContext,undefined)
 assert.equal(restoreAssistantDateContext({from:'2026-02-30',to:'2026-10-28',page:'day'}),null)
 assert.equal(restoreAssistantDateContext({from:'2026-10-22',to:'2026-10-28',page:'private'}),null)
 assert.equal(assistantPageContext('#https://example.com'),null)
})
