# 35. OAuth clients

Build on [form bodies](24-form.md) and the existing endpoint and client credential APIs.
Start with client credentials and authorization code with PKCE. Use the same typed form
and error handling in a test issuer and a real client. Keep acquiring a credential separate
from [verifying a JWT](26-jwt-without-http.md).

Before implementation decide who owns the redirect session, client authentication, scope
requests and refresh. Check the flows against RFC 6749, RFC 7636 and RFC 9700. Leave
provider-specific login pages to applications. Exercise a rejected redirect, cancellation,
a failed token request and a successful authenticated endpoint call with a fake issuer.
Check that diagnostics and request logs contain no credentials.
