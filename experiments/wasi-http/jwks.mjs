// Only the public key set and signed tokens leave this process.
import { generateKeyPairSync, sign } from 'node:crypto'

const encode = value => Buffer.from(JSON.stringify(value)).toString('base64url')
const claims = {
    iss: 'https://issuer.example', aud: 'wasi-demo', scope: 'email profile',
    exp: Math.floor(Date.now() / 1000) + 600,
}

function issuer(alg, kid, pair) {
    const jwk = {...pair.publicKey.export({format: 'jwk'}), use: 'sig', alg, kid}
    function token(fields, keyId = kid) {
        const data = encode({alg, typ: 'at+jwt', kid: keyId}) + '.' + encode({...claims, ...fields})
        const key = alg === 'ES256' ? {key: pair.privateKey, dsaEncoding: 'ieee-p1363'} : pair.privateKey
        return data + '.' + sign('sha256', Buffer.from(data), key).toString('base64url')
    }
    return {jwk, token}
}

const ec = issuer('ES256', 'ec', generateKeyPairSync('ec', {namedCurve: 'P-256'}))
const rsa = issuer('RS256', 'rsa', generateKeyPairSync('rsa', {modulusLength: 2048}))
console.log(JSON.stringify({
    keys: [ec.jwk, rsa.jwk],
    ES256: ec.token({sub: 'ada'}),
    RS256: rsa.token({sub: 'bob'}),
    unknownKid: ec.token({sub: 'ada'}, 'unknown'),
    wrongKid: ec.token({sub: 'ada'}, 'rsa'),
    otherIssuer: rsa.token({sub: 'bob', iss: 'https://other.example'}),
    otherAudience: ec.token({sub: 'ada', aud: 'elsewhere'}),
    otherScope: rsa.token({sub: 'bob', scope: 'email'}),
}))
