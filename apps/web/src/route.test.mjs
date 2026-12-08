import test from 'node:test'
import assert from 'node:assert/strict'
import {parseRoute,validRouteDate,dayHash,detailTabs,financeTabs,financeHash,searchHash,objectHash,collectionEditHash,safeReturnHash,editorHash,canonicalLegacyHash} from './route.ts'

test('old Today link resolves to the canonical home without losing legacy return compatibility',()=>{
  assert.equal(parseRoute('#today').page,'dashboard')
  assert.equal(parseRoute('#today?from=old').page,'dashboard')
  assert.equal(canonicalLegacyHash('#today'),'#dashboard')
  assert.equal(canonicalLegacyHash('#today?from=old'),'#dashboard')
  assert.equal(canonicalLegacyHash('#captures'),null)
  assert.equal(safeReturnHash('#today'),'#today')
  assert.equal(parseRoute('#captures').page,'captures')
  assert.equal(parseRoute('#timeline').page,'timeline')
  assert.equal(parseRoute('#journal').page,'journal')
})

test('day route rejects impossible dates and reads deep views',()=>{
  assert.equal(validRouteDate('2026-02-30'),false)
  assert.equal(validRouteDate('2026-10-04'),true)
  assert.deepEqual(parseRoute(dayHash('2026-10-04','detail')),{page:'day-detail',date:'2026-10-04',query:'',sourceTab:'obsidian',detailTab:'all'})
  assert.equal(parseRoute('#/day/2026-02-30?view=detail').page,'dashboard')
})

test('detail links round trip every subview and selected day',()=>{
  for(const tab of detailTabs){
    const hash=dayHash('2026-10-04','detail',tab)
    assert.equal(hash,`#/day/2026-10-04?view=detail&detailtab=${tab}`)
    assert.deepEqual({page:parseRoute(hash).page,date:parseRoute(hash).date,tab:parseRoute(hash).detailTab},{page:'day-detail',date:'2026-10-04',tab})
    const nextDay=dayHash('2026-10-05','detail',parseRoute(hash).detailTab)
    assert.deepEqual({date:parseRoute(nextDay).date,tab:parseRoute(nextDay).detailTab},{date:'2026-10-05',tab})
  }
})

test('old, unknown, and overview day links use the all subview',()=>{
  assert.equal(parseRoute('#/day/2026-10-04?view=detail').detailTab,'all')
  assert.equal(parseRoute('#/day/2026-10-04?view=detail&detailtab=unknown').detailTab,'all')
  assert.deepEqual({page:parseRoute('#/day/2026-10-04?view=overview&detailtab=analysis').page,tab:parseRoute('#/day/2026-10-04?view=overview&detailtab=analysis').detailTab},{page:'life',tab:'all'})
  assert.equal(dayHash('2026-10-04','overview','analysis'),'#/day/2026-10-04?view=overview')
})

test('history entries restore the page, date and tab from the URL',()=>{
  const entries=[dayHash('2026-10-04','overview'),dayHash('2026-10-04','detail','all'),dayHash('2026-10-04','detail','files'),dayHash('2026-10-05','detail','files')]
  assert.deepEqual(entries.map(hash=>{const {page,date,detailTab}=parseRoute(hash);return [page,date,detailTab]}),[
    ['life','2026-10-04','all'],['day-detail','2026-10-04','all'],['day-detail','2026-10-04','files'],['day-detail','2026-10-05','files']
  ])
  assert.deepEqual(parseRoute(entries[2]),parseRoute(dayHash('2026-10-04','detail','files')))
})

test('finance links round trip all five human views',()=>{
  for(const tab of financeTabs){
    const hash=financeHash(tab)
    assert.equal(hash,`#finance?tab=${tab}`)
    assert.deepEqual([parseRoute(hash).page,parseRoute(hash).financeTab],['finance',tab])
  }
})

test('legacy, missing and invalid finance tabs open overview',()=>{
  assert.equal(parseRoute('#finance').financeTab,'overview')
  assert.equal(parseRoute('#finance?tab=').financeTab,'overview')
  assert.equal(parseRoute('#finance?tab=unexpected').financeTab,'overview')
  assert.equal(parseRoute('#finance?tab=Overview').financeTab,'overview')
  assert.equal(financeHash(),'#finance?tab=overview')
  assert.equal(parseRoute('#life').financeTab,undefined)
})

test('finance history entries restore their view from each URL',()=>{
  const entries=[financeHash('overview'),financeHash('transactions'),financeHash('organize'),financeHash('accounts'),financeHash('analysis')]
  assert.deepEqual(entries.map(hash=>parseRoute(hash).financeTab),['overview','transactions','organize','accounts','analysis'])
  assert.equal(parseRoute(entries[1]).financeTab,'transactions')
})

test('finance record deep links preserve date, record and the exact event return chain',()=>{
  const id='123e4567-e89b-42d3-a456-426614174004'
  const eventId='123e4567-e89b-42d3-a456-426614174003'
  const day=dayHash('2026-10-04','detail','relations')
  const event=objectHash('event',eventId,day)
  const hash=financeHash('transactions','2026-10-04',id,event)
  assert.equal(hash,`#finance?tab=transactions&date=2026-10-04&record=${id}&from=${encodeURIComponent(event)}`)
  const route=parseRoute(hash)
  assert.deepEqual([route.page,route.financeTab,route.financeDate,route.financeRecordId,route.returnHash],['finance','transactions','2026-10-04',id,event])
  assert.equal(parseRoute(route.returnHash).returnHash,day)
  assert.equal(parseRoute(objectHash('event',eventId,hash)).returnHash,hash)
  const nextDate=parseRoute(financeHash(route.financeTab,'2026-10-05',undefined,route.returnHash))
  assert.deepEqual([nextDate.financeDate,nextDate.financeRecordId,nextDate.returnHash],['2026-10-05',undefined,event])
})

test('invalid finance focus and unsafe returns are omitted without losing the tab',()=>{
  const invalid=parseRoute('#finance?tab=transactions&date=2026-02-30&record=bad&from='+encodeURIComponent('https://evil.test'))
  assert.deepEqual([invalid.financeTab,invalid.financeDate,invalid.financeRecordId,invalid.returnHash],['transactions',undefined,undefined,undefined])
  assert.equal(financeHash('accounts','2026-13-01','bad','https://evil.test'),'#finance?tab=accounts')
  assert.equal(parseRoute('#finance?tab=transactions&date=2026-1-01').financeDate,undefined)
  assert.equal(parseRoute('#finance?date=2028-02-29').financeDate,'2028-02-29')
  assert.equal(safeReturnHash('#finance?tab=transactions&from='+encodeURIComponent('https://evil.test')),undefined)
  assert.equal(parseRoute('#finance').financeRecordId,undefined)
})

test('legacy hashes and encoded search query remain readable',()=>{
  assert.equal(parseRoute('#life').page,'life')
  assert.equal(parseRoute('#day-detail').page,'day-detail')
  assert.equal(parseRoute('#steam').page,'steam')
  assert.equal(parseRoute('#/search?q=%E6%97%A5%E8%AE%B0%20AI').query,'日记 AI')
  assert.equal(parseRoute('#sources?tab=steam').sourceTab,'steam')
  assert.equal(parseRoute('#day-detail').detailTab,'all')
})

const objectIds={collection:'123e4567-e89b-42d3-a456-426614174000',task:'123e4567-e89b-42d3-a456-426614174001',project:'123e4567-e89b-42d3-a456-426614174002',event:'123e4567-e89b-42d3-a456-426614174003'}
test('object links preserve exact kind, id, day tab, and search return',()=>{
  for(const kind of Object.keys(objectIds)){
    const from=dayHash('2026-10-04','detail','files')
    const route=parseRoute(objectHash(kind,objectIds[kind],from))
    assert.deepEqual([route.page,route.objectKind,route.objectId,route.returnHash],['object',kind,objectIds[kind],from])
  }
  const search='#/search?q='+encodeURIComponent('日记 AI')
  assert.equal(parseRoute(objectHash('task',objectIds.task,search)).returnHash,search)
})
test('object routes reject malformed IDs, kinds, external or oversize return destinations',()=>{
  assert.equal(parseRoute('#/objects/task/not-an-id').page,'dashboard')
  assert.equal(parseRoute('#/objects/event/not-an-id').page,'dashboard')
  assert.equal(parseRoute(`#/objects/person/${objectIds.task}`).page,'dashboard')
  assert.equal(parseRoute(objectHash('task',objectIds.task)+'?from='+encodeURIComponent('https://evil.test')).returnHash,undefined)
  assert.equal(safeReturnHash('#https://evil.test'),undefined)
  assert.equal(safeReturnHash('#/search?q='+ 'x'.repeat(1100)),undefined)
  assert.throws(()=>objectHash('task','bad','#life'))
})
test('event direct URLs and nested return links round trip',()=>{
  const direct=objectHash('event',objectIds.event)
  assert.deepEqual([parseRoute(direct).page,parseRoute(direct).objectKind,parseRoute(direct).objectId,parseRoute(direct).returnHash],['object','event',objectIds.event,undefined])
  const day=dayHash('2026-10-04','detail','activity')
  const event=objectHash('event',objectIds.event,day)
  assert.deepEqual([parseRoute(event).page,parseRoute(event).objectKind,parseRoute(event).objectId,parseRoute(event).returnHash],['object','event',objectIds.event,day])
  const nested=objectHash('task',objectIds.task,event)
  assert.equal(parseRoute(nested).returnHash,event)
  assert.equal(parseRoute(parseRoute(nested).returnHash).returnHash,day)
  assert.equal(safeReturnHash(event),event)
})
test('nested internal returns and collection edit links round trip safely',()=>{
  const day=dayHash('2026-10-04','detail','relations')
  const project=objectHash('project',objectIds.project,day)
  const task=objectHash('task',objectIds.task,project)
  assert.equal(parseRoute(task).returnHash,project)
  assert.equal(parseRoute(parseRoute(task).returnHash).returnHash,day)
  const editing=collectionEditHash(objectIds.collection,objectHash('collection',objectIds.collection,task))
  assert.equal(parseRoute(editing).editId,objectIds.collection)
  assert.equal(parseRoute(editing).returnHash,objectHash('collection',objectIds.collection,task))
  assert.equal(parseRoute(`#collections?edit=${objectIds.collection}&from=${encodeURIComponent('https://evil.test')}`).returnHash,undefined)
  assert.equal(parseRoute('#collections?edit=bad').editId,undefined)
})


test('life editor refresh preserves record identity, date and return section',()=>{
 const id='662934d8-d458-4878-9a0b-81c08cf0aa04',origin=dayHash('2024-08-25','detail','journal');
 const route=parseRoute(editorHash('capture','2024-08-25',id,origin));
 assert.equal(route.page,'editor');assert.equal(route.captureId,id);assert.equal(route.date,'2024-08-25');assert.equal(route.editorKind,'capture');assert.equal(route.returnHash,origin);
 assert.equal(parseRoute(editorHash('journal','2024-08-25',undefined,origin)).editorKind,'journal');
 assert.equal(parseRoute('#/write?date=2024-02-30&id=bad&from=https://other.example').captureId,undefined);
 assert.equal(parseRoute('#/write?date=2024-02-30&id=bad&from=https://other.example').returnHash,undefined);
 assert.equal(safeReturnHash('#/write?id=bad'),undefined);
});
test('health date links preserve valid day and reject impossible dates',()=>{
  assert.equal(parseRoute('#health?date=2026-10-24').date,'2026-10-24')
  assert.equal(parseRoute('#health?date=2026-02-30').date,'')
  assert.equal(parseRoute('#health').page,'health')
})
test('health knowledge search route preserves health type and selected day filter',()=>{
  const hash=searchHash('', ['health_day'], '2026-10-28','2026-10-28')
  assert.equal(hash,'#/search?types=health_day&from=2026-10-28&to=2026-10-28')
  const route=parseRoute(hash)
  assert.deepEqual([route.page,route.query,route.searchTypes,route.searchFrom,route.searchTo],['search','',['health_day'],'2026-10-28','2026-10-28'])
  assert.equal(parseRoute(searchHash('睡眠', ['health_day'], '2026-02-30', '2026-10-28')).searchFrom,undefined)
})
