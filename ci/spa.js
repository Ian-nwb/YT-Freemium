(async()=>{const W=ms=>new Promise(r=>setTimeout(r,ms));const T=()=>(document.querySelector('ytm-slim-video-metadata-section-renderer h2')||{}).innerText||'';const out=[];
window.__mark=1;
const run=async(name,id,go)=>{const before=T(),t=performance.now();try{go(id)}catch(e){out.push(name+' threw '+e)};for(let i=0;i<120;i++){await W(50);if(T()&&T()!==before&&location.search.includes(id)){out.push(name+' ok '+Math.round(performance.now()-t)+'ms '+T().slice(0,30));return}}out.push(name+' no change url='+location.href.slice(0,60)+' title='+T().slice(0,30))};
{const a=[...document.querySelectorAll('.related-items-container a[href^="/watch"]')][0];const id=new URL(a.href).searchParams.get('v');await run('related link',id,()=>a.click())}
await run('popstate','dQw4w9WgXcQ',id=>{history.pushState({},'','/watch?v='+id);dispatchEvent(new PopStateEvent('popstate',{state:{}}))});
await run('anchor','jNQXAC9IVRw',id=>{const a=document.createElement('a');a.href='/watch?v='+id;document.querySelector('ytm-app').append(a);a.click()});
return out.join('\n')+' mark='+window.__mark})()
