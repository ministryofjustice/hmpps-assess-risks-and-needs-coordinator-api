package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysSignRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.SignType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysVersionedEntityResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.OasysEventFactory
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.OasysEventPublisher
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysEvent
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysAssociationsService
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysVersionService

@Service
class Sign(
  private val oasysAssociationsService: OasysAssociationsService,
  private val oasysVersionService: OasysVersionService,
  private val oasysEventPublisher: OasysEventPublisher,
  private val oasysEventFactory: OasysEventFactory,
) {
  @Transactional
  fun execute(
    request: OasysSignRequest,
    oasysAssessmentPk: String,
  ): OasysVersionedEntityResponse {
    val associations = oasysAssociationsService.associationsFor(oasysAssessmentPk)

    val event = when (request.signType) {
      SignType.SELF -> OasysEvent.SELF_SIGNED
      SignType.COUNTERSIGN -> OasysEvent.AWAITING_COUNTERSIGN
    }
    val response = OasysVersionedEntityResponse()

    associations.forEach { association ->
      oasysVersionService.createVersionFor(event, association.entityUuid)
        .also { response.populate(it, association.requiredEntityType) }
    }

    associations.find { it.entityType == EntityType.AAP_PLAN }?.let { oasysEventPublisher.publish(oasysEventFactory.signVersionEvent(it, request, response)) }

    return response
  }
}
