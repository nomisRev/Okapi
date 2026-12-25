"""Assert parent IDs from the Java agent's local OTLP JSON log."""
import json


def check_agent(root, helpers, agent, settings, enabled):
    port = helpers["free"]()
    trace = "0af7651916cd43dd8448eb211c80319c"
    parent = "b7ad6b7169203331"
    environment = {
        **settings, "OTEL_SERVICE_NAME": "invitations", "OTEL_TRACES_EXPORTER": "logging-otlp",
        "OTEL_LOGS_EXPORTER": "none", "OTEL_METRICS_EXPORTER": "none", "OTEL_BSP_SCHEDULE_DELAY": "100",
        "OTEL_INSTRUMENTATION_KOTLINX_COROUTINES_ENABLED": enabled,
    }

    def requests():
        header = {"traceparent": f"00-{trace}-{parent}-01"}
        assert helpers["call"](port, "/invitations/1", header)[0] == 404

    log = helpers["program"](root, "invitations", port, environment, requests,
                             arguments=[f"--jvm-args=-javaagent:{agent.resolve()}"], wait=1.5)
    spans = []
    for line in log.splitlines():
        _, marker, payload = line.partition("OtlpJsonLoggingSpanExporter - ")
        if marker:
            for group in json.loads(payload)["scopeSpans"]:
                for span in group["spans"]:
                    if span["traceId"] == trace:
                        spans.append((group["scope"]["name"], span))
    summary = [(scope, s["name"], s.get("parentSpanId")) for scope, s in spans]
    assert len(spans) == 3, summary
    for scope, name in [("io.opentelemetry.netty-4.1", "GET /invitations/{id}"),
                        ("invitations", "find invitation"), ("io.opentelemetry.jdbc", "SELECT ")]:
        matches = [s for owner, s in spans if owner == scope and s["name"].startswith(name)]
        assert len(matches) == 1 and matches[0].get("parentSpanId") == parent, summary
        if scope == "invitations":
            fields = {a["key"]: a["value"] for a in matches[0]["attributes"]}
            assert fields["api.error.status"]["stringValue"] == "404", fields
            assert fields["api.error.reason"]["stringValue"] == "not_found", fields
        parent = matches[0]["spanId"]
    print(f"Agent (coroutines={enabled}): remote → Netty → application → JDBC", flush=True)
