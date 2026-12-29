package comparison

import http.Parts
import http.cache.Conditions
import kotlinx.serialization.Serializable

@Serializable
data class Catalogue(val shop: String, val product: String, val revision: Int)

@Parts
data class RequestA(val shop: String, val language: String = "en", val conditions: Conditions = Conditions())

@Parts
data class Selection(val shop: String, val language: String = "en")
