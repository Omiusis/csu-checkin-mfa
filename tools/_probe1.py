import ssl, json, urllib.request, http.cookiejar, uuid, re
ctx = ssl.create_default_context(); ctx.check_hostname=False; ctx.verify_mode=ssl.CERT_NONE
cj = http.cookiejar.CookieJar()
op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cj), urllib.request.HTTPSHandler(context=ctx))
UA="Mozilla/5.0 (Linux; Android 13; 2211133C) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Mobile Safari/537.36"
def get(u, hdr=None):
    r = urllib.request.Request(u, headers={"User-Agent":UA, **(hdr or {})})
    try:
        resp = op.open(r, timeout=25); return resp.status, dict(resp.headers), resp.read()
    except urllib.error.HTTPError as e:
        return e.code, dict(e.headers), e.read()
fp = uuid.uuid4().hex.upper()
for url in [f"https://ca.csu.edu.cn/authserver/bfp/info?bfp={fp}",
            "https://ca.csu.edu.cn/authserver/bfp/info",
            f"https://ca.csu.edu.cn/authserver/bfp/info?bfp={'0'*32}"]:
    st,h,b = get(url)
    print("URL", url, "->", st)
    print("  headers:", {k:v for k,v in h.items() if k.lower() in ("set-cookie","content-type","x-application-context")})
    print("  body:", b[:300])
print("cookies now:", [(c.name,c.value[:16],c.domain,c.path) for c in cj])
