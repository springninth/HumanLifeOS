<script setup lang="ts">
import {computed, ref} from 'vue'
import DOMPurify from 'dompurify'
import {marked} from 'marked'
const props=withDefaults(defineProps<{source?:string;empty?:string;showSource?:boolean;hideTechnicalMetadata?:boolean}>(),{source:'',empty:'暂无内容。',showSource:true,hideTechnicalMetadata:false})
const copied=ref(false)
function escapeHtml(value:string){return value.replace(/[&<>'"]/g,char=>({'&':'&amp;','<':'&lt;','>':'&gt;',"'":'&#39;','"':'&quot;'}[char]!))}
marked.use({renderer:{link({href,title,tokens}) {const label=this.parser.parseInline(tokens);try {const url=new URL(href,window.location.origin);if(url.protocol==='http:'||url.protocol==='https:')return `<a href="${escapeHtml(url.href)}" target="_blank" rel="noopener noreferrer"${title?` title="${escapeHtml(title)}"`:''}>${label}</a>`} catch {/* display unsafe links as their label */}return label},image({text}) { return `<span class="markdown-image-alt">[图片：${escapeHtml(text||'未提供说明')}]</span>` }}})
const readable=computed(()=>props.hideTechnicalMetadata?props.source
  .replace(/^#\s*保研日期记录\s*[:：]\s*\d{4}-\d{2}-\d{2}\s*\r?\n/gim,'')
  .replace(/日期取自汇总表中的事项日期或邮件头原始日期。申请材料日期只表示最早留痕；计划与回顾按原文标注。/g,'')
  .replace(/来源汇总\s*SHA-256\s*[:：]\s*[a-f0-9]{64}/gi,'')
  .replace(/[；;]\s*SHA-256\s*[:：]?\s*[a-f0-9]{8,64}/gi,'')
  .replace(/SHA-256\s*[:：]\s*[a-f0-9]{8,64}/gi,''):props.source)
const html=computed(()=>DOMPurify.sanitize(marked.parse(readable.value||props.empty,{async:false}) as string,{USE_PROFILES:{html:true},FORBID_TAGS:['img','style','svg','math'],FORBID_ATTR:['style'],ALLOWED_URI_REGEXP:/^(?:(?:https?):|[^a-z]|[a-z+.-]+(?:[^a-z+.-:]|$))/i}))
async function copySource(){try {await navigator.clipboard.writeText(props.source);copied.value=true;setTimeout(()=>copied.value=false,1600)} catch {copied.value=false}}
</script>
<template><div class="markdown-content"><div class="markdown-reader" v-html="html"></div><details v-if="showSource" class="markdown-source"><summary>查看 Markdown 原文</summary><button class="text-button" type="button" @click="copySource">{{copied?'已复制':'复制原文'}}</button><pre>{{source}}</pre></details></div></template>
