<script setup lang="ts">
defineProps<{name: string; size?: number}>()
const paths: Record<string,string> = {
 heart:'M20.8 4.8a5.5 5.5 0 0 0-7.8 0L12 5.8l-1-1a5.5 5.5 0 0 0-7.8 7.8L12 21l8.8-8.4a5.5 5.5 0 0 0 0-7.8ZM3 12h5l2-3 3 6 2-3h6',
 chart:'M4 3v17h17M8 16v-4m5 4V7m5 9v-7',
 box:'m3 7 9-4 9 4v11l-9 4-9-4zM3 7l9 4 9-4M12 11v11M7 5l9 4',
 game:'M7 8h10a4 4 0 0 1 3.9 3.1l1 5a2 2 0 0 1-3 2.1L16 16H8l-2.9 2.2a2 2 0 0 1-3-2.1l1-5A4 4 0 0 1 7 8Zm0 4v4m-2-2h4m6-1h.01M18 15h.01',
 sun:'M12 3v2m0 14v2M3 12h2m14 0h2M5.6 5.6 7 7m10 10 1.4 1.4M5.6 18.4 7 17M17 7l1.4-1.4M16 12a4 4 0 1 1-8 0 4 4 0 0 1 8 0',
 moon:'M21 12.8A9 9 0 1 1 11.2 3a7 7 0 0 0 9.8 9.8Z',
 calendar:'M8 2v4m8-4v4M3 10h18M5 5h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2Z',
 sparkles:'M12 3l1.6 4.4L18 9l-4.4 1.6L12 15l-1.6-4.4L6 9l4.4-1.6L12 3ZM5 17l.8 2.2L8 20l-2.2.8L5 23l-.8-2.2L2 20l2.2-.8L5 17ZM19 15l.6 1.6L21 17.2l-1.4.6L19 19.4l-.6-1.6L17 17.2l1.4-.6L19 15Z',
 monitor:'M4 5h16a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2Zm4 16h8m-4-4v4',
 wallet:'M3 7a2 2 0 0 1 2-2h13a2 2 0 0 1 2 2v2H16a3 3 0 0 0 0 6h4v2a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7Zm17 5h-4a1 1 0 0 0 0 2h4v-2Z',
 activity:'M3 12h4l3-7 4 14 3-7h4',
 user:'M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8Zm-7 8.5c.9-3.4 3.7-5.5 7-5.5s6.1 2.1 7 5.5',
 inbox:'M4 4h16v16H4zM4 14h5l1 2h4l1-2h5',
 folder:'M3 7V4h6l2 3h10v13H3z',
 book:'M4 3h14a2 2 0 0 1 2 2v16H6a2 2 0 0 1-2-2V3m0 14h16M8 7h8m-8 4h6',
 clock:'M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0M12 7v5l3 2',
 arrow:'M5 12h14m-5-5 5 5-5 5', plus:'M12 5v14M5 12h14', check:'m5 12 4 4L19 6',
 search:'M17 10a7 7 0 1 1-14 0 7 7 0 0 1 14 0m-2 5 6 6',
 download:'M12 3v12m-4-4 4 4 4-4M4 16v5h16v-5',
 edit:'m15 4 5 5M4 20l5-1L21 7l-4-4L5 15z',
 trash:'M3 6h18M9 6V3h6v3M5 6l1 15h12l1-15M10 10v7m4-7v7',
 close:'m6 6 12 12M6 18 18 6', menu:'M4 6h16M4 12h16M4 18h16', refresh:'M20 7v5h-5M4 17v-5h5M5.1 8a7 7 0 0 1 11.8-3L20 8M4 16l3.1 3A7 7 0 0 0 19 16',
 settings:'M4 7h16M4 17h16M9 4v6M15 14v6',
 leaf:'M20 3C8 3 2 8 5 15s15 4 15-12M4 21 15 10',
 'sidebar-expand':'M3 3h18v18H3zM9 3v18m4-12 4 3-4 3',
 'sidebar-collapse':'M3 3h18v18H3zM9 3v18m8-12-4 3 4 3',
 expand:'M8 3H3v5M16 3h5v5M3 16v5h5M21 16v5h-5',
 minimize:'M9 3v6H3M15 3v6h6M3 15h6v6M21 15h-6v6',
 chevron:'m9 5 7 7-7 7',
 'chevron-left':'m15 5-7 7 7 7',
 'chevron-down':'m6 9 6 6 6-6',
 database:'M20 5c0 2-4 3-8 3s-8-1-8-3 4-3 8-3 8 1 8 3M4 5v14c0 4 16 4 16 0V5M4 12c0 4 16 4 16 0'
}
</script>
<template><svg :width="size || 20" :height="size || 20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.65" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path :d="paths[name] || paths.leaf" /></svg></template>
