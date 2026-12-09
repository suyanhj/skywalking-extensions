<!-- SPDX-License-Identifier: Apache-2.0 -->
<script setup lang="ts">
import { computed,nextTick,onBeforeUnmount,ref,watch } from 'vue';
import { useI18n } from 'vue-i18n';
const {t}=useI18n({useScope:'global'});
const props=withDefaults(defineProps<{
  modelValue:string; options:string[]; testId:string; placeholder?:string; disabled?:boolean; description?:string;
}>(),{placeholder:'',disabled:false,description:''});
const emit=defineEmits<{'update:modelValue':[string];focus:[];blur:[]}>();
const root=ref<HTMLElement|null>(null),input=ref<HTMLInputElement|null>(null);
const open=ref(false),active=ref(-1),panelStyle=ref<Record<string,string>>({});
const listId=computed(()=>props.testId+'-choices');
const visible=computed(()=>{
  const q=props.modelValue.trim().toLowerCase();
  return props.options.filter(v=>!q||v.toLowerCase().includes(q)).slice(0,100);
});
function place(){
  const el=root.value;if(!el)return;
  const r=el.getBoundingClientRect(),edge=8,gap=4;
  const width=Math.min(Math.max(r.width,160),Math.max(0,window.innerWidth-edge*2));
  const below=window.innerHeight-r.bottom-gap-edge,above=r.top-gap-edge;
  const up=below<140&&above>below;
  panelStyle.value={left:Math.max(edge,Math.min(r.left,window.innerWidth-width-edge))+'px',width:width+'px',
    maxHeight:Math.max(60,Math.min(300,up?above:below))+'px',
    ...(up?{bottom:window.innerHeight-r.top+gap+'px'}:{top:r.bottom+gap+'px'})};
}
function track(on:boolean){
  if(on){window.addEventListener('resize',place);window.addEventListener('scroll',place,true);}
  else{window.removeEventListener('resize',place);window.removeEventListener('scroll',place,true);}
}
function show(){
  if(props.disabled||open.value)return;
  open.value=true;active.value=-1;emit('focus');
}
function close(){
  if(!open.value)return;
  open.value=false;active.value=-1;emit('blur');
}
watch(open,v=>{track(v);if(v)void nextTick(place);});
watch(visible,()=>{active.value=-1;if(open.value)void nextTick(place);});
watch(()=>props.disabled,v=>{if(v)close();});
onBeforeUnmount(()=>{track(false);if(open.value)emit('blur');});
function type(e:Event){
  emit('update:modelValue',(e.target as HTMLInputElement).value);
  show();
}
function pick(value:string){
  emit('update:modelValue',value);
  close();
}
function blur(){
  emit('update:modelValue',props.modelValue.trim());close();
}
function toggle(){
  if(open.value){close();return;}
  input.value?.focus();show();
}
function key(e:KeyboardEvent){
  if(e.key==='ArrowDown'||e.key==='ArrowUp'){
    e.preventDefault();show();const count=visible.value.length;
    if(count)active.value=e.key==='ArrowDown'?(active.value+1)%count:active.value<0?count-1:(active.value-1+count)%count;
    if(active.value>=0)void nextTick(()=>document.getElementById(listId.value+'-'+active.value)?.scrollIntoView?.({block:'nearest'}));
  }else if(e.key==='Enter'&&open.value){
    e.preventDefault();const choice=visible.value[active.value];
    if(choice!==undefined)pick(choice);else close();
  }else if(e.key==='Escape'&&open.value){
    e.preventDefault();e.stopPropagation();close();
  }else if(e.key==='Tab'){close();}
}
</script>
<template>
  <div ref="root" class="editable-filter" :class="{'is-open':open}">
    <input ref="input" type="text" class="ef-input" :data-testid="testId" :value="modelValue"
      :placeholder="placeholder" :disabled="disabled" :title="description" autocomplete="off" spellcheck="false"
      role="combobox" aria-autocomplete="list" :aria-expanded="open" :aria-controls="listId"
      :aria-activedescendant="open&&active>=0?listId+'-'+active:undefined"
      @focus="show" @click="show" @blur="blur" @input="type" @keydown="key" />
    <button type="button" class="ef-caret" tabindex="-1" :disabled="disabled" :aria-label="t('Select…')"
      @mousedown.prevent @click.prevent.stop="toggle">▾</button>
    <Teleport to="body">
      <div v-if="open" class="ef-panel" :style="panelStyle" :data-testid="testId+'-panel'" @mousedown.prevent>
        <ul :id="listId" class="ef-list" role="listbox">
          <li v-if="!visible.length" class="ef-empty">无匹配建议，可直接输入</li>
          <li v-for="(value,i) in visible" :id="listId+'-'+i" :key="value" class="ef-row"
            :class="{'is-active':i===active,'is-selected':value===modelValue}"
            role="option" :aria-selected="value===modelValue" @mouseenter="active=i" @click.prevent="pick(value)">
            <span class="ef-label">{{value}}</span>
          </li>
        </ul>
      </div>
    </Teleport>
  </div>
</template>
<style scoped>
.editable-filter{position:relative;display:flex;align-items:center;min-width:0;width:100%;height:28px;box-sizing:border-box;background:var(--sw-bg-2);border:1px solid var(--sw-line-2);border-radius:4px}
.editable-filter.is-open,.editable-filter:focus-within{border-color:var(--sw-accent)}
.ef-input{width:100%;min-width:0;flex:1;height:100%;padding:0 8px;border:0;outline:0;background:transparent;color:var(--sw-fg-0);font:inherit;font-size:11px;box-sizing:border-box}
.ef-input:disabled{opacity:.55;cursor:not-allowed}
.ef-caret{background:transparent;border:0;padding:0 8px;color:var(--sw-fg-3);font-size:10px;cursor:pointer;align-self:stretch;flex:0 0 auto}
.ef-caret:disabled{cursor:not-allowed;opacity:.55}
.ef-panel{position:fixed;z-index:1200;display:flex;flex-direction:column;background:var(--sw-bg-1);border:1px solid var(--sw-line-2);border-radius:4px;box-shadow:0 8px 24px rgba(0,0,0,.4);padding:6px;box-sizing:border-box}
.ef-list{list-style:none;margin:0;padding:0;flex:1;min-height:0;overflow-y:auto}
.ef-empty{padding:10px 8px;font-size:11px;color:var(--sw-fg-3);text-align:center}
.ef-row{display:flex;align-items:center;gap:10px;padding:5px 8px;border-radius:3px;font-size:12px;color:var(--sw-fg-1);cursor:pointer}
.ef-row.is-active{background:var(--sw-bg-2)}.ef-row.is-selected{color:var(--sw-accent)}
.ef-label{flex:1;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
</style>
