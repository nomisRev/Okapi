package contributions

import fixed.*
import http.*
import http.cache.experiment.write.*
import products.NewProduct
import products.Product

private val put = Endpoint.put { "products" / long("id") }
private val payload = json<NewProduct>().limit(128)

val reported = put
    .checkedParameters { id -> Parts.Rename(id, requiredMatch(), payload) }
    .errors(Status.PreconditionFailed)
    .returns(ok(json<Product>()))

val optionalReport = put
    .parameters { id -> Parts.Edit(id, writeConditions(), payload) }
    .reportProblems()
    .errors(Status.PreconditionFailed)
    .returns(ok(json<Product>()))

val batchReport = Endpoint.put("batch")
    .checkedParameters { Parts.Batch(ifMatch(), ifNoneMatch(), Header.int("Count"), payload) }
    .returns(Status.NoContent)
