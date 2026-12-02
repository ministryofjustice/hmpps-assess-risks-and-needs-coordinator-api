package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysGenericRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysVersionedEntityResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.OasysEventFactory
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.OasysEventPublisher
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysEvent
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysAssociationsService
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysVersionService

@Service
class Lock(
  private val oasysAssociationsService: OasysAssociationsService,
  private val oasysVersionService: OasysVersionService,
  private val oasysEventPublisher: OasysEventPublisher,
  private val oasysEventFactory: OasysEventFactory,
) {
  @Transactional
  fun execute(
    request: OasysGenericRequest,
    oasysAssessmentPk: String,
  ): OasysVersionedEntityResponse {
    val associations = oasysAssociationsService.associationsFor(oasysAssessmentPk)

    val response = OasysVersionedEntityResponse()

    associations.forEach { association ->
      oasysVersionService.createVersionFor(OasysEvent.LOCKED, association.entityUuid)
        .also { response.populate(it, association.requiredEntityType) }
    }

    associations.find { it.entityType == EntityType.AAP_PLAN }?.let { oasysEventPublisher.publish(oasysEventFactory.lockVersionEvent(it, response)) }

    log.info("Assessments locked by user ${request.userDetails.id}: ${associations.map { it.entityUuid }.joinToString()}")

    return response
  }

  private companion object {
    private val log = LoggerFactory.getLogger(this::class.java)
  }
}
