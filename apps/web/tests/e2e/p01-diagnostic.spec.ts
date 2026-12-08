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

test('P01 isolated request and lifecycle diagnostic',async({page})=>{
 test.setTimeout(90000);await page.setViewportSize({width:2560,height:1440});await mockLife(page)
 await page.route('**/api/v1/manictime/sync-status',route=>route.fulfill({json:{receipt:{state:'idle',source_coverage:null},stored_coverage:{synced_days:0}}}));await page.route('**/api/v1/day-writing/2026-04-23?include_sources=true',async route=>{await new Promise(r=>setTimeout(r,500));return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({date:day,entries:[{source_type:'capture',id:'123e4567-e89b-42d3-a456-426614174008',revision:1,body:'隔离标记甲',occurred_on:day,time_basis:'backfilled'}],body:'隔离标记甲'})})})
 await page.route('**/api/v1/day-writing/*/actions',route=>route.fulfill({json:{items:[]}}));await page.route('**/api/v1/day-writing/*/polish',route=>route.fulfill({json:{item:null,result:null,stale:false}}))
 const calls:string[]=[];page.on('request',r=>{if(r.url().includes('/api/v1/'))calls.push(r.method()+' '+new URL(r.url()).pathname)})
 const report=(phase:string,start:number)=>{const counted:Record<string,number>={};for(const call of calls.slice(start))counted[call]=(counted[call]||0)+1;console.log(JSON.stringify({phase,requests:counted}))}
 await page.goto('/#/day/'+day+'?view=detail',{waitUntil:'domcontentloaded'});await expect(page.getByText('隔离标记甲')).toBeVisible();await page.waitForTimeout(1000);report('initial-detail',0);expect(calls.filter(x=>x.endsWith('/polish'))).toHaveLength(1);expect(calls.filter(x=>x.endsWith('/actions'))).toHaveLength(1)
 const tabs=page.getByRole('tablist',{name:'这一天的内容'});await page.evaluate(()=>{(window as any).__oldJournal=document.querySelector('[aria-label="当天日记"]');(window as any).__oldMain=document.querySelector('#app-main-content')})
 for(const label of ['日记与想法','活动与消费','日记与想法','全部记录']){const start=calls.length;await tabs.getByRole('tab',{name:label}).click({timeout:10000});await page.waitForTimeout(600);const state=await page.evaluate(()=>({sameJournal:(window as any).__oldJournal===document.querySelector('[aria-label="当天日记"]'),sameMain:(window as any).__oldMain===document.querySelector('#app-main-content'),journalVisible:!!document.querySelector('[aria-label="当天日记"]'),loading:document.body.innerText.includes('正在读取当天正文')}));report(label,start);console.log(JSON.stringify({phase:label,...state}));expect(state.sameJournal).toBe(true);expect(state.sameMain).toBe(true)}
 const start=calls.length;await page.getByRole('button',{name:'← 返回生活时间'}).click();await page.waitForTimeout(800);report('return-overview',start)
 const again=calls.length;await page.evaluate(date=>{location.hash='#/day/'+date+'?view=detail'},day);await expect(page.getByText('隔离标记甲')).toBeVisible();await page.waitForTimeout(800);report('reenter-detail',again);expect(calls.slice(again).filter(x=>x==='GET /api/v1/context/day'||x==='GET /api/v1/day-writing/'+day)).toHaveLength(0)
})

test('late response from another date does not replace the current day',async({page})=>{
 test.setTimeout(60000);await mockLife(page);let release!:()=>void;const held=new Promise<void>(resolve=>{release=resolve})
 await page.route('**/api/v1/day-writing/*?include_sources=true',async route=>{const date=new URL(route.request().url()).pathname.split('/').at(-1)!;if(date===day)await held;return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({date,entries:[{source_type:'capture',id:'123e4567-e89b-42d3-a456-426614174008',revision:1,body:date===day?'旧日期标识':'新日期标识',occurred_on:date,time_basis:'backfilled'}],body:''})}).catch(()=>{})})
 await page.route('**/api/v1/day-writing/*/actions',route=>route.fulfill({json:{items:[]}}));await page.route('**/api/v1/day-writing/*/polish',route=>route.fulfill({json:{item:null,result:null,stale:false}}))
 await page.goto('/#/day/'+day+'?view=detail',{waitUntil:'domcontentloaded'});await expect(page.getByRole('button',{name:'上一段时间'})).toBeVisible();await page.evaluate(()=>{location.hash='#/day/2026-04-22?view=detail'});await expect(page.getByText('新日期标识')).toBeVisible();release();await page.waitForTimeout(1200);await expect(page.getByText('旧日期标识')).toHaveCount(0);await expect(page.getByText('新日期标识')).toBeVisible()
})

test('late source references cannot replace current date references',async({page})=>{
 test.setTimeout(60000);await mockLife(page);const id='123e4567-e89b-42d3-a456-426614174008';let release!:()=>void,count=0;const held=new Promise<void>(resolve=>{release=resolve})
 await page.route('**/api/v1/context/day?**',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({date:new URL(route.request().url()).searchParams.get('date'),finance:null,evidence:[{source_type:'capture',id,revision:1,label:'记录',text:'隔离记录'}]})}))
 await page.route('**/api/v1/intake/captures/'+id+'/references',async route=>{const n=++count;if(n===1)await held;return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({items:[{id:'ref'+n,source_id:'src'+n,relative_path:n===1?'old-source.txt':'new-source.txt',status:'verified',bytes:2}]})}).catch(()=>{})})
 await page.goto('/#/day/'+day+'?view=detail&detailtab=files',{waitUntil:'domcontentloaded'});await expect.poll(()=>count).toBe(1);await page.evaluate(()=>{location.hash='#/day/2026-04-22?view=detail&detailtab=files'});await expect.poll(()=>count).toBe(2);await expect(page.getByText('new-source.txt')).toBeVisible();release();await page.waitForTimeout(1000);await expect(page.getByText('new-source.txt')).toBeVisible();await expect(page.getByText('old-source.txt')).toHaveCount(0)
})

test('late old day health and activity responses do not reappear on the new day',async({page})=>{
 test.setTimeout(60000);await mockLife(page);let release!:()=>void;const held=new Promise<void>(resolve=>{release=resolve});let oldCalls=0
 for(const type of ['health/day','manictime/day','steam/local/day','manual-activities'])await page.route('**/api/v1/'+type+'?**',async route=>{const date=new URL(route.request().url()).searchParams.get('date');if(date===day){oldCalls++;await held}const old=date===day;let data:any
 if(type==='health/day')data={date,activity:{steps:old?111:222},sleep:{source_count:0,sessions:[],total_asleep_minutes:null},heart_rate:{sample_count:0,avg_bpm:null},coverage:{state:'complete'}}
 else if(type==='manictime/day')data={date,available:true,applications:[{common_id:old?'old':'new',name:old?'旧日应用':'新日应用',seconds:120}],hours:[],total_seconds:120,note:''}
 else if(type==='steam/local/day')data={date,available:true,items:[{account:'隔离',appid:1,name:old?'旧日游戏':'新日游戏',last_played_at:null,observed_at:null}],note:''}
 else data={date,activities:[{id:old?'old':'new',kind:'software',name:old?'旧日手动':'新日手动',duration_seconds:60,relationship_status:'unmatched',possible_overlaps:[]}],manictime_applications:[]};return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify(data)}).catch(()=>{})})
 await page.goto('/#/day/'+day+'?view=detail',{waitUntil:'domcontentloaded'});await expect.poll(()=>oldCalls).toBe(4);await page.evaluate(()=>{location.hash='#/day/2026-04-22?view=detail'});await expect(page.getByText('新日应用')).toBeVisible();await expect(page.getByText('新日游戏')).toBeVisible();await expect(page.getByText('新日手动')).toBeVisible();await expect(page.getByText(/222 步/)).toBeVisible();release();await page.waitForTimeout(1000);for(const text of ['旧日应用','旧日游戏','旧日手动'])await expect(page.getByText(text)).toHaveCount(0);await expect(page.getByText('新日应用')).toBeVisible()
})

test('home reveals first recent item while other two reads wait',async({page})=>{
 test.setTimeout(45000);await mockLife(page);let release!:()=>void,active=0,maxActive=0;const held=new Promise<void>(resolve=>{release=resolve});const dates=['2026-04-21','2026-04-22','2026-04-23']
 await page.route('**/api/v1/context/range?**',route=>route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({days:dates.map(date=>({...zero,date,captures:1})),totals:{...zero,evidence_days:3}})}))
 await page.route('**/api/v1/context/day?**',async route=>{active++;maxActive=Math.max(maxActive,active);const date=new URL(route.request().url()).searchParams.get('date')!;if(date!=='2026-04-23')await held;active--;return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({date,evidence:[{source_type:'capture',id:date,title:'记录',text:date==='2026-04-23'?'先到的记录':'稍后记录'}]})}).catch(()=>{})})
 const firstRead=page.waitForResponse(response=>new URL(response.url()).pathname==='/api/v1/context/day'&&new URL(response.url()).searchParams.get('date')===dates[2])
 await page.goto('/#dashboard',{waitUntil:'domcontentloaded'})
 try{
   await firstRead
   await expect(page.getByRole('button',{name:/先到的记录/})).toBeVisible()
   expect(maxActive).toBeLessThanOrEqual(2)
 }finally{release()}
 await expect(page.getByRole('button',{name:/稍后记录/})).toHaveCount(2)
})

test('default finance batch refreshes only dependent sources and rejects older context',async({page})=>{
 test.setTimeout(60000);await mockLife(page);page.on('console',m=>{if(m.type()==='error')console.log('ERR '+m.text())});await page.route('**/api/v1/manictime/sync-status',route=>route.fulfill({json:{receipt:{state:'idle'},stored_coverage:{synced_days:0}}}));await page.route('**/api/v1/finance/ledger?**',route=>route.fulfill({json:{summary:{event_count:0,gross_expense:0,refund_income:0,net_expense:0,pending_group_count:0},items:[]}}));const batch='123e4567-e89b-42d3-a456-426614174001';let release!:()=>void,releaseDays!:()=>void;const held=new Promise<void>(resolve=>{release=resolve}),heldDays=new Promise<void>(resolve=>{releaseDays=resolve});await page.route('**/api/v1/finance/days?**',async route=>{await heldDays;return route.fulfill({json:{items:[]}}).catch(()=>{})});const calls:string[]=[];page.on('request',r=>{if(r.url().includes('/api/v1/'))calls.push(new URL(r.url()).pathname)})
 await page.route('**/api/v1/finance/batches',async route=>{await new Promise(r=>setTimeout(r,300));return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({items:[{id:batch,source_batch:'隔离批次'}]})})})
 await page.route('**/api/v1/context/day?**',async route=>{const url=new URL(route.request().url()),selected=url.searchParams.has('finance_batch');if(!selected)await held;return route.fulfill({status:200,contentType:'application/json; charset=utf-8',body:JSON.stringify({date:day,finance:null,evidence:[{source_type:'daily_event',id:'123e4567-e89b-42d3-a456-426614174006',revision:1,label:'记录',title:selected?'新批次标识':'旧批次标识',text:''}]})}).catch(()=>{})})
 await page.goto('/#/day/'+day+'?view=detail',{waitUntil:'domcontentloaded'});await expect(page.getByText('新批次标识').first()).toBeVisible({timeout:30000});releaseDays();release();await page.waitForTimeout(1000);await expect(page.getByText('旧批次标识')).toHaveCount(0);for(const path of ['/api/v1/day-writing/'+day,'/api/v1/manictime/day','/api/v1/steam/local/day','/api/v1/manual-activities','/api/v1/day-analyses/'+day])expect(calls.filter(x=>x===path)).toHaveLength(1);expect(calls.filter(x=>x==='/api/v1/context/day')).toHaveLength(2)
})

test('clean online state survives life overview detail and back without state reload',async({page})=>{
 test.setTimeout(60000);await mockLife(page);let states=0;page.on('request',r=>{if(new URL(r.url()).pathname==='/api/v1/state')states++})
 await page.goto('/#dashboard',{waitUntil:'domcontentloaded'});await expect(page.getByRole('button',{name:'生活时间',exact:true}).first()).toBeVisible();await expect.poll(()=>states).toBe(1);await page.waitForTimeout(500);const before=states
 await page.getByRole('button',{name:'生活时间',exact:true}).first().click();await expect(page.getByRole('button',{name:'打开这一天'}).first()).toBeVisible({timeout:30000});await page.getByRole('button',{name:'打开这一天'}).first().click();await expect(page.getByRole('region',{name:'当天日记'})).toBeVisible();await page.getByRole('button',{name:'← 返回生活时间'}).click();await expect(page.getByRole('button',{name:'打开这一天'}).first()).toBeVisible();await page.waitForTimeout(500);expect(states).toBe(before)
})

test('life navigation retries state when the initial read was offline',async({page})=>{
 test.setTimeout(60000);await mockLife(page);let states=0;await page.route('**/api/v1/state?**',route=>{states++;if(states===1)return route.abort();return route.fulfill({json:{captures:[],projects:[],tasks:[],journals:[],capture_count:0,cursor:0,blocked_jobs:0}})})
 await page.goto('/#dashboard',{waitUntil:'domcontentloaded'});await expect.poll(()=>states).toBeGreaterThan(0);await page.waitForTimeout(500);const before=states;await page.getByRole('button',{name:'生活时间',exact:true}).first().click();await expect.poll(()=>states).toBeGreaterThan(before)
})

test('life navigation preserves state refresh when the record list is filtered',async({page})=>{
 test.setTimeout(60000);await mockLife(page);let states=0;page.on('request',r=>{if(new URL(r.url()).pathname==='/api/v1/state')states++});await page.goto('/#captures',{waitUntil:'domcontentloaded'});await page.getByLabel('搜索原文').fill('测试');await page.waitForTimeout(600);const before=states;await page.getByRole('button',{name:'生活时间',exact:true}).first().click();await expect.poll(()=>states).toBeGreaterThan(before)
})


test('closed date picker does not read monthly coverage until opened',async({page})=>{
 test.setTimeout(60000);await mockLife(page);const ranges:string[]=[];page.on('request',r=>{const u=new URL(r.url());if(u.pathname==='/api/v1/context/range')ranges.push(u.search)})
 await page.goto('/#/day/'+day+'?view=detail',{waitUntil:'domcontentloaded'});await expect(page.getByRole('button',{name:'选择任意日期'})).toBeVisible();await expect.poll(()=>ranges.length).toBeGreaterThan(0);await page.waitForTimeout(500);expect(ranges.some(q=>q.includes('from=2026-04-01')&&q.includes('to=2026-04-30'))).toBe(false)
 await page.getByRole('button',{name:'选择任意日期'}).click();await expect(page.getByRole('dialog',{name:'选择日期'})).toBeVisible();await expect.poll(()=>ranges.some(q=>q.includes('from=2026-04-01')&&q.includes('to=2026-04-30'))).toBe(true)
})
