<script setup lang="ts">
import {computed, onMounted, ref} from 'vue'
import {request} from './api'
import Icon from './Icon.vue'

type Availability='ready'|'unavailable'|'ambiguous'|'error'
type Snapshot={observed_at:string;game_count:number;installed_count:number;playtime_known_count:number}
type Profile={selection_index:number;account:'zijiang666'|'bigorange';game_count:number;latest_played_at:string|null}
type Status={availability:Availability;message:string;last_snapshot:Snapshot|null;source:'steam_local';profiles?:Profile[];selected_profile_index?:number|null}
type Game={appid:number;name:string;installed:boolean;playtime_forever_minutes:number|null;last_played_at:string|null;observed_at:string;source:'steam_local'}
type GamesResponse={account:string;available:boolean;observed_at:string|null;source:'steam_local';games:Game[];note:string}
type SyncResponse=Status & {synced:boolean;changed:boolean;snapshot:Snapshot|null}

const status=ref<Status|null>(null), games=ref<Game[]>([]), observedAt=ref<string|null>(null), selectedAccount=ref<string|null>('zijiang666')
const allowedAccounts=['zijiang666','bigorange'] as const
const note=ref(''), loading=ref(true), syncing=ref(false), error=ref(''), notice=ref('')
const showAll=ref(false), search=ref(''), accountLoading=ref(false), drawerOpen=ref(false)
const sortBy=ref<'playtime'|'recent'|'name'>('playtime')
const sortOptions=[{id:'playtime',label:'累计时长'},{id:'recent',label:'最近游玩'},{id:'name',label:'名称'}] as const
let gamesRequest=0
const displayGames=computed(()=>{
  const term=search.value.trim().toLocaleLowerCase()
  return games.value.filter(game=>(showAll.value||game.installed)
    &&(!term||(game.name+' '+game.appid).toLocaleLowerCase().includes(term)))
    .slice().sort((a,b)=>{
      if(sortBy.value==='name')return a.name.localeCompare(b.name,'zh-CN')
      if(sortBy.value==='recent')return (b.last_played_at||'').localeCompare(a.last_played_at||'')||a.name.localeCompare(b.name,'zh-CN')
      return (b.playtime_forever_minutes??-1)-(a.playtime_forever_minutes??-1)
        ||(b.last_played_at||'').localeCompare(a.last_played_at||'')
        ||a.name.localeCompare(b.name,'zh-CN')
    })
})
const installedCount=computed(()=>games.value.filter(g=>g.installed).length)
const knownCount=computed(()=>games.value.filter(g=>g.playtime_forever_minutes!==null).length)
const totalMinutes=computed(()=>games.value.reduce((sum,g)=>sum+(g.playtime_forever_minutes??0),0))
const maxMinutes=computed(()=>games.value.reduce((max,g)=>Math.max(max,g.playtime_forever_minutes??0),0))
const recentCount=computed(()=>{
  const cutoff=Date.now()-30*24*60*60*1000
  return games.value.filter(g=>g.last_played_at&&new Date(g.last_played_at).getTime()>=cutoff).length
})
const selectedProfile=computed(()=>status.value?.profiles?.find(p=>p.account===selectedAccount.value))
const canSync=computed(()=>!!selectedProfile.value)
const statusKey=computed(()=>canSync.value?'ready':status.value?.availability||'error')
const statusLabel=computed(()=>canSync.value?'可以读取':availabilityLabel(status.value?.availability))
const barPercent=(minutes:number|null)=>maxMinutes.value&&minutes?Math.max(2,Math.round(minutes/maxMinutes.value*100)):0
const fmtTime=(iso:string|null)=>iso?new Intl.DateTimeFormat('zh-CN',{dateStyle:'medium',timeStyle:'short'}).format(new Date(iso)):'未提供'
const fmtMinutes=(minutes:number|null)=>{if(minutes===null)return '本机资料未提供';const h=Math.floor(minutes/60),m=minutes%60;return h?`${h} 小时${m?` ${m} 分`:''}`:`${m} 分`}
const fmtHours=(minutes:number)=>minutes<60?minutes+' 分':Math.round(minutes/60).toLocaleString('zh-CN')+' 小时'
const availabilityLabel=(value:Availability|undefined)=>({ready:'可以读取',unavailable:'暂未发现',ambiguous:'需要选择',error:'暂时出错'}[value||'error'])
function applyStatus(next:Status){status.value=next;if(!allowedAccounts.some(account=>account===selectedAccount.value)){selectedAccount.value=next.profiles?.find(p=>p.selection_index===next.selected_profile_index)?.account??next.profiles?.[0]?.account??'zijiang666'}}
async function loadGames(){const account=selectedAccount.value, sequence=++gamesRequest;if(!account){games.value=[];observedAt.value=null;return}const result=await request<GamesResponse>('/steam/local/games?account='+encodeURIComponent(account));if(sequence!==gamesRequest||selectedAccount.value!==account)return;games.value=result.games||[];observedAt.value=result.observed_at;note.value=result.note||''}
async function chooseAccount(account:string){
  if(account===selectedAccount.value||syncing.value)return
  selectedAccount.value=account
  games.value=[]
  observedAt.value=null
  note.value=''
  error.value=''
  accountLoading.value=true
  try{await loadGames()}
  catch(e){if(selectedAccount.value===account)error.value=e instanceof Error?e.message:'无法读取这个账号的本机快照。'}
  finally{if(selectedAccount.value===account)accountLoading.value=false}
}
async function load(){loading.value=true;error.value='';try{const nextStatus=await request<Status>('/steam/local/status');applyStatus(nextStatus);if(nextStatus.availability==='unavailable'||nextStatus.availability==='error'||nextStatus.availability==='ambiguous')drawerOpen.value=true;await loadGames()}catch(e){error.value=e instanceof Error?e.message:'无法读取本机 Steam。'}finally{loading.value=false}}
async function sync(){if(syncing.value)return;syncing.value=true;error.value='';notice.value='';try{const profile=status.value?.profiles?.find(p=>p.account===selectedAccount.value);if(!profile){notice.value='请先选择要同步的 Steam 账号。';return}const result=await request<SyncResponse>('/steam/local/sync',{method:'POST',body:JSON.stringify({selection_index:profile.selection_index})});applyStatus(result);notice.value=result.synced?(result.changed?'已更新 '+profile.account+' 的本机 Steam 快照。':'这个账号的本机资料没有新的可见变化。'):(result.message||'没有写入任何新资料；已有快照仍被保留。');await loadGames()}catch(e){error.value=e instanceof Error?e.message:'同步没有完成。已有快照不会被清空。'}finally{syncing.value=false}}
onMounted(load)
</script>

<template>
  <section class="steam-hero">
    <div class="steam-hero-top">
      <div class="steam-hero-copy">
        <span class="steam-eyebrow">MY WORLD / LOCAL GAME SNAPSHOT</span>
        <h1>游戏与 Steam<span class="steam-title-period" aria-hidden="true">.</span></h1>
        <p>按账号查看 Steam 可识别的应用、累计时长与最近游玩。它是独立来源，不等于 ManicTime 的电脑使用记录。</p>
      </div>
      <button class="steam-connect-toggle" type="button" :aria-expanded="drawerOpen" aria-controls="steam-connect-drawer" @click="drawerOpen=!drawerOpen">
        <span :class="['steam-status-dot',statusKey]" aria-hidden="true"></span>
        <span class="steam-connect-label">连接与同步</span>
        <span class="steam-connect-state">{{statusLabel}}</span>
        <Icon name="chevron" :size="15" :class="{open:drawerOpen}"/>
      </button>
    </div>
    <div v-if="!loading" class="steam-pills" aria-label="Steam 本机快照概览" :aria-busy="accountLoading">
      <div class="steam-pill" title="当前账号本机资料中的应用"><strong>{{games.length}}</strong><span>来源条目</span></div>
      <div class="steam-pill" title="仅显示资料实际提供的时长"><strong>{{fmtHours(totalMinutes)}}</strong><span>累计游玩 · {{knownCount}} 款有时长</span></div>
      <div class="steam-pill" title="按最近游玩时间推算；不是逐次游戏会话"><strong>{{recentCount}}</strong><span>近 30 天玩过</span></div>
      <div class="steam-pill" title="已安装不等于已拥有的全部游戏"><strong>{{installedCount}}</strong><span>已安装</span></div>
      <div class="steam-pill steam-pill-time" title="不会自动生成每日游玩记录"><strong>{{fmtTime(observedAt)}}</strong><span>最近同步</span></div>
    </div>
  </section>

  <Transition name="steam-drawer">
    <div v-if="drawerOpen" id="steam-connect-drawer" class="steam-drawer">
      <div class="steam-drawer-clip">
        <section class="steam-profile" aria-label="连接与同步">
          <div class="steam-profile-head">
            <div><h3>选择 Steam 账号</h3><p>只读取你指定的两个账号；各自保存和查看，不合并累计时长。未在本机明确找到的账号仍可查看旧快照，但不能同步新资料。</p></div>
            <div class="steam-hero-actions">
              <span :class="['steam-status',statusKey]">{{statusLabel}}</span>
              <button class="primary" :disabled="syncing||!canSync" @click="sync">{{syncing?'正在同步…':'同步当前账号'}}</button>
            </div>
          </div>
          <div class="steam-profile-options"><label v-for="account in allowedAccounts" :key="account" :class="{selected:selectedAccount===account,disabled:syncing}"><input :checked="selectedAccount===account" :disabled="syncing" type="radio" :value="account" name="steam-profile" @change="chooseAccount(account)"/><strong>{{account}}</strong><span v-if="status?.profiles?.find(p=>p.account===account)">{{status?.profiles?.find(p=>p.account===account)?.game_count}} 个有时间资料的应用 · 最近游玩 {{fmtTime(status?.profiles?.find(p=>p.account===account)?.latest_played_at||null)}}</span><span v-else>本机未明确找到此账号；旧快照若有仍可查看</span></label></div>
        </section>
      </div>
    </div>
  </Transition>

  <p v-if="error" class="error-banner" role="alert">{{error}}</p><p v-if="notice" class="steam-notice" role="status">{{notice}}</p>
  <section v-if="loading" class="steam-empty panel"><p>正在读取本机 Steam 快照…</p></section>
  <template v-else>
    <section v-if="status?.availability==='unavailable'||status?.availability==='error'" class="steam-explanation panel"><h3>{{status?.message||'目前无法读取本机 Steam'}}</h3><p>此页不会猜测游戏库、累计时长或哪一天玩了多久。等待 Steam 本机资料可用后，点击“同步本机 Steam”即可重新检查；之前已保存的快照不会因此删除。</p></section>
    <section class="steam-library" :aria-busy="accountLoading">
      <header class="steam-library-heading">
        <div><span class="steam-eyebrow">GAME ARCHIVE / SOURCES</span><h3>本机识别到的应用与游戏</h3><p>只展示当前账号真实存在的来源条目；累计时长与最近游玩分别呈现，不推断每天的游玩时长。</p></div>
      </header>
      <div class="steam-toolbar">
        <label class="steam-search"><Icon name="search" :size="16"/><span class="steam-sr">查找名称</span><input v-model="search" type="search" placeholder="名称或 App ID" /></label>
        <div class="steam-segment" role="group" aria-label="游戏排序"><button v-for="option in sortOptions" :key="option.id" type="button" :class="{selected:sortBy===option.id}" :aria-pressed="sortBy===option.id" @click="sortBy=option.id">{{option.label}}</button></div>
        <button class="steam-toggle" type="button" :aria-pressed="showAll" @click="showAll=!showAll">{{showAll?'只看已安装':'查看全部来源条目'}}</button>
      </div>
      <div class="steam-list-meta" role="status">{{accountLoading?'正在读取这个账号…':`显示 ${displayGames.length} / ${games.length} 个来源条目`}}</div>
      <div v-if="accountLoading" class="steam-empty panel"><h3>正在读取这个账号的游戏资料</h3><p>不同账号的快照不会合并。</p></div>
      <TransitionGroup v-else-if="displayGames.length" tag="div" :name="displayGames.length<=80?'steam-row':'steam-row-static'" class="steam-games">
        <article v-for="(game,index) in displayGames" :key="game.appid" class="steam-game" :style="{'--i':Math.min(index,10)}">
          <div class="steam-game-mark">{{game.name.slice(0,1)}}</div>
          <div class="steam-game-main"><h4>{{game.name}}</h4><p>Steam App ID · {{game.appid}}</p><p class="steam-mobile-time">最近游玩 {{fmtTime(game.last_played_at)}}</p></div>
          <div class="steam-game-stat steam-game-time"><span>累计时长</span><strong>{{fmtMinutes(game.playtime_forever_minutes)}}</strong><span class="steam-bar" aria-hidden="true"><span :style="{width:barPercent(game.playtime_forever_minutes)+'%'}"></span></span></div>
          <div class="steam-game-stat steam-game-last"><span>最近游玩</span><strong>{{fmtTime(game.last_played_at)}}</strong></div>
          <span :class="['steam-install',game.installed?'installed':'not-installed']">{{game.installed?'已安装':'未确认安装'}}</span>
        </article>
      </TransitionGroup>
      <div v-else class="steam-empty panel">
        <h3>{{games.length?'当前筛选下没有条目':'还没有可展示的 Steam 资料'}}</h3>
        <p>{{games.length?'试试其他名称，或切换查看全部来源条目。':note||'先确认本机安装了 Steam，并同步当前账号。'}}</p>
        <button v-if="games.length" type="button" class="steam-clear" @click="search='';showAll=true">清除筛选并查看全部</button>
      </div>
    </section>
    <details class="steam-boundary"><summary>这份资料能说明什么？</summary><p>本页展示本机 Steam 快照：可识别的应用、安装状态、本机格式推断的累计时长与最近游玩时间。最近游玩时间线索会显示在对应日期；它不能证明某一天实际玩了多久，也不会写入日记。逐次游戏会话仍待独立来源。</p></details>
  </template>
</template>

<style scoped>
/* Steam is a source archive, not a gaming HUD: calm editorial space and legible provenance. */
.steam-hero { padding: 0 0 var(--space-5); border-bottom: 1px solid var(--line); }
.steam-hero-top { display: flex; justify-content: space-between; align-items: flex-end; gap: var(--space-6); }
.steam-eyebrow { display: block; color: var(--signal-ink); font-size: var(--text-xs); font-weight: 700; letter-spacing: .11em; margin-bottom: var(--space-2); }
.steam-hero h1 {
  color: var(--ink); font-family: var(--font-display); font-size: var(--text-steam-hero);
  font-weight: 730; letter-spacing: -.055em; line-height: 1.25;
}
.steam-title-period { color: var(--signal-ink); }
.steam-hero-copy p { max-width: 58ch; margin: var(--space-2) 0 0; font-size: var(--text-sm); line-height: 1.85; color: var(--ink-3); }
.steam-connect-toggle {
  flex: none; display: inline-flex; align-items: center; gap: var(--space-2); min-height: 44px; padding: 0 var(--space-4);
  border: 1px solid var(--line); border-radius: var(--radius-pill); background: var(--surface); color: var(--ink-2);
  font: inherit; font-size: var(--text-sm); font-weight: 650; cursor: pointer; box-shadow: var(--shadow-xs);
  transition: transform var(--motion-fast) var(--motion-ease),border-color var(--motion-control) var(--motion-ease),background-color var(--motion-control) var(--motion-ease);
}
.steam-connect-toggle:hover { border-color: var(--signal-line); background: var(--brand-paper); }
.steam-connect-toggle:active { transform: scale(.97); }
.steam-connect-toggle[aria-expanded="true"] { border-color: var(--signal-line); background: var(--signal-soft); color: var(--signal-ink); }
.steam-connect-toggle svg { transition: transform var(--motion-control) var(--motion-ease); }
.steam-connect-toggle svg.open { transform: rotate(90deg); }
.steam-connect-state { color: var(--ink-3); font-size: var(--text-xs); font-weight: 500; }
.steam-status-dot { width: 8px; height: 8px; border-radius: 50%; background: var(--ink-3); }
.steam-status-dot.ready { background: var(--signal-ink); }
.steam-status-dot.error { background: var(--danger); }
.steam-status-dot.unavailable,.steam-status-dot.ambiguous { background: var(--warning-solid); }

.steam-pills { display: flex; flex-wrap: wrap; gap: var(--space-3); margin-top: var(--space-5); }
.steam-pill { display: flex; flex-direction: column; gap: 2px; min-width: 0; padding: var(--space-3) var(--space-4); border: 1px solid var(--line); border-radius: var(--radius-md); background: var(--surface); box-shadow: var(--shadow-xs); transition: border-color var(--motion-control) var(--motion-ease),transform var(--motion-control) var(--motion-ease-spring); }
.steam-pill strong { font-size: var(--text-xl); font-weight: 700; font-variant-numeric: tabular-nums; letter-spacing: -.03em; color: var(--ink); line-height: 1.25; }
.steam-pill span { color: var(--ink-3); font-size: var(--text-xs); }
.steam-pill-time strong { font-size: var(--text-sm); line-height: 1.7; letter-spacing: 0; }
@media (hover:hover) and (pointer:fine) { .steam-pill:hover { border-color: var(--signal-line); transform: translateY(-1px); } }

/* Connection drawer */
.steam-drawer { display: grid; grid-template-rows: 1fr; margin-top: var(--space-4); }
.steam-drawer-clip { min-height: 0; overflow: hidden; padding: 2px; margin: -2px; }
.steam-drawer-enter-active { transition: grid-template-rows var(--motion-panel) var(--motion-ease),opacity var(--motion-control) var(--motion-ease),transform var(--motion-panel) var(--motion-ease); }
.steam-drawer-leave-active { transition: grid-template-rows var(--motion-control) var(--motion-ease),opacity var(--motion-fast) var(--motion-ease),margin var(--motion-control) var(--motion-ease); }
.steam-drawer-enter-from { grid-template-rows: 0fr; opacity: 0; transform: translateY(-6px); }
.steam-drawer-leave-to { grid-template-rows: 0fr; opacity: 0; margin-top: 0; }
.steam-profile { padding: var(--space-5); border: 1px solid var(--line); border-radius: var(--radius-lg); background: var(--brand-paper); box-shadow: var(--shadow-xs); }
.steam-profile-head { display: flex; align-items: flex-start; justify-content: space-between; gap: var(--space-5); flex-wrap: wrap; }
.steam-profile h3 { font-size: var(--text-lg); font-weight: 700; color: var(--ink); }
.steam-profile p { max-width: 70ch; margin: var(--space-2) 0 var(--space-4); color: var(--ink-3); font-size: var(--text-xs); line-height: 1.8; }
.steam-hero-actions { display: flex; align-items: center; gap: var(--space-3); flex-wrap: wrap; }
.steam-status { display: inline-flex; align-items: center; min-height: 32px; padding: 6px 11px; border-radius: var(--radius-pill); font-size: var(--text-xs); background: var(--brand-warm); color: var(--ink-2); }
.steam-status.ready { border: 1px solid var(--signal-line); background: var(--signal-soft); color: var(--signal-ink); }
.steam-status.error { border: 1px solid var(--danger-line); background: var(--danger-bg); color: var(--danger); }
.steam-notice { margin: var(--space-4) 0 0; padding: var(--space-3) var(--space-4); border-radius: var(--radius-md); border: 1px solid var(--signal-line); background: var(--signal-soft); color: var(--signal-ink); font-size: var(--text-sm); }
.steam-profile-options { display: grid; grid-template-columns: repeat(2,minmax(0,1fr)); gap: var(--space-3); }
.steam-profile-options label {
  position: relative; display: grid; grid-template-columns: 18px minmax(0,1fr); column-gap: var(--space-2);
  align-items: center; padding: var(--space-4); border: 1px solid var(--line); border-radius: var(--radius-md);
  background: var(--surface); cursor: pointer; transition: border-color var(--motion-control) var(--motion-ease),background-color var(--motion-control) var(--motion-ease),transform var(--motion-fast) var(--motion-ease);
}
.steam-profile-options label:active { transform: scale(.985); }
.steam-profile-options label.selected { border-color: var(--signal-line); background: var(--signal-soft); }
.steam-profile-options label:focus-within { outline: 2px solid var(--accent); outline-offset: 2px; }
.steam-profile-options label.disabled { opacity: .65; cursor: default; }
.steam-profile-options input { grid-row: span 2; width: 16px; height: 16px; margin: 0; accent-color: var(--signal-ink); }
.steam-profile-options strong { min-width: 0; color: var(--ink); font-size: var(--text-sm); overflow-wrap: anywhere; }
.steam-profile-options span { grid-column: 2; color: var(--ink-3); font-size: var(--text-xs); line-height: 1.65; }
.steam-explanation { margin: var(--space-5) 0 0; padding: var(--space-5); background: var(--brand-paper); border: 1px solid var(--line); border-radius: var(--radius-lg); }
.steam-explanation h3 { font-size: var(--text-sm); color: var(--ink); font-weight: 700; }
.steam-explanation p { margin-top: var(--space-2); color: var(--ink-3); line-height: 1.8; font-size: var(--text-xs); }

/* Library */
.steam-library { margin-top: var(--space-6); }
.steam-library-heading { display: flex; align-items: flex-end; justify-content: space-between; gap: var(--space-5); margin-bottom: var(--space-4); }
.steam-library-heading h3 { font-size: var(--text-2xl); color: var(--ink); font-weight: 700; letter-spacing: -.035em; }
.steam-library-heading p { margin-top: var(--space-2); max-width: 60ch; font-size: var(--text-xs); line-height: 1.7; color: var(--ink-3); }
.steam-toolbar { display: flex; align-items: center; flex-wrap: wrap; gap: var(--space-3); padding: var(--space-2); border: 1px solid var(--line); border-radius: var(--radius-lg); background: var(--surface); box-shadow: var(--shadow-xs); }
.steam-search { flex: 1 1 240px; display: flex; align-items: center; gap: var(--space-2); min-height: 42px; padding: 0 var(--space-3); border-radius: var(--radius-md); background: var(--brand-paper); color: var(--ink-3); transition: box-shadow var(--motion-control) var(--motion-ease),background-color var(--motion-control) var(--motion-ease); }
.steam-search:focus-within { background: var(--surface); box-shadow: var(--shadow-action-ring); }
.steam-search input { flex: 1; min-width: 0; border: 0; background: transparent; box-shadow: none; outline: none; color: var(--ink); font: inherit; font-size: var(--text-sm); }
.steam-sr { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); white-space: nowrap; }
.steam-segment { display: inline-flex; padding: 3px; gap: 2px; border-radius: var(--radius-md); background: var(--surface-3); }
.steam-segment button { min-height: 36px; padding: 0 var(--space-3); border: 0; border-radius: var(--radius-sm); background: transparent; color: var(--ink-3); font: inherit; font-size: var(--text-sm); font-weight: 600; white-space: nowrap; cursor: pointer; transition: background-color var(--motion-control) var(--motion-ease),color var(--motion-control) var(--motion-ease),transform var(--motion-fast) var(--motion-ease); }
.steam-segment button:hover { color: var(--ink); }
.steam-segment button.selected { background: var(--surface); color: var(--ink); box-shadow: var(--shadow-sm); }
.steam-segment button:active,.steam-toggle:active,.steam-clear:active { transform: scale(.97); }
.steam-toggle,.steam-clear { min-height: 42px; padding: 8px var(--space-3); border: 1px solid var(--line); border-radius: var(--radius-md); background: var(--surface); color: var(--accent-ink); font-size: var(--text-sm); font-weight: 650; cursor: pointer; transition: transform var(--motion-fast) var(--motion-ease),border-color var(--motion-control) var(--motion-ease),background-color var(--motion-control) var(--motion-ease); }
.steam-toggle[aria-pressed="true"] { border-color: var(--signal-line); background: var(--signal-soft); color: var(--signal-ink); }
.steam-toggle:hover,.steam-clear:hover { border-color: var(--signal-line); background: var(--brand-paper); }
.steam-segment button:focus-visible,.steam-toggle:focus-visible,.steam-clear:focus-visible,.steam-connect-toggle:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; }
.steam-list-meta { padding: var(--space-3) var(--space-2); border-bottom: 1px solid var(--line); color: var(--ink-3); font-size: var(--text-xs); font-variant-numeric: tabular-nums; }
.steam-games { position: relative; display: grid; gap: 0; }
.steam-game {
  display: grid; grid-template-columns: 44px minmax(160px,1.4fr) minmax(190px,1.1fr) minmax(150px,.8fr) auto;
  align-items: center; gap: var(--space-4); min-height: 80px;
  padding: var(--space-3) var(--space-3); border-bottom: 1px solid var(--line-soft); border-radius: var(--radius-md);
  transition: background-color var(--motion-control) var(--motion-ease);
}
.steam-game:hover { background: var(--brand-paper); }
.steam-game-mark { display: grid; place-items: center; width: 42px; height: 42px; border: 1px solid var(--signal-line); border-radius: var(--radius-md); background: var(--signal-soft); color: var(--signal-ink); font-size: var(--text-xl); font-weight: 700; transition: transform var(--motion-control) var(--motion-ease-spring); }
.steam-game:hover .steam-game-mark { transform: scale(1.06); }
.steam-game-main { min-width: 0; }
.steam-game-main h4 { color: var(--ink); font-size: var(--text-md); font-weight: 700; overflow-wrap: anywhere; }
.steam-game-main p { margin-top: 5px; color: var(--ink-3); font-size: var(--text-xs); }
.steam-game-stat { min-width: 0; display: grid; gap: var(--space-1); }
.steam-game-stat span { color: var(--ink-3); font-size: var(--text-xs); }
.steam-game-stat strong { color: var(--ink-2); font-size: var(--text-xs); font-weight: 650; overflow-wrap: anywhere; font-variant-numeric: tabular-nums; }
.steam-game-time strong { color: var(--ink); font-size: var(--text-sm); }
.steam-bar { display: block; height: 6px; border-radius: var(--radius-pill); background: var(--surface-3); overflow: hidden; }
.steam-bar > span { display: block; height: 100%; border-radius: inherit; background: var(--signal-ink); opacity: .72; transform-origin: left center; animation: steam-bar-grow 700ms var(--motion-ease) backwards; animation-delay: calc(var(--i,0) * var(--motion-stagger)); transition: opacity var(--motion-control) var(--motion-ease),width var(--motion-panel) var(--motion-ease); }
.steam-game:hover .steam-bar > span { opacity: 1; }
.steam-install { justify-self: end; padding: 5px 10px; border-radius: var(--radius-pill); font-size: var(--text-xs); white-space: nowrap; }
.steam-install.installed { border: 1px solid var(--signal-line); background: var(--signal-soft); color: var(--signal-ink); }
.steam-install.not-installed { background: var(--brand-warm); color: var(--ink-3); }
.steam-mobile-time { display: none; }
.steam-empty { margin: var(--space-4) 0; padding: var(--space-8); border: 1px dashed var(--line-strong); border-radius: var(--radius-lg); background: var(--brand-paper); text-align: left; color: var(--ink-3); }
.steam-empty h3 { color: var(--ink); font-size: var(--text-md); font-weight: 700; }
.steam-empty p { margin: var(--space-2) 0; font-size: var(--text-sm); line-height: 1.8; }
.steam-clear { margin-top: var(--space-2); }
.steam-boundary { margin-top: var(--space-8); padding: var(--space-4) 0; border-top: 1px solid var(--line); color: var(--ink-3); }
.steam-boundary summary { cursor: pointer; font-size: var(--text-sm); font-weight: 650; color: var(--ink-2); }
.steam-boundary p { max-width: 85ch; margin: var(--space-3) 0 0; font-size: var(--text-xs); line-height: 1.85; }

@keyframes steam-bar-grow { from { transform: scaleX(0); } to { transform: scaleX(1); } }
.steam-row-enter-active { transition: opacity var(--motion-control) var(--motion-ease),transform var(--motion-panel) var(--motion-ease); transition-delay: calc(var(--i,0) * 20ms); }
.steam-row-move { transition: transform var(--motion-panel) var(--motion-ease); }
.steam-row-leave-active { display: none; }
.steam-row-enter-from { opacity: 0; transform: translateY(8px); }

@media (max-width:1100px) {
  .steam-hero-top { align-items: flex-start; flex-wrap: wrap; }
  .steam-game { grid-template-columns: 44px minmax(0,1fr) minmax(170px,.9fr) auto; }
  .steam-game-last { display: none; }
  .steam-mobile-time { display: block; line-height: 1.6; }
}
@media (max-width:680px) {
  .steam-hero h1 { font-size: var(--text-3xl); }
  .steam-connect-toggle { width: 100%; justify-content: flex-start; }
  .steam-connect-toggle svg { margin-left: auto; }
  .steam-pills { display: grid; grid-template-columns: 1fr 1fr; gap: var(--space-2); }
  .steam-pill { padding: var(--space-3); }
  .steam-pill strong { font-size: var(--text-lg); }
  .steam-pill-time { grid-column: 1 / -1; }
  .steam-profile { padding: var(--space-4); }
  .steam-profile-options { grid-template-columns: 1fr; }
  .steam-toolbar { align-items: stretch; }
  .steam-search { flex-basis: 100%; }
  .steam-segment { flex: 1; }
  .steam-segment button { flex: 1; padding: 0 var(--space-2); }
  .steam-toggle { flex: 1 1 100%; }
  .steam-game { grid-template-columns: 40px minmax(0,1fr) auto; grid-template-areas: 'mark main install' '. time time'; gap: var(--space-2) var(--space-3); padding: var(--space-3) var(--space-2); }
  .steam-game-mark { grid-area: mark; width: 38px; height: 38px; }
  .steam-game-main { grid-area: main; }
  .steam-install { grid-area: install; font-size: var(--text-xs); padding: 4px 6px; }
  .steam-game-time { grid-area: time; }
  .steam-game-time > span:first-child { display: none; }
  .steam-mobile-time { margin-top: 2px; }
}
@media (prefers-reduced-motion:reduce) {
  .steam-game,.steam-profile-options label,.steam-connect-toggle,.steam-connect-toggle svg,.steam-pill,.steam-game-mark,.steam-search,.steam-segment button,.steam-toggle,.steam-clear,.steam-bar > span { transition: none; }
  .steam-bar > span { animation: none; }
  .steam-drawer-enter-active,.steam-drawer-leave-active,.steam-row-enter-active,.steam-row-move { transition: none; }
  .steam-connect-toggle:active,.steam-segment button:active,.steam-toggle:active,.steam-clear:active,.steam-profile-options label:active,.steam-pill:hover,.steam-game:hover .steam-game-mark { transform: none; }
}
</style>
