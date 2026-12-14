const { test } = require('node:test')
const assert = require('node:assert/strict')
test('same-origin proxy uses configured upstream and validates production transport',async()=>{const {apiProxyDestination}=await import('../lib/deployment.mjs');assert.equal(apiProxyDestination(),'http://localhost:8080/api/v1');assert.equal(apiProxyDestination('https://backend.example/api/v1/',true),'https://backend.example/api/v1');for(const value of [undefined,'http://backend.example/api/v1','https://user:pass@backend.example/api/v1','https://backend.example/','https://backend.example/api/v1?token=private'])assert.throws(()=>apiProxyDestination(value,true))})
test('return/cancel booking references are validated without trusting provider status',async()=>{const {paymentReturnBookingId}=await import('../lib/deployment.mjs');for(const value of [null,'','-1','1e3','0','9007199254740992','2&status=PAID'])assert.equal(paymentReturnBookingId(value),null);assert.equal(paymentReturnBookingId('42'),42)})
test('Vite proxies the same-origin API path, cookies and request body to the configured upstream', async t => {
  const { createServer: createHttpServer } = require('node:http')
  const { once } = require('node:events')
  const { createServer } = await import('vite')
  const cookie = 'refreshToken=proxy-test; HttpOnly; SameSite=Lax; Path=/api/v1/auth'
  const upstream = createHttpServer(async (request, response) => {
    const chunks = []
    for await (const chunk of request) chunks.push(chunk)
    response.setHeader('Set-Cookie', cookie)
    response.setHeader('Content-Type', 'application/json')
    response.end(JSON.stringify({
      method: request.method, url: request.url, headers: request.headers,
      body: Buffer.concat(chunks).toString(),
    }))
  })
  upstream.listen(0, '127.0.0.1')
  await once(upstream, 'listening')
  t.after(() => new Promise(resolve => upstream.close(resolve)))

  const { BACKEND_API_URL } = process.env
  process.env.BACKEND_API_URL = `http://127.0.0.1:${upstream.address().port}/api/v1/`
  t.after(() => {
    if (BACKEND_API_URL === undefined) delete process.env.BACKEND_API_URL
    else process.env.BACKEND_API_URL = BACKEND_API_URL
  })
  const server = await createServer({ server: { host: '127.0.0.1', port: 0, hmr: false } })
  t.after(() => server.close())
  await server.listen()
  const frontend = `http://127.0.0.1:${server.httpServer.address().port}`
  const response = await fetch(`${frontend}/api/v1/auth/refresh?source=reload`, {
    method: 'POST',
    headers: {
      Cookie: 'refreshToken=old-test-token', 'X-Forwarded-For': '203.0.113.7',
      'X-Client-IP': '203.0.113.7', 'X-Proxy-Secret': 'untrusted',
    },
    body: '{}',
  })
  assert.equal(response.status, 200)
  assert.equal(response.headers.get('set-cookie'), cookie)
  const forwarded = await response.json()
  assert.equal(forwarded.method, 'POST')
  assert.equal(forwarded.url, '/api/v1/auth/refresh?source=reload')
  assert.equal(forwarded.headers.cookie, 'refreshToken=old-test-token')
  assert.equal(forwarded.headers['x-forwarded-for'], '127.0.0.1')
  assert.equal(forwarded.headers['x-client-ip'], undefined)
  assert.equal(forwarded.headers['x-proxy-secret'], undefined)
  assert.equal(forwarded.body, '{}')
})
