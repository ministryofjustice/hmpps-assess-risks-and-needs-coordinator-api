package uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command

import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.AAPUser
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.hook.Hook
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.command.CommandSuccessResult
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.Value
import java.util.UUID

data class UpdateAssessmentPropertiesCommand(
  val assessmentUuid: UUID,
  override val user: AAPUser,
  val added: Map<String, Value> = emptyMap(),
  val removed: List<String> = emptyList(),
  val timeline: Timeline? = null,
  override val hooks: List<Hook>? = null,
) : Command<CommandSuccessResult>
