package uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command

import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.AAPUser
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.hook.Hook
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.command.CreateAssessmentCommandResult
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.Value

data class CreateAssessmentCommand(
  val assessmentType: String,
  val formVersion: String,
  val properties: Map<String, Value>? = null,
  val identifiers: Map<IdentifierType, String>? = null,
  val flags: List<String> = emptyList(),
  override val user: AAPUser,
  override val hooks: List<Hook>? = null,
) : Command<CreateAssessmentCommandResult>

enum class IdentifierType {
  CRN,
  NOMIS_ID,
}
