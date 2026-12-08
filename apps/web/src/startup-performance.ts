/**
 * Local-only startup timing. No URLs, account identifiers, API responses, or personal content
 * are persisted or transmitted. Open /?startup_perf=1 inside Safari and the installed app
 * to compare the latest eight launches in the same browser storage context.
 */
export type StartupStage = 'js_entry'|'vue_mount'|'first_render'|'home_state_api'|'dashboard_context_api'|'dashboard_ready'
type StageValue = { elapsedMs: number; durationMs?: number; ok?: boolean }
type Snapshot = {
  at: string
  standalone: boolean
  navigation: {htmlResponseMs:number|null;htmlDownloadMs:number|null;htmlReadyMs:number|null;redirectMs:number|null}
  assets: {count:number;transferredBytes:number;cacheLikeCount:number;elapsedMs:number}
  stages: Partial<Record<StartupStage,StageValue>>
}
const storeKey='djlife.startup.perf.v1'
const launchedAt=new Date().toISOString()
const stages:Partial<Record<StartupStage,StageValue>>={}
let saveTimer:ReturnType<typeof setTimeout>|null=null
let panel:HTMLElement|null=null
let output:HTMLElement|null=null
const debug=new URLSearchParams(location.search).get('startup_perf')==='1'
function ms(value:number){return Math.max(0,Math.round(value))}
function snapshot():Snapshot {
  const navigation=performance.getEntriesByType('navigation')[0] as PerformanceNavigationTiming|undefined
  const resources=performance.getEntriesByType('resource') as PerformanceResourceTiming[]
  const staticAssets=resources.filter(entry=>{
    try {
      const url=new URL(entry.name)
      return url.origin===location.origin
        && (/^\/assets\/.*\.(?:js|mjs|css|woff2?|svg|png|webp)$/i.test(url.pathname)
          || url.pathname==='/src/main.ts')
    }catch{return false}
  })
  const starts=staticAssets.map(r=>r.startTime)
  const ends=staticAssets.map(r=>r.responseEnd)
  return {
    at:launchedAt,
    standalone:matchMedia('(display-mode: standalone)').matches
      ||(navigator as Navigator&{standalone?:boolean}).standalone===true,
    navigation:{
      htmlResponseMs:navigation?ms(navigation.responseStart-navigation.requestStart):null,
      htmlDownloadMs:navigation?ms(navigation.responseEnd-navigation.responseStart):null,
      htmlReadyMs:navigation?ms(navigation.responseEnd):null,
      redirectMs:navigation&&navigation.redirectEnd>navigation.redirectStart
        ?ms(navigation.redirectEnd-navigation.redirectStart):null
    },
    assets:{
      count:staticAssets.length,
      transferredBytes:staticAssets.reduce((sum,r)=>sum+(r.transferSize||0),0),
      // 0 can also mean the browser did not expose transferSize; do not claim definite cache hits.
      cacheLikeCount:staticAssets.filter(r=>r.transferSize===0).length,
      elapsedMs:staticAssets.length?ms(Math.max(...ends)-Math.min(...starts)):0
    },
    stages:{...stages}
  }
}
function history():Snapshot[]{
  try {
    const saved=JSON.parse(localStorage.getItem(storeKey)||'[]') as unknown
    return Array.isArray(saved)?saved.filter((item):item is Snapshot=>!!item&&typeof item==='object'&&'stages' in item&&'assets' in item&&'at' in item).slice(0,7):[]
  }catch{return []}
}
function save(){
  const current=snapshot()
  try {
    const previous=history().filter(item=>item.at!==launchedAt)
    localStorage.setItem(storeKey,JSON.stringify([current,...previous].slice(0,8)))
  }catch{/* Metrics are optional; app start is not. */}
  render()
}
function scheduleSave(){
  if(saveTimer!==null)return
  saveTimer=setTimeout(()=>{saveTimer=null;save()},150)
}
function textReport(){
  const current=snapshot()
  const nav=current.navigation,assets=current.assets
  const stages=current.stages
  const fmt=(value:number|null|undefined)=>value==null?'不可用':value+' ms'
  const names:Record<StartupStage,string>={
    js_entry:'入口模块开始执行',
    vue_mount:'Vue 挂载用时',
    first_render:'首帧框架呈现',
    home_state_api:'首页状态 API',
    dashboard_context_api:'首页日期范围 API',
    dashboard_ready:'首页数据可用'
  }
  const ordered:StartupStage[]=['js_entry','vue_mount','first_render','home_state_api','dashboard_context_api','dashboard_ready']
  const lines=[
    'DJlife_OS 启动性能（仅保存在当前浏览器）',
    current.standalone?'模式：iPhone 主屏幕 / 独立窗口':'模式：浏览器窗口',
    'HTML 响应等待：'+fmt(nav.htmlResponseMs),
    'HTML 下载：'+fmt(nav.htmlDownloadMs),
    'HTML 完整可读：'+fmt(nav.htmlReadyMs),
    '跨源重定向：'+fmt(nav.redirectMs)+'（0 或不可用不代表未登录）',
    '静态资源：'+assets.count+' 项；传输 '+Math.round(assets.transferredBytes/1024)+' KiB；资源时间跨度 '+assets.elapsedMs+' ms',
    '传输计数为 0 的资源：'+assets.cacheLikeCount+' 项（可能来自缓存，也可能只是计量不可用）'
  ]
  for(const name of ordered){
    const value=stages[name]
    if(value)lines.push(names[name]+'：'+fmt(value.elapsedMs)
      +(value.durationMs==null?'':'，该阶段用时 '+fmt(value.durationMs))
      +(value.ok===false?'，失败':''))
  }
  lines.push('说明：HTML 出现前的 Cloudflare Access 登录/系统级启动白屏无法由页面计时。')
  const previous=history().filter(item=>item.at!==launchedAt).slice(0,3)
  for(const item of previous)lines.push('此前 '+item.at+'：首帧 '+fmt(item.stages.first_render?.elapsedMs)
    +'，静态传输 '+Math.round(item.assets.transferredBytes/1024)+' KiB')
  return lines.join('\n')
}
function ensurePanel(){
  if(!debug||panel)return
  panel=document.createElement('aside')
  panel.id='djlife-startup-diagnostics'
  panel.setAttribute('aria-label','启动性能诊断')
  panel.style.cssText='position:fixed;z-index:2147483645;right:12px;bottom:calc(12px + env(safe-area-inset-bottom,0px));width:min(410px,calc(100vw - 24px));max-height:48dvh;overflow:auto;padding:15px;border:1px solid #b9d4c7;border-radius:15px;background:#fbfaf8;color:#18212c;box-shadow:0 16px 40px rgba(0,0,0,.13);font:12px/1.7 -apple-system,BlinkMacSystemFont,sans-serif'
  output=document.createElement('pre')
  output.style.cssText='white-space:pre-wrap;overflow-wrap:anywhere;margin:0;font:inherit'
  const actions=document.createElement('div')
  actions.style.cssText='display:flex;justify-content:flex-end;gap:8px;margin-bottom:10px'
  const copy=document.createElement('button')
  copy.type='button';copy.textContent='复制 JSON'
  copy.addEventListener('click',()=>{void navigator.clipboard?.writeText(JSON.stringify([snapshot(),...history().filter(item=>item.at!==launchedAt)],null,2))})
  const close=document.createElement('button')
  close.type='button';close.textContent='关闭'
  close.addEventListener('click',()=>{panel?.remove();panel=null;output=null})
  for(const button of [copy,close]){
    button.style.cssText='padding:5px 9px;border:1px solid #b9d4c7;border-radius:8px;background:#fff;color:#315e50'
    actions.append(button)
  }
  panel.append(actions,output)
  document.body.append(panel)
}
function render(){if(!debug)return;ensurePanel();if(output)output.textContent=textReport()}
export function markStartup(stage:StartupStage,durationMs?:number,ok?:boolean){
  if(stages[stage])return
  stages[stage]={elapsedMs:ms(performance.now()),...(durationMs===undefined?{}:{durationMs:ms(durationMs)}),...(ok===undefined?{}:{ok})}
  scheduleSave()
}
export function startupClock(){return performance.now()}
