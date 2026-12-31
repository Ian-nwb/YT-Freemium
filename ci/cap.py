import http.server,socketserver,time,re
import os
class H(http.server.BaseHTTPRequestHandler):
    protocol_version='HTTP/1.1'
    def log_message(s,*a):pass
    def do_GET(s):
        D=open('/tmp/srv'+s.path.split('?')[0],'rb').read()
        m=re.search(r'range=(\d+)-(\d+)',s.path); h=re.match(r'bytes=(\d+)-(\d*)',s.headers.get('Range') or '')
        a,b,c=0,len(D)-1,200
        if m: a,b=int(m[1]),min(int(m[2]),b)
        elif h: a=int(h[1]); b=min(int(h[2]),b) if h[2] else b; c=206
        x=D[a:b+1]; s.send_response(c)
        if c==206: s.send_header('Content-Range',f'bytes {a}-{b}/{len(D)}')
        s.send_header('Content-Length',str(len(x))); s.end_headers()
        for i in range(0,len(x),8192): s.wfile.write(x[i:i+8192]); time.sleep(8192/200e3)
class S(socketserver.ThreadingMixIn,http.server.HTTPServer): daemon_threads=True
S(('0.0.0.0',8000),H).serve_forever()
