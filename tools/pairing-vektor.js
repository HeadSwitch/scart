// Prueft die Verschluesselung aus pairing.html gegen die von Node und erzeugt den Vergleichswert fuer PairingTest.kt.
//   node tools/pairing-vektor.js
const fs = require('fs'), path = require('path'), crypto = require('crypto'), assert = require('assert')
const html = fs.readFileSync(path.join(__dirname, '../app/src/main/res/raw/pairing.html'), 'utf8')
const { sha, hmac, seal } = new Function(html.match(/<script>([\s\S]*)<\/script>/)[1] + ';return{sha,hmac,seal}')()

for (let n = 0; n < 300; n++) {
  const m = crypto.randomBytes(n), k = crypto.randomBytes(n % 100)
  assert.deepStrictEqual(Buffer.from(sha(m)), crypto.createHash('sha256').update(m).digest(), 'sha ' + n)
  assert.deepStrictEqual(Buffer.from(hmac(k, m)), crypto.createHmac('sha256', k).update(m).digest(), 'hmac ' + n)
}
// Die anderen Seiten bekommen denselben Teil eingesetzt (phonePage in PairingScreen.kt). Er muss dort laufen und dasselbe liefern.
const part = html.match(/<script>([\s\S]*?)if\(typeof document/)[1]
for (const page of ['token', 'link', 'speak']) {
  const full = fs.readFileSync(path.join(__dirname, `../app/src/main/res/raw/${page}.html`), 'utf8').replace('/*KRYPTO*/', () => part)
  new Function(full.match(/<script>([\s\S]*)<\/script>/)[1])
}
const other = new Function(part + ';return seal')(), nonce = new Uint8Array(16)
assert.deepStrictEqual(other('ABCDEFGH2345', Buffer.from('x'), nonce), seal('ABCDEFGH2345', Buffer.from('x'), nonce))

const text = 'Geheime Datei mit Umlaut ä und mehr als zweiunddreißig Zeichen.\n'
console.log('ok', Buffer.from(seal('ABCDEFGH2345', Buffer.from(text), new Uint8Array(16).map((_, i) => i))).toString('hex'))
