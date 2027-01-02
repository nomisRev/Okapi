// The signing key stays in this process. Only the public JWK reaches the WASI host.
import { generateKeyPairSync, sign } from 'node:crypto'

const alg = process.argv[2] ?? 'ES256'
if (!['ES256', 'RS256'].includes(alg)) throw new Error('Expected ES256 or RS256')
const pair = () => alg === 'RS256'
    ? generateKeyPairSync('rsa', {modulusLength: Number(process.argv[3] ?? 2048)})
    : generateKeyPairSync('ec', {namedCurve: 'P-256'})
const {publicKey, privateKey} = pair()
const other = pair()
const encode = value => Buffer.from(JSON.stringify(value)).toString('base64url')
const claims = {iss: 'https://issuer.example', aud: 'wasi-demo', exp: Math.floor(Date.now() / 1000) + 600}

function token(payload, header = {}, key = privateKey) {
    const data = encode({alg, ...header}) + '.' + encode(payload)
    const signature = sign('sha256', Buffer.from(data), alg === 'RS256' ? key : {key, dsaEncoding: 'ieee-p1363'})
    return data + '.' + signature.toString('base64url')
}

function examples(payload, header) {
    const valid = token(payload, header)
    return {
        valid,
        changedPayload: valid.replace(encode(payload), encode({...payload, sub: 'changed'})),
        otherKey: token(payload, header, other.privateKey),
        expired: token({...payload, exp: 1}, header),
        otherAudience: token({...payload, aud: 'elsewhere'}, header),
        otherIssuer: token({...payload, iss: 'https://other.example'}, header),
    }
}

const access = {...claims, sub: 'ada', scope: 'email profile'}
const header = {typ: 'at+jwt'}
console.log(JSON.stringify({
    jwk: publicKey.export({format: 'jwk'}),
    ...examples(claims),
    access: {
        ...examples(access, header),
        anotherSubject: token({...access, sub: 'bob'}, {typ: 'application/at+jwt'}),
        missingExpiry: token({...access, exp: undefined}, header),
        missingType: token(access),
        otherType: token(access, {typ: 'JWT'}),
        otherAlgorithm: token(access, {...header, alg: alg === 'RS256' ? 'RS384' : 'ES384'}),
        embeddedKey: token(access, {...header, jwk: other.publicKey.export({format: 'jwk'})}, other.privateKey),
        missingSubject: token({...access, sub: undefined}, header),
        emptySubject: token({...access, sub: ''}, header),
        numericSubject: token({...access, sub: 42}, header),
        nullSubject: token({...access, sub: null}, header),
        numericScope: token({...access, scope: 42}, header),
        nullScope: token({...access, scope: null}, header),
        missingScope: token({...access, scope: undefined}, header),
        otherScope: token({...access, scope: 'email profile:read'}, header),
    },
}))
