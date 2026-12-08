<script setup lang="ts">
import {computed,nextTick,ref,watch,onMounted,onUnmounted} from 'vue'
import {request,mutate} from './api'
import Icon from './Icon.vue'
import MarkdownReader from './MarkdownReader.vue'
export type SourceNote={id:string;revision:number;title:string;relative_path:string;document_date:string|null;body?:string;preview?:string;characters:number}
type Evidence={id?:string;reference:string;title:string;text:string;label:string;source_type:string;finance_group_id?:string;finance_batch_id?:string;review_flags?:string[];event_dates?:string[];review?:{status:string;notes:string;revision:number};review_reference?:string;review_stale?:boolean}
type FinanceDay={date:string;group_count:number;ambiguous_count:number}
const props=defineProps<{cursor:number;initialId?:string;dayDate?:string;financeBatch?:string;daySeed?:number}>()
const emit=defineEmits<{write:[date:string];collect:[source:SourceNote];history:[id:string];financeSource:[group:string,batch:string];exitSource:[]}>()
const notes=ref<SourceNote[]>([]), selected=ref<SourceNote|null>(null),q=ref(''),offset=ref(0),total=ref(0),error=ref(''),busy=ref(false),dayLoading=ref(false)
const mode=ref<'library'|'day'>('library'),date=ref(new Date().toLocaleDateString('sv-SE')),financeBatch=ref('')
const readerVisible=ref(false),readerLoading=ref(false),readerError=ref(''),readerElement=ref<HTMLElement|null>(null),readerHeading=ref<HTMLElement|null>(null),sourceList=ref<HTMLElement|null>(null)
const selectedIndex=computed(()=>notes.value.findIndex(note=>note.id===selected.value?.id))
const canPrevious=computed(()=>selectedIndex.value>=0&&(selectedIndex.value>0||offset.value>0))
const canNext=computed(()=>selectedIndex.value>=0&&(selectedIndex.value<notes.value.length-1||offset.value+notes.value.length<total.value))
const status=ref<{state:string;message:string;paused?:boolean;revision?:number;last_scan?:string;last_error?:string;scope?:string;scanned?:number;changed?:number}>({state:'waiting',message:'读取日记目录…'})
const evidence=ref<Evidence[]>([]),financeDays=ref<FinanceDay[]>([]),coverage=ref<{from:string|null;to:string|null;total_days:number}>({from:null,to:null,total_days:0}),coverageKey=ref(''),financeMeta=ref<{batch_id:string;total:number;shown:number;truncated:boolean}|null>(null),financeBatches=ref<{id:string;source_batch:string}[]>([])
let generation=0,dayGeneration=0,detailGeneration=0,timer:ReturnType<typeof setTimeout>,poll:ReturnType<typeof setInterval>
const coverageCache=new Map<string,{items:FinanceDay[];coverage:{from:string|null;to:string|null;total_days:number}}>()
async function load(refreshSelected=true){
  const gen=++generation
  try{const result=await request<{items:SourceNote[];total:number;status:typeof status.value}>(`/sources?q=${encodeURIComponent(q.value)}&offset=${offset.value}`);if(gen!==generation)return;notes.value=result.items;total.value=result.total;status.value=result.status;error.value='';if(selected.value&&refreshSelected)await select(selected.value.id)}catch(e){if(gen===generation)error.value=(e as Error).message}
}
async function loadFinanceBatches(){try{financeBatches.value=(await request<{items:{id:string;source_batch:string}[]}>('/finance/batches')).items}catch{/* 日记仍可在没有账单服务时使用 */}}
async function select(id:string){const gen=++detailGeneration;readerLoading.value=true;readerError.value='';try{const result=await request<{item:SourceNote}>('/sources/'+id);if(gen===detailGeneration)selected.value=result.item}catch(e){if(gen===detailGeneration){selected.value=null;readerError.value=(e as Error).message}}finally{if(gen===detailGeneration)readerLoading.value=false}}
async function openNote(id:string){
  mode.value='library'
  readerVisible.value=true
  await select(id)
  await nextTick()
  readerElement.value?.scrollIntoView({block:'start'})
  readerHeading.value?.focus({preventScroll:true})
}
function showList(){
  readerVisible.value=false
  emit('exitSource')
  void nextTick(()=>{sourceList.value?.scrollIntoView({block:'start'});sourceList.value?.querySelector<HTMLElement>('.source-search input')?.focus({preventScroll:true})})
}
async function adjacentNote(step:-1|1){
  const index=selectedIndex.value+step
  if(index>=0&&index<notes.value.length){await openNote(notes.value[index]!.id);return}
  if(!((step===-1&&offset.value>0)||(step===1&&offset.value+notes.value.length<total.value)))return
  offset.value+=step*100
  await load(false)
  const next=step===-1?notes.value.at(-1):notes.value[0]
  if(next)await openNote(next.id)
}
async function scan(){busy.value=true;try{await request('/vault/scan',{method:'POST'});await load()}catch(e){await load();error.value=(e as Error).message}finally{busy.value=false}}
async function toggle(){busy.value=true;try{await mutate('/vault/control','PUT',{paused:!status.value.paused},status.value.revision);await load()}catch(e){await load();error.value=(e as Error).message}finally{busy.value=false}}
function dayUrl(){const p=new URLSearchParams({date:date.value});if(financeBatch.value)p.set('finance_batch',financeBatch.value);return '/context/day?'+p}
function clearCoverage(){financeDays.value=[];coverage.value={from:null,to:null,total_days:0};coverageKey.value=''}
async function loadCoverage(gen:number){const batch=financeBatch.value;if(!batch){clearCoverage();return}const key=batch+'|'+props.cursor, cached=coverageCache.get(key);if(cached){if(gen===dayGeneration&&batch===financeBatch.value){financeDays.value=cached.items;coverage.value=cached.coverage;coverageKey.value=key}return}try{const result=await request<{items:FinanceDay[];from:string|null;to:string|null;total_days:number}>('/finance/days?batch='+encodeURIComponent(batch));const value={items:result.items,coverage:{from:result.from,to:result.to,total_days:result.total_days}};coverageCache.set(key,value);if(gen===dayGeneration&&batch===financeBatch.value){financeDays.value=value.items;coverage.value=value.coverage;coverageKey.value=key}}catch(e){if(gen===dayGeneration)error.value=(e as Error).message}}
async function loadDay(){const gen=++dayGeneration;if(!/^\d{4}-\d{2}-\d{2}$/.test(date.value)){evidence.value=[];financeMeta.value=null;clearCoverage();error.value='请选择有效日期。';dayLoading.value=false;return}dayLoading.value=true;evidence.value=[];financeMeta.value=null;const expectedCoverageKey=financeBatch.value?financeBatch.value+'|'+props.cursor:'';if(coverageKey.value!==expectedCoverageKey)clearCoverage();try{const result=await request<{evidence:Evidence[];finance?:typeof financeMeta.value}>(dayUrl());if(gen===dayGeneration){evidence.value=result.evidence;financeMeta.value=result.finance||null;error.value='';void loadCoverage(gen)}}catch(e){if(gen===dayGeneration)error.value=(e as Error).message}finally{if(gen===dayGeneration)dayLoading.value=false}}
function changeDate(next:string){date.value=next;void loadDay()}
function adjacentData(step:-1|1){const dates=financeDays.value.map(x=>x.date).sort();const candidates=dates.filter(d=>step<0?d<date.value:d>date.value);const target=step<0?candidates.at(-1):candidates[0];if(target)changeDate(target)}
function financeSummary(item:Evidence){return item.text.length>260?item.text.slice(0,260)+'…':item.text}
function search(){offset.value=0;clearTimeout(timer);timer=setTimeout(load,250)}
watch(()=>props.cursor,()=>{coverageCache.clear();void load();if(mode.value==='day')void loadDay()})
watch(mode,value=>{if(value==='day'){readerVisible.value=false;void loadDay()}else void load()})
watch(()=>props.initialId,id=>{if(id)void openNote(id)})
watch([()=>props.dayDate,()=>props.financeBatch,()=>props.daySeed],([selected,batch])=>{if(!selected)return;date.value=selected;financeBatch.value=batch||'';mode.value='day';void loadDay()},{immediate:true})
onMounted(()=>{if(props.initialId)void openNote(props.initialId);void load(false);void loadFinanceBatches();poll=setInterval(()=>{if(!document.hidden)void load()},60000)})
onUnmounted(()=>{clearTimeout(timer);clearInterval(poll)})
</script>
<template>
  <div v-if="!props.initialId||!readerVisible" class="module-toolbar"><div class="view-switch"><button :class="{selected:mode==='library'}" @click="mode='library'">已有日记</button><button :class="{selected:mode==='day'}" @click="mode='day'">每日素材</button></div><button class="secondary" @click="emit('write',mode==='day'?date:new Date().toLocaleDateString('sv-SE'))"><Icon name="edit" :size="15"/>写日记</button></div>
  <p v-if="error" role="alert" class="error-banner">{{error}}</p>
  <div v-if="mode==='library'">
    <details v-if="!props.initialId||!readerVisible" class="source-maintenance">
      <summary><Icon name="refresh" :size="16"/> 原文资料维护 <span>{{status.state==='ready'?'已接入':status.message}}</span></summary>
      <div class="source-status"><span>{{status.message}}<small v-if="status.last_scan">最近读取 {{new Date(status.last_scan).toLocaleString('zh-CN')}}</small></span><div class="reader-actions"><button class="text-button" :disabled="busy||status.state==='disabled'||!status.revision" @click="toggle">{{status.paused?'恢复自动读取':'暂停自动读取'}}</button><button class="secondary" :disabled="busy||status.state==='disabled'" @click="scan">{{busy?'处理中…':'立即检查一次'}}</button></div></div>
      <p v-if="status.scope">{{status.scope}}</p><p v-if="status.scanned!==undefined">上次读取 {{status.scanned}} 篇，更新 {{status.changed}} 篇。</p><p v-if="status.last_error">{{status.last_error}}</p>
    </details>
    <div class="library-grid" :class="{'reader-active':readerVisible}">
      <section ref="sourceList" class="panel source-list"><div class="source-search"><Icon name="search" :size="16"/><input v-model="q" aria-label="搜索已有日记" placeholder="搜索已有日记" @input="search"/><small>{{total}} 篇</small></div>
        <button v-for="note in notes" :key="note.id" :class="['source-note',{chosen:selected?.id===note.id}]" @click="openNote(note.id)"><strong>{{note.title}}<span v-if="note.document_date&&note.document_date>new Date().toLocaleDateString('sv-SE')" class="pill paused">未来日期</span></strong><p>{{note.preview||'空白日记'}}</p><small>{{note.document_date||'未标注日期'}} · {{note.characters}} 字</small></button>
        <div v-if="!notes.length" class="empty"><p>{{q?'没有匹配的日记':'日记将在读取完成后出现在这里。'}}</p></div>
        <div v-if="total>100" class="pagination"><button :disabled="offset===0" @click="offset-=100;load()">上一页</button><span>{{offset+1}}–{{Math.min(offset+100,total)}}</span><button :disabled="offset+100>=total" @click="offset+=100;load()">下一页</button></div>
      </section>
      <article ref="readerElement" class="panel source-reader">
        <template v-if="selected">
          <div class="source-reader-navigation"><button class="source-back-list text-button" type="button" @click="showList">查看原文列表</button></div>
          <header class="source-reader-head">
            <div><p class="source-reader-kicker">{{selected.document_date||'日记原文'}} · 第 {{selected.revision}} 版</p><h2 ref="readerHeading" tabindex="-1">{{selected.title}}</h2></div>
            <nav class="source-neighbors" aria-label="阅读相邻日记"><button class="text-button" type="button" :disabled="!canPrevious" @click="adjacentNote(-1)">‹ 上一篇</button><button class="text-button" type="button" :disabled="!canNext" @click="adjacentNote(1)">下一篇 ›</button></nav>
          </header>
          <div class="source-prose"><MarkdownReader :source="selected.body" empty="这篇日记目前没有正文。"/></div>
          <div class="source-reading-footer">
            <button class="secondary" @click="emit('collect',selected)">关联物品或足迹</button>
            <details class="source-file-details"><summary>原始文件与修订</summary><p>{{selected.relative_path}}</p><p v-if="selected.document_date&&selected.document_date>new Date().toLocaleDateString('sv-SE')">原文件日期在未来，原样保留。</p><button class="text-button" @click="emit('history',selected.id)">查看修订历史</button></details>
          </div>
        </template>
        <div v-else class="empty"><Icon name="book" :size="30"/><h3 v-if="readerLoading" role="status">正在读取原文…</h3><h3 v-else-if="readerError" role="alert">原文读取失败：{{readerError}}</h3><h3 v-else>选择日记阅读</h3></div></article>
    </div>
  </div>
  <div v-else><div class="module-toolbar day-toolbar"><label>哪一天 <input v-model="date" aria-label="素材日期" type="date" @change="loadDay"/></label><button class="text-button" :disabled="!financeDays.some(d=>d.date<date)" @click="adjacentData(-1)">上一有数据日</button><button class="text-button" :disabled="!financeDays.some(d=>d.date>date)" @click="adjacentData(1)">下一有数据日</button><span class="pill">{{dayLoading?'读取素材…':'自动汇集 · '+evidence.length+' 条素材'}}</span></div><div class="module-toolbar"><label>账单线索批次 <select v-model="financeBatch" aria-label="账单线索批次" @change="loadDay"><option value="">不显示账单线索</option><option v-for="batch in financeBatches" :key="batch.id" :value="batch.id">{{batch.source_batch}}</option></select></label><button v-if="coverage.to" class="secondary" @click="changeDate(coverage.to!)">最近可用 {{coverage.to}}</button></div><p v-if="financeBatch" class="inline-note">账单覆盖 {{coverage.from||'—'}} 至 {{coverage.to||'—'}}，共 {{coverage.total_days}} 天。当前日有 {{financeDays.find(d=>d.date===date)?.group_count||0}} 组账单线索，其中 {{financeDays.find(d=>d.date===date)?.ambiguous_count||0}} 组存在日期歧义。</p><p v-if="financeMeta" class="inline-note">本日显示 {{financeMeta.shown}} / {{financeMeta.total}} 条账单线索{{financeMeta.truncated?'；为保持页面可读，剩余线索未展开。':''}}</p><p class="inline-note">已有日记、随手记、已完成任务和登记条目自动汇到同一天。支付记录不等于经历确认；账单在这里只是待核对线索，不会写入日记或收支统计。</p><article v-for="item in evidence" :key="item.reference" :class="['panel','evidence-card',{financeEvidence:item.source_type==='finance_observation'}]"><div class="section-heading"><h2>{{item.title}}</h2><span class="pill">{{item.label}}</span></div><p class="preserve">{{item.source_type==='finance_observation'?financeSummary(item):item.text||'此条目没有额外说明。'}}</p><p v-if="item.review_flags?.length" class="inline-note">待核对：{{item.review_flags.join('、')}}</p><div v-if="item.review" class="inline-note"><strong>核对进度：{{item.review_stale?'规则更新，待重新核对':({pending:'待核对',deferred:'暂缓',reviewed:'已核对'} as Record<string,string>)[item.review.status]}} · v{{item.review.revision}}</strong><p class="preserve">{{item.review.notes||'未填写备注'}}</p><small>核对记录不改变原始账单，也不代表已计入正式收支。</small><details><summary>核对来源与版本</summary><code>{{item.review_reference}}</code></details></div><div v-if="item.source_type==='finance_observation'" class="reader-actions"><button class="text-button" @click="item.finance_group_id&&item.finance_batch_id&&emit('financeSource',item.finance_group_id,item.finance_batch_id)">查看账单来源</button></div><details v-if="item.source_type!=='finance_observation'"><summary>来源与版本</summary><code>{{item.reference}}</code></details></article><div v-if="!evidence.length&&!dayLoading" class="empty panel"><h3>这一天还没有接入的素材</h3><p>后续将继续接入活动记录、语音、照片与票据；这里不会补写不存在的经历。</p></div></div>
</template>
