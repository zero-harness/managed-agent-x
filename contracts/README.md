# Runtime protocol samples

Synthetic, credential-free fixtures based on the sources below, checked 2026-11-06.
They are examples for offline adapter tests, not recordings of a live account.

- Anthropic: [`anthropic-sdk-java` v3.6.0 services](https://github.com/anthropics/anthropic-sdk-java/tree/v3.6.0/anthropic-java-core/src/main/kotlin/com/anthropic/services/blocking/beta), [session events](https://platform.claude.com/docs/en/managed-agents/events-and-streaming).
- Kimi: [session creation and input envelope](https://platform.kimi.com/docs/hosted-agents/sessions), [history, SSE cursors and stop reasons](https://platform.kimi.com/docs/hosted-agents/event-stream), API version `2026-09-01-beta`.

Each provider has two history pages and a deliberately truncated first SSE stream.
The resumed stream repeats a complete message. Tests assert complete output is
deduplicated and that recovery sends no additional input. Kimi's page token,
SSE cursor and business event ID deliberately differ.

`history-3.json` adds a second processed input and its result to the same session.
Conversation tests expose this third page only after the second submission, then
restore the first input from the entire history to check that its result stays
separate. These are protocol fixtures, not evidence of model context retention.

The public resource API implements a runtime subset of the Anthropic service shape,
not binary compatibility with every official SDK DTO. Provisioning, tool-result
submission and subthreads are
outside this first slice. `SessionResult.forInput` requires exclusive sequential
turns; `forNewSession` requires a fresh, exclusively owned session. A processed user interrupt ends observation of that turn.
History recovery in `SessionEvents.await` retries transient reads up to three attempts per page.
Rate limits and permanent errors surface to the caller. A failed or ambiguous write is never replayed
by the recovery loop.

<a href="runtime/README.md" target="_blank" rel="noopener noreferrer">Shared native SDK contracts and cross-language Redis takeover tests</a>
