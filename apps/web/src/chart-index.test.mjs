import test from 'node:test'
import assert from 'node:assert/strict'
import {chartBucketIndex,adjacentChartBucketDate} from './chart-index.ts'
test('plot pointer maps the drawn 5 to 95 percent range to exact endpoints',()=>{assert.equal(chartBucketIndex(150,100,1000,300),0);assert.equal(chartBucketIndex(1050,100,1000,300),299);assert.equal(chartBucketIndex(100,100,1000,300),0);assert.equal(chartBucketIndex(1100,100,1000,300),299)})
test('nearest bucket mapping handles midpoints, one bucket and narrow plots',()=>{assert.equal(chartBucketIndex(600,100,1000,5),2);assert.equal(chartBucketIndex(1,0,100,1),0);assert.equal(chartBucketIndex(9,0,0,20),0)})

test('arrow navigation follows actual weekly/monthly buckets, not adjacent dates',()=>{
 const weeks=[{from:'2026-01-01',to:'2026-01-04'},{from:'2026-01-05',to:'2026-01-11'},{from:'2026-01-12',to:'2026-01-18'}]
 assert.equal(adjacentChartBucketDate(weeks,'2026-01-07',1),'2026-01-12')
 assert.equal(adjacentChartBucketDate(weeks,'2026-01-07',-1),'2026-01-01')
 assert.equal(adjacentChartBucketDate(weeks,'2026-01-18',1),'2026-01-12')
 assert.equal(adjacentChartBucketDate(weeks,'2025-12-31',1),'2026-01-01')
 assert.equal(adjacentChartBucketDate([], '2026-01-07',1),null)
 const months=[{from:'2026-01-01',to:'2026-01-31'},{from:'2026-02-01',to:'2026-02-28'}]
 assert.equal(adjacentChartBucketDate(months,'2026-01-25',1),'2026-02-01')
})
