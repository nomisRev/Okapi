# 29. Inspect configuration before starting a process

A deploy script needs to check settings without opening database connections or a port.
A developer needs to know which variable to change when two sources define it.

```sh
service --help-config
service --check-config
service --explain-config
service --generate-env
service --generate-config-schema
```

Use [the configuration description](28-kmp-config.md) in [the launcher](34-server-distributions.md).
Help, templates and schema generation must run without reading a source. Emit keys, descriptions,
types, presence, constraints and only explicitly printable defaults. Templates should leave
credentials empty. Decide which validation rules can be represented in a generated schema.

Check and explain use exactly the normal precedence. Report every failing key and its
physical source, including line numbers where available, without showing input. Explain shows
the winning source or default for each success. A malformed file or unreadable explicit
source fails the check. Report a nonzero process status on failure.

Test the built executable with a marker secret and a startup block that fails if entered.
Capture both output streams. Reject conflicting modes before reading files. Keep process
exit in the host adapter so tests and embedded applications can call the same functions.
