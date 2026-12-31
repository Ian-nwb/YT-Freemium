(async()=>{const v=document.querySelector('video');const bin=Uint8Array.from(atob('@@B64@@'),c=>c.charCodeAt(0));
v.src=URL.createObjectURL(new Blob([bin],{type:'video/mp4'}));window.__ftUserPaused=false;await v.play();
const W=ms=>new Promise(r=>setTimeout(r,ms));
window.__ftSetSegments(new URLSearchParams(location.search).get('v'),[[3,60,'sponsor'],[80,90,'intro']]);const log=['dur '+v.duration];for(let i=0;i<8;i++){await W(800);log.push(v.currentTime.toFixed(1))}v.currentTime=10;await W(2500);log.push('seek back into it: '+v.currentTime.toFixed(1));return 'skip times '+log.join(' ')})()
