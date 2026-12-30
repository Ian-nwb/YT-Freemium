(()=>{const out=[];out.push('URL '+location.href+' '+innerWidth+'x'+innerHeight+' dark='+matchMedia('(prefers-color-scheme: dark)').matches+' UA='+navigator.userAgent);
const walk=(e,d)=>{if(d>16||out.length>420)return;const r=e.getBoundingClientRect();const cs=getComputedStyle(e);
if(['SCRIPT','STYLE','LINK','META','svg','PATH','TEMPLATE'].includes(e.tagName))return;
out.push(' '.repeat(d)+e.tagName.toLowerCase()+(e.id?'#'+e.id:'')+(e.className&&typeof e.className==='string'?'.'+e.className.trim().split(/\s+/).slice(0,5).join('.'):'')+(e.getAttribute('href')?' href='+e.getAttribute('href').slice(0,50):'')+(e.getAttribute('aria-label')?' aria='+e.getAttribute('aria-label').slice(0,30):'')+` [${Math.round(r.left)},${Math.round(r.top)} ${Math.round(r.width)}x${Math.round(r.height)}]`+(cs.position!=='static'?' '+cs.position:'')+(cs.display==='none'?' NONE':'')+(cs.zIndex!=='auto'?' z'+cs.zIndex:''));
if(cs.display==='none')return;let n=0;for(const c of e.children){if(n++>7)break;walk(c,d+1)}};
walk(document.body,0);
const p=document.querySelector('#movie_player');out.push('PLAYER '+(p&&p.className));
const v=document.querySelector('video');if(v)out.push('VIDEO '+JSON.stringify({src:v.src.slice(0,40),paused:v.paused,muted:v.muted,t:v.currentTime,w:v.videoWidth,h:v.videoHeight}));
let tt='none';try{const x=document.createElement('div');x.innerHTML='<b>a</b>'}catch(e){tt=String(e)};out.push('TRUSTEDTYPES '+tt);
return out.join('\n')})()
