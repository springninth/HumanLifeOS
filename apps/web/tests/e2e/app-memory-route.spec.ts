import {expect,test,type Page} from '@playwright/test'

const id='123e4567-e89b-42d3-a456-426614174001'
const memory={
  id,claim:'完整应用路由测试记忆',kind:'fact',status:'active',revision:1,
  source_type:'capture',source_id:id,source_revision:1,
  source_review_state:'current',primary_source_review_state:'current',
  source_title:'隔离测试来源',source_date:'2026-11-05',origin:'manual',basis:'explicit',
}

async function mockApp(page:Page){
await page.route('**/api/v1/**',async route=>{
    const url=new URL(route.request().url()),path=url.pathname
    let body:unknown={}
    if(path==='/api/v1/state'){
      body={captures:[],projects:[],tasks:[],journals:[],capture_count:0,cursor:0,blocked_jobs:0}
    }else if(path==='/api/v1/health'){
      body={mode:'private_cloud'}
    }else if(path==='/api/v1/memories'){
      body={items:[memory],total:1,has_more:false}
    }else if(path==='/api/v1/memories/'+id){
      body={item:memory}
    }else if(path==='/api/v1/memories/documents'){
      body={documents:[{id:'all',count:1},{id:'fact',count:1},{id:'experience',count:0},{id:'preference',count:0},{id:'history',count:0}]}
    }else if(path==='/api/v1/memories/status'){
      body={counts:{total:1,active:1,current:1,needs_review:0,retired:0}}
    }else if(path==='/api/v1/record-understanding/settings'){
      body={auto_memory_enabled:false}
    }
    await route.fulfill({status:200,contentType:'application/json',body:JSON.stringify(body)})
  })
 }

test('full app routes to a saved memory and browser Back restores exact focus',async({page})=>{
  await page.setViewportSize({width:390,height:844})
  await mockApp(page)
  await page.goto('/#memory?focus='+id)
  const card=page.locator('#memory-'+id)
  await expect(card).toBeFocused()
  await expect(card).toContainText('完整应用路由测试记忆')
  await page.evaluate(()=>{location.hash='#data'})
  await expect(page).toHaveURL(/#data$/)
  await expect(card).toHaveCount(0)
  await page.goBack()
  await expect(page).toHaveURL(new RegExp('#memory\\?focus='+id+'$'))
  await expect(card).toBeFocused()
})

test('desktop core navigation moves its active surface and supports arrow-key focus',async({page,isMobile})=>{
  test.skip(!!isMobile,'Desktop sidebar interaction requires a desktop pointer and viewport')
  await page.setViewportSize({width:1440,height:900})
  await mockApp(page)
  await page.goto('/#memory')
  const nav=page.getByRole('navigation',{name:'核心生活工作区'})
  await expect(nav.getByRole('button',{name:'我的认识'})).toHaveClass(/active/)
  const initialTransform=await nav.evaluate(element=>getComputedStyle(element,'::before').transform)
  await nav.getByRole('button',{name:'首页'}).click()
  await expect(page).toHaveURL(/#dashboard$/)
  await expect(nav.getByRole('button',{name:'首页'})).toHaveAttribute('aria-current','page')
  await expect.poll(()=>nav.evaluate(element=>getComputedStyle(element,'::before').transform)).toBe('matrix(1, 0, 0, 1, 0, 0)')
  expect(initialTransform).not.toBe('matrix(1, 0, 0, 1, 0, 0)')
  const life=nav.getByRole('button',{name:'生活时间'})
  await life.focus()
  await life.press('ArrowDown')
  await expect(nav.getByRole('button',{name:'生活分析'})).toBeFocused()
  await page.keyboard.press('Home')
  await expect(nav.getByRole('button',{name:'首页'})).toBeFocused()
  await page.keyboard.press('End')
  await expect(nav.getByRole('button',{name:'我的认识'})).toBeFocused()
})

test('mobile core selection travels horizontally and arrow keys move focus',async({page})=>{
  await page.setViewportSize({width:390,height:844})
  await mockApp(page)
  await page.goto('/#memory')
  const nav=page.getByRole('navigation',{name:'核心生活工作区'})
  await expect(nav.getByRole('button',{name:'我的认识'})).toHaveClass(/active/)
  const initialLeft=await nav.evaluate(element=>parseFloat(getComputedStyle(element,'::before').left))
  expect(initialLeft).toBeGreaterThan(60)
  await nav.getByRole('button',{name:'首页'}).click()
  await expect(page).toHaveURL(/#dashboard$/)
  await expect.poll(()=>nav.evaluate(element=>parseFloat(getComputedStyle(element,'::before').left))).toBe(0)
  const home=nav.getByRole('button',{name:'首页'})
  await home.focus()
  await home.press('ArrowRight')
  await expect(nav.getByRole('button',{name:'生活时间'})).toBeFocused()
  await page.keyboard.press('End')
  await expect(nav.getByRole('button',{name:'我的认识'})).toBeFocused()
  const overflow=await page.evaluate(()=>document.documentElement.scrollWidth>window.innerWidth+1)
  expect(overflow).toBe(false)
})

test('desktop sidebar collapses for real, stays compact during hover and keyboard focus, and persists',async({page,isMobile})=>{
  test.skip(!!isMobile,'Desktop sidebar is not displayed in the iPhone navigation layout')
  await page.setViewportSize({width:1440,height:900})
  await mockApp(page)
  await page.goto('/#dashboard')
  const rail=page.locator('.sidebar')
  const railWidth=()=>rail.evaluate(element=>element.getBoundingClientRect().width)
  await expect.poll(railWidth).toBeGreaterThan(200)
  await page.getByRole('button',{name:'收起桌面侧栏'}).click()
  await expect.poll(railWidth).toBeLessThan(100)
  const expand=page.getByRole('button',{name:'固定展开桌面侧栏'})
  await expect(expand).toBeVisible()
  expect(await page.evaluate(()=>localStorage.getItem('djlife.sidebar-expanded.v1'))).toBe('false')
  await rail.hover()
  await expect.poll(railWidth).toBeLessThan(100)
  await expand.focus()
  await expect.poll(railWidth).toBeLessThan(100)
  await page.reload()
  await expect.poll(railWidth).toBeLessThan(100)
  await page.getByRole('button',{name:'固定展开桌面侧栏'}).click()
  await expect.poll(railWidth).toBeGreaterThan(200)
})

test('statistics presets stay visible while individual metrics open on demand',async({page})=>{
  await mockApp(page)
  await page.goto('/#analytics')
  const custom=page.locator('details.metric-custom')
  await expect(custom).not.toHaveAttribute('open','')
  await page.getByRole('button',{name:'全部',exact:true}).click()
  await expect(custom.locator('summary')).toContainText('已选 9 / 9')
  await custom.locator('summary').focus()
  await page.keyboard.press('Enter')
  await expect(custom).toHaveAttribute('open','')
  const sleep=custom.getByRole('button',{name:'睡眠',exact:true})
  await expect(sleep).toHaveAttribute('aria-pressed','true')
  await sleep.click()
  await expect(sleep).toHaveAttribute('aria-pressed','false')
  await expect(custom.locator('summary')).toContainText('已选 8 / 9')
  await expect(page.getByRole('heading',{name:'睡眠',exact:true})).toHaveCount(0)
})
