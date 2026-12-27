(module
  (import "cm32p2|wasi:http/types@0.2" "[method]incoming-request.path-with-query"
    (func $path (param i32 i32)))
  (import "cm32p2|wasi:http/types@0.2" "incoming-request_drop" (func $drop (param i32)))
  (import "cm32p2|wasi:http/types@0.2" "[constructor]fields" (func $fields (result i32)))
  (import "cm32p2|wasi:http/types@0.2" "[constructor]outgoing-response"
    (func $response (param i32) (result i32)))
  (import "cm32p2|wasi:http/types@0.2" "[static]response-outparam.set"
    (func $set (param i32 i32 i32 i32 i64 i32 i32 i32 i32)))
  (memory (export "cm32p2_memory") 1)
  ;; One allocation per request for the short target. Reserve 0..15 for the result.
  (func (export "cm32p2_realloc") (param i32 i32 i32 i32) (result i32)
    (i32.const 16))
  (func (export "cm32p2|wasi:http/incoming-handler@0.2|handle") (param $req i32) (param $out i32)
    (call $path (local.get $req) (i32.const 0))
    (call $drop (local.get $req))
    ;; Always return 200. No guest code interprets the target.
    (call $set (local.get $out) (i32.const 0) (call $response (call $fields)) (i32.const 0)
      (i64.const 0) (i32.const 0) (i32.const 0) (i32.const 0) (i32.const 0))))
