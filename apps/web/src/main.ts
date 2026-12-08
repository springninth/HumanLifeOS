import { createApp } from 'vue'
import App from './App.vue'
import { markStartup, startupClock } from './startup-performance'
import './styles/tokens.css'
import './styles/base.css'
import './styles/primitives.css'
import './styles/shell.css'

// All static imports and Vite dependency downloads have completed at this point.
// Resource Timing (including memory/disk cache transfer sizes) is collected separately.
markStartup('js_entry')
const mountStart=startupClock()
createApp(App).mount('#app')
markStartup('vue_mount',startupClock()-mountStart)

// The static HTML splash is outside #app, so Vue never replaces it too early.
// Wait for the browser to paint the actual navigation and skeleton before fading away.
requestAnimationFrame(()=>{
  requestAnimationFrame(()=>{
    markStartup('first_render')
    document.documentElement.classList.add('djlife-ready')
    const splash=document.getElementById('djlife-startup')
    if(splash)window.setTimeout(()=>splash.remove(),440)
  })
})
