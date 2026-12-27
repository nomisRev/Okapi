use p256::ecdsa::{signature::Verifier, Signature, VerifyingKey};
use sha2::{Digest, Sha256};

wit_bindgen::generate!();
struct Backend;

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
}

export!(Backend);
