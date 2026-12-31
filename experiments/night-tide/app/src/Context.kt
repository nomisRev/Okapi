package observation

import http.HttpClient
import kotlin.time.Clock

context(value: Clock)
val clock: Clock get() = value

context(value: HttpClient)
val httpClient: HttpClient get() = value
