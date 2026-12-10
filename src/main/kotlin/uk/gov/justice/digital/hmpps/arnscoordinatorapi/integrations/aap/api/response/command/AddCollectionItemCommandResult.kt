package uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.command

import java.util.UUID

data class AddCollectionItemCommandResult(
  val collectionItemUuid: UUID,
  override val message: String = "",
  override val success: Boolean = true,
) : CommandResult
