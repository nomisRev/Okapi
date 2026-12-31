---
name: typed-http-how-to-ask
description: How Simon wants design questions, options, names and run-time checks put to him in typed-http
metadata:
  type: feedback
---

- **A decision question stands on its own**, with the code before and after and what each answer changes. A question in one abstract line got "Wdym?", "Unclear" and "Please Clarify" (2026-12-19). It happened again on 2026-12-22: five one-line "Decisions for you" at the end of a long reply got "What?" and "What additions?", because each pointed at a section above and named things ("the four additions") without listing them.
- **An open design starts from concrete needs.** Give the reason for each mechanism and code for each option. Nothing goes into `src` before he picks. When a discussion stalls he prefers small real code with tests: "maybe it's easier to review after we have the code".
- **While he is prototyping, do not ask to build it.** Asked whether to build issue 30 from a first probe: "No, we're not done prototyping. What does an app look like now? Something meaningful with like hikari" (2026-12-24). Show a whole application with a real dependency, compiled against the real modules and run, and say what writing it showed. The proposal to build comes from him.
- **Do not defend a name or a slot with what the data mostly holds**: "'almost all tenancy' still might indicate we're not finding the right abstraction".
- **Name a parameter after what it is used for.** He questioned `response(value, to: Request?)`, whose request was there only for its `Accept` header.
- **Say plainly when a mistake is caught at run time.** "Refused at endpoint creation" got "Wait, what?". Write "at run time, when the value is created", and give the compile-time route next to it.
- **Names must be known to a KotlinConf audience**: "imap ... is a foreign name in KotlinConf".
- **Limits are backed by data and worded as an invitation.** A limit is counted in the corpus ([[openapi-kt-corpus]]), and its message says to open an issue.
- **An overload that only carries an error message needs a reason**: "are they incorrect composition? Do we really need them?" It needs a plausible mistake, and a measured compiler message without it. Do not add a new one without asking.
- **Never ask whether he has the use case.** We are building a framework: a feature is judged by what the standard says and what other frameworks offer, not by what this project needs. On step-up (RFC 9470) "Do you have the use case?" got "We're building a framework so it's not about \"our use-cases\"." (2026-12-24).

**Why:** these are his reactions in the design rounds of 2026-12-18 to 2026-12-20.
**How to apply:** check a design answer against this list before sending it.
