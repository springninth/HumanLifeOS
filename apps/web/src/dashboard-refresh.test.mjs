import test from 'node:test'
import assert from 'node:assert/strict'
import {createDashboardRefresh} from './dashboard-refresh.ts'

test('initial cursor waits for readiness and in-flight changes produce one follow-up',async()=>{
  const finishes=[]
  let calls=0
  const refresh=createDashboardRefresh(()=>{calls++;return new Promise(resolve=>finishes.push(resolve))})
  refresh.update(false,0)
  refresh.update(false,14)
  assert.equal(calls,0)
  refresh.update(true,14)
  refresh.update(true,14)
  assert.equal(calls,1)
  refresh.update(true,15)
  refresh.update(true,16)
  finishes.shift()()
  await new Promise(resolve=>setImmediate(resolve))
  assert.equal(calls,2)
  finishes.shift()()
  await new Promise(resolve=>setImmediate(resolve))
  assert.equal(calls,2)
  refresh.dispose()
})

test('unmount cancels a pending follow-up',async()=>{
  let finish,calls=0
  const refresh=createDashboardRefresh(()=>{calls++;return new Promise(resolve=>{finish=resolve})})
  refresh.update(true,1);refresh.update(true,2);refresh.dispose();finish()
  await new Promise(resolve=>setImmediate(resolve))
  assert.equal(calls,1)
})
