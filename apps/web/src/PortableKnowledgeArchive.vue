<script setup lang="ts">
import {computed,onBeforeUnmount,onMounted,ref,watch} from 'vue'
import {listKnowledgeArchives,readKnowledgeArchive,submitKnowledgeArchive,type ArchivePending,type KnowledgeArchiveJob,type KnowledgeArchiveOptions} from './knowledge-archives'
const props=defineProps<{active:boolean}>()
const includeArchived=ref(false),includeDeleted=ref(false),jobs=ref<KnowledgeArchiveJob[]>([]),job=ref<KnowledgeArchiveJob|null>(null),selectedId=ref('')
const pending=ref<ArchivePending|null>(null),sending=ref(false),loading=ref(false),error=ref(''),storageNotice=ref(''),notice=ref('')
const storageKey='djlife:knowledge-archive'
let alive=true,poll:ReturnType<typeof setTimeout>|null=null,refreshGeneration=0
const running=computed(()=>job.value?.status==='queued'||job.value?.status==='running')
const statusLabel=(status:string)=>({queued:'等待生成',running:'正在生成',ready:'可以下载',failed:'生成失败',interrupted:'服务中断，任务已保留'} as Record<string,string>)[status]||'状态待读取'
const phaseLabel=(phase:string)=>({queued:'正在排队',records:'整理完整正文与历史',assets:'核对并携带附件原件',zip:'正在打包 ZIP',done:'档案已生成',failed:'本次生成未完成'} as Record<string,string>)[phase]||'正在处理资料'
const time=(value:string|null|undefined)=>value?new Date(value).toLocaleString('zh-CN'):'尚未提供'
const bytes=(value:number|null)=>value===null?'大小待提供':value<1024*1024?(value/1024).toFixed(1)+' KB':(value/1024/1024).toFixed(1)+' MB'
const downloadHref=computed(()=>job.value?.status==='ready'&&job.value.download_url?'/api/v1/knowledge-archives/'+encodeURIComponent(job.value.id)+'/download':undefined)
const assetCounts=computed(()=>job.value?.manifest?.asset_status_counts)
const vaultLinkCounts=computed(()=>job.value?.manifest?.vault_link_counts)
function clearPoll(){if(poll)clearTimeout(poll);poll=null}
function persist(strict=false){
  try{localStorage.setItem(storageKey,JSON.stringify({selectedId:selectedId.value,pending:pending.value}));storageNotice.value=''}
  catch{if(strict)throw new Error('无法保存本机重试请求，尚未创建新任务；请检查浏览器存储后再试。');storageNotice.value='浏览器未记住当前选择，任务仍在服务器保存，可从最近任务找回。'}
}
function schedulePoll(){clearPoll();if(alive&&props.active&&running.value)poll=setTimeout(()=>{void loadJob(selectedId.value)},2000)}
async function loadJob(id:string){
  if(!id)return
  loading.value=true;error.value=''
  try{
    const result=await readKnowledgeArchive(id)
    if(!alive||selectedId.value!==id)return
    if(result.item.id!==id)throw new Error('任务身份未核对，请重新读取。')
    job.value=result.item
    const index=jobs.value.findIndex(item=>item.id===id)
    if(index>=0)jobs.value[index]=result.item
    else jobs.value=[result.item,...jobs.value].slice(0,20)
    schedulePoll()
  }catch(cause){if(alive&&selectedId.value===id){error.value=(cause as Error).message;clearPoll()}}
  finally{if(alive&&selectedId.value===id)loading.value=false}
}
async function refresh(){
  const generation=++refreshGeneration
  loading.value=true;error.value=''
  try{
    const result=await listKnowledgeArchives()
    if(!alive||generation!==refreshGeneration)return
    jobs.value=result.items
    if(!selectedId.value&&result.items[0]){selectedId.value=result.items[0].id;persist()}
    if(selectedId.value)await loadJob(selectedId.value)
  }catch(cause){if(alive&&generation===refreshGeneration)error.value=(cause as Error).message}
  finally{if(alive&&generation===refreshGeneration)loading.value=false}
}
function chooseJob(){clearPoll();persist();void loadJob(selectedId.value)}
async function submit(){
  if(!pending.value||sending.value)return
  sending.value=true;error.value='';notice.value=''
  try{
    persist(true)
    const result=await submitKnowledgeArchive(pending.value)
    if(!alive)return
    if(!result.item.id||!['queued','running','ready','failed','interrupted'].includes(result.item.status))throw new Error('任务回执未核对完整，原请求已保留，请重试。')
    selectedId.value=result.item.id;job.value=result.item;pending.value=null;persist()
    notice.value='任务已保存在本机服务，可离开页面；回来只读取进度，不重复创建。'
    await refresh()
  }catch(cause){if(alive)error.value=(cause as Error).message}
  finally{if(alive)sending.value=false}
}
function create(){
  if(pending.value||sending.value||running.value)return
  const options:KnowledgeArchiveOptions={include_archived:includeArchived.value,include_deleted:includeDeleted.value,include_history:true,include_assets:true,include_originals:true}
  pending.value={key:crypto.randomUUID(),action:'create',body:options}
  void submit()
}
function retry(){
  if(!job.value||!['failed','interrupted'].includes(job.value.status)||sending.value||pending.value)return
  pending.value={key:crypto.randomUUID(),action:'retry',jobId:job.value.id,body:{}}
  void submit()
}
onMounted(()=>{
  try{
    const raw=localStorage.getItem(storageKey)
    if(raw){const saved=JSON.parse(raw) as {selectedId?:string;pending?:ArchivePending|null};selectedId.value=saved.selectedId||'';if(saved.pending){if(!saved.pending.key||!['create','retry'].includes(saved.pending.action)||(saved.pending.action==='retry'&&!saved.pending.jobId))throw new Error('本机档案请求不完整，请保留信息并重新核对。');pending.value=saved.pending}}
  }catch(cause){storageNotice.value='本机任务选择未能恢复：'+(cause as Error).message}
  if(props.active)void refresh()
})
watch(()=>props.active,active=>{if(active)void refresh();else clearPoll()})
onBeforeUnmount(()=>{alive=false;refreshGeneration++;clearPoll()})
</script>

<template>
  <section class="portable-archive" aria-label="携带人生资料">
    <header><div><h2>把已接入的资料带走</h2><p>生成一个可下载的 ZIP，包含 14 类已接入资料的完整正文、引用关系、可得历史及可读取附件。未指定日期的记录也包含在内。</p></div></header>
    <p class="archive-boundary">这是已接入资料的快照，不是全电脑扫描、云同步或数据库恢复备份。未接入的目录、账号和材料不会自动补齐。</p>
    <div class="archive-options"><label><input v-model="includeArchived" type="checkbox" :disabled="sending||!!pending||running"/>包含已归档资料</label><label><input v-model="includeDeleted" type="checkbox" :disabled="sending||!!pending||running"/>包含回收站资料</label></div>
    <div class="archive-actions"><button type="button" :class="job?'secondary':'primary'" :disabled="sending||!!pending||running" @click="create">{{sending?'正在提交…':running?'任务正在生成':job?'按当前选项生成新快照':'生成资料档案'}}</button><button type="button" class="secondary" :disabled="loading||sending" @click="refresh">{{loading?'读取进度…':'刷新任务状态'}}</button></div>
    <p v-if="pending" class="archive-warning">有一份创建或重试请求尚未核对。刷新不会新建任务；可用原请求继续核对。<button type="button" class="secondary" :disabled="sending" @click="submit">按原请求核对 / 重试</button></p>
    <p v-if="error" class="archive-error" role="alert">{{error}}</p><p v-if="storageNotice" class="archive-warning">{{storageNotice}}</p><p v-if="notice" role="status">{{notice}}</p>
    <label v-if="jobs.length" class="archive-job-picker">最近的档案任务<select v-model="selectedId" :disabled="sending" @change="chooseJob"><option v-for="entry in jobs" :key="entry.id" :value="entry.id">{{time(entry.created_at)}} · {{statusLabel(entry.status)}}</option></select></label>
    <section v-if="job" class="archive-job" aria-label="档案生成进度">
      <header><h3>{{statusLabel(job.status)}}</h3><span>{{time(job.created_at)}}</span></header>
      <p role="status">{{running||job.status==='ready'?phaseLabel(job.progress.phase):'最后进度：'+phaseLabel(job.progress.phase)}}</p>
      <dl class="archive-counts"><div><dt>已写完整资料</dt><dd>{{job.progress.records}}</dd></div><div><dt>已写历史版本</dt><dd>{{job.progress.history}}</dd></div><div><dt>已处理附件身份</dt><dd>{{job.progress.assets}}</dd></div><div><dt>问题记录</dt><dd>{{job.progress.issues}}</dd></div></dl>
      <p v-if="running">显示实际写入条目数；正在处理的总量尚未确定，不据此计算百分比。</p>
      <p>本任务{{job.options.include_archived?'包含':'不含'}}归档、{{job.options.include_deleted?'包含':'不含'}}回收资料，无日期记录包含在内；{{job.options.include_history?'携带已留存历史':'未启用历史版本'}}，{{job.options.include_assets?'携带可读取附件':'未启用附件字节'}}，{{job.options.include_originals?'核验外部原件':'未启用外部原件'}}。</p>
      <template v-if="job.status==='ready'">
        <p>资料档案已生成，{{bytes(job.bytes)}}。解压后从 index.md 开始阅读，完整资料保留在正文与 JSONL 文件中。</p>
        <dl v-if="assetCounts" class="archive-assets"><div><dt>已携带原件</dt><dd>{{assetCounts.included}}</dd></div><div><dt>缺失</dt><dd>{{assetCounts.missing}}</dd></div><div><dt>内容已变化</dt><dd>{{assetCounts.changed}}</dd></div><div><dt>不可读取</dt><dd>{{assetCounts.unavailable}}</dd></div><div><dt>按选项排除</dt><dd>{{assetCounts.excluded}}</dd></div></dl>
        <template v-if="vaultLinkCounts">
          <p><strong>Vault 正文链接附件</strong> · 本地明确路径 {{vaultLinkCounts.local}} 处，按引用出现次数统计，不是去重文件数。</p>
          <dl class="archive-assets"><div><dt>已解析链接</dt><dd>{{vaultLinkCounts.parsed}}</dd></div><div><dt>已携带本地引用</dt><dd>{{vaultLinkCounts.included}}</dd></div><div><dt>缺失或不可读</dt><dd>{{vaultLinkCounts.missing+vaultLinkCounts.unavailable}}</dd></div><div><dt>变化、歧义或不支持</dt><dd>{{vaultLinkCounts.changed+vaultLinkCounts.ambiguous+vaultLinkCounts.rejected+vaultLinkCounts.unsupported}}</dd></div><div><dt>按选项排除</dt><dd>{{vaultLinkCounts.excluded}}</dd></div></dl>
          <p>外部地址 {{vaultLinkCounts.external}} 处未下载，本页锚点 {{vaultLinkCounts.anchors}} 处不抓取文件；历史附件未留存 {{vaultLinkCounts.historical_unretained}} 处。未携带原因逐链接写入问题说明。</p>
        </template>
        <p v-else class="archive-boundary">这份档案未记录 Vault 链接附件覆盖计数，不能用当前功能推定旧包已携带这些附件；请以该包的原件清单和问题说明为准。</p>
        <p v-if="job.progress.issues" class="archive-warning">有 {{job.progress.issues}} 条问题说明，档案可下载，但不能视为全部原件完整。缺失或变化的字节不会冒充已核验原件；详细边界在 issues.jsonl 与 manifest.json。</p>
        <a v-if="downloadHref" class="archive-download" :href="downloadHref">下载资料档案 ZIP</a><p v-else class="archive-warning">下载地址尚未返回，请刷新任务状态。</p>
      </template>
      <template v-if="job.status==='failed'||job.status==='interrupted'"><p class="archive-warning">{{job.message||'本次未生成可下载档案，原资料没有修改。'}}重试会按本任务选项从新的资料快照重新生成，不接续旧快照。</p><button type="button" class="primary" :disabled="sending||!!pending" @click="retry">用原选项重新生成</button></template>
      <details><summary>资料范围与离线使用</summary><p>数据库资料在同一快照中读取；外部原件逐件核验，文件系统与数据库无法形成同一原子快照。</p><p>财务批次中已登记、可读取的原始 Excel、manifest 和预检 JSON 会纳入原件。</p><template v-if="vaultLinkCounts"><p>Vault 从已索引 Markdown 中解析显式本地链接，包括普通链接、引用式链接和 Wiki 链接。只按笔记所在目录或配置 Vault 根内的明确路径查找，不模糊搜盘、不递归收集被链接笔记的更多附件，也不下载外部网址。</p><p>只重写供阅读的 Markdown 副本，让已携带附件可离线点开；原正文和原始 Markdown 保持不变。未登记附件的字节仅是本次导出观察，不证明它就是历史版本当时的内容；未留存的历史附件字节不会用今天的文件补齐。越界、歧义、变化或不支持的链接逐条说明。</p></template><p v-else-if="job.status==='ready'">此档案未提供新版 Vault 链接覆盖信息，不能推定全部图片或附件已携带。是否包含某个原件，以该包的资产与问题清单为准。</p><p v-else>Vault 链接附件的具体覆盖以完成后的计数和逐链接说明为准，不能把正在生成视为全部附件已携带。</p><p>历史只包含确实保留的版本；财务事实、计划、观测线索及来源复核状态保持原有区分。相同字节可去重保存，上方原件数量按资产身份计算。</p><p>解压后，正文与已携带附件使用离线路径，可脱离原服务阅读；原 API 地址仅保留来源身份。本档案是当前已接入范围的交付，不代表完整可移植知识能力全部完成。</p><p v-if="job.manifest?.snapshot.started_at">资料快照开始时间：{{time(job.manifest.snapshot.started_at)}}</p><p v-if="job.manifest?.coverage.unsupported?.length">另有 {{job.manifest.coverage.unsupported.length}} 项尚未接入的范围，不包含在本档案。</p></details>
    </section>
    <p v-else-if="!loading&&!pending" class="archive-empty">尚未选择已生成档案。点击生成后，可离开页面再回来查看。</p>
  </section>
</template>

<style scoped>
.portable-archive{max-width:1160px;margin:0 auto;display:grid;gap:var(--space-5);color:var(--ink-2);font-size:var(--text-md);line-height:var(--leading-ui)}
.portable-archive h2{margin:0 0 var(--space-2);font-size:var(--text-2xl);color:var(--ink)}
.portable-archive p{margin:0}
.archive-boundary{color:var(--ink-3)}
.archive-options,.archive-actions{display:flex;align-items:center;gap:var(--space-4);flex-wrap:wrap}
.archive-options label{display:flex;align-items:center;gap:var(--space-2);font-size:var(--text-sm)}
.archive-options input{width:auto;accent-color:var(--accent)}
.archive-job-picker{display:grid;gap:var(--space-2);font-size:var(--text-sm);max-width:540px}
.archive-job-picker select{min-width:0;max-width:100%;padding:var(--space-2);border:1px solid var(--line);border-radius:var(--radius-sm);background:var(--surface);color:var(--ink);font:inherit}
.archive-job{display:grid;gap:var(--space-4);padding:var(--space-6);border:1px solid var(--line);border-radius:var(--radius-lg);background:var(--surface);box-shadow:var(--shadow-xs)}
.archive-job>header{display:flex;align-items:baseline;justify-content:space-between;gap:var(--space-3);flex-wrap:wrap}
.archive-job h3{margin:0;font-size:var(--text-xl);color:var(--ink)}
.archive-job>header span{font-size:var(--text-xs);color:var(--ink-3)}
.archive-counts,.archive-assets{display:flex;flex-wrap:wrap;gap:var(--space-6);margin:0}
.archive-counts div,.archive-assets div{display:grid;gap:var(--space-1)}
.archive-counts dt,.archive-assets dt{font-size:var(--text-xs);color:var(--ink-3)}
.archive-counts dd,.archive-assets dd{margin:0;font-size:var(--text-xl);font-variant-numeric:tabular-nums;color:var(--ink)}
.archive-warning{color:var(--warning)}
.archive-error{color:var(--danger)}
.archive-empty{padding:var(--space-5) 0;color:var(--ink-3)}
.archive-download{justify-self:start;padding:var(--space-2) var(--space-5);border-radius:var(--radius-sm);background:var(--accent);color:var(--on-accent);text-decoration:none;font-weight:600}
.archive-job details{border-top:1px solid var(--line-soft);padding-top:var(--space-4);font-size:var(--text-sm);color:var(--ink-3)}
.archive-job details p{margin-top:var(--space-2)}
.archive-job summary{cursor:pointer;color:var(--ink-2)}
@media(max-width:680px){.archive-job{padding:var(--space-4)}.archive-counts,.archive-assets{gap:var(--space-4)}.archive-actions{gap:var(--space-2)}}
</style>
