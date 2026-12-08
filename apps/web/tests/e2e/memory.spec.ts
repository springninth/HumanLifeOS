import {expect,test,type Page} from '@playwright/test'

const ids=Array.from({length:18},(_,index)=>`123e4567-e89b-42d3-a456-${String(index+1).padStart(12,'0')}`)
const target=(number:number)=>`#memory-${ids[number-1]}`
const jsonBody=(value:unknown)=>JSON.stringify(value).replace(/[^\x00-\x7f]/g,char=>'\\u'+char.charCodeAt(0).toString(16).padStart(4,'0'))

function item(number:number,overrides:Record<string,unknown>={}){
  return {
    id:ids[number-1],claim:`用于验收的认识 ${number}`,kind:'fact',status:'active',revision:1,
    source_type:'capture',source_id:ids[number-1],source_revision:1,
    source_review_state:'current',primary_source_review_state:'current',
    source_title:`隔离测试来源 ${number}`,source_date:'2026-11-05',origin:'manual',basis:'explicit',
    ...overrides,
  }
}

async function mockMemoryApi(page:Page,options:{delayHistory?:number;extraReview?:boolean}={}){
  const current=ids.map((_,index)=>item(index+1,index===1&&options.extraReview
    ?{evidence_summary:{current:1,needs_review:1,unavailable:0,sources:2}}
    :{}))
  const historical=[item(18,{status:'retired',claim:'已归档的认识 18'})]
  const focusNotes:{id:string;body:string;created_at:string}[]=[]
  await page.route('**/api/v1/**',async route=>{
    const url=new URL(route.request().url())
    let body:unknown={}
    if(url.pathname==='/api/v1/memories/focus-notes'){
      if(route.request().method()==='POST'){
        const input=route.request().postDataJSON() as {body:string}
        focusNotes.unshift({id:`focus-${focusNotes.length+1}`,body:input.body,created_at:'2026-11-14T08:00:00Z'})
        body={item:focusNotes[0]}
      }else body={items:focusNotes}
    }else if(/^\/api\/v1\/memories\/focus-notes\/.+/.test(url.pathname)){
      const id=url.pathname.split('/').at(-1)
      const index=focusNotes.findIndex(note=>note.id===id)
      if(index>=0)focusNotes.splice(index,1)
      body={deleted:true}
    }else if(url.pathname.endsWith('/memories')){
      const history=url.searchParams.get('status')==='retired'
      if(history&&options.delayHistory)await new Promise(resolve=>setTimeout(resolve,options.delayHistory))
      const kind=url.searchParams.get('kind')
      const q=url.searchParams.get('q')||''
      const review=url.searchParams.get('review_only')==='true'
      const all=(history?historical:current).filter(entry=>
        (!kind||entry.kind===kind)&&(!q||entry.claim.toLowerCase().includes(q.toLowerCase()))&&
        (!review||((entry.evidence_summary as {needs_review?:number}|undefined)?.needs_review||0)>0))
      const offset=Number(url.searchParams.get('offset')||0),limit=Number(url.searchParams.get('limit')||100)
      body={items:all.slice(offset,offset+limit),total:all.length,has_more:offset+limit<all.length,next_offset:offset+limit<all.length?offset+limit:null}
    }else if(url.pathname.endsWith('/memories/documents')){
      body={documents:[{id:'all',count:18},{id:'fact',count:18},{id:'experience',count:0},{id:'preference',count:0},{id:'history',count:1}]}
    }else if(/\/memories\/[0-9a-f-]{36}$/.test(url.pathname)){
      const id=url.pathname.split('/').at(-1)
      body={item:[...current,...historical].find(entry=>entry.id===id)}
    }else if(url.pathname.endsWith('/memories/status')){
      body={counts:{total:19,active:18,current:18,needs_review:options.extraReview?1:0,retired:1}}
    }else if(url.pathname.endsWith('/record-understanding/history-memory')){
      body={scope_revision:1,state:'disabled',discovery_complete:false,coverage:{selected_records:0,discovered:0,processed:0,with_memory:0},items:[],total:0,has_more:false,next_offset:null,as_of:'2026-11-16T00:00:00Z'}
    }else if(url.pathname.endsWith('/record-understanding/settings')){
      body={auto_memory_enabled:false}
    }else if(url.pathname.includes('/evidence')){
      body={items:[],total:0}
    }else if(url.pathname.endsWith('/context/day')){
      body={evidence:[]}
    }
    await route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:jsonBody(body)})
  })
}
async function openArchive(page:Page){
  await page.getByRole('button',{name:'查看完整档案'}).click()
  await expect(page.getByRole('heading',{name:'记忆资料库'})).toBeVisible()
}

test('default recent view keeps archive separate and focus notes round-trip in isolation',async({page})=>{
  await page.setViewportSize({width:1440,height:900})
  await mockMemoryApi(page)
  await page.goto('/tests/e2e/fixtures/memory.html#memory')
  await expect(page.getByRole('heading',{name:'我最近怎么样'})).toBeVisible()
  await expect(page.getByRole('heading',{name:'记忆资料库'})).toHaveCount(0)
  await page.locator('.memory-folder-more > summary').click()
  await page.getByText('我的关注',{exact:true}).click()
  await page.getByRole('textbox',{name:'新增本人关注'}).fill('隔离关注：回看记录')
  await page.getByRole('button',{name:'保存关注'}).click()
  await expect(page.getByText('隔离关注：回看记录')).toBeVisible()
  await page.reload()
  await page.locator('.memory-folder-more > summary').click()
  await page.getByText('我的关注',{exact:true}).click()
  await expect(page.getByText('隔离关注：回看记录')).toBeVisible()
  await page.getByRole('button',{name:'删除'}).click()
  await expect(page.getByText('隔离关注：回看记录')).toHaveCount(0)
})

test('iPhone: deep link reveals the seventeenth stored memory',async({page})=>{
  await page.setViewportSize({width:390,height:844})
  await mockMemoryApi(page)
  await page.goto(`/tests/e2e/fixtures/memory.html#memory?focus=${ids[16]}`)
  await expect(page.locator(target(17))).toBeVisible()
  await expect(page.locator(target(17))).toBeFocused()
  await expect(page.locator(target(17))).toHaveClass(/memory-entry-focused/)
  await expect(page.locator('.memory-entry-list .memory-entry')).toHaveCount(13)
  expect(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth+1)).toBe(false)
})

test('same-page deep links clear document filters and focus the requested statement',async({page})=>{
  await page.setViewportSize({width:430,height:932})
  await mockMemoryApi(page)
  await page.goto('/tests/e2e/fixtures/memory.html#memory')
  await openArchive(page)
  await expect(page.locator('.memory-entry-list .memory-entry')).toHaveCount(12)
  await page.getByRole('searchbox',{name:'搜索当前档案'}).fill('无匹配的文字')
  await expect(page.getByText('当前筛选没有符合的认识')).toBeVisible()
  await page.evaluate(id=>{location.hash='#memory?focus='+id},ids[16])
  await expect(page.locator(target(17))).toBeFocused()
  await expect(page.getByRole('searchbox',{name:'搜索当前档案'})).toHaveValue('')
  await page.evaluate(id=>{location.hash='#memory?focus='+id},ids[3])
  await expect(page.locator(target(4))).toBeFocused()
})

test('supplementary evidence remains visible on demand and review filter works',async({page})=>{
  await mockMemoryApi(page,{extraReview:true})
  await page.goto('/tests/e2e/fixtures/memory.html#memory')
  await openArchive(page)
  await page.getByRole('button',{name:'只看待核对'}).click()
  await expect(page.locator('.memory-entry-list .memory-entry')).toHaveCount(1)
  const entry=page.locator(target(2))
  await expect(entry).toContainText('来源待核对')
  await entry.locator('summary').click()
  await expect(entry).toContainText('补充依据需要复核')
})

test('deep link arriving while history loads returns to the current document',async({page})=>{
  await mockMemoryApi(page,{delayHistory:250})
  await page.goto('/tests/e2e/fixtures/memory.html#memory')
  await openArchive(page)
  await expect(page.locator('.memory-entry-list .memory-entry')).toHaveCount(12)
  await page.getByRole('button',{name:/^过去的认识 1$/}).click()
  await page.evaluate(id=>{location.hash='#memory?focus='+id},ids[16])
  await expect(page.locator(target(17))).toBeFocused()
  await expect(page.getByRole('heading',{name:'记忆资料库'})).toBeVisible()
})

test('mobile document folders expose reading, source inspection and review through More',async({page})=>{
  await page.setViewportSize({width:390,height:844})
  await mockMemoryApi(page)
  await page.goto('/tests/e2e/fixtures/memory.html#memory')
  await expect(page.getByRole('heading',{name:'我最近怎么样'})).toBeVisible()
  await openArchive(page)
  await page.locator('.memory-entry').first().locator('summary').click()
  await expect(page.locator('.memory-entry').first()).toContainText('人工补充或维护')
  await page.locator('.memory-folder-more > summary').click()
  await expect(page.getByRole('button',{name:'待确认建议'})).toBeVisible()
  expect(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth+1)).toBe(false)
})

test('desktop document folders filter real memory kinds and allow Markdown export',async({page})=>{
  await page.setViewportSize({width:1920,height:1080})
  await mockMemoryApi(page)
  await page.goto('/tests/e2e/fixtures/memory.html#memory')
  await openArchive(page)
  await expect(page.locator('.memory-entry-list .memory-entry')).toHaveCount(12)
  await page.getByRole('button',{name:/^事实 18$/}).click()
  await expect(page.getByRole('heading',{name:'记忆资料库'})).toBeVisible()
  await expect(page.locator('.memory-entry-list .memory-entry')).toHaveCount(12)
  await expect(page.getByRole('link',{name:'下载完整文档'})).toHaveAttribute('href','/api/v1/memories/documents/fact.md')
  await expect(page.getByRole('button',{name:/^偏好/})).toHaveCount(0)
})

test('desktop document and folder navigation fit a medium window',async({page})=>{
  await page.setViewportSize({width:1280,height:900})
  await mockMemoryApi(page)
  await page.goto('/tests/e2e/fixtures/memory.html#memory')
  await openArchive(page)
  await expect(page.locator('.memory-entry-list .memory-entry')).toHaveCount(12)
  await expect(page.locator('.memory-folder-tree')).toBeVisible()
  await expect(page.locator('.memory-document-reader')).toBeVisible()
  expect(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth+1)).toBe(false)
})

test('online folders search beyond the first 100 records and keep full document counts',async({page})=>{
  const rows=Array.from({length:130},(_,index)=>item(index+1,{id:`123e4567-e89b-42d3-a456-${String(index+1).padStart(12,'0')}`,claim:`第 ${index+1} 条认识`}))
  await page.route('**/api/v1/memories*',async route=>{
    const url=new URL(route.request().url())
    if(url.pathname==='/api/v1/memories/documents'){
      await route.fulfill({contentType:'application/json; charset=utf-8',body:jsonBody({documents:[{id:'all',count:130},{id:'fact',count:130},{id:'experience',count:0},{id:'preference',count:0},{id:'history',count:0}]})})
      return
    }
    const target=url.pathname.split('/').at(-1)
    if(target&&target!=='memories'){
      await route.fulfill({contentType:'application/json; charset=utf-8',body:jsonBody({item:rows.find(row=>row.id===target)})})
      return
    }
    const query=url.searchParams.get('q')||'',offset=Number(url.searchParams.get('offset')||0),limit=Number(url.searchParams.get('limit')||50)
    const matches=rows.filter(row=>row.claim.includes(query))
    await route.fulfill({contentType:'application/json; charset=utf-8',body:jsonBody({items:matches.slice(offset,offset+limit),total:matches.length,has_more:offset+limit<matches.length,next_offset:offset+limit<matches.length?offset+limit:null})})
  })
  await page.goto('/tests/e2e/fixtures/memory.html#memory')
  await openArchive(page)
  await expect(page.locator('.memory-document-count')).toContainText('130 条')
  await page.getByRole('searchbox',{name:'搜索当前档案'}).fill('第 119 条认识')
  await expect(page.locator('.memory-entry-list')).toContainText('第 119 条认识')
  await expect(page.locator('.memory-document-count')).toContainText('1 条')
  await expect(page.getByRole('link',{name:'下载完整文档'})).toHaveAttribute('href','/api/v1/memories/documents/all.md')
  await page.getByRole('searchbox',{name:'搜索当前档案'}).fill('')
  await expect(page.locator('.memory-document-count')).toContainText('130 条')
  for(let i=0;i<10;i++)await page.getByRole('button',{name:/继续阅读/}).click()
  await expect(page.locator('.memory-entry-list .memory-entry')).toHaveCount(130)
  await expect(page.getByRole('button',{name:/继续阅读/})).toHaveCount(0)
  await expect(page.locator('.memory-list-meta')).toContainText('当前显示 130 条')
})


test('enabled historical accumulation shows zero formed and opens a source',async({page})=>{
  await mockMemoryApi(page)
  const sourceId=ids[0], limits:string[]=[]
  const source={type:'capture',id:sourceId,revision:1,date:'2026-11-01',title:'隔离历史原文',available:true}
  const locator={source_type:'capture',source_id:sourceId,source_date:source.date,purpose:'memory_history'}
  await page.route('**/api/v1/record-understanding/history-memory?*',async route=>{
    const url=new URL(route.request().url());limits.push(url.searchParams.get('limit')||'')
    await route.fulfill({json:{scope_revision:1,state:'processing',discovery_complete:false,coverage:{selected_records:135,available_records:99,unavailable_records:36,discovered:1,processed:1,reused:1,with_memory:0},items:[{id:'row-1',source,disposition:'waiting',reason:null,job:null,locator}],total:1,has_more:false,next_offset:null,as_of:'2026-11-16T00:00:00Z'}})
  })
  await page.route('**/api/v1/record-understanding/capture/**',async route=>{
    await route.fulfill({json:{source,job:null,candidates:[],memory_candidates:[],association_candidates:[],chunks:[]}})
  })
  await page.route('**/api/v1/knowledge/read',async route=>{
    await route.fulfill({json:{item:{...source,version:'1',text:'这是隔离测试的历史原文。',start:0,next_start:null,total_chars:13,fields:{},source_review_state:'current'},as_of:'2026-11-16T00:00:00Z'}})
  })
  await page.goto('/tests/e2e/fixtures/memory.html?automatic=true#memory')
  const progress=page.locator('.history-coverage')
  await expect(progress).toBeHidden()
  await page.locator('.memory-folder-more > summary').click()
  await progress.locator('summary').click()
  await expect(progress).toContainText('有认识结果 0 份')
  expect(limits).toContain('20')
  await progress.getByRole('button',{name:'阅读原文与认识结果'}).click()
  await expect(page.getByRole('region',{name:'历史资料与认识结果'})).toBeVisible()
  await expect(page.getByText('这是隔离测试的历史原文。')).toBeVisible()
  await page.getByRole('button',{name:'返回原视图'}).click()
  await expect(progress).toBeVisible()
})


test('topic review keeps its route, groups dated and undated hits, and opens exact evidence',async({page})=>{
  await mockMemoryApi(page)
  const queries:Record<string,unknown>[]=[]
  const entry=(type:string,id:string,date:string|null,title:string)=>({type,id,version:'1',reference:{type,id,version:'1'},date,date_basis:date?'source_date':null,title,excerpt:'保研相关资料',available:true,evidence_class:'source_text',source_review_state:'current'})
  const dated=entry('capture',ids[0],'2026-05-12','五月原文'),undated=entry('memory',ids[1],null,'已有认识'),older=entry('journal',ids[2],'2025-03-02','往年日记')
  await page.route('**/api/v1/knowledge/query',async route=>{
    const query=route.request().postDataJSON() as Record<string,unknown>;queries.push(query)
    await route.fulfill({json:{items:query.cursor?[older]:[dated,undated],total:3,counts:{capture:1,memory:1,journal:1},next_cursor:query.cursor?null:'next',has_more:!query.cursor,omitted_budget:0,coverage:{scope:'persisted_index'},as_of:'2026-11-16T00:00:00Z'}})
  })
  await page.route('**/api/v1/knowledge/read',async route=>{const input=route.request().postDataJSON() as {type:string;id:string;version:string};await route.fulfill({json:{item:{...dated,...input,text:'隔离原文内容',fields:{},start:0,next_start:null,total_chars:6},as_of:'2026-11-16T00:00:00Z'}})})
  await page.goto('/tests/e2e/fixtures/memory.html#memory')
  await page.getByText('按主题回看',{exact:true}).filter({visible:true}).first().click()
  await page.getByRole('searchbox',{name:'按关键词搜索原记录'}).fill('保研')
  await page.getByRole('button',{name:'按主题回看'}).click()
  await expect(page).toHaveURL(/topic=/)
  const review=page.getByRole('region',{name:'主题回看'})
  await expect(review).toContainText('匹配 3 条 · 已载入 2 条')
  await expect(review).toContainText('2026-05')
  await expect(review).toContainText('已形成的认识 · 未注明日期')
  await review.getByRole('button',{name:'继续读取匹配资料'}).click()
  await expect(review).toContainText('2025-03')
  const readRequest=page.waitForRequest(request=>request.url().endsWith('/knowledge/read'))
  await review.locator('article').filter({hasText:'五月原文'}).getByRole('button',{name:'阅读资料'}).click()
  expect((await readRequest).postDataJSON()).toMatchObject(dated.reference)
  await expect(review.getByText('隔离原文内容')).toBeVisible()
  await review.getByRole('button',{name:'收起'}).click()
  await expect(review).toContainText('已载入 3 条')
  expect(queries[0]).toMatchObject({q:'保研',match:'literal',include_undated:true,include_unavailable:false})
  expect(queries[1]).toMatchObject({cursor:'next'})
  await page.reload()
  await expect(page.getByRole('heading',{name:'主题：保研'})).toBeVisible()
  await page.getByRole('region',{name:'主题回看'}).getByRole('button',{name:'返回近况'}).click()
  await expect(page.getByRole('region',{name:'主题回看'})).toHaveCount(0)
  await page.goBack()
  await expect(page.getByRole('heading',{name:'主题：保研'})).toBeVisible()
})


test('empty topic reports no matching data while preserving global search',async({page})=>{
  await mockMemoryApi(page)
  await page.route('**/api/v1/knowledge/query',route=>route.fulfill({json:{items:[],total:0,counts:{},next_cursor:null,has_more:false,omitted_budget:0,coverage:{scope:'persisted_index'},as_of:'2026-11-16T00:00:00Z'}}))
  await page.goto('/tests/e2e/fixtures/memory.html#memory?topic=%E4%BF%9D%E7%A0%94')
  await expect(page.getByRole('region',{name:'主题回看'})).toContainText('没有找到匹配资料')
  await page.getByRole('button',{name:'搜索原记录'}).click()
  await expect(page).toHaveURL(/#\/search\?q=/)
})


test('explicit topic synthesis saves canonical memory and restores without another AI request',async({page})=>{
  await mockMemoryApi(page)
  const conversation={id:ids[4],title:'主题认识',revision:1,created_at:'2026-11-16T00:00:00Z',updated_at:'2026-11-16T00:00:00Z'}
  const saved={...item(6),claim:'已经保存的主题认识',origin:'automatic'}
  const job={id:ids[5],conversation_id:conversation.id,status:'succeeded',stage:'complete',answer:{text:'模型回答',memory_id:saved.id,citations:[],limitations:[]},can_retry:false}
  let posts=0,body:Record<string,unknown>|null=null
  await page.route('**/api/v1/knowledge/conversations',async route=>{posts++;await route.fulfill({json:{conversation}})})
  await page.route('**/api/v1/knowledge/conversations/*/turns',async route=>{posts++;body=route.request().postDataJSON();await route.fulfill({json:{conversation,turn:job}})})
  await page.route('**/api/v1/knowledge/conversations/*/turns/*',async route=>route.fulfill({json:{conversation,turn:job}}))
  await page.route(`**/api/v1/memories/${saved.id}`,async route=>route.fulfill({json:{item:saved}}))
  await page.goto('/tests/e2e/fixtures/memory.html#memory')
  await page.getByText('按主题回看',{exact:true}).filter({visible:true}).first().click()
  await page.getByRole('searchbox',{name:'按关键词搜索原记录'}).fill('保研')
  await page.getByRole('button',{name:'AI 整理并保存认识'}).click()
  await expect(page.getByText('已经保存的主题认识')).toBeVisible()
  expect(body).toMatchObject({memory_topic:'保研',expected_conversation_revision:1,parent_turn_id:null})
  await expect(page.getByRole('link',{name:'查看认识与依据'})).toHaveAttribute('href',`#memory?focus=${saved.id}`)
  expect(posts).toBe(2)
  await page.reload()
  await page.getByText('按主题回看',{exact:true}).filter({visible:true}).first().click()
  await expect(page.getByText('已经保存的主题认识')).toBeVisible()
  expect(posts).toBe(2)
})


test('saved historical synthesis is readable on arrival and after refresh without searching',async({page})=>{
  await mockMemoryApi(page)
  const conclusion='先准备申请材料，再比较了不同方向，随后作出选择。'
  await page.route('**/api/v1/memories?*historical_topics=true*',route=>route.fulfill({
    status:200,contentType:'application/json; charset=utf-8',
    body:jsonBody({items:[item(1,{claim:conclusion,kind:'experience',origin:'automatic',basis:'inferred',
      automation:{temporal_scope:'historical_topic',topic:'隔离经历',life_evidence:[{id:'finance-sample',label:'阶段购买线索',
        domain:'finance',from:'2026-08-13',to:'2026-09-11',href:'#analytics?from=2026-08-13&to=2026-09-11',
        summary:{'代表性购买线索':[{date:'2026-08-15',name:'报名材料打印',amount:15.5,status:'manual'}]}}]},
      observation_range:{from:'2026-08-13',to:'2026-09-11'}})],total:1})
  }))
  await page.goto('/#memory')
  const history=page.getByRole('region',{name:'历史综合认识'})
  await expect(history.getByText(conclusion)).toBeVisible()
  await expect(history.getByText('隔离经历')).toBeVisible()
  await expect(history.getByText(/报名材料打印/)).toBeHidden()
  await history.getByText('生活资料（1）').click()
  await expect(history.getByText(/报名材料打印/)).toBeVisible()
  await expect(history.getByRole('link',{name:'阶段购买线索'})).toHaveAttribute('href','#analytics?from=2026-08-13&to=2026-09-11')
  await expect(page.getByRole('searchbox',{name:'按关键词搜索原记录'})).toBeHidden()
  await page.reload()
  await expect(history.getByText(conclusion)).toBeVisible()
})


test('the profile displays synthesized reading and source links before archived notes',async({page})=>{
  await mockMemoryApi(page)
  await page.route('**/api/v1/memories/profile',route=>route.fulfill({
    status:200,contentType:'application/json; charset=utf-8',
    body:jsonBody({item:{revision:1,generated_at:'2026-11-19T04:00:00Z',as_of:'2026-10-22',
      overview:'方向逐步从探索转向实践。',memory_ids:[ids[0]],life_evidence_ids:['health-sample'],
      life_evidence:[{id:'health-sample',label:'健康设备记录',domain:'health',from:'2026-10-12',to:'2026-10-22',href:'#health?date=2026-10-22'}],
      domains:[{title:'学习与成长',body:'几次记录显示方向逐渐明确。',memory_ids:[ids[0]],life_evidence_ids:['health-sample']},
        {title:'健康设备记录',body:'旧版只列了睡眠分钟。',memory_ids:[],life_evidence_ids:['health-sample']}]}})
  }))
  await page.goto('/#memory')
  const profile=page.getByRole('region',{name:'现在的我'})
  await expect(profile.getByText('方向逐步从探索转向实践。')).toBeVisible()
  await expect(profile.getByRole('heading',{name:'学习与成长'})).toBeVisible()
  await expect(profile.getByText('旧版只列了睡眠分钟。')).toBeHidden()
  await profile.getByText('数据明细',{exact:true}).click()
  await expect(profile.getByText('旧版只列了睡眠分钟。')).toBeVisible()
  await profile.getByText('综合依据（2）').click()
  await expect(profile.locator(':scope > .profile-evidence').getByRole('link',{name:/健康设备记录/})).toHaveAttribute('href','#health?date=2026-10-22')
  await expect(profile.locator(':scope > .profile-evidence').getByRole('link',{name:'认识 1'})).toHaveAttribute('href','#memory?focus='+ids[0])
  await profile.locator(':scope > .profile-evidence').getByRole('link',{name:'认识 1'}).click()
  await expect(page.locator(target(1))).toBeVisible()
  await page.goBack()
  await expect(profile.getByText('方向逐步从探索转向实践。')).toBeVisible()
})
