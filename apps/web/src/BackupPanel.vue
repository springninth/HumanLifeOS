<script setup lang="ts">
import {ref,onMounted,onUnmounted} from 'vue'
import {request,ApiError} from './api'
type Backup={id:string;status:string;created_at?:string;verified_at?:string;bytes?:number;error?:string;tables?:{name:string;rows:number}[];dump_sha256?:string}
const items=ref<Backup[]>([]),error=ref(''),busy=ref(false),scope=ref('')
const labels:Record<string,string>={creating:'正在导出',verifying:'正在恢复验证',verified:'恢复验证通过',failed:'处理未完成',interrupted:'上次处理已中断'}
let timer:ReturnType<typeof setInterval>,loading=false
async function load(){if(loading)return;loading=true;try{const r=await request<{items:Backup[];scope:string}>('/backups');items.value=r.items;scope.value=r.scope}catch(e){error.value=(e as Error).message}finally{loading=false}}
async function create(){
  busy.value=true;error.value='';const key=sessionStorage.getItem('djlife-backup-key')||crypto.randomUUID();sessionStorage.setItem('djlife-backup-key',key)
  try{await request('/backups',{method:'POST',headers:{'Idempotency-Key':key}});sessionStorage.removeItem('djlife-backup-key');await load()}
  catch(e){error.value=(e as Error).message;if(e instanceof ApiError&&e.status>=400&&e.status<500)sessionStorage.removeItem('djlife-backup-key')}
  finally{busy.value=false}
}
async function verify(id:string){busy.value=true;error.value='';try{await request('/backups/'+id+'/verify',{method:'POST'});await load()}catch(e){error.value=(e as Error).message}finally{busy.value=false}}
const processing=()=>items.value.some(b=>b.status==='creating'||b.status==='verifying')
onMounted(()=>{void load();timer=setInterval(()=>{if(!document.hidden)void load()},3000)})
onUnmounted(()=>clearInterval(timer))
</script>
<template>
  <section class="panel backup-panel">
    <div class="section-heading"><div><h2>数据库备份</h2><p>创建一份副本，并自动恢复到临时数据库逐表核对。</p></div><button class="primary" :disabled="busy||processing()" @click="create">{{busy?'提交中…':'创建并验证备份'}}</button></div>
    <p class="inline-note">{{scope}} 当前由你手动创建，文件保存在项目的 backups 目录。</p>
    <p v-if="error" class="error-banner" role="alert">{{error}}</p>
    <p v-if="!items.length" class="inline-note">还没有数据库备份。下方 JSON 导出可供阅读和迁移，恢复请使用这里的备份包。</p>
    <article v-for="b in items" :key="b.id" class="backup-entry">
      <div><strong>{{b.created_at?new Date(b.created_at).toLocaleString('zh-CN'):'备份清单异常'}}</strong><span class="pill">{{labels[b.status]||b.status}}</span><p class="inline-note">{{b.bytes?(b.bytes/1024).toFixed(1)+' KB · ':''}}{{b.tables?.length?b.tables.length+' 张表':''}}<span v-if="b.verified_at"> · 最近验证 {{new Date(b.verified_at).toLocaleString('zh-CN')}}</span></p><p v-if="b.error" role="alert">{{b.error}}</p></div>
      <div class="reader-actions"><a v-if="b.status==='verified'" class="secondary" :href="'/api/v1/backups/'+b.id+'/download'">下载备份包</a><button v-if="b.dump_sha256" class="text-button" :disabled="busy||processing()" @click="verify(b.id)">重新验证</button></div>
    </article>
    <details><summary>如何恢复</summary><p>解压备份包到项目 backups / 对应备份编号目录，按包内说明运行恢复脚本。恢复脚本会建立新数据库，核对记录与版本；切换正在使用的数据库仍需单独操作。</p></details>
  </section>
</template>
<style scoped>
.backup-panel{margin-bottom:24px;padding:24px}.backup-panel h2{margin:0 0 8px}.backup-panel .section-heading{align-items:center;gap:20px}.backup-entry{display:flex;justify-content:space-between;gap:16px;border-top:1px solid var(--line,var(--line));padding:18px 0}.backup-entry .pill{margin-left:12px}.backup-entry .reader-actions{flex-wrap:wrap}.backup-panel details{font-size:var(--text-sm);line-height:1.8}.backup-panel a{text-decoration:none;display:inline-flex;align-items:center}@media(max-width:650px){.backup-entry,.backup-panel .section-heading{align-items:flex-start;flex-direction:column}}
</style>
