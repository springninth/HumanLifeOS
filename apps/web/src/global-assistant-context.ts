export type AssistantDateContext = {from:string;to:string;page:string}
export type AssistantPageContext = {label:string;questionPrefix:string;pageContext?:AssistantDateContext}
const names:Record<string,string>={dashboard:'首页',health:'健康',life:'我的每一天','day-detail':'每日详情',analytics:'统计',finance:'财务',projects:'工作',journal:'日记',captures:'生活记录',collections:'物品与足迹',steam:'游戏',memory:'个人认识',sources:'数据来源',search:'记录检索'}
function date(value:string|null){if(!value||!/^\d{4}-\d{2}-\d{2}$/.test(value))return null;const d=new Date(value+'T00:00:00Z');return Number.isFinite(d.getTime())&&d.toISOString().slice(0,10)===value?value:null}
export function restoreAssistantDateContext(value:unknown):AssistantDateContext|null{
  if(!value||typeof value!=='object')return null
  const raw=value as Record<string,unknown>
  if(typeof raw.from!=='string'||typeof raw.to!=='string'||typeof raw.page!=='string'||!(raw.page==='day'||raw.page==='write'||raw.page in names))return null
  const from=date(raw.from),to=date(raw.to),days=from&&to?(Date.parse(to)-Date.parse(from))/86400000:null
  return from&&to&&days!==null&&days>=0&&days<(raw.page==='day'?31:731)?{from,to,page:raw.page}:null
}
/** Only explicit current route context; never reads editor drafts, nested return URLs or grants. */
export function assistantPageContext(hash:string):AssistantPageContext|null{
  const raw=hash.replace(/^#/,''),split=raw.indexOf('?'),path=split<0?raw:raw.slice(0,split),params=new URLSearchParams(split<0?'':raw.slice(split+1))
  const day=/^\/day\/(\d{4}-\d{2}-\d{2})$/.exec(path)
  const page=day?'day':path==='/write'?'write':path==='/search'?'search':path
  const name=names[day?'life':page==='write'?'captures':page];if(!name)return null
  const from=date(params.get('from')),to=date(params.get('to'))
  const selected=date(day?.[1]||params.get('date'))
  const validRange=restoreAssistantDateContext({from,to,page})
  const pageContext:AssistantDateContext|undefined=validRange&&(!day||params.get('view')==='overview'&&!!selected&&validRange.from<=selected&&selected<=validRange.to)?validRange:selected?{from:selected,to:selected,page}:undefined
  const range=pageContext?(pageContext.from===pageContext.to?pageContext.from:`${pageContext.from} 至 ${pageContext.to}`):null
  const label=name+(range?` · ${range}`:'')
  return {label,questionPrefix:`当前查看：${label}。请以此作为提问背景，按问题需要检索相关历史；页面范围不是全部证据范围，仍遵守已有资料授权。\n\n`,...(pageContext?{pageContext}:{})}
}
