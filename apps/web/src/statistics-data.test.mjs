import test from 'node:test'
import assert from 'node:assert/strict'
import {aggregateDaily,summarizeDaily,describeCoverage} from './statistics-data.ts'
test('missing daily values are gaps, while observed zero stays zero',()=>{const r=aggregateDaily('2026-01-01','2026-01-03',[{date:'2026-01-01',value:0},{date:'2026-01-03',value:12}],'day');assert.deepEqual(r.map(x=>x.value),[0,null,12])})
test('week aggregation preserves actual coverage and partial week bounds',()=>{const r=aggregateDaily('2026-01-01','2026-01-05',[{date:'2026-01-01',value:60},{date:'2026-01-03',value:30}],'week');assert.deepEqual(r,[{from:'2026-01-01',to:'2026-01-04',value:90,covered:2,days:4},{from:'2026-01-05',to:'2026-01-05',value:null,covered:0,days:1}])})
test('sleep averages only observed days, never missing dates',()=>{const r=aggregateDaily('2026-01-01','2026-01-04',[{date:'2026-01-01',value:300},{date:'2026-01-02',value:420}],'week','mean');assert.equal(r[0].value,360);assert.equal(r[0].covered,2);assert.equal(r[0].days,4)})
test('heart rate averages weigh samples and reject missing or zero weights',()=>{const r=aggregateDaily('2026-01-01','2026-01-04',[{date:'2026-01-01',value:60,weight:1},{date:'2026-01-02',value:90,weight:3},{date:'2026-01-03',value:200,weight:0}],'week','weighted');assert.equal(r[0].value,82.5);assert.equal(r[0].samples,4);assert.equal(r[0].covered,2);assert.equal(r[0].days,4)})
test('period totals survive a missing selected day and exclude out-of-range data',()=>{const series=[{date:'2026-01-01',value:10},{date:'2026-01-02',value:20},{date:'2026-01-04',value:100}];assert.deepEqual(summarizeDaily('2026-01-01','2026-01-03',series),{from:'2026-01-01',to:'2026-01-03',value:30,covered:2,days:3})})
test('whole-period means weight observed sleep days and heart-rate samples rather than monthly means',()=>{const sleep=[{date:'2026-01-31',value:300},{date:'2026-02-01',value:420},{date:'2026-02-02',value:480}];assert.equal(summarizeDaily('2026-01-31','2026-02-02',sleep,'mean').value,400);const heart=[{date:'2026-01-31',value:60,weight:1},{date:'2026-02-01',value:90,weight:3}];assert.deepEqual(summarizeDaily('2026-01-31','2026-02-02',heart,'weighted'),{from:'2026-01-31',to:'2026-02-02',value:82.5,covered:2,days:3,samples:4})})
test('entirely missing period remains null and explicit zero remains observed',()=>{assert.equal(summarizeDaily('2026-01-01','2026-01-02',[]).value,null);assert.deepEqual(summarizeDaily('2026-01-01','2026-01-02',[{date:'2026-01-01',value:0}]),{from:'2026-01-01',to:'2026-01-02',value:0,covered:1,days:2})})

test('coverage labels distinguish an observed zero from a missing date',()=>{
 const buckets=aggregateDaily('2026-01-01','2026-01-03',[
  {date:'2026-01-01',value:0},{date:'2026-01-03',value:12}
 ],'week')
 assert.equal(describeCoverage(buckets[0]),'2 / 3 天有数值 · 其余不补零')
 assert.equal(describeCoverage({covered:0,days:7}),'7 天中没有该指标的数值')
 assert.equal(describeCoverage({covered:1,days:1}),'当日有数值')
 assert.equal(describeCoverage({covered:7,days:7}),'全部 7 天有数值')
 assert.equal(describeCoverage({covered:0,days:0}),'没有可核对的日期')
})
