import {expect,test,type Page} from '@playwright/test'

const journalId='123e4567-e89b-42d3-a456-426614174005'
const journalDay='2026-04-23'

test('new capture starts empty and restores an older draft only by choice',async({page})=>{
  await mockJournal(page)
  // The editor now uses IndexedDB as the primary draft store. Seed a complete
  // previous draft on the same origin before opening the new-record editor.
  await page.goto('/#/write?kind=capture&date=2026-11-08')
  await expect(page.locator('.life-editor-shell')).toBeVisible()
  await page.evaluate(async()=>{
    await new Promise<void>((resolve,reject)=>{
      const req=indexedDB.open('djlife-editor-drafts',1)
      req.onupgradeneeded=()=>{
        if(!req.result.objectStoreNames.contains('drafts'))req.result.createObjectStore('drafts',{keyPath:'key'})
      }
      req.onerror=()=>reject(req.error)
      req.onsuccess=()=>{
        const db=req.result,tx=db.transaction('drafts','readwrite')
        tx.objectStore('drafts').put({
          key:'capture:2026-11-04:new',date:'2026-11-04',kind:'capture',captureId:null,
          title:'',sourceLabel:'',media:[],references:[],baselineRevision:0,
          operationKey:'test',frozen:null,updatedAt:'2026-11-08T09:00:00Z',
          doc:{type:'doc',content:[{type:'paragraph',content:[{type:'text',text:'原有未完成草稿'}]}]},
        })
        tx.oncomplete=()=>{db.close();resolve()}
        tx.onerror=()=>reject(tx.error)
        tx.onabort=()=>reject(tx.error)
      }
    })
  })
  await page.reload()
  await expect(page.locator('.life-editor-shell')).toBeVisible()
  await expect(page.getByText('原有未完成草稿')).toHaveCount(0)
  await expect(page.getByRole('button',{name:/属于 2026-11-08/})).toBeVisible()
  await page.getByRole('button',{name:/恢复 2026-11-04/}).click()
  await expect(page.getByText('原有未完成草稿')).toBeVisible()
  await expect(page.getByRole('button',{name:/属于 2026-11-04/})).toBeVisible()
})

async function mockJournal(page:Page){
  await page.route('**/api/v1/**',route=>{
    const url=new URL(route.request().url()),path=url.pathname
    let data:unknown={items:[]}
    if(path==='/api/v1/state')data={
      captures:[],projects:[],tasks:[],
      journals:[{id:journalId,journal_date:journalDay,preview:'那一天的日记',revision:2}],
      capture_count:0,cursor:0,blocked_jobs:0,
    }
    else if(path==='/api/v1/health')data={mode:'private_cloud'}
    else if(path==='/api/v1/record-understanding/settings')data={
      auto_enabled:false,provider:'test',model:'test',
      limits:{max_input_chars:12000,max_candidates:12,max_context_chars:8000},
      long_term_memory:false,
    }
    else if(path==='/api/v1/day-analyses/provider')data={connected:false,reason:'测试环境'}
    else if(path==='/api/v1/sources')data={
      items:[],total:0,status:{state:'ready',message:'已连接',paused:false,revision:1},
    }
    else if(path==='/api/v1/journals/by-id/'+journalId)data={item:{id:journalId,journal_date:journalDay,revision:2,body:'已保存的正式日记'}}
    else if(path==='/api/v1/journals/'+journalDay)data={item:{id:journalId,journal_date:journalDay,revision:2,body:'已保存的正式日记'}}
    else if(path.startsWith('/api/v1/journals/'))data={item:null}
    return route.fulfill({status:200,contentType:'application/json',body:JSON.stringify(data)})
  })
}

test('writing library opens the unified LifeEditor for a new record',async({page})=>{
  await mockJournal(page)
  await page.goto('/#journal')
  await expect(page.getByRole('heading',{name:'我的写作'})).toBeVisible()
  await expect(page.getByRole('button',{name:'手动写日记'})).toHaveCount(0)
  await expect(page.getByRole('textbox',{name:'日记正文'})).toHaveCount(0)
  await page.getByRole('button',{name:'写一条',exact:true}).click()
  await expect(page).toHaveURL(/#\/write\?kind=capture/)
  await expect(page.locator('.life-editor-shell')).toBeVisible()
  await page.getByRole('button',{name:'← 返回'}).click()
  await expect(page).toHaveURL(/#journal$/)
  await expect(page.getByRole('heading',{name:'我的写作'})).toBeVisible()
})

test('confirmed phase dates survive draft recovery and save with the original',async({page})=>{
  await mockJournal(page)
  const date='2026-04-23', linked='2026-04-20'
  let saved:Record<string,unknown>|undefined
  await page.route('**/api/v1/captures',route=>{
    saved=route.request().postDataJSON()
    return route.fulfill({status:201,json:{item:{...saved,id:journalId,revision:1}}})
  })
  await page.goto('/#/write?kind=capture&date='+date)
  await page.locator('.tiptap').fill('这是一份跨日回顾原文')
  await page.getByRole('button',{name:/这条记录属于/}).click()
  await page.getByRole('button',{name:'添加关联日期',exact:true}).click()
  await page.getByRole('group',{name:'选择关联日期'}).getByRole('button',{name:linked,exact:true}).click()
  await expect(page.getByRole('button',{name:'移除 '+linked})).toBeVisible()
  await page.reload()
  await page.getByRole('button',{name:/恢复 2026-04-23/}).click()
  await expect(page.locator('.tiptap')).toContainText('这是一份跨日回顾原文')
  await page.getByRole('button',{name:/这条记录属于/}).click()
  await expect(page.getByRole('button',{name:'移除 '+linked})).toBeVisible()
  await page.getByRole('button',{name:'保存到数据库'}).click()
  await expect.poll(()=>saved?.phase_dates).toEqual([linked])
  expect(saved?.occurred_on).toBe(date)
  await page.route('**/api/v1/day-writing/'+linked+'?include_sources=true',route=>route.fulfill({json:{
    date:linked,entries:[],body:'',phase_references:[{id:journalId,title:'阶段回顾',occurred_on:date,revision:1}],
  }}))
  await page.route('**/api/v1/captures/'+journalId,route=>route.fulfill({json:{
    item:{id:journalId,revision:1,occurred_on:date,content:saved?.content,original_content:saved?.content},
  }}))
  await page.goto('/#/day/'+linked+'?view=detail&detailtab=journal')
  const phase=page.getByRole('region',{name:'关联的阶段记录'})
  await expect(phase).toBeVisible()
  await expect(page.getByText('这是一份跨日回顾原文')).toBeHidden()
  await phase.getByRole('button',{name:'阶段回顾'}).click()
  await expect(page.getByRole('dialog').getByText('这是一份跨日回顾原文').first()).toBeVisible()
})

test('existing manual journal opens in rich editor on its original date',async({page})=>{
  await mockJournal(page)
  await page.goto('/#journal')
  await page.getByRole('button',{name:/2026-04-23.*那一天的日记/}).click()
  await expect(page).toHaveURL(/#\/write\?kind=journal&date=2026-04-23/)
  await expect(page.locator('.life-editor-shell')).toBeVisible()
  await page.getByRole('button',{name:'素材库',exact:true}).click()
  await page.getByRole('tab',{name:'AI识别与整理'}).click()
  await expect(page.getByRole('region',{name:'整理结果与集中确认'})).toHaveCount(1)
  await expect(page.getByText('暂时无法核对这条记录的身份')).toHaveCount(0)
})

test('saved journal reviews grouped candidates on wide and narrow screens',async({page})=>{
  await mockJournal(page)
  const quote='已保存的正式日记',candidateId='123e4567-e89b-42d3-a456-426614174018'
  await page.route('**/api/v1/record-understanding/journal/'+journalId+'**',route=>{
    const path=new URL(route.request().url()).pathname
    if(path.endsWith('/plan'))return route.fulfill({json:{mode:'single',source_revision:2,total_chars:quote.length,chunk_count:1,max_chunk_chars:6000}})
    return route.fulfill({json:{
      source:{type:'journal',id:journalId,revision:2,date:journalDay,title:'日记'},
      job:{id:'123e4567-e89b-42d3-a456-426614174017',status:'succeeded',source_revision:2,schema_version:1},
      candidates:[{id:candidateId,revision:1,status:'pending',classification:'occurred',quote,quote_start:0,quote_end:quote.length,confirmable:true,reason:null,existing_targets:[],proposal:{event:null,finance:{kind:'expense',title:'测试账单',amount:'20',event_date:journalDay},collection:null}}],
      receipts:[],association_candidates:[],association_receipts:[],
    }})
  })
  await page.goto('/#journal')
  await page.getByRole('button',{name:/2026-04-23.*那一天的日记/}).click()
  await page.getByRole('button',{name:'素材库',exact:true}).click()
  await page.getByRole('tab',{name:'AI识别与整理'}).click()
  const result=page.getByRole('region',{name:'整理结果与集中确认'}),group=result.getByRole('region',{name:'账单识别结果'})
  await expect(group).toBeVisible()
  for(const viewport of (test.info().project.name==='chromium'?[{width:2560,height:1440},{width:390,height:844}]:[{width:390,height:844}])){
    await page.setViewportSize(viewport)
    await expect(group).toBeVisible()
    const overflow=await group.evaluate(element=>element.scrollWidth-element.clientWidth)
    expect(overflow).toBeLessThanOrEqual(2)
    await group.getByRole('button',{name:/账单（1）/}).click()
    await expect(group.getByRole('button',{name:'编辑识别结果'})).toBeHidden()
    await group.getByRole('button',{name:/账单（1）/}).click()
    await expect(group.getByRole('button',{name:'编辑识别结果'})).toBeVisible()
  }
})

test('old local journal draft remains recoverable without opening a parallel default editor',async({page})=>{
  await page.addInitScript(day=>{
    localStorage.setItem('djlife-journal:'+day,JSON.stringify({body:'本机旧草稿原文',revision:2}))
  },journalDay)
  await mockJournal(page)
  await page.goto('/#journal')
  await page.getByRole('button',{name:/2026-04-23.*那一天的日记/}).click()
  await expect(page).toHaveURL(/#journal$/)
  await expect(page.getByRole('heading',{name:'旧版草稿与叙事审阅'})).toBeVisible()
  await expect(page.getByRole('textbox',{name:'日记正文'})).toHaveValue('本机旧草稿原文')
  await expect(page.getByRole('button',{name:'保存日记'})).toBeVisible()
})

test('imported source library writes a journal with selected day and returns to sources',async({page})=>{
  await mockJournal(page)
  await page.goto('/#sources?tab=obsidian')
  await page.getByRole('button',{name:'写日记'}).click()
  await expect(page).toHaveURL(/#\/write\?kind=journal/)
  await expect(page.locator('.life-editor-shell')).toBeVisible()
  await page.getByRole('button',{name:'← 返回'}).click()
  await expect(page).toHaveURL(/#sources\?tab=obsidian$/)
})
