import sys,json,time,urllib.request
sys.path.insert(0,sys.argv[1])
import yt_dlp
from yt_dlp.extractor.youtube._base import INNERTUBE_CLIENTS as IC
def ask(c,v):
    cl=dict(IC[c]['INNERTUBE_CONTEXT']['client'],hl='en',timeZone='UTC',utcOffsetMinutes=0)
    r=urllib.request.Request('https://www.youtube.com/youtubei/v1/player?prettyPrint=false',json.dumps({'context':{'client':cl},'videoId':v,'contentCheckOk':True,'racyCheckOk':True,'playbackContext':{'contentPlaybackContext':{'html5Preference':'HTML5_PREF_WANTS'}}}).encode(),{'Content-Type':'application/json','User-Agent':cl.get('userAgent','x'),'Origin':'https://www.youtube.com','X-YouTube-Client-Name':str(IC[c]['INNERTUBE_CONTEXT_CLIENT_NAME']),'X-YouTube-Client-Version':cl['clientVersion']})
    try: d=json.load(urllib.request.urlopen(r,timeout=10))
    except Exception as e: return repr(e)
    ps=d.get('playabilityStatus',{}); sd=d.get('streamingData',{}); a=sd.get('adaptiveFormats',[])
    return ps.get('status'),ps.get('reason'),len(a),[(f['itag'],'url' in f,'signatureCipher' in f,f.get('contentLength'),f.get('mimeType'),f.get('audioTrack',{}).get('displayName'),bool(f.get('drmFamilies'))) for f in a if f.get('mimeType','').startswith('audio')][:6]
y=yt_dlp.YoutubeDL({'quiet':True,'extract_flat':True,'no_warnings':True})
ids=['dQw4w9WgXcQ']
for q in ('I Will Survive Demi Lovato Angry Birds Movie soundtrack topic','Provided to YouTube by official audio topic song'):
    try:
        for e in y.extract_info('ytsearch6:'+q,download=False)['entries']: print(e['id'],e.get('title'),'|',e.get('channel'),flush=True); ids.append(e['id'])
    except Exception as e: print('search',e)
for v in ids[:9]: print(v,ask('visionos',v),flush=True)
