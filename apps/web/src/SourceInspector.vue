<script setup lang="ts">
import {computed, nextTick, onMounted, onUnmounted, ref, watch} from 'vue'
import {request} from './api'
import type {Item} from './api'
import MarkdownReader from './MarkdownReader.vue'

type Reference={id:string;source_id:string;batch:string;relative_path:string;sha256:string;bytes:number;source_created_at:string|null;locator:string|null;status:string}
const props=defineProps<{captureId:string;initialSourceId?:string}>()
const emit=defineEmits<{close:[];edit:[id:string]}>()
const capture=ref<Item|null>(null),references=ref<Reference[]>([]),loading=ref(true),error=ref(''),referencesError=ref('')
const selectedId=ref(''),sourceText=ref(''),sourceLoading=ref(false),sourceError=ref(''),imageError=ref(false),initialSourceError=ref('')
const sourceReadStatus=ref<Partial<Record<string,'changed'|'unavailable'>>>({})
const imageFit=ref(true),imageZoom=ref(100),imageNaturalWidth=ref(0)
const closeButton=ref<HTMLButtonElement|null>(null)
const inspectorPanel=ref<HTMLElement|null>(null)
let requestNumber=0,sourceRequest=0,returnFocus:HTMLElement|null=null,previousBodyOverflow=''
const selected=computed(()=>references.value.find(item=>item.source_id===selectedId.value)||null)
const fileName=(item:Reference)=>item.relative_path.split(/[\\/]/).filter(Boolean).at(-1)||'原始文件'
const image=(item:Reference)=>/\.(jpe?g|png|webp|gif)$/i.test(item.relative_path)
const readable=(item:Reference)=>/\.(md|markdown|txt)$/i.test(item.relative_path)
const url=(item:Reference,kind:'download'|'preview')=>'/api/v1/intake/sources/'+encodeURIComponent(item.source_id)+'/'+kind
const effectiveStatus=(item:Reference)=>sourceReadStatus.value[item.source_id]||item.status
const status=(item:Reference)=>effectiveStatus(item)==='verified'?'当前原件已核验':effectiveStatus(item)==='changed'?'原件内容已改变':effectiveStatus(item)==='missing'?'原件当前不可读取':effectiveStatus(item)==='cached'?'仅有缓存，未核验当前原件':'当前原件无法确认可读取'
const size=(bytes:number)=>bytes<1024?bytes+' B':bytes<1048576?(bytes/1024).toFixed(1)+' KB':(bytes/1048576).toFixed(1)+' MB'
const when=(value:string)=>new Date(value).toLocaleString('zh-CN')
async function load(){
  const n=++requestNumber
  sourceRequest++
  loading.value=true;error.value='';referencesError.value='';initialSourceError.value='';capture.value=null;references.value=[];sourceReadStatus.value={};selectedId.value='';sourceText.value='';sourceLoading.value=false;sourceError.value='';imageError.value=false
  const results=await Promise.allSettled([request<{item:Item}>('/captures/'+encodeURIComponent(props.captureId)),request<{items:Reference[]}>('/intake/captures/'+encodeURIComponent(props.captureId)+'/references')])
  if(n!==requestNumber)return
  if(results[0].status==='fulfilled')capture.value=results[0].value.item
  else error.value=(results[0].reason as Error).message||'记录读取失败。'
  if(results[1].status==='fulfilled')references.value=results[1].value.items
  else referencesError.value=(results[1].reason as Error).message||'来源关联读取失败。'
  if(props.initialSourceId){
    if(references.value.some(item=>item.source_id===props.initialSourceId))void selectSource(props.initialSourceId)
    else if(!referencesError.value)initialSourceError.value='此原件不属于当前记录，或关联已不存在。'
  }
  loading.value=false
}
async function selectSource(id:string){
  const n=++sourceRequest
  selectedId.value=id;sourceText.value='';sourceError.value='';imageError.value=false;sourceLoading.value=false;imageFit.value=true;imageZoom.value=100;imageNaturalWidth.value=0
  const item=references.value.find(reference=>reference.source_id===id)
  if(!item||effectiveStatus(item)!=='verified'||!readable(item))return
  if(item.bytes>2_000_000){sourceError.value='原件超过 2 MB，请下载后阅读。';return}
  sourceLoading.value=true
  try{
    const response=await fetch(url(item,'download'),{signal:AbortSignal.timeout(30000)})
    if(!response.ok){
      const body=await response.json().catch(()=>null) as {code?:string;message?:string}|null
      if(n===sourceRequest)sourceReadStatus.value={...sourceReadStatus.value,[id]:body?.code==='SOURCE_CHANGED'?'changed':'unavailable'}
      throw new Error(body?.message||'原件读取失败（'+response.status+'）。')
    }
    const value=await response.text()
    if(n===sourceRequest)sourceText.value=value
  }catch(e){if(n===sourceRequest){if(!sourceReadStatus.value[id])sourceReadStatus.value={...sourceReadStatus.value,[id]:'unavailable'};sourceError.value=(e as Error).message}}
  finally{if(n===sourceRequest)sourceLoading.value=false}
}
function close(){emit('close')}
function switchView(event:Event){
  const id=(event.target as HTMLSelectElement).value
  if(id)void selectSource(id)
  else{sourceRequest++;selectedId.value='';sourceText.value='';sourceError.value=''}
  void nextTick(()=>{if(inspectorPanel.value)inspectorPanel.value.scrollTop=0})
}
function onImageLoad(event:Event){imageNaturalWidth.value=(event.target as HTMLImageElement).naturalWidth}
function onImageError(id:string){if(selectedId.value!==id)return;imageError.value=true;sourceReadStatus.value={...sourceReadStatus.value,[id]:'unavailable'};sourceError.value='图片预览读取失败；当前原件无法确认可读取。'}
function onKeydown(event:KeyboardEvent){
  if(event.key==='Escape'){event.preventDefault();close();return}
  if(event.key!=='Tab')return
  const dialog=document.querySelector<HTMLElement>('.source-inspector')
  const nodes=Array.from(dialog?.querySelectorAll<HTMLElement>('button:not([disabled]),select:not([disabled]),a[href],summary,[tabindex]:not([tabindex="-1"])')||[]).filter(node=>node.getClientRects().length>0)
  if(!nodes.length)return
  const first=nodes[0],last=nodes[nodes.length-1]
  if(event.shiftKey&&document.activeElement===first){event.preventDefault();last.focus()}
  else if(!event.shiftKey&&document.activeElement===last){event.preventDefault();first.focus()}
}
onMounted(()=>{returnFocus=document.activeElement instanceof HTMLElement?document.activeElement:null;previousBodyOverflow=document.body.style.overflow;document.body.style.overflow='hidden';document.addEventListener('keydown',onKeydown);void nextTick(()=>closeButton.value?.focus())})
onUnmounted(()=>{requestNumber++;sourceRequest++;document.body.style.overflow=previousBodyOverflow;document.removeEventListener('keydown',onKeydown);void nextTick(()=>returnFocus?.isConnected&&returnFocus.focus())})
watch(()=>props.captureId,load,{immediate:true})
watch(()=>props.initialSourceId,id=>{initialSourceError.value='';if(!id){selectedId.value='';sourceRequest++;return}if(references.value.some(item=>item.source_id===id))void selectSource(id);else if(!loading.value&&!referencesError.value)initialSourceError.value='此原件不属于当前记录，或关联已不存在。'})
</script>

<template>
  <div class="inspector-shade" @click.self="close">
    <aside ref="inspectorPanel" class="source-inspector" role="dialog" aria-modal="true" aria-labelledby="inspector-title">
      <header class="inspector-header"><div><small>只读 · 来源阅读</small><h2 id="inspector-title">{{capture?.source_label||'记录与来源'}}</h2></div><button ref="closeButton" type="button" class="inspector-close" aria-label="关闭来源阅读" @click="close">关闭 ✕</button><label v-if="capture" class="inspector-picker">选择关联原件<select :value="selectedId" aria-label="选择关联原件" @change="switchView"><option value="">记录内容</option><option v-for="item in references" :key="item.id" :value="item.source_id">{{fileName(item)}} · {{status(item)}}</option></select></label></header>
      <div class="inspector-body">
        <p v-if="loading">正在读取记录与关联来源…</p>
        <p v-if="error" role="alert" class="inspector-warning">记录读取失败：{{error}}</p>
        <template v-if="capture"><div class="inspector-summary"><span>{{capture.occurred_on||'未指定归属日期'}}</span><span>{{capture.deleted_at?'已移入回收站':'已保存的记录'}}</span></div>
          <p v-if="initialSourceError" role="alert" class="inspector-warning">{{initialSourceError}}</p>
          <section v-if="!selectedId" aria-label="记录内容"><MarkdownReader :source="capture.content||''" empty="没有记录内容。" :show-source="false" :hide-technical-metadata="true"/><div class="inspector-actions"><button v-if="!capture.deleted_at" type="button" @click="emit('edit',capture.id)">编辑这条记录</button></div></section>
          <section v-else-if="selected" aria-label="原件阅读"><button type="button" class="inspector-back" @click="selectedId='';sourceRequest++">← 返回记录内容</button><h3>{{fileName(selected)}}</h3><p :class="effectiveStatus(selected)==='verified'?'inspector-ok':'inspector-warning'">{{status(selected)}}</p><p v-if="sourceError" role="alert" class="inspector-warning">{{sourceError}}</p><template v-if="effectiveStatus(selected)==='verified'"><p v-if="sourceLoading">正在读取原件…</p><MarkdownReader v-if="readable(selected)&&!sourceLoading&&!sourceError" :source="sourceText" :show-source="false"/><template v-if="image(selected)"><div class="inspector-image-tools"><button type="button" @click="imageFit=true">适应窗口</button><button type="button" @click="imageFit=false;imageZoom=100">100%</button><button type="button" :disabled="imageFit||imageZoom<=100" @click="imageZoom=Math.max(100,imageZoom-50)">缩小</button><button type="button" :disabled="imageZoom>=400" @click="imageFit=false;imageZoom=Math.min(400,imageZoom+50)">放大</button><span v-if="!imageFit">{{imageZoom}}%</span></div><div class="inspector-image-viewport"><img v-if="!imageError" class="inspector-image" :style="{width:imageFit||!imageNaturalWidth?'auto':Math.round(imageNaturalWidth*imageZoom/100)+'px',maxWidth:imageFit?'100%':'none',maxHeight:imageFit?'75vh':'none'}" :src="url(selected,'preview')" :alt="fileName(selected)" @load="onImageLoad" @error="onImageError(selected.source_id)"/></div></template><p v-if="!readable(selected)&&!image(selected)">此格式可下载后用本机应用打开。</p><a :href="url(selected,'download')" class="inspector-download">下载原件</a></template><p v-else>当前无法确认原件内容，请核对来源文件。</p></section>
          <details class="inspector-files"><summary>关联文件 · {{references.length}} 项</summary><p v-if="referencesError" role="alert" class="inspector-warning">来源关联读取失败：{{referencesError}}</p><p v-else-if="!references.length">{{capture.source_label?'有来源标记，尚无可阅读的关联原件。':'尚无关联原件。'}}</p><div v-for="item in references" :key="item.id" class="inspector-file"><div><strong>{{fileName(item)}}</strong><small>{{status(item)}} · {{size(item.bytes)}}</small></div><button type="button" @click="selectSource(item.source_id);inspectorPanel?.scrollTo(0,0)">{{selectedId===item.source_id?'正在阅读':'查看原件'}}</button></div></details>
          <details class="inspector-technical"><summary>来源与版本信息</summary><dl><dt>记录版本</dt><dd>{{capture.revision}}</dd><dt>日期依据</dt><dd>{{capture.date_basis==='source_date'?'来源日期':capture.date_basis==='user_supplied'?'手动指定':'未指定'}}</dd><dt>创建时间</dt><dd>{{when(capture.created_at)}}</dd></dl><div v-for="item in references" :key="item.id"><strong>{{fileName(item)}}</strong><dl><dt>批次</dt><dd>{{item.batch}}</dd><dt>位置</dt><dd>{{item.relative_path}}</dd><dt>定位</dt><dd>{{item.locator||'无'}}</dd><dt>SHA-256</dt><dd>{{item.sha256}}</dd><dt>来源记录时间</dt><dd>{{item.source_created_at?when(item.source_created_at):'未记录'}}</dd></dl></div></details>
        </template>
      </div>
    </aside>
  </div>
</template>

<style scoped>
.inspector-shade{position:fixed;inset:0;z-index:100;background:var(--overlay);display:flex;justify-content:flex-end}.source-inspector{box-sizing:border-box;width:min(900px,92vw);height:100%;overflow-y:auto;background:var(--warning-bg);box-shadow:var(--shadow-md);color:var(--ink)}.inspector-header{position:sticky;top:0;z-index:2;background:var(--warning-bg);border-bottom:1px solid var(--line);display:grid;grid-template-columns:minmax(0,1fr) auto;align-items:center;gap:12px 16px;padding:20px 28px}.inspector-header small{color:var(--ink-3)}.inspector-header h2{font-size:var(--text-21);margin:5px 0 0;overflow-wrap:anywhere}.inspector-picker{grid-column:1/-1;display:flex;align-items:center;gap:12px;font-size:var(--text-xs);color:var(--ink-2)}.inspector-picker select{box-sizing:border-box;flex:1;min-width:0;max-width:100%;padding:8px 10px;border:1px solid var(--line-strong);border-radius:var(--radius-sm);background:var(--surface);color:var(--ink);font:inherit}.inspector-close,.inspector-back,.inspector-actions button,.inspector-file button,.inspector-tabs button{border:1px solid var(--line-strong);background:var(--surface);border-radius:var(--radius-sm);padding:8px 12px;color:var(--ink);cursor:pointer}.inspector-body{padding:26px 32px 70px;line-height:1.75}.inspector-summary{display:flex;flex-wrap:wrap;gap:8px;margin-bottom:18px}.inspector-summary span{background:var(--surface-3);border-radius:var(--radius-xl);padding:4px 12px;font-size:var(--text-xs)}.inspector-tabs{display:flex;gap:8px;border-bottom:1px solid var(--line);margin-bottom:22px;padding-bottom:10px}.inspector-tabs .active{background:var(--accent);color:var(--on-dark)}.inspector-actions{margin:24px 0}.inspector-files{border-top:1px solid var(--line);margin-top:30px;padding-top:14px}.inspector-files summary{font-size:var(--text-md);font-weight:600;color:var(--ink);cursor:pointer}.inspector-files h3{font-size:var(--text-lg)}.inspector-files h3 small{color:var(--ink-3)}.inspector-file{border-top:1px solid var(--line);padding:12px 0;display:flex;justify-content:space-between;align-items:center;gap:15px}.inspector-file strong,.inspector-file small{display:block;overflow-wrap:anywhere}.inspector-file small{font-size:var(--text-xs);color:var(--ink-2)}.inspector-file button:disabled{opacity:.5;cursor:default}.inspector-warning{color:var(--danger)}.inspector-ok{color:var(--ink-2)}.inspector-image-tools{display:flex;flex-wrap:wrap;gap:7px;margin:12px 0}.inspector-image-tools button{border:1px solid var(--line-strong);background:var(--surface);border-radius:var(--radius-sm);padding:6px 9px;color:var(--ink);cursor:pointer}.inspector-image-tools button:disabled{opacity:.5;cursor:default}.inspector-image-viewport{overflow:auto;max-height:78vh;border:1px solid var(--line);background:var(--surface-2)}.inspector-image{object-fit:contain;display:block;margin:auto}.inspector-download{display:inline-block;margin:12px 0;color:var(--ink)}.inspector-technical{margin-top:30px;border-top:1px solid var(--line);padding-top:14px;font-size:var(--text-xs);color:var(--ink-2);overflow-wrap:anywhere}.inspector-technical summary{cursor:pointer}.inspector-technical dl{display:grid;grid-template-columns:100px minmax(0,1fr);gap:4px 12px}.inspector-technical dd{margin:0}.inspector-back{margin-bottom:8px}@media(max-width:680px){.source-inspector{width:100vw}.inspector-header{padding:15px 18px}.inspector-body{padding:18px 18px 60px}.inspector-header h2{font-size:var(--text-xl)}.inspector-file{align-items:flex-start}}
</style>
