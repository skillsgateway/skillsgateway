## Decisions

- `principal_bindings` (folded into the unreleased V4). Keyed by issuer, so moving identity provider locks
  nobody out; granting the name again resets it. No new estate object: bindings are observed, not declared.
- TLS trust manager checks the peer address; JGit offers no resolver hook.
- A share lock with a 2 s timeout instead of guessing from timestamps.
