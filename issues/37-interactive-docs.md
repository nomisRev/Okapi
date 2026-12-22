# 37. Interactive documentation from the endpoint descriptions

Offer routes for the [OpenAPI document](4-openapi.md) and a Redoc or Swagger UI page.
The application picks the mount path and access policy. Installing a server alone must
leave both routes absent.

Try a service under a path prefix and a service with authentication. Decide whether to
bundle assets or let the caller host them. Keep browser assets out of the endpoint core.
Test the links from the page to the schema in a browser and confirm the schema describes
the same routes as the application.
