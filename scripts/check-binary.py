"""Check the real WebSocket frames independently of the Kotlin serializers."""
from pathlib import Path
import json
import sys

import cbor2
from google.protobuf import descriptor_pb2, descriptor_pool, message_factory
from grpc_tools import protoc
from jsonschema import Draft7Validator

work = Path(sys.argv[1])
doc = json.loads((work / "binary.json").read_text())
Draft7Validator(json.loads(Path(sys.argv[2]).read_text())).validate(doc)


def message(operation):
    current = doc
    pointer = doc["operations"][operation]["messages"][0]["$ref"]
    for part in pointer.removeprefix("#/").split("/"):
        current = current[part]
    return current


def validate_cbor(operation, name):
    payload = message(operation)["payload"]
    value = cbor2.loads((work / name).read_bytes())
    Draft7Validator(dict(payload, components=doc["components"])).validate(value)
    return value


book = validate_cbor("getBooks_receive", "book.cbor")
assert book == {"book_id": 19, "title": "Café"}
assert validate_cbor("getOptional_send", "optional.cbor") == {"book": {}}
native = message("getBooks_send")["payload"]
assert native["schemaFormat"] == "application/vnd.google.protobuf;version=2"
(work / "book.proto").write_text(native["schema"])
assert protoc.main(["protoc", f"-I{work}", f"--descriptor_set_out={work / 'book.desc'}", "book.proto"]) == 0
descriptor = descriptor_pb2.FileDescriptorSet.FromString((work / "book.desc").read_bytes()).file[0]
pool = descriptor_pool.DescriptorPool()
pool.Add(descriptor)
Book = message_factory.GetMessageClass(pool.FindMessageTypeByName("Book"))
reply = Book.FromString((work / "book.pb").read_bytes())
assert reply.IsInitialized() and reply.book_id == book["book_id"] and reply.title == book["title"]
print("Validated real CBOR messages and decoded the reply with the generated proto2 schema")
