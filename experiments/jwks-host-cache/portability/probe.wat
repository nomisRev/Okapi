;; One request per instance. Use the same empty bucket name on both hosts.
;; Status 200 + increment("n"). Header x-seen indicates a previous set("x").
(module
  (import "cm32p2|wasi:keyvalue/store@0.2.0-draft" "open" (func $open (param i32 i32 i32)))
  (import "cm32p2|wasi:keyvalue/store@0.2.0-draft" "[method]bucket.get" (func $get (param i32 i32 i32 i32)))
  (import "cm32p2|wasi:keyvalue/store@0.2.0-draft" "[method]bucket.set" (func $set (param i32 i32 i32 i32 i32 i32)))
  (import "cm32p2|wasi:keyvalue/store@0.2.0-draft" "bucket_drop" (func $drop (param i32)))
  (import "cm32p2|wasi:keyvalue/atomics@0.2.0-draft" "increment" (func $inc (param i32 i32 i32 i64 i32)))
  (import "cm32p2|wasi:http/types@0.2" "[constructor]fields" (func $fields (result i32)))
  (import "cm32p2|wasi:http/types@0.2" "[method]fields.append" (func $append (param i32 i32 i32 i32 i32 i32)))
  (import "cm32p2|wasi:http/types@0.2" "[constructor]outgoing-response" (func $response (param i32) (result i32)))
  (import "cm32p2|wasi:http/types@0.2" "[method]outgoing-response.set-status-code" (func $status (param i32 i32) (result i32)))
  (import "cm32p2|wasi:http/types@0.2" "[method]outgoing-response.body" (func $body (param i32 i32)))
  (import "cm32p2|wasi:http/types@0.2" "[static]response-outparam.set" (func $out (param i32 i32 i32 i32 i64 i32 i32 i32 i32)))
  (import "cm32p2|wasi:http/types@0.2" "[static]outgoing-body.finish" (func $finish (param i32 i32 i32 i32)))
  (import "cm32p2|wasi:http/types@0.2" "incoming-request_drop" (func $close (param i32)))

  (memory (export "cm32p2_memory") 1)
  (data (i32.const 0) "x-seen")
  (data (i32.const 8) "01")
  (data (i32.const 16) "xn")
  ;; The only successful allocation is the single byte returned by get.
  (func (export "cm32p2_realloc") (param i32 i32 i32 i32) (result i32) i32.const 1024)
  (func $ok (param i32)
    local.get 0 i32.load8_u if unreachable end)

  (func (export "cm32p2|wasi:http/incoming-handler@0.2|handle") (param i32 i32)
    (local $b i32) (local $f i32) (local $r i32)
    local.get 0 call $close
    i32.const 0 i32.const 0 i32.const 32 call $open
    i32.const 32 call $ok
    i32.const 36 i32.load local.set $b
    local.get $b i32.const 16 i32.const 1 i32.const 64 call $get
    i32.const 64 call $ok
    local.get $b i32.const 16 i32.const 1 i32.const 16 i32.const 1 i32.const 96 call $set
    i32.const 96 call $ok
    local.get $b i32.const 17 i32.const 1 i64.const 1 i32.const 128 call $inc
    i32.const 128 call $ok
    local.get $b call $drop

    call $fields local.tee $f
    i32.const 0 i32.const 6 i32.const 8 i32.const 68 i32.load8_u i32.add i32.const 1 i32.const 160 call $append
    i32.const 160 call $ok
    local.get $f call $response local.tee $r
    i32.const 200 i32.const 136 i64.load i32.wrap_i64 i32.add call $status if unreachable end
    local.get $r i32.const 192 call $body
    i32.const 192 call $ok
    local.get 1 i32.const 0 local.get $r i32.const 0 i64.const 0 i32.const 0 i32.const 0 i32.const 0 i32.const 0 call $out
    i32.const 196 i32.load i32.const 0 i32.const 0 i32.const 224 call $finish
    i32.const 224 call $ok))
