import assert from 'node:assert/strict'
import test from 'node:test'
import {knowledgeTypeLabel,evidenceClassLabel,dateBasisLabel,evidenceAttention,readableFields,observationRows,sourceFileLink,editorAssetLink,sourceReviewLabel} from './knowledge-display.ts'
test('all actual supported backend types have human labels even when capability label is raw type',()=>{
  for(const type of ['capture','journal','source','source_file','daily_event','finance_manual_record','finance_ledger_event','collection','memory','project','task','manual_activity','manictime','manictime_app','steam','health_day'])assert.notEqual(knowledgeTypeLabel(type,type),type)
  assert.equal(knowledgeTypeLabel('capture','用户的记录'),'用户的记录')
})
test('actual backend evidence classes and date bases preserve meaning in Chinese',()=>{
  assert.equal(evidenceClassLabel('foreground_observation'),'前台观测线索');assert.equal(evidenceClassLabel('human_claim'),'人工确认认识')
  assert.equal(evidenceClassLabel('ledger_fact'),'已整理账本');assert.equal(dateBasisLabel('planned_date'),'计划日期')
  assert.equal(dateBasisLabel('snapshot_observed_at'),'快照观测日期');assert.equal(dateBasisLabel('unknown'),'日期未注明')
  assert.equal(dateBasisLabel('device_observed_date'),'设备记录日期（睡眠按醒来日期）')
  assert.equal(evidenceClassLabel('device_health_summary'),'设备健康日摘要')
  assert.equal(dateBasisLabel('file_created_at'),'原文件创建日期（非发生日）')
})
test('health day summary fields use human labels and avoid raw nested JSON',()=>{
  const fields=readableFields({date:'2026-10-28',timezone:'Asia/Shanghai',sleep:{total_asleep_minutes:435,sessions:[{start_at:'2026-10-27T23:10:00Z',end_at:'2026-10-28T06:25:00Z',time_asleep_minutes:435}]},heart_rate:{avg_bpm:72,sample_count:18,min_bpm:55,max_bpm:110,samples:[{bpm:72}]},activity:{steps:5400,distance_m:3800},coverage:{observation_count:35},allowed_metrics:['sleep','activity'],calculation_notes:['样本算术平均','缺失不补零'],source_refs:[{id:'private'}]})
  assert.equal(fields.find(item=>item.key==='sleep').value,'实际睡眠 7 小时 15 分钟；睡眠 2026/10/28 07:10:00 至 2026/10/28 14:25:00 · 实际睡眠 7 小时 15 分钟')
  assert.equal(fields.find(item=>item.key==='heart_rate').value,'均值 72 次/分；范围 55–110 次/分；18 个样本')
  assert.equal(fields.find(item=>item.key==='activity').value,'5400 步；3800 米')
  assert.equal(fields.find(item=>item.key==='coverage').value,'本日包含 35 条设备观测')
  assert.equal(fields.find(item=>item.key==='allowed_metrics').value,'睡眠、活动摘要')
  assert.equal(fields.find(item=>item.key==='calculation_notes').value,'样本算术平均；缺失不补零')
  assert.equal(fields.some(item=>item.key==='source_refs'),false)
})
test('actual top-level grouped observations and metadata-only files remain explicit',()=>{
  assert.deepEqual(observationRows([{application:'浏览器',common_id:'app',seconds:120}]),[{application:'浏览器',hour:'当天汇总',duration:'2 分钟'}])
  const fields=readableFields({relative_path:'归档/资料.pdf',bytes:2048,file_availability:'not_checked',source_created_at:'2026-10-13T08:00:00Z'})
  assert.equal(fields.find(item=>item.key==='bytes').value,'2.0 KB')
  assert.equal(fields.find(item=>item.key==='source_created_at').label,'原文件创建时间（非发生时间）')
  assert.ok(fields.find(item=>item.key==='file_availability').value.includes('原件尚未核验'))
  assert.equal(evidenceClassLabel('file_metadata'),'文件登记元数据')
})
test('ManicTime and Steam real field names render duration and applications instead of only JSON',()=>{
  const observations=observationRows([{application:'VS Code',hour_local:9,seconds:3670},{application:'浏览器',hour_local:10,seconds:null}])
  assert.deepEqual(observations,[{application:'VS Code',hour:'9 时',duration:'1 小时 1 分钟 10 秒'},{application:'浏览器',hour:'10 时',duration:'时长未记录'}])
  const fields=readableFields({name:'游戏',account_name:'账号',playtime_forever_minutes:90,last_played_at:'2026-10-13T09:00:00Z',total_seconds:3600})
  assert.equal(fields.find(item=>item.key==='playtime_forever_minutes').value,'1 小时 30 分钟')
  assert.equal(fields.find(item=>item.key==='total_seconds').value,'1 小时')
  assert.ok(fields.some(item=>item.key==='last_played_at'))
})
test('application foreground evidence shows the observed date and both duration scopes',()=>{
  assert.equal(knowledgeTypeLabel('manictime_app'),'软件前台观测')
  const fields=readableFields({title:'写作软件',activity_date:'2026-10-28',common_id:7,seconds:3000,total_day_seconds:5400,source_id:'local',source_version:'v1'})
  assert.equal(fields.find(item=>item.key==='activity_date').label,'前台观测日期')
  assert.equal(fields.find(item=>item.key==='seconds').value,'50 分钟')
  assert.equal(fields.find(item=>item.key==='total_day_seconds').value,'1 小时 30 分钟')
  assert.ok(!fields.some(item=>['source_id','source_version'].includes(item.key)))
})
test('missing amounts are omitted, observation seconds stay separate from finances',()=>{
  assert.ok(!readableFields({amount:null}).some(item=>item.key==='amount'))
  assert.equal(readableFields({amount:'20.00',kind:'refund'})[1].value,'退款')
})
test('only known local file endpoints become actionable download links',()=>{
  const id='975e161a-d538-4ab6-915f-570ed053bdc7'
  assert.equal(sourceFileLink({read_url:`/api/v1/intake/sources/${id}/download`}),`/api/v1/intake/sources/${id}/download`)
  assert.equal(sourceFileLink({read_url:'javascript:alert(1)'}),null)
  assert.equal(sourceFileLink({read_url:'https://external.example/file'}),null)
  assert.equal(editorAssetLink({id}),`/api/v1/editor-assets/${id}/content`)
})
test('available record with stale, unknown or unavailable upstream is not silently current',()=>{
  assert.equal(evidenceAttention({available:true,source_review_state:'unavailable'}),'原依据不可用')
  assert.equal(evidenceAttention({available:true,source_review_state:'unknown'}),'原依据版本尚未确认')
  assert.equal(sourceReviewLabel('needs_review'),'依据已变化，待复核')
})
