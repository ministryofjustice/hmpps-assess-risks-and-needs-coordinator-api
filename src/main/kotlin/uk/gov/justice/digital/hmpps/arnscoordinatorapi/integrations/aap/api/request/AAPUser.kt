package uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request

data class AAPUser(
  val id: String,
  val name: String,
) {
  companion object {
    val COORDINATOR = AAPUser(id = "COORDINATOR_API", name = "Coordinator API User")
  }
}
