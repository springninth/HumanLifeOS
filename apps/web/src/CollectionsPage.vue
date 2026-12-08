<script setup lang="ts">
import {ref,computed,watch,onMounted,onUnmounted,nextTick} from 'vue'
import {request,mutate,ApiError} from './api'
import type {Item} from './api'
import type {SourceNote} from './DiaryLibrary.vue'
import Icon from './Icon.vue'
type Entry=Item&{kind:string;notes:string;occurred_on:string|null;amount:number|null;project_id:string|null;source_document_id:string|null;parent_id:string|null;source_candidate_id?:string;evidence_quote?:string;evidence_type?:string;evidence_id?:string;evidence_revision?:number;evidence_stale?:boolean}
type CollectionImage={id:string;filename:string;content_type:string;bytes:number;created_at:string}
type CollectionCategory={code:string;label:string;sort_order:number;archived_at:string|null;item_count:number;revision:number}
type LightboxImage={src:string;alt:string}
const props=defineProps<{projects:Item[];cursor:number;seed?:SourceNote|null;seedEditId?:string}>()
const emit=defineEmits<{changed:[];source:[id:string];history:[id:string];openObject:[kind:'collection',id:string];editFinished:[]}>()
const categories=ref<CollectionCategory[]>([]),categoryError=ref(''),categoryBusy=ref(false),manageCategories=ref(false),newCategory=ref(''),renameCategory=ref<Record<string,string>>({})
const kinds=computed<Record<string,string>>(()=>Object.fromEntries(categories.value.map(c=>[c.code,c.label])))
const items=ref<Entry[]>([]),sources=ref<SourceNote[]>([]),category=ref('all'),q=ref(''),trash=ref(false),error=ref(''),busy=ref(false),loading=ref(true)
const sortBy=ref<'date'|'updated'|'name'>('date'),view=ref<'grid'|'compact'>('grid'),sheetEl=ref<HTMLElement|null>(null)
const edit=ref<Partial<Entry>|null>(null),conflict=ref<Entry|null>(null),images=ref<Record<string,CollectionImage[]>>({}),pendingImages=ref<File[]>([]),imageError=ref(''),imageBusy=ref(false)
const sourceQuery=ref(''),dragging=ref(false),lightbox=ref<{images:LightboxImage[];index:number;zoom:number}|null>(null)
const imageLimit=12,byteLimit=12*1024*1024
const previewUrls=new Map<File,string>()
const categoryCounts=computed(()=>new Map(Object.entries(items.value.reduce<Record<string,number>>((result,item)=>{result[item.kind]=(result[item.kind]||0)+1;return result},{}))))
const filtered=computed(()=>{
  const term=q.value.trim().toLocaleLowerCase()
  return items.value.filter(item=>(category.value==='all'||item.kind===category.value)
    &&(!term||((item.title||'')+' '+(item.notes||'')).toLocaleLowerCase().includes(term)))
    .slice().sort((a,b)=>{
      if(sortBy.value==='name')return (a.title||'').localeCompare(b.title||'','zh-CN')
      const left=(sortBy.value==='updated'?a.updated_at:a.occurred_on)||''
      const right=(sortBy.value==='updated'?b.updated_at:b.occurred_on)||''
      return right.localeCompare(left)||(a.title||'').localeCompare(b.title||'','zh-CN')
    })
})
const visibleCategories=computed(()=>categories.value.filter(c=>!c.archived_at||items.value.some(i=>i.kind===c.code)||edit.value?.kind===c.code))
const selectableCategories=computed(()=>categories.value.filter(c=>!c.archived_at||(!!edit.value?.id&&edit.value.kind===c.code)))
const filteredSources=computed(()=>{const query=sourceQuery.value.trim().toLowerCase();return query?sources.value.filter(s=>(s.relative_path+' '+(s.document_date||'')).toLowerCase().includes(query)).slice(0,30):sources.value.slice(0,20)})
let gen=0
const lightboxCloseButton=ref<HTMLButtonElement|null>(null)
let lightboxReturnFocus:HTMLElement|null=null
function openLightbox(list:LightboxImage[],index:number){if(!list.length)return;lightboxReturnFocus=document.activeElement instanceof HTMLElement?document.activeElement:null;lightbox.value={images:list,index,zoom:1};void nextTick(()=>lightboxCloseButton.value?.focus())}
function closeLightbox(){lightbox.value=null;void nextTick(()=>{if(lightboxReturnFocus?.isConnected)lightboxReturnFocus.focus({preventScroll:true});lightboxReturnFocus=null})}
function imageUrl(collectionId:string,imageId:string){return `/api/v1/collections/${encodeURIComponent(collectionId)}/images/${encodeURIComponent(imageId)}/content`}
function size(bytes:number){return bytes<1024*1024?Math.ceil(bytes/1024)+' KB':(bytes/1024/1024).toFixed(1)+' MB'}
function pendingImageUrl(file:File){let url=previewUrls.get(file);if(!url){url=URL.createObjectURL(file);previewUrls.set(file,url)}return url}
function releasePendingImage(file:File){const url=previewUrls.get(file);if(url){URL.revokeObjectURL(url);previewUrls.delete(file)}}
function clearPendingImages(){for(const file of pendingImages.value)releasePendingImage(file);pendingImages.value=[]}
function viewImages(collectionId:string,index=0){const list=(images.value[collectionId]||[]).map(image=>({src:imageUrl(collectionId,image.id),alt:image.filename}));openLightbox(list,index)}
function viewEditorImages(index:number){const saved=edit.value?.id?(images.value[edit.value.id]||[]).map(image=>({src:imageUrl(edit.value!.id!,image.id),alt:image.filename})):[];const pending=pendingImages.value.map(file=>({src:pendingImageUrl(file),alt:file.name}));const list=[...saved,...pending];openLightbox(list,index)}
function stepImage(step:number){if(lightbox.value){lightbox.value.index=(lightbox.value.index+step+lightbox.value.images.length)%lightbox.value.images.length;lightbox.value.zoom=1}}
function zoomImage(step:number){if(lightbox.value)lightbox.value.zoom=Math.min(4,Math.max(1,Math.round((lightbox.value.zoom+step)*2)/2))}
function onKeydown(event:KeyboardEvent){if(!lightbox.value)return;if(event.key==='Escape'){event.preventDefault();closeLightbox()}else if(event.key==='ArrowLeft')stepImage(-1);else if(event.key==='ArrowRight')stepImage(1);else if(event.key==='+'||event.key==='=')zoomImage(.5);else if(event.key==='-')zoomImage(-.5)}
function closeEditor(){if(busy.value||imageBusy.value)return;const wasSeedEdit=!!props.seedEditId&&edit.value?.id===props.seedEditId;clearPendingImages();edit.value=null;if(wasSeedEdit)emit('editFinished')}
async function loadImages(collectionId:string){try{images.value={...images.value,[collectionId]:(await request<{items:CollectionImage[]}>(`/collections/${collectionId}/images`)).items}}catch(e){if(edit.value?.id===collectionId)imageError.value=(e as Error).message}}
async function load(){
  const n=++gen
  loading.value=true
  error.value=''
  try {
    const result=await request<{items:Entry[]}>('/collections?trash='+trash.value)
    if(n===gen){items.value=result.items;void Promise.all(result.items.map(item=>loadImages(item.id)))}
  }catch(e){if(n===gen)error.value=(e as Error).message}
  finally{if(n===gen)loading.value=false}
}
async function loadCategories(){try{categories.value=(await request<{items:CollectionCategory[]}>('/collection-categories')).items.sort((a,b)=>a.sort_order-b.sort_order);categoryError.value=''}catch(e){categoryError.value=(e as Error).message}}
async function addCategory(){const label=newCategory.value.trim();if(!label||categoryBusy.value)return;categoryBusy.value=true;categoryError.value='';try{await mutate('/collection-categories','POST',{label});newCategory.value='';await loadCategories()}catch(e){categoryError.value=(e as Error).message}finally{categoryBusy.value=false}}
async function rename(c:CollectionCategory){const label=(renameCategory.value[c.code]??c.label).trim();if(!label||label===c.label)return;categoryBusy.value=true;categoryError.value='';try{await mutate(`/collection-categories/${encodeURIComponent(c.code)}`,'PATCH',{label},c.revision);await loadCategories()}catch(e){categoryError.value=(e as Error).message}finally{categoryBusy.value=false}}
async function setArchived(c:CollectionCategory){categoryBusy.value=true;categoryError.value='';try{await mutate(`/collection-categories/${encodeURIComponent(c.code)}/${c.archived_at?'restore':'archive'}`,'POST',{},c.revision);if(category.value===c.code)category.value='all';await loadCategories()}catch(e){categoryError.value=(e as Error).message}finally{categoryBusy.value=false}}
function open(item?:Entry){error.value='';imageError.value='';conflict.value=null;sourceQuery.value='';clearPendingImages();edit.value=item?{...item}:{title:'',kind:categories.value.find(c=>!c.archived_at)?.code||'device',notes:'',occurred_on:new Date().toLocaleDateString('sv-SE'),amount:null,project_id:null,parent_id:null,source_document_id:props.seed?.id||null};if(item)void loadImages(item.id);if(!item&&props.seed)edit.value.occurred_on=props.seed.document_date}
async function openSeedEdit(id:string){if(!id)return;try{const result=await request<{item:Entry}>(`/collections/${encodeURIComponent(id)}`);if(props.seedEditId===id)open(result.item)}catch(e){error.value='指定条目暂时无法读取：'+(e as Error).message}}
function addImages(picked:File[]){const valid=picked.filter(file=>['image/jpeg','image/png','image/webp','image/gif'].includes(file.type)&&file.size<=byteLimit),current=(edit.value?.id?images.value[edit.value.id]?.length||0:0)+pendingImages.value.length;if(picked.length!==valid.length)imageError.value='只接受 JPEG、PNG、WebP、GIF，且单张不超过 12 MiB。';if(current+valid.length>imageLimit){imageError.value=`每个条目最多 ${imageLimit} 张图片。`;pendingImages.value.push(...valid.slice(0,Math.max(0,imageLimit-current)))}else pendingImages.value.push(...valid)}
function chooseImages(event:Event){const input=event.target as HTMLInputElement;addImages(Array.from(input.files||[]));input.value=''}
function dropImages(event:DragEvent){dragging.value=false;event.preventDefault();addImages(Array.from(event.dataTransfer?.files||[]))}
function removePending(index:number){const [file]=pendingImages.value.splice(index,1);if(file)releasePendingImage(file)}
async function uploadPending(collectionId:string){if(!pendingImages.value.length)return true;imageBusy.value=true;imageError.value='';const failed:File[]=[],errors:string[]=[];for(const file of pendingImages.value){const form=new FormData();form.append('file',file);try{const response=await fetch(`/api/v1/collections/${encodeURIComponent(collectionId)}/images`,{method:'POST',headers:{'Idempotency-Key':crypto.randomUUID()},body:form,signal:AbortSignal.timeout(30000)});let body:{message?:string}={};try{body=await response.json()}catch{/* response status is enough */}if(!response.ok)throw new Error(body.message||`上传失败（${response.status}）`);releasePendingImage(file)}catch(e){failed.push(file);errors.push(`${file.name}：${e instanceof Error?e.message:'图片上传失败。'}`)}}pendingImages.value=failed;imageBusy.value=false;await loadImages(collectionId);if(errors.length)imageError.value=`${errors.length} 张图片未上传成功：${errors.join('；')}。条目已保存，可保留图片并重试。`;return !failed.length}
async function save(){if(!edit.value||busy.value)return;busy.value=true;error.value='';const e=edit.value,body={title:e.title,kind:e.kind,notes:e.notes||'',occurred_on:e.occurred_on||null,amount:e.amount===null||e.amount===undefined||String(e.amount)===''?null:Number(e.amount),project_id:e.project_id||null,source_document_id:e.source_document_id||null,parent_id:e.parent_id||null};try{const result=await mutate('/collections'+(e.id?'/'+e.id:''),e.id?'PATCH':'POST',body,e.id?e.revision:undefined),saved=result.item as Entry;edit.value={...saved};await load();emit('changed');if(await uploadPending(saved.id)){const wasSeedEdit=!!props.seedEditId&&saved.id===props.seedEditId;clearPendingImages();edit.value=null;if(wasSeedEdit)emit('editFinished')}}catch(err){error.value=(err as Error).message;if(err instanceof ApiError&&err.status===412)conflict.value=err.details.current as Entry}finally{busy.value=false}}
async function deleteImage(image:CollectionImage){if(!edit.value?.id||imageBusy.value)return;imageBusy.value=true;imageError.value='';try{await mutate(`/collections/${edit.value.id}/images/${image.id}`,'DELETE');await loadImages(edit.value.id)}catch(e){imageError.value=(e as Error).message}finally{imageBusy.value=false}}
async function remove(item:Entry){if(busy.value)return;busy.value=true;try{await mutate(`/collections/${item.id}/${trash.value?'restore':'delete'}`,'POST',{},item.revision);await load();emit('changed')}catch(err){error.value=(err as Error).message}finally{busy.value=false}}
watch(()=>props.cursor,load);watch(trash,()=>{items.value=[];void load()});watch(()=>props.seedEditId,id=>{if(id)void openSeedEdit(id)})
const reduceMotion=()=>typeof window!=='undefined'&&!!window.matchMedia?.('(prefers-reduced-motion: reduce)').matches
function focusSheet(){(sheetEl.value?.querySelector('input,select,textarea') as HTMLElement|null)?.focus({preventScroll:true})}
watch(()=>edit.value?(edit.value.id||'new'):'',(key,old)=>{if(key&&(!old||!busy.value))void nextTick(()=>sheetEl.value?.scrollIntoView({behavior:reduceMotion()?'auto':'smooth',block:'start'}))})
onMounted(async()=>{window.addEventListener('keydown',onKeydown);await Promise.all([load(),loadCategories()]);try{sources.value=(await request<{items:SourceNote[]}>('/sources')).items}catch(e){error.value=(e as Error).message}if(props.seedEditId)await openSeedEdit(props.seedEditId);else if(props.seed)open()})
onUnmounted(()=>{window.removeEventListener('keydown',onKeydown);for(const url of previewUrls.values())URL.revokeObjectURL(url);previewUrls.clear()})
</script>
<template>
<header class="archive-collection-hero">
  <div><span class="archive-collection-eyebrow">MY COLLECTION / LIFE ARCHIVE</span><h1>{{trash?'回收站':'物品与足迹'}}<span aria-hidden="true">.</span></h1></div>
  <div class="archive-collection-hero-side">
    <div class="archive-collection-summary"><strong>{{items.length}}</strong><span>{{trash?'回收站条目':'当前收藏条目'}}</span></div>
    <button v-if="!trash" class="primary archive-collection-cta" type="button" :aria-expanded="!!edit&&!edit.id" @click="open()"><Icon name="plus" :size="16"/>新增条目</button>
  </div>
</header>
<Transition name="coll-sheet" @after-enter="focusSheet">
  <div v-if="edit" ref="sheetEl" class="coll-sheet">
    <div class="coll-sheet-clip">
      <section class="modal collection-modal collection-sheet" role="region" aria-labelledby="collection-title">
        <div class="section-heading"><h2 id="collection-title">{{edit.id?'编辑条目':'登记藏品与足迹'}}</h2><button class="icon-button" type="button" :disabled="busy||imageBusy" aria-label="关闭条目编辑" @click="closeEditor"><Icon name="close"/></button></div>
        <form class="coll-form" @submit.prevent="save">
          <label class="coll-f-title">名称<input v-model="edit.title" aria-label="条目名称" required maxlength="200" placeholder="例如：第一台相机的包装盒"/></label>
          <div class="form-two coll-f-meta"><label>类别<select v-model="edit.kind" aria-label="条目类别" required><option v-for="c in selectableCategories" :key="c.code" :value="c.code">{{c.label}}{{c.archived_at?'（已归档）':''}}</option></select></label><label>发生 / 获得日期<input v-model="edit.occurred_on" type="date" aria-label="条目日期"/></label></div>
          <label class="coll-f-notes">说明<textarea v-model="edit.notes" aria-label="条目说明" maxlength="10000" placeholder="放在哪里、为什么留下、这段旅程的起终点……"/></label>
          <section class="collection-images coll-f-images" :class="{'is-dragging':dragging}" @dragenter.prevent="dragging=true" @dragover.prevent="dragging=true" @dragleave.prevent="dragging=false" @drop="dropImages">
            <div class="section-heading"><div><h3>照片</h3><p>拖入或选择 · 最多 12 张，单张 12 MiB</p></div><label class="secondary image-picker">选择图片<input type="file" accept="image/jpeg,image/png,image/webp,image/gif" multiple @change="chooseImages"/></label></div>
            <p v-if="!edit.id" class="inline-note">保存条目后自动上传已选图片。失败的图片会留在这里，可重试。</p>
            <div class="image-gallery"><figure v-for="(image,index) in (edit.id?(images[edit.id]||[]):[])" :key="image.id"><button type="button" class="gallery-preview" :aria-label="'放大'+image.filename" @click="viewEditorImages(index)"><img :src="imageUrl(edit.id!,image.id)" :alt="image.filename"/></button><figcaption>{{image.filename}} · {{size(image.bytes)}} <button type="button" class="text-button" :disabled="imageBusy" @click="deleteImage(image)">移除</button></figcaption></figure><figure v-for="(file,index) in pendingImages" :key="file.name+index" class="pending-image"><button type="button" class="gallery-preview" :aria-label="'放大'+file.name" @click="viewEditorImages((edit.id?images[edit.id]?.length||0:0)+index)"><img :src="pendingImageUrl(file)" :alt="file.name"/></button><figcaption>{{file.name}} · {{size(file.size)}} · 待上传 <button type="button" class="text-button" :disabled="imageBusy" @click="removePending(index)">取消</button></figcaption></figure></div>
            <p v-if="imageError" class="form-error">{{imageError}}</p></section>
          <details class="collection-links coll-f-links" :open="!!seed"><summary>其他关联与金额（可选）</summary>
            <label>所属设备 / 行程 / 其他条目<select v-model="edit.parent_id"><option :value="null">没有关联</option><option v-for="p in items.filter(i=>i.id!==edit?.id)" :key="p.id" :value="p.id">{{kinds[p.kind]||p.kind}} · {{p.title}}</option></select></label>
            <label>关联项目<select v-model="edit.project_id"><option :value="null">没有关联</option><option v-for="p in projects" :key="p.id" :value="p.id">{{p.title}}</option></select></label>
            <label>查找已有来源日记<input v-model="sourceQuery" type="search" placeholder="输入日期或文件名；不关联也可以保存"/></label>
            <label>来源日记<select v-model="edit.source_document_id"><option :value="null">不关联日记</option><option v-if="edit.source_document_id&&!filteredSources.some(s=>s.id===edit?.source_document_id)" :value="edit.source_document_id">{{sources.find(s=>s.id===edit?.source_document_id)?.relative_path||'当前关联日记'}}</option><option v-for="s in filteredSources" :key="s.id" :value="s.id">{{s.relative_path}}</option></select></label>
            <label>登记金额（人民币）<input v-model="edit.amount" type="number" min="0" max="999999999999.99" step="0.01"/></label></details>
          <div v-if="conflict" class="conflict-panel coll-f-wide"><strong>这个条目已有新版本</strong><pre>{{JSON.stringify(conflict,null,2)}}</pre><button type="button" class="secondary" @click="edit.revision=conflict.revision;conflict=null">已比较，使用新版本继续保存</button></div>
          <p v-if="error" class="form-error coll-f-wide">{{error}}</p>
          <footer class="coll-f-wide"><span>{{pendingImages.length?'将保存条目并上传 '+pendingImages.length+' 张图片。':'之后也可以补充关联和照片。'}}</span><span class="coll-f-actions"><button type="button" class="secondary" :disabled="busy||imageBusy" @click="closeEditor">取消</button><button class="primary" :disabled="busy||imageBusy||!!conflict||!categories.length">{{busy?'保存中…':imageBusy?'上传中…':pendingImages.length&&edit.id?'保存并重试上传':'保存条目'}}</button></span></footer>
        </form>
      </section>
    </div>
  </div>
</Transition>
<div class="module-toolbar archive-collection-toolbar">
  <label class="search-box"><Icon name="search" :size="16"/><input v-model="q" type="search" aria-label="搜索藏品与足迹" placeholder="搜索名称、备注…"/></label>
  <label class="archive-collection-sort">排序<select v-model="sortBy" aria-label="条目排序"><option value="date">按发生日期</option><option value="updated">最近更新</option><option value="name">按名称</option></select></label>
  <div class="coll-view-switch" role="group" aria-label="查看方式"><button type="button" :aria-pressed="view==='grid'" :class="{selected:view==='grid'}" @click="view='grid'">卡片</button><button type="button" :aria-pressed="view==='compact'" :class="{selected:view==='compact'}" @click="view='compact'">紧凑</button></div>
  <button class="secondary" type="button" @click="trash=!trash">{{trash?'返回收藏':'回收站'}}</button>
</div>

<div class="archive-collection-categories">
  <div class="category-tabs" role="group" aria-label="条目类别">
    <button type="button" :aria-pressed="category==='all'" :class="{selected:category==='all'}" @click="category='all'">全部 <small>{{items.length}}</small></button>
    <button v-for="c in visibleCategories" :key="c.code" type="button" :aria-pressed="category===c.code" :class="{selected:category===c.code}" @click="category=c.code">{{c.label}} <small>{{categoryCounts.get(c.code)||0}}</small></button>
  </div>
  <button type="button" class="category-manage-toggle" @click="manageCategories=true">管理类别</button>
</div>
<p v-if="loading||error||q||category!=='all'" class="archive-collection-results" role="status">{{loading?'正在读取收藏…':error?'收藏读取失败':`当前显示 ${filtered.length} / ${items.length} 项`}}</p>
<p v-if="categoryError" class="form-error" role="alert">类别未载入或保存失败：{{categoryError}}</p>
<div v-if="manageCategories" class="modal-overlay"><section class="modal category-manager" role="dialog" aria-modal="true" aria-labelledby="category-title"><div class="section-heading"><h2 id="category-title">管理藏品类别</h2><button class="icon-button" aria-label="关闭类别管理" @click="manageCategories=false"><Icon name="close"/></button></div><p class="inline-note">归档会从新建选项中隐藏类别，已有藏品仍保留类别名称和历史。</p><form class="category-create" @submit.prevent="addCategory"><input v-model="newCategory" aria-label="新类别名称" maxlength="40" placeholder="新增类别，例如：书籍"/><button class="primary" :disabled="categoryBusy||!newCategory.trim()">添加类别</button></form><div class="category-manager-list"><div v-for="c in categories" :key="c.code" class="category-manager-row"><input v-model="renameCategory[c.code]" :aria-label="'重命名'+c.label" :placeholder="c.label" maxlength="40"/><small>{{c.item_count}} 条{{c.archived_at?' · 已归档':''}}</small><button class="secondary" :disabled="categoryBusy||!(renameCategory[c.code]||'').trim()" @click="rename(c)">保存名称</button><button class="text-button" :disabled="categoryBusy" @click="setArchived(c)">{{c.archived_at?'恢复':'归档'}}</button></div></div><p v-if="categoryError" class="form-error">{{categoryError}}</p></section></div>
<p v-if="error&&!edit" role="alert" class="error-banner">{{error}}</p><div v-if="!loading&&!error&&!filtered.length" class="empty panel archive-collection-empty">
  <Icon name="box" :size="32"/>
  <h3>{{items.length?'没有符合筛选条件的条目':trash?'回收站里没有条目':'给珍藏的东西，一个能找回的位置'}}</h3>
  <p>{{items.length?'试试其他关键词或类别，也可以清空筛选条件。':'例如一台电脑和它的包装盒，或者一段旅程与对应的车票。'}}</p>
  <button v-if="items.length" type="button" class="secondary" @click="q='';category='all'">清除筛选</button>
</div>
﻿<div v-if="loading&&!items.length" class="collection-grid archive-collection-grid" aria-hidden="true"><div v-for="n in 6" :key="n" class="coll-skeleton"><span></span><span></span><span></span></div></div>
<TransitionGroup v-if="!error&&(!loading||items.length)" tag="div" name="coll-card" appear :class="['collection-grid','archive-collection-grid',{'is-compact':view==='compact'}]">
  <article v-for="(item,index) in filtered" :key="item.id" :style="{'--i':Math.min(index,12)}" :class="['panel','collection-card',{'is-editing':edit?.id===item.id}]">
    <button v-if="images[item.id]?.length" class="collection-cover" :aria-label="'放大查看'+item.title+'的照片'" @click="viewImages(item.id)"><img :src="imageUrl(item.id,images[item.id][0].id)" :alt="images[item.id][0].filename" loading="lazy"/><span v-if="images[item.id].length>1">+{{images[item.id].length-1}}</span></button>
    <div v-else class="archive-collection-no-photo" aria-label="这个条目尚未添加照片"><Icon name="box" :size="27"/></div>
    <div class="section-heading"><span class="pill">{{kinds[item.kind]||item.kind}}</span><button class="icon-button" :aria-label="'编辑条目：'+item.title" :disabled="trash" @click="open(item)"><Icon name="edit" :size="16"/></button></div>
    <h2>{{item.title}}</h2>
    <p v-if="item.notes" class="preserve">{{item.notes}}</p>
    <div class="coll-chips"><span class="coll-chip"><small>日期</small>{{item.occurred_on||'尚未填写'}}</span><span v-if="item.amount!==null" class="coll-chip"><small>登记金额</small>¥ {{Number(item.amount).toFixed(2)}}</span></div>
    <dl v-if="item.parent_id||item.project_id"><template v-if="item.parent_id"><dt>关联条目</dt><dd>{{items.find(i=>i.id===item.parent_id)?.title||'关联条目位于回收站'}}</dd></template><template v-if="item.project_id"><dt>关联项目</dt><dd>{{projects.find(p=>p.id===item.project_id)?.title||'项目'}}</dd></template></dl>
    <button v-if="item.source_document_id" class="text-button" @click="emit('source',item.source_document_id)"><Icon name="book" :size="14"/>查看来源日记</button>
    <footer><button class="text-button coll-open" @click="emit('openObject','collection',item.id)">查看详情 <span aria-hidden="true">→</span></button><button class="text-button" @click="emit('history',item.id)">修订历史</button><button class="text-button" :disabled="busy" @click="remove(item)">{{trash?'恢复条目':'移到回收站'}}</button></footer>
  </article>
</TransitionGroup>
<div v-if="lightbox" class="collection-lightbox" role="dialog" aria-modal="true" aria-label="照片大图查看" @click.self="closeLightbox()"><div class="lightbox-tools"><button aria-label="缩小照片" :disabled="lightbox.zoom<=1" @click="zoomImage(-.5)">−</button><span>{{Math.round(lightbox.zoom*100)}}%</span><button aria-label="放大照片" :disabled="lightbox.zoom>=4" @click="zoomImage(.5)">+</button><button class="lightbox-reset" :disabled="lightbox.zoom===1" @click="lightbox.zoom=1">适应屏幕</button></div><button ref="lightboxCloseButton" type="button" class="lightbox-close" aria-label="关闭大图" @click="closeLightbox()">×</button><button v-if="lightbox.images.length>1" class="lightbox-nav" aria-label="上一张" @click="stepImage(-1)">‹</button><figure><div class="lightbox-stage" :class="{'is-zoomed':lightbox.zoom>1}"><img :src="lightbox.images[lightbox.index].src" :alt="lightbox.images[lightbox.index].alt" :style="lightbox.zoom>1?{width:(lightbox.zoom*100)+'%'}:{}"/></div><figcaption>{{lightbox.images[lightbox.index].alt}} · {{lightbox.index+1}} / {{lightbox.images.length}}</figcaption></figure><button v-if="lightbox.images.length>1" class="lightbox-nav" aria-label="下一张" @click="stepImage(1)">›</button></div>
</template>



<style scoped>
/* The collection shelf: browsing stays unobstructed; creating/editing slides open above the gallery. */
.archive-collection-hero {
  display: flex; align-items: flex-end; justify-content: space-between; gap: var(--space-5);
  padding: 0 0 var(--space-5); margin-bottom: var(--space-5); border-bottom: 1px solid var(--line);
}
.archive-collection-eyebrow { font-size: var(--text-xs); letter-spacing: .11em; color: var(--signal-ink); font-weight: 680; }
.archive-collection-hero h1 { margin: var(--space-2) 0 0; font-family: var(--font-display); font-size: var(--text-collection-hero); font-weight: 720; letter-spacing: -.055em; line-height: 1.2; }
.archive-collection-hero h1 span { color: var(--signal-ink); }
.archive-collection-hero-side { flex: none; display: flex; align-items: center; gap: var(--space-4); }
.archive-collection-summary { display: flex; flex-direction: column; align-items: flex-end; gap: 3px; }
.archive-collection-summary strong { font-size: var(--text-3xl); font-variant-numeric: tabular-nums; color: var(--ink); line-height: 1.1; }
.archive-collection-summary span { font-size: var(--text-xs); color: var(--ink-3); }
.archive-collection-cta { min-height: 44px; padding-inline: var(--space-5); }
.archive-collection-cta,.coll-view-switch button,.archive-collection-toolbar .secondary { transition: transform var(--motion-fast) var(--motion-ease),background-color var(--motion-control) var(--motion-ease),border-color var(--motion-control) var(--motion-ease),color var(--motion-control) var(--motion-ease); }
.archive-collection-cta:active,.archive-collection-toolbar .secondary:active,.coll-view-switch button:active { transform: scale(.97); }

/* Sheet: grid-rows 0fr -> 1fr gives a true height animation without measuring. */
.coll-sheet { display: grid; grid-template-rows: 1fr; margin-bottom: var(--space-5); }
.coll-sheet-clip { min-height: 0; overflow: hidden; padding: 2px; margin: -2px; }
.coll-sheet-enter-active { transition: grid-template-rows var(--motion-panel) var(--motion-ease),opacity var(--motion-control) var(--motion-ease),transform var(--motion-panel) var(--motion-ease); }
.coll-sheet-leave-active { transition: grid-template-rows var(--motion-control) var(--motion-ease),opacity var(--motion-fast) var(--motion-ease),margin var(--motion-control) var(--motion-ease); }
.coll-sheet-enter-from { grid-template-rows: 0fr; opacity: 0; transform: translateY(-8px); }
.coll-sheet-leave-to { grid-template-rows: 0fr; opacity: 0; margin-bottom: 0; }
.coll-sheet-clip > .collection-sheet.modal {
  width: 100%; max-width: none; max-height: none; overflow: visible; margin: 0; animation: none;
  padding: var(--space-5) var(--space-6); border: 1px solid var(--signal-line); border-radius: var(--radius-lg);
  background: var(--surface); box-shadow: var(--shadow-card-lift);
}
.collection-sheet .section-heading { margin-bottom: var(--space-2); }
.coll-form { display: grid; grid-template-columns: minmax(0,1fr); gap: 0 var(--space-6); align-items: start; }
.coll-f-wide,.coll-f-links { grid-column: 1 / -1; }
.coll-form .collection-images.coll-f-images { margin-top: var(--space-4); transition: border-color var(--motion-control) var(--motion-ease),background-color var(--motion-control) var(--motion-ease),box-shadow var(--motion-control) var(--motion-ease); }
.coll-form .collection-images.is-dragging { border-color: var(--accent); background: var(--accent-soft); box-shadow: var(--shadow-action-ring); }
.coll-form .collection-images .section-heading { align-items: flex-start; flex-wrap: wrap; }
.coll-form .collection-images .section-heading p { margin: var(--space-1) 0 0; color: var(--ink-3); font-size: var(--text-xs); }
.coll-form .coll-f-notes textarea { min-height: 110px; }
.coll-f-actions { display: inline-flex; gap: var(--space-2); }
.collection-sheet footer { flex-wrap: wrap; }
@media (min-width:1000px) {
  .coll-form { grid-template-columns: minmax(0,1.1fr) minmax(0,1fr); }
  .coll-f-title,.coll-f-meta,.coll-f-notes { grid-column: 1; }
  .coll-form .coll-f-images { grid-column: 2; grid-row: 1 / span 3; margin-top: var(--space-4); height: calc(100% - var(--space-4)); }
}

.archive-collection-toolbar { gap: var(--space-3); margin-bottom: var(--space-3); padding: var(--space-2); border: 1px solid var(--line); border-radius: var(--radius-lg); background: var(--surface); box-shadow: var(--shadow-xs); }
.archive-collection-toolbar .search-box { min-width: min(240px,100%); flex: 1 1 270px; padding: 0 var(--space-3); border-radius: var(--radius-md); background: var(--brand-paper); transition: box-shadow var(--motion-control) var(--motion-ease),background-color var(--motion-control) var(--motion-ease); }
.archive-collection-toolbar .search-box:focus-within { background: var(--surface); box-shadow: var(--shadow-action-ring); }
.archive-collection-toolbar .search-box input { min-width: 0; width: 100%; border: 0; background: transparent; box-shadow: none; outline: none; }
.archive-collection-sort { display: flex; gap: var(--space-2); align-items: center; color: var(--ink-3); font-size: var(--text-xs); white-space: nowrap; }
.archive-collection-sort select { min-height: 40px; border-color: var(--line); border-radius: var(--radius-md); background: var(--surface); color: var(--ink-2); font-size: var(--text-sm); }
.coll-view-switch { display: inline-flex; padding: 3px; gap: 2px; border-radius: var(--radius-md); background: var(--surface-3); }
.coll-view-switch button { min-height: 34px; padding: 0 var(--space-3); border: 0; border-radius: var(--radius-sm); background: transparent; color: var(--ink-3); font-size: var(--text-sm); font-weight: 600; cursor: pointer; }
.coll-view-switch button.selected { background: var(--surface); color: var(--ink); box-shadow: var(--shadow-sm); }
.archive-collection-categories { display: flex; align-items: center; gap: var(--space-3); margin-bottom: var(--space-2); }
.archive-collection-categories .category-tabs {
  flex: 1; display: flex; flex-wrap: nowrap; min-width: 0; overflow-x: auto;
  margin: 0; padding: 5px 1px; gap: var(--space-2); scroll-snap-type: x proximity;
  overscroll-behavior-x: contain; scrollbar-width: thin; -webkit-overflow-scrolling: touch;
}
.archive-collection-categories .category-tabs button {
  flex: none; min-height: 38px; white-space: nowrap; scroll-snap-align: start;
  border-radius: var(--radius-pill); background: var(--surface); font-weight: 600;
  transition: border-color var(--motion-control) var(--motion-ease), background-color var(--motion-control) var(--motion-ease), color var(--motion-control) var(--motion-ease), transform var(--motion-fast) var(--motion-ease);
}
.archive-collection-categories .category-tabs button[aria-pressed="true"] { border-color: var(--signal-line); background: var(--signal-soft); color: var(--signal-ink); }
.archive-collection-categories .category-tabs button:active { transform: scale(.96); }
.archive-collection-categories .category-manage-toggle {
  flex: none; min-height: 38px; padding: 7px var(--space-3); border: 1px solid var(--line);
  border-radius: var(--radius-md); color: var(--ink-2); background: var(--brand-paper); font-size: var(--text-sm);
  transition: transform var(--motion-fast) var(--motion-ease),border-color var(--motion-control) var(--motion-ease);
}
.archive-collection-categories .category-manage-toggle:hover { border-color: var(--line-strong); }
.archive-collection-categories .category-manage-toggle:active { transform: scale(.97); }
.archive-collection-results { margin: 0 0 var(--space-4); color: var(--ink-3); font-size: var(--text-xs); font-variant-numeric: tabular-nums; }

/* Gallery */
.archive-collection-grid { position: relative; gap: var(--space-4); align-items: stretch; }
.archive-collection-grid .collection-card {
  display: flex; flex-direction: column; min-width: 0; position: relative;
  padding: var(--space-4); border: 1px solid var(--line); border-radius: var(--radius-lg);
  background: var(--surface); box-shadow: var(--shadow-xs);
  transition: border-color var(--motion-control) var(--motion-ease), transform var(--motion-control) var(--motion-ease-spring), box-shadow var(--motion-control) var(--motion-ease);
}
.archive-collection-grid .collection-card.is-editing { border-color: var(--accent); box-shadow: var(--shadow-action-ring); }
.archive-collection-grid .collection-card .collection-cover { flex: none; height: 194px; border-radius: var(--radius-md); width: 100%; margin: 0 0 var(--space-4); }
.archive-collection-grid .collection-card .collection-cover img { transition: transform var(--motion-panel) var(--motion-ease); }
.archive-collection-no-photo {
  display: flex; align-items: center; justify-content: center; flex: none;
  width: 100%; height: 194px; margin-bottom: var(--space-4); border: 1px solid var(--line-soft);
  border-radius: var(--radius-md); background: var(--brand-paper);
  color: var(--signal-ink); opacity: .9;
}
.archive-collection-grid .collection-card .section-heading { margin-bottom: var(--space-2); }
.archive-collection-grid .collection-card h2 { font-size: var(--text-xl); font-weight: 700; letter-spacing: -.025em; overflow-wrap: anywhere; }
.archive-collection-grid .collection-card > p { display: -webkit-box; -webkit-line-clamp: 3; -webkit-box-orient: vertical; overflow: hidden; min-height: 2.8em; white-space: pre-wrap; line-height: 1.75; }
.coll-chips { display: flex; flex-wrap: wrap; gap: var(--space-2); margin: var(--space-2) 0 var(--space-3); }
.coll-chip { display: inline-flex; align-items: center; gap: var(--space-2); padding: 3px var(--space-3); border: 1px solid var(--line-soft); border-radius: var(--radius-pill); background: var(--brand-paper); color: var(--ink-2); font-size: var(--text-xs); font-variant-numeric: tabular-nums; }
.coll-chip small { color: var(--ink-3); font-size: var(--text-xs); }
.archive-collection-grid .collection-card dl { grid-template-columns: minmax(65px,auto) minmax(0,1fr); gap: var(--space-2); }
.archive-collection-grid .collection-card footer { margin-top: auto; padding-top: var(--space-2); gap: var(--space-2); flex-wrap: wrap; }
.archive-collection-grid .collection-card footer button { font-size: var(--text-xs); }
.coll-open span { display: inline-block; transition: transform var(--motion-control) var(--motion-ease); }
.coll-open:hover span { transform: translateX(3px); }
.archive-collection-empty { max-width: none; padding: var(--space-8); background: var(--brand-paper); border: 1px dashed var(--line-strong); }
.archive-collection-empty .secondary { margin-top: var(--space-3); }

/* Compact view: thumbnail rows for scanning many items. */
.archive-collection-grid.is-compact { grid-template-columns: minmax(0,1fr); gap: var(--space-3); }
.archive-collection-grid.is-compact .collection-card { display: grid; grid-template-columns: 120px minmax(0,1fr); column-gap: var(--space-4); align-content: start; padding: var(--space-3); }
.archive-collection-grid.is-compact .collection-card > * { grid-column: 2; }
.archive-collection-grid.is-compact .collection-card > .collection-cover,.archive-collection-grid.is-compact .collection-card > .archive-collection-no-photo { grid-column: 1; grid-row: 1 / span 8; width: 120px; height: 120px; margin: 0; align-self: start; }
.archive-collection-grid.is-compact .collection-card h2 { font-size: var(--text-lg); }
.archive-collection-grid.is-compact .collection-card > p { -webkit-line-clamp: 1; min-height: 0; }
.archive-collection-grid.is-compact .coll-chips { margin: var(--space-1) 0 var(--space-2); }
@media (min-width:1100px) {
  .archive-collection-grid.is-compact { grid-template-columns: repeat(2,minmax(0,1fr)); }
}

/* Skeleton */
.coll-skeleton { display: grid; gap: var(--space-3); padding: var(--space-4); border: 1px solid var(--line-soft); border-radius: var(--radius-lg); background: var(--surface); }
.coll-skeleton span { display: block; height: 14px; border-radius: var(--radius-pill); background: linear-gradient(90deg,var(--surface-3) 0%,var(--brand-paper) 50%,var(--surface-3) 100%); background-size: 200% 100%; animation: coll-shimmer 1.4s linear infinite; }
.coll-skeleton span:first-child { height: 150px; border-radius: var(--radius-md); }
.coll-skeleton span:last-child { width: 60%; }
@keyframes coll-shimmer { from { background-position: 100% 0; } to { background-position: -100% 0; } }

/* Gallery choreography: cards rise in with a stagger, neighbours glide into place, leavers vanish cleanly. */
.coll-card-enter-active { transition: opacity var(--motion-panel) var(--motion-ease), transform var(--motion-panel) var(--motion-ease-spring); transition-delay: calc(var(--i,0) * var(--motion-stagger)); }
.coll-card-move { transition: transform var(--motion-panel) var(--motion-ease); }
.coll-card-leave-active { display: none; }
.coll-card-enter-from { opacity: 0; transform: translateY(12px) scale(.98); }

@media (hover:hover) and (pointer:fine) {
  .archive-collection-grid .collection-card:hover { transform: translateY(-3px); border-color: var(--signal-line); box-shadow: var(--shadow-card-lift); }
  .archive-collection-grid .collection-card:hover .collection-cover img { transform: scale(1.04); }
}
.archive-collection-grid .collection-card:active { transform: scale(.99); }
@media (max-width:680px) {
  .archive-collection-hero { flex-wrap: wrap; align-items: flex-start; }
  .archive-collection-hero-side { width: 100%; justify-content: space-between; }
  .archive-collection-summary { flex-direction: row; align-items: baseline; gap: var(--space-2); }
  .archive-collection-hero h1 { font-size: var(--text-3xl); }
  .archive-collection-toolbar .search-box { flex-basis: 100%; }
  .archive-collection-toolbar .secondary { flex: 1; justify-content: center; }
  .archive-collection-sort { flex: 1; }
  .archive-collection-sort select { flex: 1; min-width: 0; }
  .archive-collection-categories { flex-direction: column; align-items: stretch; gap: var(--space-2); }
  .archive-collection-categories .category-manage-toggle { align-self: flex-end; }
  .archive-collection-grid .collection-card { padding: var(--space-4); }
  .archive-collection-grid .collection-card .collection-cover { height: 176px; }
  .archive-collection-no-photo { height: 176px; }
  .archive-collection-grid.is-compact .collection-card { grid-template-columns: 88px minmax(0,1fr); column-gap: var(--space-3); }
  .archive-collection-grid.is-compact .collection-card > .collection-cover,.archive-collection-grid.is-compact .collection-card > .archive-collection-no-photo { width: 88px; height: 88px; }
  .coll-sheet-clip > .collection-sheet.modal { padding: var(--space-4); }
  .coll-f-actions { width: 100%; }
  .coll-f-actions > button { flex: 1; justify-content: center; }
}
@media (prefers-reduced-motion:reduce) {
  .archive-collection-grid .collection-card,.archive-collection-grid .collection-card .collection-cover img,
  .archive-collection-categories .category-tabs button,.archive-collection-cta,.coll-view-switch button,.archive-collection-toolbar .secondary,
  .archive-collection-categories .category-manage-toggle,.coll-open span,.archive-collection-toolbar .search-box,.coll-form .collection-images.coll-f-images { transition: none; }
  .coll-sheet-enter-active,.coll-sheet-leave-active,.coll-card-enter-active,.coll-card-move { transition: none; }
  .coll-skeleton span { animation: none; }
  .archive-collection-grid .collection-card:hover,.archive-collection-grid .collection-card:active,.archive-collection-categories .category-tabs button:active,
  .archive-collection-cta:active,.archive-collection-toolbar .secondary:active,.coll-view-switch button:active,.archive-collection-categories .category-manage-toggle:active { transform: none; }
  .archive-collection-grid .collection-card:hover .collection-cover img,.coll-open:hover span { transform: none; }
}
</style>