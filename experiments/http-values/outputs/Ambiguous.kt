package tickets

import http.Cases

@Cases sealed interface Ambiguous
sealed interface First : Ambiguous
sealed interface Second : Ambiguous
data object Overlap : First, Second
