package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.module.kotlin.jacksonObjectMapper
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.AssessmentType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysCreateRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysVersionedEntityResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.OasysEventFactory
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.OasysEventPublisher
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.ConflictException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoAssociationsForEntityException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.AAPApi
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.CreateAssessmentCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.PropertyValue
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.Timeline
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.UpdateAssessmentPropertiesCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.UpdateFlagsCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.hook.StartNewPeriodOfSupervision
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.hook.UpdateOasysDataMapping
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.hook.formconfig.FormConfig
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.promise.CommandPromise
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.promise.then
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.AAPAssessmentType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysAssociationEntity
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysEvent
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysAssociationsService
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysVersionService
import java.util.UUID

@Service
class Create(
  private val oasysAssociationsService: OasysAssociationsService,
  private val oasysVersionService: OasysVersionService,
  private val oasysEventPublisher: OasysEventPublisher,
  private val oasysEventFactory: OasysEventFactory,
  private val aapApi: AAPApi,
) {
  @Transactional
  fun execute(requestData: OasysCreateRequest): OasysVersionedEntityResponse {
    oasysAssociationsService
      .getExistingAssociationTypes(requestData.oasysAssessmentPk)
      .takeIf { it.isNotEmpty() }
      ?.let {
        throw ConflictException("Cannot create due to conflicting associations: ${it.joinToString(", ")}")
      }

    val response = OasysVersionedEntityResponse()

    listOfNotNull(
      EntityType.AAP_PLAN,
      EntityType.AAP_SAN.takeIf { requestData.assessmentType == AssessmentType.SAN_SP },
    ).flatMap { entityType ->
      when (val previousPk = requestData.previousPkFor(entityType)) {
        null -> listOf(createAssessment(requestData, entityType, response))
        else -> linkAssessment(requestData, entityType, previousPk, response)
      }
    }.run(aapApi::dispatch)

    oasysEventPublisher.publish(oasysEventFactory.createVersionEvent(requestData, response))

    return response
  }

  private fun createAssessment(
    requestData: OasysCreateRequest,
    entityType: EntityType,
    response: OasysVersionedEntityResponse,
  ): CommandPromise<*> = when (entityType) {
    EntityType.AAP_PLAN -> createPlanCommand(requestData)
    EntityType.AAP_SAN -> createSanCommand(requestData)
  }.then { result ->
    OasysAssociationEntity(
      oasysAssessmentPk = requestData.oasysAssessmentPk,
      entityType = entityType,
      entityUuid = result.assessmentUuid,
      regionPrisonCode = requestData.regionPrisonCode,
    ).run(oasysAssociationsService::save)

    oasysVersionService.createVersionFor(OasysEvent.CREATED, result.assessmentUuid)
      .also { response.populate(it, entityType) }
  }

  private fun linkAssessment(
    request: OasysCreateRequest,
    entityType: EntityType,
    previousPk: String,
    response: OasysVersionedEntityResponse,
  ): List<CommandPromise<*>> {
    val existingAssociation = oasysAssociationsService
      .findAssociationsByPkAndType(previousPk, entityType)
      .firstOrNull()
      ?: throw NoAssociationsForEntityException(entityType = entityType, oasysPk = previousPk)

    val resetPlan = entityType == EntityType.AAP_PLAN && request.newPeriodOfSupervision == "Y"

    val commands: MutableList<CommandPromise<*>> = UpdateFlagsCommand(
      assessmentUuid = existingAssociation.entityUuid,
      flags = request.assessmentType.toFlags(),
      user = request.userDetails.toAAPUser(),
      timeline = Timeline(type = "FLAGS_UPDATED"),
    ).then {
      OasysAssociationEntity(
        oasysAssessmentPk = request.oasysAssessmentPk,
        entityType = entityType,
        entityUuid = existingAssociation.entityUuid,
        baseVersion = oasysVersionService
          .createVersionFor(if (resetPlan) OasysEvent.CREATED else OasysEvent.CLONED, existingAssociation.entityUuid)
          .also { response.populate(it, entityType) }
          .version,
        regionPrisonCode = request.regionPrisonCode,
      ).run(oasysAssociationsService::save)
    }.run(::mutableListOf)

    if (resetPlan) {
      resetPlanCommand(request, existingAssociation.entityUuid).then {}.run(commands::add)
    }

    return commands
  }

  companion object {
    private val objectMapper = jacksonObjectMapper()

    fun createPlanCommand(request: OasysCreateRequest) = CreateAssessmentCommand(
      assessmentType = AAPAssessmentType.SENTENCE_PLAN.name,
      formVersion = "v1.0",
      properties = mapOf(
        "PLAN_TYPE" to PropertyValue(type = "Single", value = request.planType.name),
      ),
      identifiers = request.identifiers(),
      flags = request.assessmentType.toFlags(),
      user = request.userDetails.toAAPUser(),
    )

    fun resetPlanCommand(request: OasysCreateRequest, planUuid: UUID) = UpdateAssessmentPropertiesCommand(
      assessmentUuid = planUuid,
      user = request.userDetails.toAAPUser(),
      hooks = listOf(StartNewPeriodOfSupervision),
    )

    fun createSanCommand(request: OasysCreateRequest): CreateAssessmentCommand {
      val formVersion = "v1.0"
      return CreateAssessmentCommand(
        assessmentType = AAPAssessmentType.STRENGTHS_AND_NEEDS.name,
        formVersion = formVersion,
        identifiers = request.identifiers(),
        flags = request.assessmentType.toFlags(),
        user = request.userDetails.toAAPUser(),
        hooks = listOf(
          UpdateOasysDataMapping(
            formConfig = objectMapper.readValue(
              requireNotNull(Create::class.java.getResourceAsStream("/san/formconfig/$formVersion.json")) {
                "Missing form config fixture: src/main/resources/san/formconfig/$formVersion.json"
              },
              FormConfig::class.java,
            ),
          ),
        ),
      )
    }
  }
}
