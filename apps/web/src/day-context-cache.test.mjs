import test from 'node:test'
import assert from 'node:assert/strict'
import {invalidateDayContexts,peekDayContext,readDayContext} from './day-context-cache.ts'
test('same cursor and full URL share a read; other cursor or batch do not',async()=>{
 invalidateDayContexts();let reads=0;const load=async()=>({read:++reads});const url='/context/day?date=2026-04-23'
 const [a,b]=await Promise.all([readDayContext(1,url,load),readDayContext(1,url,load)]);assert.equal(reads,1);assert.deepEqual(a,b);assert.deepEqual(peekDayContext(1,url),a)
 await readDayContext(2,url,load);await readDayContext(1,url+'&finance_batch=x',load);assert.equal(reads,3)
})
test('invalidation prevents an old in-flight read from repopulating the cache',async()=>{
 invalidateDayContexts();let finish;const delayed=new Promise(resolve=>{finish=resolve});const old=readDayContext(1,'/day-writing/2026-04-23',()=>delayed);invalidateDayContexts();finish('old');assert.equal(await old,'old');assert.equal(peekDayContext(1,'/day-writing/2026-04-23'),undefined);assert.equal(await readDayContext(1,'/day-writing/2026-04-23',async()=> 'new'),'new')
})
test('cache expires and evicts older entries',async()=>{
 invalidateDayContexts();let reads=0;const load=async()=>++reads;const original=Date.now;let now=100000;Date.now=()=>now
 try{for(let i=0;i<13;i++)await readDayContext(1,'/day-writing/'+i,load);assert.equal(peekDayContext(1,'/day-writing/0'),undefined);now+=60001;assert.equal(peekDayContext(1,'/day-writing/12'),undefined)}finally{Date.now=original;invalidateDayContexts()}
})
