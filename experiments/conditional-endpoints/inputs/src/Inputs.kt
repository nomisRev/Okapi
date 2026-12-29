package comparison

import http.Parts
import http.cache.Conditions

@Parts
data class RequestA(val shop: String, val language: String = "en", val conditions: Conditions = Conditions())

@Parts
data class Selection(val shop: String, val language: String = "en")
