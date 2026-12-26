// The signing key stays in this process. Only the public JWK reaches Wasmtime.
import { generateKeyPairSync, sign } from 'node:crypto'

const pair = () => generateKeyPairSync('ec', { namedCurve: 'P-256' })
const {publicKey, privateKey} = pair()
const encode = value => Buffer.from(JSON.stringify(value)).toString('base64url')
const claims = {iss: 'https://issuer.example', aud: 'wasi-demo', exp: Math.floor(Date.now() / 1000) + 600}

function token(payload, key = privateKey) {
    const data = encode({alg: 'ES256'}) + '.' + encode(payload)
    const signature = sign('sha256', Buffer.from(data), {key, dsaEncoding: 'ieee-p1363'})
    return data + '.' + signature.toString('base64url')
}

const valid = token(claims)
console.log(JSON.stringify({
    jwk: publicKey.export({format: 'jwk'}),
    valid,
    changedPayload: valid.replace(encode(claims), encode({...claims, sub: 'changed'})),
    otherKey: token(claims, pair().privateKey),
    expired: token({...claims, exp: 1}),
    otherAudience: token({...claims, aud: 'elsewhere'}),
    otherIssuer: token({...claims, iss: 'https://other.example'}),
}))
