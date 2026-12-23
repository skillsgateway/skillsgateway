## Why
Revoking a principal's tokens (GW_AUTH_0055) leaves their browser sessions working, and a surviving session can mint a new token. Sessions also have no absolute lifetime, so roles read from identity-provider claims at sign-in last as long as the session is kept in use.

## What Changes
- Revoking all of a principal's tokens also ends every browser session of theirs, and the response reports how many.
- A signed-in browser session ends 12 hours after it began; `skills-gateway.oidc.session-max-lifetime` changes it.
- Behavior change on upgrade: sessions older than the lifetime end.

## Capabilities
### New Capabilities
None.
### Modified Capabilities
- `token-lifecycle`: GW_AUTH_0095, GW_AUTH_0096.

## Impact
`auth/` (trust boundary), one response field, one configuration leaf (budget 116 to 117). The capability map cannot absorb it: how long a sign-in may stand is a deployment's policy and no existing leaf states it.
