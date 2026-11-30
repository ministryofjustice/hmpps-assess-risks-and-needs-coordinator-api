package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysGenericRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysVersionedEntityResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.CoordinatorEvent
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.OasysEventFactory
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.OasysEventPublisher
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.AAPApi
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.Command
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.SoftDeleteAssessmentCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysAssociationsService
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysVersionService

@Service
class SoftDelete(
  private val oasysAssociationsService: OasysAssociationsService,
  private val oasysVersionService: OasysVersionService,
  private val oasysEventPublisher: OasysEventPublisher,
  private val oasysEventFactory: OasysEventFactory,
  private val aapApi: AAPApi,
) {
  @Transactional
  fun execute(
    request: OasysGenericRequest,
    oasysAssessmentPk: String,
  ): OasysVersionedEntityResponse {
    val response = OasysVersionedEntityResponse()
    val commands = mutableListOf<Command<*>>()
    val events = mutableListOf<CoordinatorEvent>()

    oasysAssociationsService.associationsFor(oasysAssessmentPk).forEach { association ->
      val entityType = association.requiredEntityType
      val versionFrom = association.baseVersion
      val versionTo = oasysAssociationsService.versionTo(association)

      if (versionTo == null) {
        commands += SoftDeleteAssessmentCommand(
          assessmentUuid = association.entityUuid,
          user = request.userDetails.toAAPUser(),
          pointInTime = association.baseVersionTimestamp,
        )
      }

      oasysVersionService.softDeleteVersions(association.entityUuid, versionFrom, versionTo)
        .also { response.populate(it, entityType) }

      association.apply { deleted = true }.run(oasysAssociationsService::save)

      if (entityType == EntityType.AAP_PLAN) {
        events += oasysEventFactory.softDeleteEvent(association, versionTo)
      }
    }

    commands.ifEmpty { null }?.run(aapApi::dispatch)
    events.forEach(oasysEventPublisher::publish)

    return response
  }
}
