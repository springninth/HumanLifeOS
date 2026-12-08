import type { EvidenceItem } from './knowledge-access'
export const evidenceKey = (item: {type:string;id:string;version:string}) => `${item.type}:${item.id}:${item.version}`
export const knowledgeTypeLabel = (type:string,label?:string) => label&&label!==type?label:({capture:'生活记录',journal:'人工日记',source:'日记与来源文件',source_file:'原始文件登记',daily_event:'生活活动',finance_manual_record:'手动收支',finance_ledger_event:'已整理账本',collection:'物品与足迹',memory:'长期认识',project:'项目',task:'任务',manual_activity:'手动软件与游戏',manictime:'ManicTime 前台观测',manictime_app:'软件前台观测',steam:'Steam 游戏快照',health_day:'健康日摘要'} as Record<string,string>)[type]||'已接入资料'
export const evidenceClassLabel = (value: string) => ({system_derived:'系统派生关系',system_derived_claim:'系统推断认识',system_extracted_claim:'系统整理的明确表达',source_text:'原文资料',structured_fact:'已登记事实',user_claim:'人工确认认识',observation:'观测线索',manual_fact:'人工登记事实',confirmed_memory:'人工确认认识',user_fact:'本人确认活动',manual_finance:'手动财务记录',ledger_fact:'已整理账本',registered_item:'已登记物品',human_claim:'人工确认认识',human_confirmed_claim:'本人已确认认识',project:'项目资料',task_plan:'任务与计划',manual_activity:'手填活动',foreground_observation:'前台观测线索',steam_snapshot:'快照线索',device_health_summary:'设备健康日摘要',file_metadata:'文件登记元数据'} as Record<string,string>)[value] || '资料内容'
export const dateBasisLabel = (value: string | null) => ({user_supplied:'手动指定日期',source_date:'来源日期',event_date:'发生日期',document_date:'文档日期',planned_date:'计划日期',observation_date:'观测日期',snapshot_date:'快照日期',journal_date:'日记日期',filename_date:'来源文件日期',occurred_on:'发生 / 入藏日期',activity_date:'活动日期',observation_day:'前台观测日期',snapshot_observed_at:'快照观测日期',device_observed_date:'设备记录日期（睡眠按醒来日期）',unknown:'日期未注明',file_metadata_date:'文件元数据日期（非发生日）',file_created_at:'原文件创建日期（非发生日）',source_created_at:'原件创建日期（非发生日）'} as Record<string,string>)[value || ''] || (value ? '资料自有日期' : '日期未注明')
export function evidenceAttention(item: Pick<EvidenceItem,'available'|'source_review_state'>) {
  if (!item.available) return '已删除、归档或暂不可用'
  return ['changed','upstream_changed','needs_review'].includes(item.source_review_state) ? '依据已变化，阅读时请复核' : ['missing','deleted','unavailable'].includes(item.source_review_state) ? '原依据不可用' : item.source_review_state==='unknown' ? '原依据版本尚未确认' : ''
}
export const sourceReviewLabel=(state:string)=>({current:'依据版本当前',needs_review:'依据已变化，待复核',changed:'依据已变化',upstream_changed:'上游依据已变化',unavailable:'原依据不可用',missing:'原依据不可用',deleted:'原依据已删除',unknown:'原依据版本尚未确认'} as Record<string,string>)[state]||'依据状态待核对'
export function observationRows(observations:unknown){return Array.isArray(observations)?observations.filter(value=>value&&typeof value==='object').map((value:Record<string,unknown>)=>({application:String(value.application||'未注明应用'),hour:value.hour_local!==null&&value.hour_local!==undefined?`${value.hour_local} 时`:'当天汇总',duration:value.seconds!==null&&value.seconds!==undefined?durationSeconds(value.seconds):'时长未记录'})):[]}
export function durationSeconds(value:unknown){const seconds=Math.max(0,Math.round(Number(value)||0)),hours=Math.floor(seconds/3600),minutes=Math.floor(seconds%3600/60),remaining=seconds%60;return [hours?`${hours} 小时`:'',minutes?`${minutes} 分钟`:'',remaining?`${remaining} 秒`:''].filter(Boolean).join(' ')||'0 秒'}
export function sourceFileLink(value:unknown):string|null {if(!value||typeof value!=='object')return null;const url=(value as Record<string,unknown>).read_url;return typeof url==='string'&&/^\/api\/v1\/intake\/sources\/[0-9a-f-]{36}\/download$/i.test(url)?url:null}
export function editorAssetLink(value:unknown):string|null {if(!value||typeof value!=='object')return null;const id=(value as Record<string,unknown>).id;return typeof id==='string'&&/^[0-9a-f-]{36}$/i.test(id)?`/api/v1/editor-assets/${id}/content`:null}
export const omissionLabel=(reason:string)=>({budget:'超出本次预算',unavailable:'资料当前不可用',truncated:'原文因预算截短',hourly_observations_summarized:'按应用汇总；逐小时资料仍可回读'} as Record<string,string>)[reason]||reason
export const versionLabel=(version:string)=>/^\d+$/.test(version)?`第 ${version} 版`:'固定快照版本'
export const unsupportedLabel=(value:unknown)=>typeof value==='string'?({unindexed_files:'未入索引的文件尚不可检索',file_ocr:'尚不支持独立文件全文与 OCR 检索',offline_archive:'尚未形成完整离线档案',raw_finance_consumption:'原始账单不能直接当作已发生消费',portable_archive_health_day:'可移植档案暂不包含健康日摘要'} as Record<string,string>)[value]||value:JSON.stringify(value)
const fieldLabels: Record<string,string> = {title:'名称',name:'名称',kind:'类型',amount:'金额',currency:'币种',category:'类别',event_date:'发生日期',occurred_on:'发生 / 入藏日期',planned_date:'计划日期',journal_date:'日记日期',activity_date:'活动日期',status:'状态',note:'补充说明',notes:'补充说明',claim:'本人确认的认识',description:'说明',duration_seconds:'手填时长',seconds:'前台时长',total_seconds:'当天前台时长',total_day_seconds:'当日全部应用前台时长',common_id:'软件来源编号',application:'应用',appid:'Steam App',playtime_forever_minutes:'累计游玩时长',last_played_at:'最近游玩线索',observed_at:'快照时间',account:'来源账号',account_name:'来源账号',installed:'当前安装状态',relative_path:'登记位置',batch:'来源批次',bytes:'文件大小',source_created_at:'原文件创建时间（非发生时间）',file_modified_at:'文件修改时间',file_availability:'原件核验状态',date:'设备记录日期',timezone:'时区',sleep:'睡眠摘要',heart_rate:'心率摘要',activity:'活动摘要',coverage:'数据覆盖',calculation_notes:'计算口径',allowed_metrics:'授权摘要范围'}
const healthMinutes=(value:unknown)=>durationSeconds(Math.max(0,Math.round(Number(value)||0))*60)
function healthStamp(value:unknown){if(typeof value!=='string')return String(value??'');const date=new Date(value);return Number.isNaN(date.getTime())?value:date.toLocaleString('zh-CN',{timeZone:'Asia/Shanghai',hour12:false})}
function healthObjectText(key:string,value:unknown){
  if(key==='calculation_notes')return Array.isArray(value)?value.map(String).join('；'):String(value??'')
  if(key==='allowed_metrics')return Array.isArray(value)?value.map(metric=>({sleep:'睡眠',heart_rate:'心率摘要',activity:'活动摘要'} as Record<string,string>)[String(metric)]||String(metric)).join('、'):String(value??'')
  if(!value||typeof value!=='object'||Array.isArray(value))return String(value??'')
  const item=value as Record<string,unknown>,parts:string[]=[]
  if(key==='sleep'){
    const asleep=item.total_asleep_minutes??item.time_asleep_minutes??item.asleep_minutes
    if(asleep!=null)parts.push('实际睡眠 '+healthMinutes(asleep))
    const sessions=Array.isArray(item.sessions)?item.sessions:[]
    for(const raw of sessions){if(!raw||typeof raw!=='object')continue;const session=raw as Record<string,unknown>,start=healthStamp(session.start_at),end=healthStamp(session.end_at),minutes=session.time_asleep_minutes;if(start&&end)parts.push((session.is_nap?'小睡':'睡眠')+' '+start+' 至 '+end+(minutes!=null?' · 实际睡眠 '+healthMinutes(minutes):''))}
    if(item.session_count!=null)parts.push(String(item.session_count)+' 段睡眠')
  }else if(key==='heart_rate'){
    if(item.avg_bpm!=null)parts.push('均值 '+item.avg_bpm+' 次/分')
    if(item.min_bpm!=null||item.max_bpm!=null)parts.push('范围 '+(item.min_bpm??'未记录')+'–'+(item.max_bpm??'未记录')+' 次/分')
    if(item.sample_count!=null)parts.push(String(item.sample_count)+' 个样本')
    if(item.resting_bpm!=null)parts.push('静息类型样本 '+item.resting_bpm+' 次/分')
  }else if(key==='activity'){
    if(item.steps!=null)parts.push(String(item.steps)+' 步')
    if(item.distance_m!=null)parts.push(String(item.distance_m)+' 米')
    if(item.active_kcal!=null)parts.push('活动热量 '+item.active_kcal+' 千卡')
  }else if(key==='coverage'){
    if(item.observation_count!=null)parts.push('本日包含 '+item.observation_count+' 条设备观测')
    else parts.push('本日观测数量未提供')
  }
  return parts.join('；')||'摘要字段未提供'
}
export function readableFields(fields: Record<string,unknown>) {
  return Object.entries(fields).filter(([key,value]) => key in fieldLabels && value !== null && value !== undefined && value !== '').map(([key,value]) => {
    const financialKinds: Record<string,string>={expense:'支出',income:'收入',refund:'退款',transfer:'转账',own_transfer:'本人账户互转',duplicate:'重复流水'}
    let text=typeof value==='object'?JSON.stringify(value):String(value)
    if(['sleep','heart_rate','activity','coverage','calculation_notes','allowed_metrics'].includes(key))text=healthObjectText(key,value)
    if(key==='timezone'&&value==='Asia/Shanghai')text='北京时间（Asia/Shanghai）'
    if(key==='kind')text=financialKinds[text]||({game:'游戏',software:'软件',fact:'事实',experience:'经历',preference:'偏好'} as Record<string,string>)[text]||text
    if(['duration_seconds','seconds','total_seconds','total_day_seconds'].includes(key))text=durationSeconds(value)
    if(key==='playtime_forever_minutes')text=durationSeconds(Number(value)*60)
    if(key==='installed')text=value?'已安装':'未安装'
    if(key==='bytes')text=Number(value)<1024?`${value} B`:Number(value)<1048576?`${(Number(value)/1024).toFixed(1)} KB`:`${(Number(value)/1048576).toFixed(1)} MB`
    if(key==='file_availability'&&value==='not_checked')text='元数据可读；原件尚未核验，点击下载时核对'
    if(key==='amount'&&Number.isFinite(Number(value)))text=`${Number(value).toFixed(2)}${fields.currency?' '+fields.currency:' 元'}`
    return {key,label:key==='activity_date'&&fields.total_day_seconds!=null?'前台观测日期':fieldLabels[key]!,value:text}
  })
}
