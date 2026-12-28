// Kleiner Server nur fuer diesen PC: zeigt die Webseite und nimmt die gemalten Bilder aus art.html entgegen.
//   node tools/web/server.js        http://127.0.0.1:8097/        http://127.0.0.1:8097/tools/web/art.html
const http = require('http'), fs = require('fs'), path = require('path')
const root = path.resolve(__dirname, '../..')
const types = { html: 'text/html; charset=utf-8', css: 'text/css', js: 'text/javascript', svg: 'image/svg+xml', jpg: 'image/jpeg', png: 'image/png', webp: 'image/webp', woff: 'font/woff', json: 'application/json' }
// Nur diese Ordner sind lesbar und nur in diese kommen Bilder.
const readable = ['tools/web/', 'app/src/test/art/', 'app/build/shots/'], writable = ['app/src/test/art/', 'web/img/', 'docs/', 'app/src/main/res/drawable-xxxhdpi/']

http.createServer((q, r) => {
  const url = new URL(q.url, 'http://x'), want = path.posix.normalize(decodeURIComponent(url.pathname)).slice(1)
  const end = (code, body = '', type = 'text/plain') => r.writeHead(code, { 'Content-Type': type, 'Cache-Control': 'no-store' }).end(body)
  if (q.headers.host !== '127.0.0.1:8097') return end(403)
  if (q.method === 'PUT') {
    if (q.headers.origin !== 'http://127.0.0.1:8097' || !writable.some(d => want.startsWith(d)) || !/^[\w./-]+\.(jpg|webp)$/.test(want)) return end(403)
    const file = path.join(root, want), parts = []
    q.on('data', d => parts.push(d)).on('end', () => {
      fs.mkdirSync(path.dirname(file), { recursive: true })
      fs.writeFileSync(file, Buffer.concat(parts))
      end(200)
    })
    return
  }
  let file = path.join(root, readable.some(d => want.startsWith(d)) ? want : 'web/' + want)
  if (fs.existsSync(file) && fs.statSync(file).isDirectory()) {
    if (!url.pathname.endsWith('/')) return r.writeHead(301, { Location: url.pathname + '/' }).end()
    file = path.join(file, 'index.html')
  }
  if (!fs.existsSync(file)) return end(404, 'fehlt')
  end(200, fs.readFileSync(file), types[path.extname(file).slice(1)] || 'application/octet-stream')
}).listen(8097, '127.0.0.1')
