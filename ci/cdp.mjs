// usage: node cdp.mjs <port> <urlSubstring> <jsfile|-e expr>
import fs from 'fs';
const [,, port, match, a, b] = process.argv;
const list = await (await fetch(`http://127.0.0.1:${port}/json`)).json();
if (match === 'list') { console.log(JSON.stringify(list.map(t=>({url:t.url,title:t.title})),null,1)); process.exit(0); }
const t = list.find(t => t.url.includes(match)); if (!t) { console.log('NO TARGET', match, list.map(t=>t.url)); process.exit(0); }
const expr = a === '-e' ? b : fs.readFileSync(a, 'utf8');
const ws = new WebSocket(t.webSocketDebuggerUrl);
ws.onopen = () => ws.send(JSON.stringify({id:1,method:'Runtime.evaluate',params:{expression:expr,returnByValue:true,awaitPromise:true}}));
ws.onmessage = m => { const d = JSON.parse(m.data); if (d.id===1) { const r=d.result?.result?.value; console.log(typeof r==='string'?r:JSON.stringify(d.result,null,1)); process.exit(0);} };
setTimeout(()=>{console.log('TIMEOUT');process.exit(0)},20000);
