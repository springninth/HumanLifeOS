import {createApp} from 'vue'
import GlobalPersonalAssistant from '../../../src/GlobalPersonalAssistant.vue'
import '../../../src/styles/tokens.css'
import '../../../src/styles/base.css'
import '../../../src/styles/primitives.css'
import '../../../src/styles/shell.css'

// No backend is connected here. Playwright supplies an isolated saved conversation.
createApp(GlobalPersonalAssistant,{
  open:true,
  mode:'ask',
  context:null,
  contextEnabled:false,
  contextProvider:()=>null,
  target:null,
}).mount('#app')
