import test from 'node:test'
import assert from 'node:assert/strict'
import {healthCalendarDays,healthMoveMonth,healthLinkedPages,healthDetailViewFromHash,healthSampleView,hasHealthObservation,hasHealthSection} from './health-workspace.ts'

test('calendar represents actual leap dates and adjacent months',()=>{
 const days=healthCalendarDays('2024-02')
 assert.equal(days.filter(Boolean).length,29)
 assert.equal(days.at(-1),'2024-02-29')
 assert.equal(healthMoveMonth('2024-01',1),'2024-02')
 assert.equal(healthMoveMonth('2024-01',-1),'2023-12')
 assert.deepEqual(healthCalendarDays('2024-13'),[])
})

test('day and statistics links preserve the selected date and active range',()=>{
 const links=healthLinkedPages('2026-10-28','2026-10-22','2026-10-28')
 assert.equal(links.day,'#/day/2026-10-28?view=detail')
 assert.equal(links.statistics,'#analytics?from=2026-10-22&to=2026-10-28&day=2026-10-28')
})
test('health detail subview accepts only explicit supported values',()=>{
 assert.equal(healthDetailViewFromHash('#health?date=2026-10-28&detail=heart'),'heart')
 assert.equal(healthDetailViewFromHash('#health?date=2026-10-28&detail=activity'),'activity')
 assert.equal(healthDetailViewFromHash('#health?date=2026-10-28&detail=spo2'),'spo2')
 assert.equal(healthDetailViewFromHash('#health?date=2026-10-28&detail=stress'),'stress')
 assert.equal(healthDetailViewFromHash('#health?date=2026-10-28&detail=workouts'),'workouts')
 assert.equal(healthDetailViewFromHash('#health?date=2026-10-28&detail=unknown'),'sleep')
})
test('empty stale day remains empty while observed zero steps remains present',()=>{
 const empty={sleep:{source_count:0,sessions:[],total_asleep_minutes:null},heart_rate:{sample_count:0},activity:null}
 assert.equal(hasHealthObservation(empty),false)
 assert.equal(hasHealthSection(empty,'heart'),false)
 const zeroSteps={...empty,activity:{steps:0,distance_m:null,step_calories_kcal:null,device_calories_kcal:null,active_kcal:null}}
 assert.equal(hasHealthObservation(zeroSteps),true)
 assert.equal(hasHealthSection(zeroSteps,'activity'),true)
 assert.equal(hasHealthSection({...empty,activity:{steps:null,distance_m:null,step_calories_kcal:null,device_calories_kcal:null,active_kcal:null}},'activity'),true)
 assert.equal(hasHealthObservation({...empty,spo2:{sample_count:1,samples:[]}}),true)
 assert.equal(hasHealthSection({...empty,stress:{sample_count:0,samples:[{id:'s',at:'2026-10-28T02:00:00Z',score:21}]}},'stress'),true)
 assert.equal(hasHealthSection({...empty,workouts:{session_count:1,sessions:[]}},'workouts'),true)
})

test('sample plot keeps actual extrema and ignores unusable times',()=>{
 const samples=Array.from({length:20},(_,index)=>({id:String(index),at:`2026-10-28T${String(index).padStart(2,'0')}:00:00+08:00`,value:index===10?99:index}))
 samples.push({id:'bad',at:'unknown',value:1000})
 const points=healthSampleView(samples,4)
 assert.equal(points.length<=4,true)
 assert.equal(points.some(point=>point.sample.id==='10'),true)
 assert.equal(points.some(point=>point.sample.id==='bad'),false)
})
