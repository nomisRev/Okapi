wit_bindgen::generate!({ generate_all });

use std::sync::atomic::{AtomicBool, Ordering};
use wasi::http::types::{Fields, IncomingRequest, OutgoingResponse, ResponseOutparam};
use wasi::keyvalue::atomics::{increment, swap, Cas, CasError};
use wasi::keyvalue::store;

struct Probe;
static HANDLED: AtomicBool = AtomicBool::new(false);

fn claim(cas: Cas, value: &[u8]) -> &'static str {
    match swap(cas, value) {
        Ok(_) => "won",
        Err(CasError::CasFailed(_)) => "lost",
        Err(e) => panic!("{e:?}"),
    }
}

fn probe(path: &str) -> String {
    let store = match store::open("default") {
        Ok(v) => v,
        Err(store::Error::AccessDenied) => return "denied".into(),
        Err(e) => panic!("{e:?}"),
    };
    let mut args = path.rsplit('/');
    let key = args.next().unwrap();
    let action = args.next().unwrap();
    let read = || {
        store
            .get(key)
            .unwrap()
            .map(|b| String::from_utf8(b).unwrap())
            .unwrap_or("empty".into())
    };
    match action {
        "read" => read(),
        "seed" => {
            store.set(key, b"v1").unwrap();
            read()
        }
        "ticket" => increment(&store, key, 1).unwrap().to_string(),
        "pair" => {
            // Deterministic overlap without any timing assumptions.
            let first = Cas::new(&store, key).unwrap();
            let second = Cas::new(&store, key).unwrap();
            assert_eq!(first.current().unwrap(), second.current().unwrap());
            assert_eq!(claim(first, b"first"), "won");
            format!("{}-{}", claim(second, b"second"), read())
        }
        "race" => {
            let cas = Cas::new(&store, key).unwrap();
            match cas.current().unwrap().as_deref() {
                Some(b"v2") => return "late".into(),
                Some(b"v1") | None => (),
                _ => panic!("unexpected initial value"),
            }
            std::thread::sleep(std::time::Duration::from_millis(100));
            claim(cas, b"v2").into()
        }
        _ => panic!("unknown path {path}"),
    }
}

impl exports::wasi::http::incoming_handler::Guest for Probe {
    fn handle(req: IncomingRequest, out: ResponseOutparam) {
        assert!(!HANDLED.swap(true, Ordering::Relaxed), "guest state reused");
        let result = probe(&req.path_with_query().unwrap());
        let fields = Fields::new();
        fields.append("x-probe", result.as_bytes()).unwrap();
        ResponseOutparam::set(out, Ok(OutgoingResponse::new(fields)));
    }
}
export!(Probe);
