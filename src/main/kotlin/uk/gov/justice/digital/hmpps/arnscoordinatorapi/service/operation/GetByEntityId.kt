package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysGetResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoAssociationsForEntityException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoAssociationsForEntityUuidException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysAssociationsService
import java.util.UUID

@Service
class GetByEntityId(
  private val oasysAssociationsService: OasysAssociationsService,
  private val get: Get,
) {
  @Transactional
  fun execute(entityUuid: UUID, entityType: EntityType): OasysGetResponse {
    val oasysAssessmentPk = oasysAssociationsService.findOasysPkByEntityId(entityUuid)
      ?: throw NoAssociationsForEntityUuidException(entityUuid)

    val association = oasysAssociationsService.findAssociationsByPk(oasysAssessmentPk)
      .firstOrNull { it.entityType == entityType }
      ?: throw NoAssociationsForEntityException(entityType, oasysAssessmentPk)

    return get.fetchLatest(listOf(association))
  }
}
