import {expect,test,type Page} from '@playwright/test'
import {readFile} from 'node:fs/promises'

const day='2026-04-23'
const yesterday='2026-04-22'
const zero={
  source_diaries:0,manual_journals:0,captures:0,daily_events:0,
  planned_tasks:0,completed_tasks:0,collections:0,finance_groups:0,
  finance_manual_records:0,app_activity:0,
}

async function mockLife(page:Page){
  await page.route('**/api/v1/**',route=>{
    const url=new URL(route.request().url()),path=url.pathname
    let data:unknown={items:[]}
    if(path==='/api/v1/state')data={captures:[],projects:[],tasks:[],journals:[],capture_count:0,cursor:0,blocked_jobs:0}
    else if(path==='/api/v1/health')data={mode:'private_cloud'}
    else if(path==='/api/v1/health/day')data={sleep:{source_count:0,sessions:[],total_asleep_minutes:null},heart_rate:{sample_count:0,avg_bpm:null},activity:null,coverage:{state:'none'}}
    else if(path==='/api/v1/finance/manual-records')data={items:[],summary:{expense:0,income:0,transfer:0,refund:0,net_expense:0,count:0}}
    else if(path==='/api/v1/context/range'){
      const from=url.searchParams.get('from')||day,to=url.searchParams.get('to')||from
      data={mode:'evidence_coverage_only',from,to,totals:{...zero,evidence_days:1},
        days:[...new Set([from,to])].sort().map(date=>({...zero,date}))}
    }else if(path==='/api/v1/context/day'){
      data={date:url.searchParams.get('date')||day,evidence:[],finance:null}
    }else if(path.startsWith('/api/v1/day-writing/'))data={date:path.slice(-10),entries:[],body:''}
    else if(path==='/api/v1/day-explorer'){
      data={
        rail:{days:[]},
        selection:{items:[{date:day,id:'123e4567-e89b-42d3-a456-426614174006',source_type:'daily_event',title:'测试日的经历',text:'一段已保存的经历'}],total:1,has_more:false},
        stats:{
          records:{total:1},computer:{total_seconds:0,covered_days:0},
          sleep:{total_asleep_minutes:0,covered_days:0},steps:{total:0,covered_days:0},
          spending:{manual_expense_amount:0,manual_count:0,candidate_expense_amount:0,candidate_count:0,batch_id:null},
        },
      }
    }else if(path==='/api/v1/steam/local/day')data={date:url.searchParams.get('date'),available:false,items:[]}
    else if(path==='/api/v1/steam/local/days')data={items:[]}
    else if(path==='/api/v1/manictime/day')data={date:url.searchParams.get('date'),available:false,applications:[],hours:[],total_seconds:0}
    else if(path==='/api/v1/manual-activities')data={date:url.searchParams.get('date'),activities:[],manual_known_seconds:0,manictime_foreground_seconds:0,combined_known_seconds:0,unresolved_manual_seconds:0,manictime_applications:[]}
    else if(path==='/api/v1/finance/batches')data={items:[]}
    else if(path==='/api/v1/analysis/provider')data={provider:'codex_chatgpt',connected:false,reason:'not configured'}
    else if(path==='/api/v1/record-understanding/settings')data={auto_enabled:false,model:'',limits:{max_input_chars:6000,max_candidates:12,max_context_chars:0}}
    return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify(data)})
  })
}

test('polish is explicit, retains original and old result through failure and refresh',async({page})=>{
  test.setTimeout(60000)
  await mockLife(page)
  let posts=0,reads=0,status='idle',stale=false
  const original='原文不会被覆盖',old='此前整理结果',fresh='新整理结果'
  const job=(state:string,body:string|null)=>({id:'job',status:state,body,error_code:state==='failed'?'temporary_error':null})
  await page.route('**/api/v1/day-writing/'+day+'?include_sources=true',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({date:day,entries:[{source_type:'capture',id:'123e4567-e89b-42d3-a456-426614174008',revision:1,body:original,content_doc:null,occurred_on:day,time_basis:'backfilled'}],body:original})}))
  await page.route('**/api/v1/context/day?**',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({date:day,evidence:[{source_type:'capture',id:'123e4567-e89b-42d3-a456-426614174008',revision:1,label:'记录',text:original}],finance:null})}))
  await page.route('**/api/v1/day-writing/'+day+'/polish',route=>{
    if(route.request().method()==='POST'){posts++;expect(route.request().postDataJSON().force).toBe(posts>1);status=posts===1?'queued':'failed';return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:job(status,null),result:posts===1?null:job('succeeded',old),stale})})}
    reads++;if(status==='queued'&&reads>1)status='running';else if(status==='running')status='succeeded'
    return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:status==='idle'?null:job(status,status==='succeeded'?fresh:null),result:status==='succeeded'?job('succeeded',fresh):status==='failed'?job('succeeded',old):null,stale})})
  })
  await page.goto('/#/day/'+day+'?view=detail',{waitUntil:'domcontentloaded'})
  const writing=page.getByRole('region',{name:'当天日记'})
  await expect(writing.getByText(original)).toBeVisible();expect(posts).toBe(0)
  await writing.getByRole('button',{name:'整理成文',exact:true}).click()
  await expect(writing.getByText('整理任务等待中… 原文仍可阅读。')).toBeVisible()
  await expect(writing.getByText('正在整理成文… 原文仍可阅读。')).toBeVisible({timeout:10000});expect(posts).toBe(1)
  await expect(writing.getByRole('button',{name:'重新整理',exact:true})).toBeVisible({timeout:10000})
  await writing.getByRole('button',{name:'整理稿',exact:true}).click()
  await expect(writing.getByText(fresh)).toBeVisible()
  if(test.info().project.name==='local-chrome')for(const width of [2560,390]){await page.setViewportSize({width,height:width===390?844:1440});await writing.scrollIntoViewIfNeeded();await page.screenshot({path:`../../.runtime/cloud/day-polish-${width}.png`})}
  await writing.getByRole('button',{name:'原文',exact:true}).click();await expect(writing.getByText(original)).toBeVisible()
  stale=true;await writing.getByRole('button',{name:'重新整理'}).click()
  await expect(writing.getByText('原文已更新')).toBeVisible();await expect(writing.getByText(/整理未完成/)).toBeVisible()
  await writing.getByRole('button',{name:'整理稿',exact:true}).click();await expect(writing.getByText(old)).toBeVisible()
  await page.reload();await expect(writing.getByText(original)).toBeVisible();expect(posts).toBe(2)
})

test('late polish response cannot appear on another date',async({page})=>{
  await mockLife(page)
  let release!:()=>void
  const delayed=new Promise<void>(resolve=>{release=resolve})
  await page.route('**/api/v1/day-writing/*/polish',async route=>{
    const date=new URL(route.request().url()).pathname.split('/').at(-2)
    if(date===day){await delayed;return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:null,result:{id:'old',status:'succeeded',body:'旧日整理稿'},stale:false})}).catch(()=>{})}
    return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:null,result:null,stale:false})})
  })
  await page.goto('/#/day/'+day+'?view=detail',{waitUntil:'domcontentloaded'})
  await page.getByRole('button',{name:'上一段时间'}).click()
  await expect(page).toHaveURL(new RegExp(yesterday))
  release()
  await expect(page.getByRole('region',{name:'当天日记'}).getByRole('button',{name:'整理稿'})).toHaveCount(0)
})

test('AI queue opens the requested day journal',async({page})=>{
  await mockLife(page)
  await page.route('**/api/v1/ai/settings',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:{revision:1,model:'test',effort:null,paused:false},runtime:{connection:{state:'unknown'},catalog:{state:'unknown',models:[]},limits:{state:'unknown',buckets:[]}}})}))
  await page.route('**/api/v1/ai/queue?**',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({items:[{id:'job',kind:'day_writing_polish',title:'日记整理测试',status:'queued',stored_status:'queued',reason:'quota_wait',locator:{date:day,job_id:'job'},actual_runtime:null,configured_runtime:{model:'test',effort:null}}],counts:{queued:1,running:0,waiting:1},total:1,has_more:false,next_offset:null,paused:false})}))
  await page.goto('/#dashboard')
  await page.getByRole('button',{name:'打开个人 AI 助手'}).click()
  await page.getByRole('region',{name:'个人 AI 助手'}).getByRole('button',{name:'设置',exact:true}).click()
  await page.getByRole('tab',{name:/任务/}).click()
  const task=page.locator('.ai-task').filter({hasText:'日记整理测试'})
  await expect(task.getByText('日记整理',{exact:true})).toBeVisible()
  await expect(task.getByText(/额度/)).toBeVisible()
  await task.getByRole('button',{name:'打开当天日记'}).click()
  await expect(page).toHaveURL(new RegExp('#/day/'+day+'\\?view=detail&detailtab=journal'))
  await expect(page.getByRole('region',{name:'当天日记'})).toBeVisible()
})

test('AI settings configure compatible API without persisting the key in browser storage',async({page})=>{
  test.setTimeout(90000);await mockLife(page)
  const runtime={connection:{state:'unknown'},catalog:{state:'available',models:[{slug:'codex-model',display_name:'Codex',supported_efforts:[]}]},limits:{state:'unknown',buckets:[]}}
  let item={revision:1,provider:'codex_chatgpt',model:'codex-model',effort:null,paused:false},base_url='',keySaved=false,modelReads=0,saves=0
  const secret='isolation-test-secret-not-real'
  await page.route('**/api/v1/ai/settings',route=>{if(route.request().method()==='PUT'){const body=route.request().postDataJSON();expect(route.request().headers()['if-match']).toBe(`"${item.revision}"`);expect(JSON.stringify(body)).not.toContain(secret);item={...item,...body,revision:item.revision+1};saves++}return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item,runtime})})})
  await page.route('**/api/v1/ai/api-config',route=>{if(route.request().method()==='PUT'){const body=route.request().postDataJSON();expect(body.api_key).toBe(secret);base_url=body.base_url;keySaved=true;item={...item,revision:item.revision+1}}return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({base_url,api_key_configured:keySaved})})})
  await page.route('**/api/v1/ai/models',route=>{modelReads++;expect(route.request().postDataJSON()).toEqual({base_url:'https://example.test/v1',api_key:secret});return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({models:[{id:'sample-model'}],note:'directory only'})})})
  await page.route('**/api/v1/ai/queue?**',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({items:[],counts:{queued:0,running:0,waiting:0},total:0,has_more:false})}))
  await page.goto('/#dashboard',{waitUntil:'domcontentloaded'});await page.getByRole('button',{name:'打开个人 AI 助手'}).click();await page.getByRole('region',{name:'个人 AI 助手'}).getByRole('button',{name:'设置',exact:true}).click()
  const panel=page.getByRole('region',{name:'AI设置'});await panel.getByRole('radio',{name:/OpenAI 兼容接口/}).click();await panel.getByLabel('接口地址 Base URL').fill('https://example.test/v1');await panel.getByLabel('API 密钥').fill(secret)
  expect(modelReads).toBe(0);expect(saves).toBe(0);expect(await panel.getByLabel('API 密钥').getAttribute('type')).toBe('password')
  expect(await page.evaluate(()=>JSON.stringify({local:{...localStorage},session:{...sessionStorage}}))).not.toContain(secret)
  await panel.getByRole('button',{name:'获取列表'}).click();await expect(panel.getByText(/实际调用权限将在使用时验证/)).toBeVisible();expect(saves).toBe(0)
  await panel.getByLabel('模型名称').fill('sample-model')
  if(test.info().project.name==='local-chrome')for(const width of [2560,390]){await page.setViewportSize({width,height:width===390?844:1440});await page.screenshot({path:`../../.runtime/cloud/ai-provider-${width}.png`})}
  await panel.getByRole('button',{name:'保存设置'}).click();await expect.poll(()=>saves).toBe(1);await expect(panel.getByLabel('API 密钥')).toHaveValue('');await expect(panel.getByLabel('API 密钥')).toHaveAttribute('placeholder','已保存，留空保持不变')
  const storage=await page.evaluate(()=>JSON.stringify({local:{...localStorage},session:{...sessionStorage}}));expect(storage).not.toContain(secret)
  await panel.getByRole('radio',{name:/Codex ChatGPT/}).click();await panel.getByRole('combobox').selectOption('codex-model');await panel.getByRole('button',{name:'保存设置'}).click();await expect.poll(()=>saves).toBe(2);expect(item.provider).toBe('codex_chatgpt')
})

test('day analysis keeps compatible API provenance through save',async({page})=>{
  test.setTimeout(90000);await mockLife(page)
  const meta={schema_version:1,from:day,to:day,question:'',include_history:true,base_context_hash:'base',memory_context_hash:null,model_context_hash:'model',model_runtime:{provider:'openai_compatible',model:'example-model'},history:{requested:true,performed:false,state:'no_matches',method:'none',fallback_reason:null,coverage:{},sampling:{},budget:{},items:[]}}
  let saved:any=null,generated=0
  await page.route('**/api/v1/day-analyses/provider',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({provider:'openai_compatible',model:'example-model',connected:true,reason:'API 通道已配置，可发起调用；连接及模型权限尚未验证。'})}))
  await page.route('**/api/v1/day-analyses/'+day+'/memory-context',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({selected_count:0,excluded_needs_review:0,omitted_budget_or_limit:0,context_text:'',context_hash:null,items:[]})}))
  await page.route('**/api/v1/day-analyses/'+day+'/draft',route=>{generated++;return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({body:'隔离 API 分析',context_text:'隔离上下文',source_label:'API · 兼容通道',provider:'openai_compatible',model:'example-model',generation_context:meta})})})
  await page.route('**/api/v1/day-analyses/'+day,route=>{if(route.request().method()==='PUT'){const body=route.request().postDataJSON();expect(body.source_label).toBe('API · 兼容通道');saved={...body,revision:1}}return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:saved})})})
  await page.goto('/#/day/'+day+'?view=detail&detailtab=analysis',{waitUntil:'domcontentloaded'});await expect(page.getByText(/连接及模型权限尚未验证/)).toBeVisible({timeout:30000});await page.getByRole('button',{name:'分析这一天'}).click();await expect(page.getByLabel('分析结果，可编辑')).toHaveValue('隔离 API 分析');await expect(page.getByText('本次模型：API · 兼容通道 · example-model')).toBeVisible();await page.getByRole('button',{name:'保存分析'}).click();await expect.poll(()=>saved?.source_label).toBe('API · 兼容通道');expect(generated).toBe(1)
})

test('range analysis keeps compatible API provenance after reload',async({page})=>{
  test.setTimeout(90000);await mockLife(page)
  const meta={schema_version:1,from:day,to:day,question:'',include_history:true,base_context_hash:'base',memory_context_hash:null,model_context_hash:'model',model_runtime:{provider:'openai_compatible',model:'example-model'},history:{requested:true,performed:false,state:'no_matches',method:'none',fallback_reason:null,coverage:{},sampling:{},budget:{},items:[]}}
  let saved:any=null
  await page.route('**/api/v1/insights?**',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({monthly:[],categories:[],projects:[],totals:{diary_days:0,future_sources:0,undated_sources:0,empty_sources:0,undated_items:0}})}))
  await page.route('**/api/v1/range-analyses/context?**',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({context_text:'隔离上下文',context_hash:'h',days:[{date:day,evidence:[]}],omissions:[]})}))
  await page.route('**/api/v1/range-analyses/draft?**',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({body:'隔离范围分析',context_text:'隔离上下文',context_hash:'h',source_label:'API · 兼容通道',provider:'openai_compatible',model:'example-model',generation_context:meta})}))
  await page.route('**/api/v1/range-analyses?**',route=>{if(route.request().method()==='PUT'){const body=route.request().postDataJSON();expect(body.source_label).toBe('API · 兼容通道');saved={...body,id:'range',revision:1,context_hash:'h'}}return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:saved,possibly_stale:false})})})
  await page.goto('/#analytics?from='+day+'&to='+day,{waitUntil:'domcontentloaded'});await page.getByRole('button',{name:'详细报表与 AI'}).click();await page.getByRole('button',{name:'载入证据与已保存分析'}).click();await page.getByRole('button',{name:'生成 AI 草稿'}).click();await expect(page.getByText('本次模型：API · 兼容通道 · example-model')).toBeVisible();await page.getByRole('button',{name:'保存这份分析'}).click();await expect.poll(()=>saved?.source_label).toBe('API · 兼容通道');await page.getByRole('button',{name:'载入证据与已保存分析'}).click();await expect(page.getByLabel('来源标记')).toHaveValue('API · 兼容通道');await expect(page.getByLabel('生成草稿（请核对后修改）')).toHaveValue('隔离范围分析')
})

test('journal date correction preserves draft on conflict and supports delete undo',async({page})=>{
  test.setTimeout(90000);await mockLife(page)
  const id='123e4567-e89b-42d3-a456-426614174009',target='2026-04-22';let record={id,revision:1,journal_date:day,body:'旧日记正文',content_doc:null as any,deleted_at:null as string|null},conflict=true,patches=0
  await page.route('**/api/v1/day-writing/*',route=>{const date=new URL(route.request().url()).pathname.split('/').at(-1);const entries=date===record.journal_date&&!record.deleted_at?[{source_type:'journal',id,revision:record.revision,body:record.body,content_doc:record.content_doc,occurred_on:date,time_basis:'undated'}]:[];return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({date,entries,body:record.body})})})
  await page.route('**/api/v1/journals/by-id/'+id+'**',route=>{const path=new URL(route.request().url()).pathname;if(path.endsWith('/delete'))record={...record,revision:record.revision+1,deleted_at:'deleted'};else if(path.endsWith('/restore')){expect(route.request().headers()['if-match']).toBe(`"${record.revision}"`);record={...record,revision:record.revision+1,deleted_at:null}}else if(route.request().method()==='PATCH'){patches++;const body=route.request().postDataJSON();expect(body.journal_date).toBe(target);expect(body.body).toContain('修改后的正文');if(conflict)return route.fulfill({status:409,contentType:'application/json; charset=utf-8',body:JSON.stringify({code:'JOURNAL_DATE_OCCUPIED',message:'目标日期已有日记'})});record={...record,revision:record.revision+1,journal_date:target,body:body.body,content_doc:body.content_doc}}return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:record})})})
  await page.route('**/api/v1/journals/2026-04-*',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:record.deleted_at?null:record})}))
  await page.goto('/#/day/'+day+'?view=detail&detailtab=journal&from=2026-04-01&to=2026-04-30&mode=month',{waitUntil:'domcontentloaded'});const writing=page.getByRole('region',{name:'当天日记'});await writing.getByRole('button',{name:'编辑'}).click();await expect(page.locator('.tiptap')).toContainText('旧日记正文',{timeout:30000});await page.locator('.tiptap').fill('修改后的正文');await page.getByRole('button',{name:/这条记录属于/}).click();await page.getByRole('button',{name:target,exact:true}).click();if(test.info().project.name==='local-chrome')for(const width of [2560,390]){await page.setViewportSize({width,height:width===390?844:1440});await page.screenshot({path:`../../.runtime/cloud/editor-correction-${width}.png`})}await page.getByRole('button',{name:'保存到数据库'}).click();await expect(page.getByText('目标日期已有日记')).toBeVisible();await expect(page.locator('.tiptap')).toContainText('修改后的正文');expect(record.journal_date).toBe(day);expect(record.body).toBe('旧日记正文');await page.reload({waitUntil:'domcontentloaded'});await expect(page.locator('.tiptap')).toContainText('修改后的正文',{timeout:30000});await expect(page.getByRole('button',{name:/属于 2026-04-22/})).toBeVisible()
  conflict=false;await page.getByRole('button',{name:'保存到数据库'}).click();await expect(page.getByText('已保存到这一天。')).toBeVisible();await page.getByRole('button',{name:'← 返回'}).click();await expect(page).toHaveURL(new RegExp('/day/'+target));await expect(page).toHaveURL(/from=2026-04-01.*to=2026-04-30.*mode=month/);await expect(page.getByText('修改后的正文')).toBeVisible();const journal=page.getByRole('region',{name:'当天日记'});await journal.getByRole('button',{name:'删除'}).click();await expect(page.getByRole('button',{name:'撤销删除'})).toBeVisible();await page.getByRole('button',{name:'撤销删除'}).click();await expect(journal.getByText('修改后的正文')).toBeVisible();expect(patches).toBe(2)
  if(test.info().project.name==='local-chrome')for(const width of [2560,390]){await page.setViewportSize({width,height:width===390?844:1440});await journal.scrollIntoViewIfNeeded();await page.screenshot({path:`../../.runtime/cloud/journal-correction-${width}.png`})}
})

test('editing a saved capture can change its date without losing text',async({page})=>{
  test.setTimeout(90000);await mockLife(page);const id='123e4567-e89b-42d3-a456-426614174008',target='2026-05-02';let record={id,revision:1,occurred_on:day,content:'旧随手记',content_doc:null as any}
  await page.route('**/api/v1/day-writing/*',route=>{const date=new URL(route.request().url()).pathname.split('/').at(-1);const entries=date===record.occurred_on?[{source_type:'capture',id,revision:record.revision,body:record.content,content_doc:record.content_doc,occurred_on:date,time_basis:'backfilled'}]:[];return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({date,entries,body:record.content})})})
  await page.route('**/api/v1/captures/'+id,route=>{if(route.request().method()==='PATCH'){const body=route.request().postDataJSON();expect(body.occurred_on).toBe(target);expect(body.date_basis).toBe('user_supplied');expect(body.content).toContain('保存的随手记');record={...record,revision:2,occurred_on:target,content:body.content,content_doc:body.content_doc}}return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:record})})})
  await page.addInitScript(()=>sessionStorage.setItem('djlife-day-explorer-view',JSON.stringify({from:'2026-04-01',to:'2026-04-30',focus:'2026-04-23',mode:'month'})));await page.goto('/#/day/'+day+'?view=detail&detailtab=journal&from=2026-04-01&to=2026-04-30&mode=month&offset=50',{waitUntil:'domcontentloaded'});await page.getByRole('region',{name:'当天日记'}).getByRole('button',{name:'编辑'}).click();await expect(page.locator('.tiptap')).toContainText('旧随手记',{timeout:30000});await page.locator('.tiptap').fill('保存的随手记');await page.getByRole('button',{name:/这条记录属于/}).click();await page.getByRole('button',{name:'下个月'}).click();await page.getByRole('button',{name:target,exact:true}).click();await page.getByRole('button',{name:'保存到数据库'}).click();await expect(page.getByText('已保存到这一天。')).toBeVisible();await page.getByRole('button',{name:'← 返回'}).click();await expect(page).toHaveURL(new RegExp('/day/'+target));await expect(page).toHaveURL(/from=2026-05-02.*to=2026-05-02.*mode=day/);expect(page.url()).not.toContain('offset=');await expect(page.getByRole('region',{name:'当天日记'}).getByText('保存的随手记')).toBeVisible();const saved=await page.evaluate(()=>JSON.parse(sessionStorage.getItem('djlife-day-explorer-view')||'null'));expect(saved).toMatchObject({from:target,to:target,focus:target,mode:'day'})
})

test('deleted journal can be restored from shared recycle bin',async({page})=>{
  test.setTimeout(90000);await mockLife(page);const id='123e4567-e89b-42d3-a456-426614174009';let deleted=true,attempt=0
  await page.route('**/api/v1/journals/trash',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({items:deleted?[{id,revision:4,journal_date:day,body:'回收站日记',deleted_at:'deleted'}]:[]})}))
  await page.route('**/api/v1/journals/by-id/'+id+'/restore',route=>{expect(route.request().headers()['if-match']).toBe('"4"');attempt++;if(attempt===1)return route.fulfill({status:409,contentType:'application/json; charset=utf-8',body:JSON.stringify({code:'JOURNAL_DATE_OCCUPIED',message:'原日期已有日记'})});expect(route.request().postDataJSON().journal_date).toBe('2026-04-22');deleted=false;return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:{id,revision:5}})})})
  await page.goto('/#captures',{waitUntil:'domcontentloaded'});await page.getByRole('button',{name:'回收站',exact:true}).click();await expect(page.getByText('回收站日记')).toBeVisible();await page.getByRole('button',{name:'恢复日记'}).click();await expect(page.getByText('原日期已有日记，请选择空日期恢复。')).toBeVisible();await page.getByRole('button',{name:'2026-04-22',exact:true}).click();await page.getByRole('button',{name:'恢复到 2026-04-22'}).click();await expect(page.getByText('回收站日记')).toHaveCount(0);expect(deleted).toBe(false)
})

test('capture deletion in journal can be undone immediately',async({page})=>{
  test.setTimeout(90000);await mockLife(page);const id='123e4567-e89b-42d3-a456-426614174008';let deleted=false,revision=2
  await page.route('**/api/v1/day-writing/'+day+'?include_sources=true',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({date:day,entries:deleted?[]:[{source_type:'capture',id,revision,body:'要恢复的记录',content_doc:null,occurred_on:day,time_basis:'backfilled'}],body:''})}))
  await page.route('**/api/v1/captures/'+id+'/**',route=>{const restore=new URL(route.request().url()).pathname.endsWith('/restore');expect(route.request().headers()['if-match']).toBe(`"${revision}"`);revision++;deleted=!restore;return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:{id,revision}})})})
  await page.goto('/#/day/'+day+'?view=detail&detailtab=journal',{waitUntil:'domcontentloaded'});const journal=page.getByRole('region',{name:'当天日记'});await journal.getByRole('button',{name:'删除'}).click();await page.getByRole('button',{name:'撤销删除'}).click();await expect(journal.getByText('要恢复的记录')).toBeVisible();expect(revision).toBe(4)
})

test('new backfilled capture saves to the chosen past day',async({page})=>{
  test.setTimeout(90000);await mockLife(page);let written:any=null
  await page.route('**/api/v1/captures',route=>{written=route.request().postDataJSON();return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:{id:'123e4567-e89b-42d3-a456-426614174008',revision:1,content:written.content,content_doc:written.content_doc}})})})
  await page.goto('/#/write?kind=capture&date=2026-04-23',{waitUntil:'domcontentloaded'});await expect(page.getByRole('button',{name:/这条记录属于/})).toBeEnabled();await page.locator('.tiptap').fill('补记一件事');await page.getByRole('button',{name:/这条记录属于/}).click();await page.getByRole('button',{name:'2026-04-22',exact:true}).click();await page.getByRole('button',{name:'保存到数据库'}).click();await expect.poll(()=>written?.occurred_on).toBe('2026-04-22');expect(written.content).toContain('补记一件事')
})

test('old journal link opens the same identity at its current date',async({page})=>{
  test.setTimeout(90000);await mockLife(page);const id='123e4567-e89b-42d3-a456-426614174009',current='2026-05-02';let patches=0,dateReads=0
  await page.route('**/api/v1/journals/2026-04-23',route=>{dateReads++;return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:{id:'other',revision:1,body:'旧日期另一份日记'}})})})
  await page.route('**/api/v1/journals/by-id/'+id,route=>{if(route.request().method()==='PATCH'){patches++;expect(route.request().postDataJSON().journal_date).toBe(current)}return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:{id,revision:patches?3:2,journal_date:current,body:patches?'已修改同一日记':'移动后的原日记'}})})})
  await page.goto('/#/write?kind=journal&date='+day+'&id='+id,{waitUntil:'domcontentloaded'});await expect(page.locator('.tiptap')).toContainText('移动后的原日记',{timeout:30000});await expect(page.getByRole('button',{name:/属于 2026-05-02/})).toBeVisible();await expect(page.getByText('旧日期另一份日记')).toHaveCount(0);await page.locator('.tiptap').fill('已修改同一日记');await page.getByRole('button',{name:'保存到数据库'}).click();await expect.poll(()=>patches).toBe(1);expect(dateReads).toBe(0);await expect(page).toHaveURL(new RegExp('id='+id))
})

test('existing journal offers old date-key draft without overwriting the saved record',async({page})=>{
  test.setTimeout(90000);await mockLife(page);const id='123e4567-e89b-42d3-a456-426614174009';await page.addInitScript(date=>localStorage.setItem('djlife:editor-shadow:journal:'+date+':day',JSON.stringify({date,updatedAt:'2026-11-09T00:00:00Z',title:'',sourceLabel:'',doc:{type:'doc',content:[{type:'paragraph',content:[{type:'text',text:'旧日期草稿正文'}]}]},baselineRevision:2,operationKey:'old',references:[],frozen:null})),day)
  await page.route('**/api/v1/journals/by-id/'+id,route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:{id,revision:2,journal_date:day,body:'数据库日记正文'}})}))
  await page.route('**/api/v1/journals/'+day,route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:{id,revision:2,journal_date:day,body:'数据库日记正文'}})}))
  await page.goto('/#/write?kind=journal&date='+day,{waitUntil:'domcontentloaded'});await expect(page.locator('.tiptap')).toContainText('数据库日记正文',{timeout:30000});await expect(page.getByText('旧日期草稿正文')).toHaveCount(0);await page.getByRole('button',{name:/恢复 2026-04-23/}).click();await expect(page.locator('.tiptap')).toContainText('旧日期草稿正文');expect(await page.evaluate(date=>!!localStorage.getItem('djlife:editor-shadow:journal:'+date+':day'),day)).toBe(true);await page.reload({waitUntil:'domcontentloaded'});await expect(page.locator('.tiptap')).toContainText('旧日期草稿正文',{timeout:30000})
})

test('deleted journal identity is read only and points to recovery',async({page})=>{
  test.setTimeout(90000);await mockLife(page);const id='123e4567-e89b-42d3-a456-426614174009';let writes=0
  await page.route('**/api/v1/journals/by-id/'+id,route=>{if(route.request().method()!=='GET')writes++;return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:{id,revision:3,journal_date:day,body:'已删除的日记',deleted_at:'2026-11-10'}})})})
  await page.goto('/#/write?kind=journal&date='+day+'&id='+id,{waitUntil:'domcontentloaded'});await expect(page.getByText('这条记录已移至回收站', {exact:false})).toBeVisible({timeout:30000});await expect(page.getByRole('button',{name:'保存到数据库'})).toBeDisabled();await expect(page.getByRole('link',{name:'记录回收站'})).toBeVisible();expect(writes).toBe(0)
})

test('old capture link follows identity and offers its old date draft',async({page})=>{
  test.setTimeout(90000);await mockLife(page);const id='123e4567-e89b-42d3-a456-426614174008';let sent:any=null
  await page.addInitScript(({id,date})=>localStorage.setItem('djlife:editor-shadow:capture:'+date+':'+id,JSON.stringify({date,updatedAt:'2026-11-09T00:00:00Z',doc:{type:'doc',content:[{type:'paragraph',content:[{type:'text',text:'旧记录草稿'}]}]},baselineRevision:2,operationKey:'old',references:[],frozen:null})),{id,date:day})
  await page.route('**/api/v1/captures/'+id,route=>{if(route.request().method()==='PATCH')sent=route.request().postDataJSON();return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:{id,revision:sent?3:2,occurred_on:'2026-05-02',content:sent?sent.content:'已移动的记录'}})})})
  await page.goto('/#/write?kind=capture&date='+day+'&id='+id,{waitUntil:'domcontentloaded'});await expect(page.locator('.tiptap')).toContainText('已移动的记录',{timeout:30000});await expect(page.getByRole('button',{name:/属于 2026-05-02/})).toBeVisible();await expect(page.getByRole('button',{name:/恢复 2026-04-23/})).toBeVisible();expect(sent).toBeNull();await page.locator('.tiptap').fill('核对后保存');await page.getByRole('button',{name:'保存到数据库'}).click();await expect.poll(()=>sent?.occurred_on).toBe('2026-05-02');await expect(page.getByRole('button',{name:/恢复 2026-04-23/})).toBeVisible();await page.getByRole('button',{name:/恢复 2026-04-23/}).click();await expect(page.locator('.tiptap')).toContainText('旧记录草稿');expect(await page.evaluate(({id,date})=>!!localStorage.getItem('djlife:editor-shadow:capture:'+date+':'+id),{id,date:day})).toBe(true)
})

test('deleted capture link is read only and offers recovery',async({page})=>{
  test.setTimeout(90000);await mockLife(page);const id='123e4567-e89b-42d3-a456-426614174008';let writes=0
  await page.route('**/api/v1/captures/'+id,route=>{if(route.request().method()!=='GET')writes++;return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:{id,revision:3,occurred_on:day,content:'已删除记录',deleted_at:'2026-11-10'}})})})
  await page.goto('/#/write?kind=capture&date='+day+'&id='+id,{waitUntil:'domcontentloaded'});await expect(page.getByText('这条记录已移至回收站',{exact:false})).toBeVisible({timeout:30000});await expect(page.getByRole('button',{name:'保存到数据库'})).toBeDisabled();await expect(page.getByRole('link',{name:'记录回收站'})).toBeVisible();expect(writes).toBe(0)
})

test('day journal reads and exports self-written records with read-only vault originals',async({page})=>{
 test.setTimeout(90000);await mockLife(page);const capture='123e4567-e89b-42d3-a456-426614174008',journal='123e4567-e89b-42d3-a456-426614174009',source='123e4567-e89b-42d3-a456-426614174010';let revision=1,cursor=1,polishReads=0,polishPosts=0,writingReads=0
 const original='Vault 原始段落。'.repeat(150)+'原文独特结尾';const self='自写短记录\n\n自写长日记'
 await page.route('**/api/v1/state?**',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({captures:[],projects:[],tasks:[],journals:[],capture_count:0,cursor,blocked_jobs:0})}))
 await page.route('**/api/v1/context/day?**',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({date:day,finance:null,evidence:[{source_type:'source',id:source,revision,label:'日记原文',text:original}]})}))
 await page.route('**/api/v1/day-writing/'+day+'?include_sources=true',route=>{writingReads++;return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({date:day,entries:[{source_type:'capture',id:capture,revision:1,title:null,body:'自写短记录',content_doc:null,recorded_at:null,occurred_on:day,time_basis:'backfilled'},{source_type:'journal',id:journal,revision:1,title:null,body:'自写长日记',content_doc:null,recorded_at:null,occurred_on:day,time_basis:'undated'},{source_type:'source',id:source,revision,title:'2026/04/23.md',body:original,content_doc:null,recorded_at:null,occurred_on:day,time_basis:'undated'}],body:self+'\n\n'+original})})})
 await page.route('**/api/v1/day-writing/'+day+'/polish',route=>{if(route.request().method()==='POST')polishPosts++;else polishReads++;return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:null,result:null,stale:false})})})
 await page.route('**/api/v1/day-writing/'+day+'/actions',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({items:[]})}))
 await page.goto('/#/day/'+day+'?view=detail',{waitUntil:'domcontentloaded'});const writing=page.getByRole('region',{name:'当天日记'});await expect(writing.getByText('自写短记录')).toBeVisible();await expect(writing.getByText('自写长日记')).toBeVisible();await expect(writing.getByText(/原文独特结尾/)).toBeVisible();await expect(page.getByText(/原文独特结尾/)).toHaveCount(1)
 const sourceEntry=writing.locator('[data-record-id="'+source+'"]');await expect(sourceEntry.getByText(/只读/)).toBeVisible();await expect(sourceEntry.getByRole('button',{name:'打开原文'})).toBeVisible();await expect(sourceEntry.getByRole('button',{name:'编辑'})).toHaveCount(0);await expect(sourceEntry.getByRole('button',{name:'删除'})).toHaveCount(0);await expect(sourceEntry.getByRole('button',{name:'识别与关联'})).toHaveCount(0);await expect(writing.getByText('日记原文只读；整理成文仅处理自写记录。')).toBeVisible()
 const [file]=await Promise.all([page.waitForEvent('download'),writing.getByRole('button',{name:'下载当天 Markdown'}).click()]);const text=await readFile((await file.path())!,'utf8');expect(text).toContain(self);expect(text).toContain(original);expect(polishPosts).toBe(0)
 const reads=polishReads;revision=2;cursor=2;await page.getByRole('button',{name:'刷新',exact:true}).first().click();await expect.poll(()=>writingReads).toBeGreaterThan(1);await page.waitForTimeout(300);expect(polishReads).toBe(reads);await expect(sourceEntry.getByText(/原文独特结尾/)).toBeVisible()
 await sourceEntry.getByRole('button',{name:'打开原文'}).click();await expect(page).toHaveURL(/#journal/)
})

test('vault original opens before directory and finance and can always return to the day',async({page})=>{
 test.setTimeout(60000);await mockLife(page);const id='123e4567-e89b-42d3-a456-426614174010';let release!:()=>void,releaseNote!:()=>void,fail=false;const held=new Promise<void>(resolve=>{release=resolve}),heldNote=new Promise<void>(resolve=>{releaseNote=resolve})
 await page.route('**/api/v1/day-writing/'+day+'?include_sources=true',route=>route.fulfill({json:{date:day,entries:[{source_type:'source',id,revision:1,title:'原文.md',body:'隔离原文',content_doc:null,recorded_at:null,occurred_on:day,time_basis:'undated'}],body:'隔离原文'}}))
 await page.route('**/api/v1/sources?**',async route=>{await held;return route.fulfill({json:{items:[],total:0,status:{state:'ready',message:'已接入'}}}).catch(()=>{})});await page.route('**/api/v1/finance/batches',async route=>{await held;return route.fulfill({json:{items:[]}}).catch(()=>{})})
 await page.route('**/api/v1/sources/'+id,async route=>{if(fail)return route.fulfill({status:500,json:{message:'隔离读取失败'}});await heldNote;return route.fulfill({json:{item:{id,revision:1,title:'原文标题',relative_path:'原文.md',body:'完整隔离原文',document_date:day,characters:6}}}).catch(()=>{})})
 await page.goto('/#/day/'+day+'?view=detail&detailtab=journal',{waitUntil:'domcontentloaded'});await page.getByRole('button',{name:'打开原文'}).click();const back=page.getByRole('button',{name:'返回之前的页面'});await expect(back).toBeVisible();await expect(page.getByText('正在读取原文…')).toBeVisible();releaseNote();await expect(page.locator('.source-prose p').filter({hasText:'完整隔离原文'})).toBeVisible();await expect(back).toHaveCount(1);await back.click();await expect(page).toHaveURL(new RegExp('/day/'+day));await expect(page.getByRole('button',{name:'打开原文'})).toBeVisible();fail=true;await page.getByRole('button',{name:'打开原文'}).click();await expect(page.getByText(/原文读取失败/)).toBeVisible();await expect(page.getByRole('button',{name:'返回之前的页面'})).toBeVisible();await page.getByRole('button',{name:'返回之前的页面'}).click();await expect(page).toHaveURL(new RegExp('/day/'+day));release()
})

test('day surfaces current suggestions and confirms explicit finance and project actions',async({page})=>{
  test.setTimeout(90000)
  await mockLife(page)
  const id='123e4567-e89b-42d3-a456-426614174008',job='123e4567-e89b-42d3-a456-426614174011',candidate='123e4567-e89b-42d3-a456-426614174012'
  const proposal={event:null,finance:{kind:'expense',title:'午餐',amount:'20',event_date:day},collection:null}
  const suggestion={id:candidate,revision:1,status:'pending',classification:'occurred',quote:'午餐花了20元',quote_start:0,quote_end:7,confirmable:true,reason:null,existing_targets:[],proposal}
  const association={id:'association',revision:1,status:'accepted',target:{type:'project',id:'p',title:'学习计划',available:true,version_current:true}}
  let confirmed=0,projects=0
  const existingProjectId='123e4567-e89b-42d3-a456-426614174025'
  await page.route('**/api/v1/record-associations/options?**',route=>route.fulfill({json:{
    items:[{type:'project',id:existingProjectId,title:'新项目',status:'active',version:'1',available:true,version_current:true}],
    total:1,next_cursor:null,has_more:false,as_of:day,
  }}))
  await page.route('**/api/v1/day-writing/'+day+'?include_sources=true',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({date:day,entries:[{source_type:'capture',id,revision:1,body:'午餐花了20元',content_doc:null,occurred_on:day,time_basis:'backfilled'}],body:'午餐花了20元'})}))
  await page.route('**/api/v1/day-writing/'+day+'/actions',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({date:day,items:[{source_type:'capture',source_id:id,source_revision:1,job:{id:job,status:'succeeded'},money_candidates:confirmed?[]:[suggestion],finance_references:[],project_associations:[association],project_suggestions:projects?[]:[{candidate_id:candidate,title:'新项目',quote:'午餐花了20元',quote_start:0,quote_end:7}]}]})}))
  const state=(accepted=false)=>({source:{type:'capture',id,revision:1,date:day,title:'记录'},job:{id:job,status:'succeeded',source_revision:1,schema_version:1},candidates:[{...suggestion,status:accepted?'accepted':'pending'}],receipts:accepted?[{candidate_id:candidate,targets:[{type:'finance_manual_record',id:'123e4567-e89b-42d3-a456-426614174026',available:true,item:{title:'午餐',amount:28.5,event_date:day}}]}]:[],association_candidates:[],association_receipts:[]})
  await page.route('**/api/v1/record-understanding/capture/'+id+'**',route=>{
    const path=new URL(route.request().url()).pathname
    if(path.endsWith('/plan'))return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({mode:'legacy',max_chunk_chars:6000,chunk_count:1})})
    if(path.endsWith('/confirm')){confirmed++;expect(route.request().postDataJSON().selections[0].candidate_id).toBe(candidate);expect(route.request().postDataJSON().selections[0].proposal.finance.amount).toBe('28.50');return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify(state(true))})}
    if(path.endsWith('/project-association')){projects++;const sent=route.request().postDataJSON();expect(sent.quote).toBe('午餐花了20元');expect(sent.job_id).toBe(job);expect(sent.source_revision).toBe(1);expect(sent.quote_start).toBe(0);expect(sent.quote_end).toBe(7);if(projects===1){expect(sent.title).toBe('新项目');expect(sent.mode).toBe('new')};if(projects===2){expect(sent.mode).toBe('existing');expect(sent.project_id).toBe(existingProjectId);expect(sent.project_version).toBe('1')}expect(route.request().headers()['idempotency-key']).toBeTruthy();return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({created:projects!==2,project:{id:existingProjectId,title:'新项目'}})})}
    return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify(state(confirmed>0))})
  })
  await page.goto('/#/day/'+day+'?view=detail',{waitUntil:'domcontentloaded'})
  const journal=page.getByRole('region',{name:'当天日记'})
  await expect(journal.getByText(/发现支出20元/)).toBeVisible({timeout:20000});await expect(journal.getByText(/已关联项目.*学习计划/)).toBeVisible()
  if(test.info().project.name==='local-chrome')for(const width of [2560,390]){await page.setViewportSize({width,height:width===390?844:1440});await journal.scrollIntoViewIfNeeded();await page.screenshot({path:`../../.runtime/cloud/day-actions-${width}.png`})}
  expect(confirmed).toBe(0);expect(projects).toBe(0)
  await expect(journal.getByText('项目建议：新项目 · 尚未创建或关联')).toBeVisible()
  await journal.getByRole('button',{name:'选择已有项目或新建'}).click()
  await expect(journal.getByRole('group',{name:'已有项目搜索结果'}).getByRole('button',{name:/新项目/})).toBeVisible()
  await journal.getByRole('button',{name:'创建新项目',exact:true}).click()
  await expect(journal.getByLabel('新项目名称')).toHaveValue('新项目')
  await journal.getByRole('button',{name:'新建并关联项目'}).click()
  await expect.poll(()=>projects).toBe(1)
  await expect(journal.getByText('项目建议：新项目 · 尚未创建或关联')).toHaveCount(0)
  await journal.getByRole('button',{name:'查看并确认'}).click()
  const financeGroup=journal.getByRole('region',{name:'账单识别结果'})
  await expect(financeGroup).toBeVisible()
  await expect(financeGroup.getByRole('button',{name:'编辑识别结果'})).toBeVisible()
  await financeGroup.getByRole('button',{name:/账单（1）/}).click()
  await expect(financeGroup.getByRole('button',{name:'编辑识别结果'})).toBeHidden()
  await financeGroup.getByRole('button',{name:/账单（1）/}).click()
  await financeGroup.getByRole('button',{name:'本次忽略'}).click()
  await expect(journal.getByRole('button',{name:'应用到记录（0）'})).toBeDisabled()
  expect(confirmed).toBe(0)
  await financeGroup.getByRole('button',{name:'恢复待处理'}).click()
  await financeGroup.getByRole('checkbox',{name:/选择整理：/}).check()
  await journal.getByRole('button',{name:'编辑识别结果'}).click()
  await journal.getByLabel('金额（元）').fill('28.50')
  await expect(financeGroup.getByText(/¥28\.50/)).toBeVisible()
  await journal.getByRole('button',{name:/应用到记录/}).click()
  await expect.poll(()=>confirmed).toBe(1)
  await expect(journal.getByRole('link',{name:/午餐 · ¥28.50 · 打开对应记录/})).toHaveAttribute('href',/#finance\?tab=transactions/)
  const project=journal.getByRole('button',{name:'关联已有项目 / 新建项目'});await project.click()
  await journal.getByRole('textbox',{name:'搜索已有项目'}).fill('新项目')
  await journal.getByRole('button',{name:'查找'}).click()
  await journal.getByRole('group',{name:'已有项目搜索结果'}).getByRole('button',{name:/新项目/}).click()
  await journal.getByRole('button',{name:'关联所选项目'}).click()
  await expect.poll(()=>projects).toBe(2)
  await journal.getByText('手动关联这条记录到项目').click()
  await journal.getByLabel('原文片段').fill('午餐花了20元')
  await journal.getByLabel('手动关联的项目名称').fill('另一个项目')
  await journal.getByRole('button',{name:'确认手动关联'}).click()
  await expect.poll(()=>projects).toBe(3)
  await page.route('**/api/v1/projects/'+existingProjectId,route=>route.fulfill({json:{item:{id:existingProjectId,title:'新项目',status:'active',revision:1,description:'',created_at:day,updated_at:day},tasks:[],source_associations:[{candidate_id:candidate,status:'accepted',source:{type:'capture',id,title:'生活记录',date:day,revision:1,current_revision:1,stale:false,available:true},quote:'午餐花了20元',quote_start:0,quote_end:7,target:{type:'project',id:existingProjectId,title:'新项目',version:'1',available:true,version_current:true}}],source_associations_total:1,source_associations_has_more:false}}))
  await page.goto('/#/objects/project/'+existingProjectId,{waitUntil:'domcontentloaded'})
  const records=page.getByRole('region',{name:'关联这项记录的原文'})
  await expect(records.getByRole('heading',{name:'关联记录与进展'})).toBeVisible()
  await expect(records.getByText(day,{exact:false})).toBeVisible()
  await expect(records.getByText('午餐花了20元')).toBeVisible()
  await expect(records.getByRole('link',{name:'打开原记录与整理结果'})).toBeVisible()
})

test('day writing presents complete records once, exports and edits original identity',async({page})=>{
  await mockLife(page)
  const capture='123e4567-e89b-42d3-a456-426614174008',journal='123e4567-e89b-42d3-a456-426614174009',capture2='123e4567-e89b-42d3-a456-426614174010'
  const long='日记完整正文。'.repeat(180)+'独特结尾'
  let body='短记录原文'
  await page.route('**/api/v1/day-writing/**',route=>{
    const date=new URL(route.request().url()).pathname.slice(-10)
    const entries=date===day?[
      {source_type:'capture',id:capture,revision:1,title:null,body,content_doc:null,recorded_at:'2026-04-23T01:00:00Z',occurred_on:day,time_basis:'recorded_same_day'},
      {source_type:'capture',id:capture2,revision:1,title:null,body:'第二条完整记录',content_doc:null,recorded_at:'2026-04-23T02:00:00Z',occurred_on:day,time_basis:'recorded_same_day'},
      {source_type:'journal',id:journal,revision:2,title:null,body:long,content_doc:null,recorded_at:null,occurred_on:day,time_basis:'undated'}]:[]
    return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({date,entries,body:entries.map(item=>item.body).join('\n\n')})})
  })
  await page.route('**/api/v1/day-writing/'+day+'/actions',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({items:[{source_type:'capture',source_id:capture,source_revision:2,job:{status:'succeeded'},money_candidates:[{status:'pending',classification:'occurred'}],finance_references:[],project_associations:[]}]})}))
  await page.route('**/api/v1/context/day?**',route=>{const date=new URL(route.request().url()).searchParams.get('date');return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({date,evidence:date===day?[{source_type:'capture',id:capture,revision:1,label:'记录',text:body},{source_type:'journal',id:journal,revision:2,label:'日记',text:long}]:[],finance:null})})})
  await page.route('**/api/v1/captures/'+capture,route=>{
    if(route.request().method()==='PATCH'){const submitted=route.request().postDataJSON();body=submitted.content;return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:{id:capture,revision:2,content:body,content_doc:submitted.content_doc,occurred_on:day}})})}
    return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:{id:capture,revision:1,content:body,occurred_on:day}})})
  })
  await page.goto('/#/day/'+day+'?view=detail',{waitUntil:'domcontentloaded'})
  const writing=page.getByRole('region',{name:'当天日记'})
  await expect(writing.getByText('短记录原文')).toBeVisible()
  await expect(writing.getByText('第二条完整记录')).toBeVisible()
  await expect(writing.getByText(/独特结尾/)).toBeVisible()
  await expect(page.getByText('短记录原文',{exact:true})).toHaveCount(1)
  await expect(page.getByText('这一天暂无已同步健康数据。')).toBeVisible()
  for(const width of [2560,390]){await page.setViewportSize({width,height:width===390?844:1440});await page.screenshot({path:`../../.runtime/cloud/day-writing-${width}.png`,fullPage:true})}
  const [file]=await Promise.all([page.waitForEvent('download'),writing.getByRole('button',{name:'下载当天 Markdown'}).click()])
  expect(await file.suggestedFilename()).toBe(day+'-日记.md')
  const exported=await readFile((await file.path())!,'utf8');expect(exported).toContain('第二条完整记录');expect(exported).toContain('独特结尾')
  await writing.locator('[data-record-id="'+capture+'"]').getByRole('button',{name:'编辑'}).click()
  await expect(page).toHaveURL(new RegExp('id='+capture))
  await page.locator('.tiptap').fill('保存后重读正文')
  await page.getByRole('button',{name:'保存到数据库'}).click()
  await expect(page.getByText('已保存到这一天。')).toBeVisible()
  await expect(page.getByText('发现待确认的消费或关联，可在当天记录旁查看。')).toBeVisible()
  await page.getByRole('button',{name:'← 返回'}).click()
  await page.reload()
  await expect(writing.getByText(body)).toBeVisible()
  await page.getByRole('button',{name:'上一段时间'}).click()
  await expect(writing.getByText('这一天还没有写下的记录。')).toBeVisible()
  await expect(page.getByText(body)).toHaveCount(0)
})

test('date range editor only takes space in multi-day mode',async({page})=>{
  await mockLife(page)
  await page.goto('/#life')
  const group=page.getByRole('group',{name:'时间视图'})
  await expect(group.getByRole('button',{name:'单日'})).toHaveAttribute('aria-pressed','true')
  await expect(page.locator('.selection-bar')).toHaveCount(0)
  await group.getByRole('button',{name:'多日'}).click()
  await expect(page.locator('.selection-bar')).toBeVisible()
  await expect(page.locator('.selection-bar').getByLabel('开始')).toBeVisible()
  await expect(page.locator('.selection-bar').getByLabel('结束')).toBeVisible()
  await group.getByRole('button',{name:'月视图'}).click()
  await expect(page.locator('.selection-bar')).toHaveCount(0)
})

test('detail return restores previous source-reading mode and day selection',async({page})=>{
  await mockLife(page)
  await page.goto('/#/day/'+day+'?view=overview')
  await page.getByRole('group',{name:'生活时间浏览方式'}).getByRole('button',{name:'全部来源'}).click()
  await expect(page.locator('.reading-day')).toBeVisible()
  await page.getByRole('button',{name:'打开这一天'}).click()
  await expect(page).toHaveURL(new RegExp('#/day/'+day+'\\?view=detail'))
  await expect(page.getByRole('button',{name:'返回生活时间'})).toBeVisible()
  await page.getByRole('button',{name:'返回生活时间'}).click()
  await expect(page).toHaveURL(new RegExp('#/day/'+day+'\\?view=overview'))
  await expect(page.getByRole('group',{name:'生活时间浏览方式'}).getByRole('button',{name:'全部来源'})).toHaveAttribute('aria-pressed','true')
  await expect(page.locator('.reading-day')).toBeVisible()
})

test('adjacent detail navigation updates the URL and survives reload',async({page})=>{
  await mockLife(page)
  await page.goto('/#/day/'+day+'?view=detail',{waitUntil:'domcontentloaded'})
  const back=page.getByRole('button',{name:'上一段时间'})
  await expect(back).toBeEnabled()
  await back.click()
  await expect(page).toHaveURL(new RegExp('#/day/'+yesterday+'\\?view=detail'))
  await expect(page.getByRole('button',{name:'返回生活时间'})).toBeVisible()
  await expect(page.getByRole('button',{name:'跳到日期'})).toHaveCount(0)
  await expect(page.getByRole('button',{name:'选择任意日期'})).toBeVisible()
  await expect(page.locator('.day-stats')).toHaveCount(0)
  await page.reload()
  await expect(page).toHaveURL(new RegExp('#/day/'+yesterday+'\\?view=detail'))
  await expect(page.getByRole('button',{name:'选择任意日期'})).toBeVisible()
})


test('second source page survives editor return and keeps the reading anchor',async({page})=>{
  await mockLife(page)
  const entries=Array.from({length:120},(_,index)=>({
    date:day,source_type:'journal',
    id:'123e4567-e89b-42d3-a456-'+String(index+1).padStart(12,'0'),
    title:'人工日记 '+(index+1),text:'这一段生活正文。'.repeat(12),
  }))
  await page.route('**/api/v1/day-explorer?**',route=>{
    const url=new URL(route.request().url()),offset=Number(url.searchParams.get('offset')||0)
    const items=entries.slice(offset,offset+50)
    return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({
      rail:{days:[]},selection:{items,total:entries.length,offset,limit:50,has_more:offset+items.length<entries.length},
      stats:{records:{total:entries.length},computer:{total_seconds:0,covered_days:0},
        sleep:{total_asleep_minutes:0,covered_days:0},steps:{total:0,covered_days:0},
        spending:{manual_expense_amount:0,manual_count:0,candidate_expense_amount:0,candidate_count:0,batch_id:null}},
    })})
  })
  await page.route('**/api/v1/journals/'+day,route=>route.fulfill({
    status:200,contentType:'application/json; charset=utf-8',
    body:JSON.stringify({item:null}),
  }))
  await page.goto('/#/day/'+day+'?view=overview')
  await page.getByRole('group',{name:'生活时间浏览方式'}).getByRole('button',{name:'全部来源'}).click()
  await expect(page.locator('.pagination')).toContainText('显示 1–50 / 120')
  await page.getByRole('button',{name:'下一页'}).click()
  await expect(page.locator('.pagination')).toContainText('显示 51–100 / 120')
  const entry=page.locator('.reading-day .entry').nth(9)
  await entry.scrollIntoViewIfNeeded()
  await entry.getByRole('button',{name:'编辑这篇日记'}).click()
  await expect(page.locator('.life-editor-shell')).toBeVisible()
  await page.getByRole('button',{name:'← 返回'}).click()
  await expect(page.locator('.pagination')).toContainText('显示 51–100 / 120')
  await expect(page.getByRole('group',{name:'生活时间浏览方式'}).getByRole('button',{name:'全部来源'})).toHaveAttribute('aria-pressed','true')
  await expect(page.locator('.reading-day .entry').nth(9)).toBeInViewport()
})

test('day actions preserve the selected date and delete only the chosen capture',async({page})=>{
  await mockLife(page)
  const captureId='123e4567-e89b-42d3-a456-426614174009'
  let deleted=false,deletedPath='',match=''
  await page.route('**/api/v1/context/day?**',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({date:day,finance:null,evidence:deleted?[]:[{source_type:'capture',id:captureId,revision:3,label:'随手记',text:'独立保存的生活记录'}]})}))
  await page.route('**/api/v1/captures/'+captureId+'**',route=>{
    if(route.request().method()==='POST'){
      deleted=true;deletedPath=new URL(route.request().url()).pathname;match=route.request().headers()['if-match']||''
      return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:{id:captureId,revision:4},committed_change_cursor:1})})
    }
    return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({item:{id:captureId,content:'独立保存的生活记录'}})})
  })
  const healthDay={date:day,activity:{steps:200,distance_m:null,active_kcal:null,step_calories_kcal:null,device_calories_kcal:null},sleep:{sessions:[],total_asleep_minutes:null,source_count:0},heart_rate:{sample_count:0,min_bpm:null,max_bpm:null,avg_bpm:null,resting_bpm:null,samples:[]},coverage:{last_sync_at:null,state:'complete'}}
  await page.route('**/api/v1/health/day?**',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify(healthDay)}))
  await page.goto('/#/day/'+day+'?view=detail',{waitUntil:'domcontentloaded'})
  const shortcuts=page.getByRole('navigation',{name:'这一天的记录入口'})
  await expect(shortcuts.getByRole('button')).toHaveCount(1)
  await shortcuts.getByRole('button',{name:'写下生活'}).click()
  await expect(page.locator('.life-editor-shell')).toBeVisible()
  await expect(page).toHaveURL(new RegExp('date='+day))
  await page.getByRole('button',{name:'← 返回'}).click()
  await expect(page).toHaveURL(new RegExp('#/day/'+day+'\\?view=detail'))
  await expect(page.getByText('独立保存的生活记录').first()).toBeVisible()
  page.once('dialog',dialog=>dialog.accept())
  await page.getByRole('button',{name:'删除记录'}).click()
  await expect.poll(()=>deleted).toBe(true)
  expect(deletedPath).toBe('/api/v1/captures/'+captureId+'/delete')
  expect(match).toBe('"3"')
  await expect(page.getByText('独立保存的生活记录')).toHaveCount(0)
  await page.getByRole('button',{name:'查看健康'}).click()
  await expect(page).toHaveURL(/#health\?.*return=/)
  await expect(page.getByRole('button',{name:'返回',exact:true})).toBeVisible()
  await page.getByRole('button',{name:'返回',exact:true}).click()
  await expect(page).toHaveURL(new RegExp('#/day/'+day+'\\?view=detail'))
})


