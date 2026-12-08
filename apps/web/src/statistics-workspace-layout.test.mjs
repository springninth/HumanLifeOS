import test from 'node:test'
import assert from 'node:assert/strict'
import {clampInspectorWidth,inspectorWidthFromKey,readStatisticsPreference} from './statistics-workspace-layout.ts'

test('inspector preference starts closed and keeps a bounded presentation',()=>{
 assert.deepEqual(readStatisticsPreference(null),{metrics:null,inspectorOpen:false,inspectorMode:'floating',inspectorWidth:440})
 assert.deepEqual(readStatisticsPreference(JSON.stringify({metrics:['records','sleep','private','sleep'],inspectorOpen:true,inspectorMode:'docked',inspectorWidth:900})),{metrics:['sleep','records'],inspectorOpen:true,inspectorMode:'docked',inspectorWidth:760})
 assert.equal(readStatisticsPreference('{').inspectorOpen,false)
 assert.deepEqual(readStatisticsPreference(JSON.stringify({metrics:['heart','steps'],inspectorOpen:false})).metrics,['heart','steps'])
 assert.deepEqual(readStatisticsPreference(JSON.stringify({metrics:['stress','spo2','workouts'],inspectorOpen:false})).metrics,['spo2','stress','workouts'])
})

test('floating edge supports keyboard resizing inside the visible viewport',()=>{
 assert.equal(inspectorWidthFromKey(440,'ArrowLeft',2560),456)
 assert.equal(inspectorWidthFromKey(440,'ArrowRight',2560,true),400)
 assert.equal(clampInspectorWidth(760,390),294)
 assert.equal(inspectorWidthFromKey(440,'End',390),294)
})
