package samples.bound

import arrow.core.raise.Raise
import arrow.core.raise.recover
import http.*
import kotlinx.coroutines.flow.Flow
import samples.scoped.ValidationProblem

// --8<-- [start:bound-group]
object Office : Group() {
    val health by Endpoint.get("health").returns(Status.NoContent)
    val explicitUnit by Endpoint.post("unit").parameters { fixed(Unit) }.returns(Status.NoContent)
    val validate by samples.scoped.validate
    val versioned by samples.scoped.versioned
}
// --8<-- [end:bound-group]

// --8<-- [start:bound-recovery]
context(_: Raise<Status.Unauthorized>, _: Raise<Status.NotFound>)
suspend fun validate(http: HttpClient, token: suspend () -> String, id: Int): List<ValidationProblem> {
    val office = Office.client(http)  // Public operations only.
    val buyer = office.with(token)   // Adds validate; token is requested for each protected call.
    return buyer.validate.exchange(id) { response ->
        recover({ response.decode(); emptyList() }) { problems: Flow<ValidationProblem> ->
            buildList { problems.collect { add(it) } }
        }
    }
}
// --8<-- [end:bound-recovery]

// --8<-- [start:bound-inputs]
suspend fun publicCalls(office: OfficePublicClient) {
    office.health()
    office.health.exchange { it.decode() }
    office.explicitUnit(Unit)
    office.explicitUnit.exchange(Unit) { it.decode() }
    office.versioned.exchange(7, given = { 1 }) { response ->
        // Decoding here would require handling NotFound and the streamed validation error.
    }
}
// --8<-- [end:bound-inputs]
