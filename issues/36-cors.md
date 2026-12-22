# 36. Cross-origin requests

Provide explicit middleware for an application or a group of routes. Describe allowed
origins, methods, headers and credential handling as values. Use the Fetch standard's CORS
protocol when deciding response headers and preflight handling.

Try one browser client on a different origin from the API. Test allowed and refused
preflights, credentialed requests, errors, a normal OPTIONS route and requests without
Origin. Include caching and existing Vary headers in the tests. Decide where preflight
runs relative to routing and authentication before picking the public API.
