package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.CounterSignOutcome
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysCounterSignRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysVersionedEntityResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.OasysEventFactory
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.OasysEventPublisher
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.CoordinatorException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysEvent
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysAssociationsService
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysVersionService

@Service
class CounterSign(
  private val oasysAssociationsService: OasysAssociationsService,
  private val oasysVersionService: OasysVersionService,
  private val oasysEventPublisher: OasysEventPublisher,
  private val oasysEventFactory: OasysEventFactory,
) {
  @Transactional
  fun execute(
    oasysAssessmentPk: String,
    request: OasysCounterSignRequest,
  ): OasysVersionedEntityResponse {
    val associations = oasysAssociationsService.associationsFor(oasysAssessmentPk)

    val event = when (request.outcome) {
      CounterSignOutcome.COUNTERSIGNED -> OasysEvent.COUNTERSIGNED
      CounterSignOutcome.AWAITING_DOUBLE_COUNTERSIGN -> OasysEvent.AWAITING_DOUBLE_COUNTERSIGN
      CounterSignOutcome.DOUBLE_COUNTERSIGNED -> OasysEvent.DOUBLE_COUNTERSIGNED
      CounterSignOutcome.REJECTED -> OasysEvent.REJECTED
    }
    val response = OasysVersionedEntityResponse()

    associations.forEach { association ->
      val entityType = association.requiredEntityType
      val version = request.versionFor(entityType)
        ?: throw CoordinatorException("Unable to countersign, no version number provided for $entityType entity ${association.entityUuid}")

      oasysVersionService.updateVersion(event, association.entityUuid, version)
        .also { response.populate(it, entityType) }
    }

    associations.find { it.entityType == EntityType.AAP_PLAN }?.let { oasysEventPublisher.publish(oasysEventFactory.counterSignVersionEvent(it, request, response)) }

    return response
  }
}
