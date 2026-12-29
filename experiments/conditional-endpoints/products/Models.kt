package products

import http.Cases
import http.Parts
import kotlinx.serialization.Serializable

@Serializable
data class Product(val id: Long, val name: String, val version: Int)

@Serializable
data class NewProduct(val name: String)

@Parts
data class Rename(val id: Long, val ifMatch: String?, val body: NewProduct)

data object Missing

@Cases
sealed interface RenameError {
    data object Required : RenameError
    data object Invalid : RenameError
    data object Mismatch : RenameError
}
