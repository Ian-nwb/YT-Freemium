(async()=>{
 const v=document.querySelector('video'); const c=document.createElement('canvas'); c.width=640;c.height=360; const g=c.getContext('2d'); let n=0;
 setInterval(()=>{g.fillStyle='hsl('+(n++*4%360)+',70%,45%)';g.fillRect(0,0,640,360);g.fillStyle='#fff';g.font='80px sans-serif';g.fillText('TEST '+n,170,210)},60);
 const s=c.captureStream(15); const ac=new AudioContext(); const o=ac.createOscillator(); const d=ac.createMediaStreamDestination(); o.connect(d); o.start(); s.addTrack(d.stream.getAudioTracks()[0]);
 const st=document.createElement('style'); st.textContent='.player-error-overlay{display:none!important} #player-container-id{height:56.25vw} #player{display:block!important;width:100%;height:100%} #movie_player{width:100%;height:100%;position:relative} .html5-video-container{z-index:9999!important;position:absolute!important;inset:0} #movie_player video{width:100%;height:56.25vw;left:0;top:0}'; document.head.appendChild(st);
 document.body.appendChild(v); v.style.cssText='position:fixed;left:0;top:0;width:100vw;height:56.25vw;z-index:99998;background:#000'; v.srcObject=s; window.__ftUserPaused=false; try{await v.play()}catch(e){return 'play failed '+e}
 await new Promise(r=>setTimeout(r,1500)); return 'playing='+!v.paused+' parents='+[v.parentElement,v.parentElement.parentElement,v.parentElement.parentElement.parentElement].map(e=>e.className.slice(0,30)+'#'+e.id+' h'+e.offsetHeight).join(' < ')+' size='+v.videoWidth+'x'+v.videoHeight;
})()
