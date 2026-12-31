import http.server,os,time,socketserver
class H(http.server.SimpleHTTPRequestHandler):
    def __init__(s,*a,**k): super().__init__(*a,directory='/tmp/srv',**k)
    def copyfile(s,src,dst):
        while (b:=src.read(16384)):
            dst.write(b); time.sleep(16384/60000)
class S(socketserver.ThreadingMixIn,http.server.HTTPServer): daemon_threads=True
S(('0.0.0.0',8000),H).serve_forever()
