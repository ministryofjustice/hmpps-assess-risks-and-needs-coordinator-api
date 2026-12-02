package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysRollbackRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysVersionedEntityResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.OasysEventFactory
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.OasysEventPublisher
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.CoordinatorException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysEvent
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysAssociationsService
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysVersionService

@Service
class Rollback(
  private val oasysAssociationsService: OasysAssociationsService,
  private val oasysVersionService: OasysVersionService,
  private val oasysEventPublisher: OasysEventPublisher,
  private val oasysEventFactory: OasysEventFactory,
) {
  @Transactional
  fun execute(
    request: OasysRollbackRequest,
    oasysAssessmentPk: String,
  ): OasysVersionedEntityResponse {
    val associations = oasysAssociationsService.associationsFor(oasysAssessmentPk)

    val response = OasysVersionedEntityResponse()

    associations.forEach { association ->
      val entityType = association.requiredEntityType
      val version = request.versionFor(entityType)
        ?: throw CoordinatorException("$entityType version does not exist on the request")

      oasysVersionService.updateVersion(OasysEvent.ROLLED_BACK, association.entityUuid, version)
        .also { response.populate(it, entityType) }
    }

    associations.find { it.entityType == EntityType.AAP_PLAN }?.let { oasysEventPublisher.publish(oasysEventFactory.rollbackVersionEvent(it, response)) }

    return response
  }
}
