import {expect,test,type Page} from '@playwright/test'

const conversationId='123e4567-e89b-42d3-a456-426614174000'
const turnId='123e4567-e89b-42d3-a456-426614174001'
const evidenceId='123e4567-e89b-42d3-a456-426614174002'
const reference={type:'capture',id:evidenceId,version:'1'}
const conversation={id:conversationId,title:'最近的生活',revision:1,created_at:'2026-11-05T09:00:00Z',updated_at:'2026-11-05T09:00:00Z'}
const source={evidence_id:'e1',reference,title:'仅用于测试的原始随手记',date:'2026-11-05',date_basis:'source_date',evidence_class:'source_text',scope:'full',text:'这是一段可回看的模拟原文。'}
const answerText=Array.from({length:45},(_,index)=>`第 ${index+1} 段：模拟的已保存生活摘要，不包含真实个人资料。`).join('\n\n')
const turn={
  id:turnId,conversation_id:conversationId,request_key:'test-only',parent_turn_id:null,question:'过去的一段生活如何？',
  revision:1,status:'succeeded',stored_status:'succeeded',stage:'complete',lease_state:'none',
  attempts:{plan:1,answer:1,scope:'isolated'},grant:{limit:2,remaining:1,used:1},
  provider:'isolated',model:'not-called',plan:{queries:[],relation_hops:0,reason:''},
  evidence:{items:[source],coverage:{},context_hash:'fixture'},
  answer:{text:answerText,citations:[{evidence_id:'e1',quote:'这是一段可回看的模拟原文。'}],limitations:[]},
  error_code:null,message:null,recovery:null,can_retry:false,created_at:'2026-11-05T09:00:00Z',updated_at:'2026-11-05T09:00:00Z',
  evidence_current:[{reference,available:true,current_version:'1',version_current:true,reason:null}],
}

async function setupSavedConversation(page:Page){
  await page.addInitScript(({conversationId,turnId})=>{
    localStorage.setItem('djlife:personal-history-question',JSON.stringify({
      conversationId,turnId,question:'尚未提交的测试草稿',requestQuestion:null,parentId:null,
      requestPageContext:null,pending:null,needsCheck:false,
    }))
  },{conversationId,turnId})
  await page.route('**/api/v1/**',async route=>{
    const url=new URL(route.request().url()),path=url.pathname
    let body:unknown={}
    if(path==='/api/v1/knowledge/conversations'){
      body={items:[conversation],total:1,has_more:false,next_offset:null}
    }else if(path===`/api/v1/knowledge/conversations/${conversationId}`){
      body={conversation,items:[turn],total:1,has_more:false,next_offset:null}
    }else if(path===`/api/v1/knowledge/conversations/${conversationId}/turns/${turnId}`){
      body={conversation,turn}
    }else if(path==='/api/v1/knowledge/read'){
      body={as_of:'2026-11-05T09:00:00Z',item:{
        ...reference,reference,title:source.title,date:source.date,date_basis:source.date_basis,
        available:true,current_available:true,evidence_class:'source_text',source_review_state:'current',
        content_doc:null,fields:{},projection:'text',text:source.text,start:0,next_start:null,total_chars:source.text.length,
        related_references:[],assets:[],
      }}
    }else if(path==='/api/v1/knowledge/relations'){
      body={anchor:{reference,current_reference:reference,title:source.title,available:true,current_available:true},state:'current',items:[],total:0,counts:{},next_cursor:null,has_more:false,coverage:{complete:true}}
    }
    await route.fulfill({status:200,contentType:'application/json',body:JSON.stringify(body)})
  })
}

test('mobile: long answer opens a fixed-source reader, closes to original citation, then returns to draft',async({page})=>{
  await page.setViewportSize({width:390,height:844})
  await setupSavedConversation(page)
  let writes=0
  page.on('request',request=>{if(request.method()==='POST'&&request.url().includes('/api/v1/knowledge/conversations'))writes++})
  await page.goto('/tests/e2e/fixtures/assistant.html')
  const trigger=page.getByRole('button',{name:'阅读保存时的原文'})
  await expect(trigger).toBeVisible()
  await trigger.click()
  await expect(page.getByLabel('当前选择的原文依据')).toBeFocused()
  await expect(page.getByRole('heading',{name:source.title})).toBeVisible()
  await page.getByRole('button',{name:'收起',exact:true}).click()
  await expect(trigger).toBeFocused()
  await page.getByRole('button',{name:'写问题'}).click()
  await expect(page.locator('#personal-question')).toBeFocused()
  await expect(page.locator('#personal-question')).toHaveValue('尚未提交的测试草稿')
  expect(writes).toBe(0)
  const fits=await page.locator('.assistant-body').evaluate(element=>element.scrollWidth<=element.clientWidth+1)
  expect(fits).toBe(true)
})

test('mobile drawer supports the compose shortcut without opening an old conversation',async({page})=>{
  await page.setViewportSize({width:430,height:932})
  await page.route('**/api/v1/**',route=>route.fulfill({
    status:200,contentType:'application/json',
    body:JSON.stringify({items:[],total:0,has_more:false,next_offset:null}),
  }))
  await page.goto('/tests/e2e/fixtures/assistant.html')
  await page.getByRole('button',{name:'写问题'}).click()
  await expect(page.locator('#personal-question')).toBeFocused()
  await expect(page.getByRole('button',{name:'关闭个人 AI 助手'})).toBeVisible()
})

test('narrow mobile drawer keeps the compose and close controls together',async({page})=>{
  await page.setViewportSize({width:320,height:568})
  await page.route('**/api/v1/**',route=>route.fulfill({
    status:200,contentType:'application/json',
    body:JSON.stringify({items:[],total:0,has_more:false,next_offset:null}),
  }))
  await page.goto('/tests/e2e/fixtures/assistant.html')
  const compose=page.getByRole('button',{name:'写问题'})
  const close=page.getByRole('button',{name:'关闭个人 AI 助手'})
  await expect(compose).toBeVisible()
  await expect(close).toBeVisible()
  const composeBox=await compose.boundingBox()
  const closeBox=await close.boundingBox()
  expect(composeBox).not.toBeNull()
  expect(closeBox).not.toBeNull()
  expect(Math.abs(composeBox!.y-closeBox!.y)).toBeLessThan(5)
  expect(Math.max(composeBox!.x+composeBox!.width,closeBox!.x+closeBox!.width)).toBeLessThanOrEqual(320)
  await compose.click()
  await expect(page.locator('#personal-question')).toBeFocused()
})

test('desktop AI opens full-screen chat and restores the floating conversation',async({page})=>{
  await page.setViewportSize({width:1440,height:900})
  await page.route('**/api/v1/**',route=>route.fulfill({
    status:200,contentType:'application/json',
    body:JSON.stringify({items:[],total:0,has_more:false,next_offset:null}),
  }))
  await page.goto('/tests/e2e/fixtures/assistant.html')
  const assistant=page.getByRole('region',{name:'个人 AI 助手'})
  const before=await assistant.boundingBox()
  await page.getByRole('button',{name:'展开为全屏对话'}).click()
  await expect(assistant).toHaveClass(/assistant-fullscreen/)
  await expect.poll(async()=>assistant.evaluate(element=>element.getBoundingClientRect().width)).toBeGreaterThan(before!.width+180)
  await page.reload()
  await expect(assistant).toHaveClass(/assistant-fullscreen/)
  await page.getByRole('button',{name:'退出全屏对话'}).click()
  await expect(assistant).not.toHaveClass(/assistant-fullscreen/)
  await page.getByRole('button',{name:'写问题'}).click()
  await expect(page.locator('#personal-question')).toBeFocused()
})
