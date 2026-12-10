package uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command

import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.AAPUser
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.hook.Hook
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.command.CreateCollectionCommandResult
import java.util.UUID

data class CreateCollectionCommand(
  val name: String,
  val assessmentUuid: UUID,
  override val user: AAPUser,
  val parentCollectionItemUuid: UUID? = null,
  val timeline: Timeline? = null,
  override val hooks: List<Hook>? = null,
) : Command<CreateCollectionCommandResult>
