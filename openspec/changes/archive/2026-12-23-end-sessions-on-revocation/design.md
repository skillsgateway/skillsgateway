## Context
Sessions are in the shared database through Spring Session JDBC, which indexes them by principal name.

## Decisions
- **Delete the sessions, then revoke the tokens**, so no surviving session mints a token after the revocation. A mint request already in flight can still land; accepted as a window of one request.
- **Absolute lifetime for every signed-in session**, measured from the session's creation and checked before the security context loads. It bounds claim-derived roles without refreshing claims. Rejected: OIDC back-channel logout (needs provider support and setup) and a claim-age check only (leaves a stolen session alive).

## Risks / Trade-offs
- A removed group member keeps the role up to the lifetime, unless an administrator revokes the principal.
- A principal the provider still admits can sign in again: offboarding starts at the provider.
- No estate key: sessions are runtime state, not configuration the estate declares.
