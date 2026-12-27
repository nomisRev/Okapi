use p256::ecdsa::{signature::Verifier, Signature, VerifyingKey};
use rsa::{BoxedUint, PublicKey};
use sha2::{Digest, Sha256};

wit_bindgen::generate!();
struct Backend;

fn rsa_key(n: &[u8], e: &[u8]) -> Option<PublicKey> {
    // RFC 7518, 3.3. RS256 requires a modulus of at least 2048 bits.
    const MIN_BITS: usize = 2048;
    // RFC 7518, 2 and 6.3.1. Each integer uses the fewest big-endian bytes.
    // RustCrypto bounds the public exponent at 33 bits (up to five bytes).
    if !(MIN_BITS / 8..=PublicKey::MAX_SIZE / 8).contains(&n.len())
        || !(1..=5).contains(&e.len())
        || n[0] == 0
        || e[0] == 0
    {
        return None;
    }
    let n = BoxedUint::from_be_slice(n, (n.len() * 8) as u32).ok()?;
    let e = BoxedUint::from_be_slice(e, (e.len() * 8) as u32).ok()?;
    PublicKey::new_with_size_limits(n, e, MIN_BITS..=PublicKey::MAX_SIZE).ok()
}

impl exports::typed_http::crypto::operations::Guest for Backend {
    fn sha256(data: Vec<u8>) -> Vec<u8> {
        Sha256::digest(data).to_vec()
    }

    fn valid_p256_key(point: Vec<u8>) -> bool {
        VerifyingKey::from_sec1_bytes(&point).is_ok()
    }

    fn verify_es256(point: Vec<u8>, message: Vec<u8>, signature: Vec<u8>) -> bool {
        let Ok(key) = VerifyingKey::from_sec1_bytes(&point) else {
            return false;
        };
        let Ok(signature) = Signature::from_slice(&signature) else {
            return false;
        };
        key.verify(&message, &signature).is_ok()
    }

    fn valid_rsa_key(n: Vec<u8>, e: Vec<u8>) -> bool {
        rsa_key(&n, &e).is_some()
    }

    fn verify_rs256(n: Vec<u8>, e: Vec<u8>, message: Vec<u8>, signature: Vec<u8>) -> bool {
        // RFC 8017, 8.2.2. A signature has exactly the modulus length in octets.
        signature.len() == n.len()
            && rsa_key(&n, &e)
                .is_some_and(|key| key.pkcs1v15_verify::<Sha256>(&message, &signature).is_ok())
    }
}

export!(Backend);

#[cfg(test)]
mod tests {
    use super::rsa_key;

    // Synthetic public inputs check import bounds. The shared JWT tests use RFC 7515, A.2.
    #[test]
    fn rsa_modulus_limits_are_in_bits() {
        let e = &[1, 0, 1];
        let mut n = [0x81; 256];
        assert!(rsa_key(&n, e).is_some());
        n[0] = 0x7f;
        assert!(rsa_key(&n, e).is_none());
        assert!(rsa_key(&[0x81; 1024], e).is_some());
        assert!(rsa_key(&[0x81; 1025], e).is_none());
    }

    #[test]
    fn rsa_components_are_minimal_and_checked_by_the_provider() {
        let n = &[0x81; 256];
        assert!(rsa_key(n, &[3]).is_some());
        assert!(rsa_key(n, &[1, 255, 255, 255, 255]).is_some());
        for e in [&[][..], &[0, 3], &[1], &[4], &[2, 0, 0, 0, 1]] {
            assert!(rsa_key(n, e).is_none());
        }
        assert!(rsa_key(&[&[0][..], n].concat(), &[3]).is_none());
        assert!(rsa_key(&[0x80; 256], &[3]).is_none());
    }
}
