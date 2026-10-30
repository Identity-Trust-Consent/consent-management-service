// Production-JAR + Next.js proxy smoke test, using a disposable LOCAL test DB.
// No browser, user credentials, or production Keycloak instance is used.
import assert from 'node:assert/strict'
import { generateKeyPairSync, randomUUID, sign } from 'node:crypto'
import { createServer } from 'node:http'
import { spawn } from 'node:child_process'
import { existsSync, openSync, closeSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const catalogue = resolve(root, '../Catalogue_Service')
const database = process.env.CONSENT_TEST_DB_URL || ''
assert.match(database, /^jdbc:postgresql:\/\/(127\.0\.0\.1|localhost):\d+\/[a-zA-Z0-9_]*test[a-zA-Z0-9_]*$/, 'Use a disposable LOCAL test database URL.')
const jar = resolve(root, 'target/consent-management-service-0.0.1-SNAPSHOT.jar')
assert.ok(existsSync(jar) && existsSync(resolve(catalogue, '.next/BUILD_ID')), 'Build both projects before running this test.')

const issuer = 'http://127.0.0.1:55085/realms/consent-test'
const { privateKey, publicKey } = generateKeyPairSync('rsa', { modulusLength: 2048 })
const jwk = { ...publicKey.export({ format: 'jwk' }), kid: 'ephemeral-consent-test', use: 'sig', alg: 'RS256' }
const jwks = createServer((request, response) => {
  response.setHeader('Content-Type', 'application/json')
  response.end(JSON.stringify({ keys: [jwk] }))
})
const token = roles => {
  const encode = value => Buffer.from(JSON.stringify(value)).toString('base64url')
  const now = Math.floor(Date.now() / 1000)
  const unsigned = `${encode({ alg: 'RS256', kid: jwk.kid, typ: 'JWT' })}.${encode({ iss: issuer, sub: 'disposable-smoke-actor', typ: 'Bearer', iat: now, exp: now + 600, aud: ['account'], realm_access: { roles } })}`
  return `${unsigned}.${sign('RSA-SHA256', Buffer.from(unsigned), privateKey).toString('base64url')}`
}
const admin = token(['APPLICATION_SUPER_ADMIN'])
const auditor = token(['privy_auditor'])
const processes = []
const descriptors = []
function launch(command, args, cwd, env, log) {
  const fd = openSync(resolve(root, 'target', log), 'w'); descriptors.push(fd)
  const child = spawn(command, args, { cwd, env: { ...process.env, ...env }, windowsHide: true, stdio: ['ignore', fd, fd] })
  processes.push(child)
  child.on('error', error => { console.error('Test server failed:', error.message) })
  return child
}
async function waitFor(url, child) {
  const end = Date.now() + 45000
  while (Date.now() < end) {
    if (child.exitCode != null) throw new Error('Test server exited; inspect target smoke logs.')
    try { const response = await fetch(url); if (response.status < 500) return } catch { /* Server is starting. */ }
    await new Promise(done => setTimeout(done, 300))
  }
  throw new Error(`Test server did not start: ${url}`)
}
async function request(path, { method = 'GET', body, bearer = admin } = {}) {
  return fetch(`http://127.0.0.1:53000/api/consent/${path}`, {
    method, headers: { 'Content-Type': 'application/json', ...(bearer ? { Authorization: `Bearer ${bearer}` } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  })
}
try {
  await new Promise((done, reject) => { jwks.once('error', reject); jwks.listen(55085, '127.0.0.1', done) })
  // Use the actual JVM, not Windows' Oracle javapath launcher (which forks a
  // second process that would otherwise outlive child.kill()).
  assert.ok(process.env.JAVA_HOME, 'Set JAVA_HOME to the installed JDK directory.')
  const javaExecutable = resolve(process.env.JAVA_HOME, 'bin', process.platform === 'win32' ? 'java.exe' : 'java')
  const java = launch(javaExecutable, ['-jar', jar], root, {
    CONSENT_DB_URL: database, DB_USERNAME: process.env.CONSENT_TEST_DB_USERNAME || 'postgres',
    DB_PASSWORD: process.env.CONSENT_TEST_DB_PASSWORD || '', CONSENT_SQL_INIT_MODE: 'never', CONSENT_SERVICE_PORT: '58088',
    KEYCLOAK_ISSUER_URI: issuer, KEYCLOAK_JWK_SET_URI: 'http://127.0.0.1:55085/certs', CONSENT_JWT_AUDIENCE: 'account',
    CONSENT_ADMIN_ROLES: 'privy_cgp_admin,APPLICATION_SUPER_ADMIN', DEBUG: 'false',
  }, 'smoke-java.log')
  await waitFor('http://127.0.0.1:58088/actuator/health', java)
  const next = launch(process.execPath, ['node_modules/next/dist/bin/next', 'start', '-p', '53000', '-H', '127.0.0.1'], catalogue,
    { CONSENT_SERVICE_URL: 'http://127.0.0.1:58088' }, 'smoke-catalogue.log')
  await waitFor('http://127.0.0.1:53000/api/consent/repository/business-units', next)
  assert.equal((await request('repository/business-units', { bearer: '' })).status, 401)
  assert.equal((await request('repository/business-units', { bearer: 'invalid-token' })).status, 401)
  const body = { name: 'Proxy smoke organization', code: `smoke-${randomUUID()}`, active: true }
  const response = await request('repository/business-units', { method: 'POST', body })
  assert.equal(response.status, 201, await response.clone().text())
  const saved = await response.json()
  assert.equal(response.headers.get('location'), `/api/consent/repository/business-units/${saved.id}`)
  const read = await request(`repository/business-units/${saved.id}`)
  assert.equal(read.status, 200); assert.equal((await read.json()).code, body.code)
  assert.equal((await request('repository/business-units', { method: 'POST', body })).status, 409)
  assert.equal((await request('repository/business-units', { method: 'POST', body, bearer: auditor })).status, 403)
  assert.equal((await request('repository/business-units', { bearer: auditor })).status, 200)
  assert.equal((await request(`repository/business-units/${saved.id}`, { method: 'PUT', body: { ...body, active: false } })).status, 200)
  for (const path of ['history', 'notices', 'records/options']) {
    assert.equal((await request(path, { bearer: '' })).status, 401)
    assert.equal((await request(path, { bearer: auditor })).status, 200)
    assert.equal((await request(path, { bearer: token(['unrelated_role']) })).status, 403)
  }
  const missingId = randomUUID()
  for (const path of [`notices/${missingId}`, `notices/${missingId}/consents`, `consents/${missingId}`, `consents/${missingId}/events`]) assert.equal((await request(path, { bearer: auditor })).status, 404)
  assert.equal((await request('history?limit=101', { bearer: auditor })).status, 400)
  assert.equal((await request('notices', { method: 'POST', body: {} })).status, 404)
  console.log('PASS: production JAR, signed JWT verification, Catalogue proxy, repository writes, history/notice reads, validation and reader-role enforcement.')
} finally {
  for (const child of processes.reverse()) if (child.exitCode == null) await new Promise(done => {
    const timeout = setTimeout(done, 5000)
    child.once('exit', () => { clearTimeout(timeout); done() })
    child.kill()
  })
  jwks.close()
  for (const fd of descriptors) closeSync(fd)
}
