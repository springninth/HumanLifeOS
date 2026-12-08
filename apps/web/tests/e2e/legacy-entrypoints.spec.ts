import {expect,test,type Page} from '@playwright/test'

async function mockArchive(page:Page){
  await page.route('**/api/v1/**',route=>{
    const path=new URL(route.request().url()).pathname
    const data=path==='/api/v1/state'
      ?{captures:[],projects:[],tasks:[],journals:[],capture_count:0,cursor:0,blocked_jobs:0}
      :path==='/api/v1/health'?{mode:'private_cloud'}:{items:[]}
    return route.fulfill({status:200,contentType:'application/json',body:JSON.stringify(data)})
  })
}

test('old Today deep link opens the real dashboard instead of a duplicate page',async({page})=>{
  await mockArchive(page)
  await page.goto('/#today')
  await expect(page).toHaveURL(/#dashboard$/)
  await expect(page.getByRole('navigation',{name:'核心生活工作区'}).getByRole('button',{name:'首页'})).toHaveAttribute('aria-current','page')
  await expect(page.locator('.capture-index')).toHaveCount(0)
  await expect(page.locator('.dashboard-grid')).toHaveCount(0)
})

test('record management shows records first and keeps text import as a secondary action',async({page})=>{
  await mockArchive(page)
  await page.goto('/#captures')
  await expect(page.getByRole('heading',{name:'记录检索'})).toBeVisible()
  const entry=page.locator('.capture-entry-actions')
  const importPanel=entry.locator('details')
  await expect(entry.getByRole('button',{name:'写记录'})).toBeVisible()
  await expect(importPanel).not.toHaveAttribute('open',/.+/)
  await expect(page.getByRole('textbox',{name:'随手记内容'})).toBeHidden()
  await entry.getByText('导入 MD / TXT').click()
  await expect(importPanel).toHaveAttribute('open','')
  await expect(page.getByRole('textbox',{name:'随手记内容'})).toBeVisible()
  await entry.getByRole('button',{name:'写记录'}).click()
  await expect(page).toHaveURL(/#\/write\?kind=capture/)
  await expect(page.getByRole('button',{name:/返回/}).first()).toBeVisible()
})

test('old calendar link continues to open the unified month explorer',async({page})=>{
  await mockArchive(page)
  await page.goto('/#timeline')
  const switcher=page.getByRole('group',{name:'时间视图'})
  await expect(switcher.getByRole('button',{name:'月视图'})).toHaveAttribute('aria-pressed','true')
  await expect(page.getByRole('heading',{name:'生活时间'})).toBeVisible()
})
