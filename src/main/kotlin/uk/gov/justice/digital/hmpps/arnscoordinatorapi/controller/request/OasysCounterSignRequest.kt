package uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request

import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.Valid
import jakarta.validation.constraints.PositiveOrZero
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.dto.OasysUserDetails
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType

data class OasysCounterSignRequest(
  @Schema(description = "The SAN Assessment version number that was returned from the Sign Assessment API call.", example = "2")
  @field:PositiveOrZero
  val sanVersionNumber: Long?,

  @Schema(description = "The Sentence Plan version number that was returned from the Sign Plan API call.", example = "2")
  @field:PositiveOrZero
  val sentencePlanVersionNumber: Long?,

  @Schema(description = "Indicates what type of case this is")
  val outcome: CounterSignOutcome,

  @Schema(description = "OASys User Details")
  @field:Valid
  val userDetails: OasysUserDetails,
) {
  fun versionFor(entityType: EntityType): Long? = when (entityType) {
    EntityType.AAP_PLAN -> sentencePlanVersionNumber
    EntityType.AAP_SAN -> sanVersionNumber
  }
}

enum class CounterSignOutcome {
  COUNTERSIGNED,
  AWAITING_DOUBLE_COUNTERSIGN,
  DOUBLE_COUNTERSIGNED,
  REJECTED,
}
