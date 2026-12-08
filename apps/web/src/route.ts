export const legacyPages=['dashboard','world','health','life','day-detail','today','captures','projects','journal','timeline','data','analytics','collections','review','finance','steam','memory','search','sources'] as const
export type Page=typeof legacyPages[number]|'object'|'editor'
export type ObjectKind='collection'|'task'|'project'|'event'
export const detailTabs=['all','journal','activity','files','relations','analysis'] as const
export type DetailTab=typeof detailTabs[number]
export const financeTabs=['overview','transactions','analysis','accounts','organize'] as const
export type FinanceTab=typeof financeTabs[number]

export function normalizeFinanceTab(value:string|null):FinanceTab{
  return (financeTabs as readonly string[]).includes(value||'')?value as FinanceTab:'overview'
}

export function financeHash(tab:FinanceTab='overview',date?:string,recordId?:string,from?:string){
  const origin=safeReturnHash(from)
  return `#finance?tab=${tab}${date&&validRouteDate(date)?'&date='+date:''}${recordId&&validObjectId(recordId)?'&record='+recordId:''}${origin?'&from='+encodeURIComponent(origin):''}`
}

export function normalizeDetailTab(value:string|null):DetailTab{
  return (detailTabs as readonly string[]).includes(value||'')?value as DetailTab:'all'
}

export function validRouteDate(value:string){
  if(!/^\d{4}-\d{2}-\d{2}$/.test(value))return false
  const parsed=new Date(value+'T00:00:00Z')
  return !Number.isNaN(parsed.getTime())&&parsed.toISOString().slice(0,10)===value
}

const uuidPattern=/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
const objectPattern=/^\/objects\/(collection|task|project|event)\/([0-9a-f-]+)$/i
const collectionEditPattern=/^collections$/
export function validObjectId(value:string){return uuidPattern.test(value)}
export type ParsedRoute={page:Page;date:string;query:string;searchTypes?:string[];searchFrom?:string;searchTo?:string;sourceTab:'obsidian'|'steam';detailTab:DetailTab;financeTab?:FinanceTab;financeDate?:string;financeRecordId?:string;objectKind?:ObjectKind;objectId?:string;returnHash?:string;editId?:string;editorKind?:'capture'|'journal';captureId?:string}
function routeParts(hash:string){const raw=hash.replace(/^#/,'');const split=raw.indexOf('?');return {path:split<0?raw:raw.slice(0,split),params:new URLSearchParams(split<0?'':raw.slice(split+1))}}
// A return destination is a bounded local route. Nested object/edit links are accepted for a short navigation chain.
export function safeReturnHash(value:string|null|undefined,depth=0):string|undefined{
  if(!value||value.length>1024||depth>4||!value.startsWith('#')||value.includes('\\')||/[\u0000-\u001f]/.test(value))return undefined
  const {path,params}=routeParts(value)
  const day=/^\/day\/(\d{4}-\d{2}-\d{2})$/.exec(path)
  if(day){if(!validRouteDate(day[1])||!['overview','detail',null].includes(params.get('view')))return undefined;return value}
  if(path==='/write'){const id=params.get('id'),date=params.get('date');if(id&&!validObjectId(id)||date&&!validRouteDate(date))return undefined;const nested=params.get('from');if(nested&&!safeReturnHash(nested,depth+1))return undefined;return value}
  if(path==='/search'||path==='search')return value
  if(path==='sources')return value
  if((legacyPages as readonly string[]).includes(path)){
    if(path==='finance'){
      const nested=params.get('from')
      if(nested&&!safeReturnHash(nested,depth+1))return undefined
    }
    if(path==='collections'&&params.has('edit')){
      if(!validObjectId(params.get('edit')||''))return undefined
      const nested=params.get('from')
      if(nested&&!safeReturnHash(nested,depth+1))return undefined
    }
    return value
  }
  const object=objectPattern.exec(path)
  if(object&&validObjectId(object[2])){
    const nested=params.get('from')
    if(nested&&!safeReturnHash(nested,depth+1))return undefined
    return value
  }
  return undefined
}
export function objectHash(kind:ObjectKind,id:string,from?:string){
  if(!validObjectId(id))throw new Error('Invalid object ID')
  const origin=safeReturnHash(from)
  return `#/objects/${kind}/${id}${origin?'?from='+encodeURIComponent(origin):''}`
}
export function collectionEditHash(id:string,from?:string){
  if(!validObjectId(id))throw new Error('Invalid collection ID')
  const origin=safeReturnHash(from)
  return `#collections?edit=${id}${origin?'&from='+encodeURIComponent(origin):''}`
}
export function canonicalLegacyHash(hash:string):string|null{
  return routeParts(hash).path==='today'?'#dashboard':null
}

export function parseRoute(hash:string):ParsedRoute{
  const {path,params}=routeParts(hash)
  if(path==='today')return {page:'dashboard',date:'',query:'',sourceTab:'obsidian',detailTab:'all'}
  const match=/^\/day\/(\d{4}-\d{2}-\d{2})$/.exec(path)
  if(match&&validRouteDate(match[1])){
    const detail=params.get('view')==='detail'
    return {page:detail?'day-detail':'life',date:match[1],query:'',sourceTab:'obsidian',detailTab:detail?normalizeDetailTab(params.get('detailtab')):'all'}
  }
  if(path==='/write')return {page:'editor',date:validRouteDate(params.get('date')||'')?params.get('date')!:'',query:'',sourceTab:'obsidian',detailTab:'all',editorKind:params.get('kind')==='journal'?'journal':'capture',captureId:validObjectId(params.get('id')||'')?params.get('id')!:undefined,returnHash:safeReturnHash(params.get('from'))}
  const object=objectPattern.exec(path)
  if(object&&validObjectId(object[2]))return {page:'object',date:'',query:'',sourceTab:'obsidian',detailTab:'all',objectKind:object[1] as ObjectKind,objectId:object[2],returnHash:safeReturnHash(params.get('from'))}
  if(path==='/search'||path==='search')return {page:'search',date:'',query:params.get('q')||'',searchTypes:[...new Set((params.get('types')||'').split(',').filter(value=>/^[a-z_]{1,50}$/.test(value)))],searchFrom:validRouteDate(params.get('from')||'')?params.get('from')!:undefined,searchTo:validRouteDate(params.get('to')||'')?params.get('to')!:undefined,sourceTab:'obsidian',detailTab:'all'}
  if(path==='sources')return {page:'sources',date:'',query:'',sourceTab:params.get('tab')==='steam'?'steam':'obsidian',detailTab:'all'}
  if(path==='health'){const date=params.get('date')||'';return {page:'health',date:validRouteDate(date)?date:'',query:'',sourceTab:'obsidian',detailTab:'all'}}
  if(path==='finance'){
    const date=params.get('date')||'',recordId=params.get('record')||''
    return {page:'finance',date:'',query:'',sourceTab:'obsidian',detailTab:'all',financeTab:normalizeFinanceTab(params.get('tab')),financeDate:validRouteDate(date)?date:undefined,financeRecordId:validObjectId(recordId)?recordId:undefined,returnHash:safeReturnHash(params.get('from'))}
  }
  if(collectionEditPattern.test(path)&&validObjectId(params.get('edit')||''))return {page:'collections',date:'',query:'',sourceTab:'obsidian',detailTab:'all',editId:params.get('edit')!,returnHash:safeReturnHash(params.get('from'))}
  return {page:(legacyPages as readonly string[]).includes(path)?path as Page:'dashboard',date:'',query:'',sourceTab:'obsidian',detailTab:'all'}
}

export function searchHash(query:string='',types:string[]=[],from?:string,to?:string){
  const params=new URLSearchParams()
  if(query)params.set('q',query)
  const normalized=[...new Set(types.filter(value=>/^[a-z_]{1,50}$/.test(value)))].sort()
  if(normalized.length)params.set('types',normalized.join(','))
  if(from&&validRouteDate(from))params.set('from',from)
  if(to&&validRouteDate(to))params.set('to',to)
  const serialized=params.toString()
  return '#/search'+(serialized?'?'+serialized:'')
}

export function dayHash(date:string,view:'overview'|'detail',detailTab:DetailTab='all'){
  return `#/day/${date}?view=${view}${view==='detail'?'&detailtab='+detailTab:''}`
}

export function editorHash(kind:'capture'|'journal',date:string,id?:string,from?:string){const origin=safeReturnHash(from);return `#/write?kind=${kind}${validRouteDate(date)?'&date='+date:''}${id&&validObjectId(id)?'&id='+id:''}${origin?'&from='+encodeURIComponent(origin):''}`}
