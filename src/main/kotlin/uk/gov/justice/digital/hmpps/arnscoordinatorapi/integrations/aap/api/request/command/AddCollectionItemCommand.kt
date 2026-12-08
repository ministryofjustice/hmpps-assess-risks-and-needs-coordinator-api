package uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command

import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.AAPUser
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.hook.Hook
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.command.AddCollectionItemCommandResult
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.Value
import java.util.UUID

data class AddCollectionItemCommand(
  val collectionUuid: UUID,
  val assessmentUuid: UUID,
  override val user: AAPUser,
  val answers: Map<String, Value> = emptyMap(),
  val properties: Map<String, Value> = emptyMap(),
  val index: Int? = null,
  val timeline: Timeline? = null,
  override val hooks: List<Hook>? = null,
) : Command<AddCollectionItemCommandResult>
