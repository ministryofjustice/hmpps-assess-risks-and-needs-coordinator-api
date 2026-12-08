package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.module.kotlin.jacksonObjectMapper
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.config.Clock
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.config.toAAPTimestamp
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.AssessmentType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysCreateRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.SanAssessmentType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysVersionedEntityResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.OasysEventFactory
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.OasysEventPublisher
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.ConflictException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoAssociationsForEntityException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.AAPApi
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.AAPUser
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.AssessmentIdentifier
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.ClearAssessmentCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.CreateAssessmentCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.PropertyValue
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.Timeline
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.UpdateAssessmentPropertiesCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.UpdateFlagsCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.hook.PrepopulateFromOasys
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.hook.StartNewPeriodOfSupervision
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.hook.UpdateOasysDataMapping
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.hook.formconfig.FormConfig
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.promise.CommandPromise
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.promise.then
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.query.AssessmentVersionQuery
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.AAPAssessmentType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysAssociationEntity
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysEvent
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysAssociationsService
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysVersionService
import java.time.LocalDateTime
import java.util.UUID

@Service
class Create(
  private val oasysAssociationsService: OasysAssociationsService,
  private val oasysVersionService: OasysVersionService,
  private val oasysEventPublisher: OasysEventPublisher,
  private val oasysEventFactory: OasysEventFactory,
  private val aapApi: AAPApi,
  private val clock: Clock,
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
    EntityType.AAP_SAN -> createSanCommand(requestData, clock.now())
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

    if (entityType == EntityType.AAP_SAN) {
      changeSanPathwayCommand(request, existingAssociation.entityUuid)
        ?.then {}?.run(commands::add)

      UpdateAssessmentPropertiesCommand(
        assessmentUuid = existingAssociation.entityUuid,
        user = request.userDetails.toAAPUser(),
        added = mutableMapOf(
          "OASYS_LINKED" to PropertyValue(type = "Single", value = clock.now().toAAPTimestamp()),
        ).also { properties ->
          request.sanAssessmentType?.let { properties["SAN_ASSESSMENT_TYPE"] = PropertyValue(type = "Single", value = it.name) }
        },
      ).then {}.run(commands::add)
    }

    return commands
  }

  private fun changeSanPathwayCommand(
    request: OasysCreateRequest,
    assessmentUuid: UUID,
  ): ClearAssessmentCommand? {
    val newPathway = request.sanAssessmentType ?: return null

    val assessment = AssessmentVersionQuery(
      user = AAPUser.COORDINATOR,
      assessmentIdentifier = AssessmentIdentifier(assessmentUuid),
    ).run(aapApi::query)

    val previousPathway = SanAssessmentType.from(assessment)

    if (previousPathway == newPathway) return null

    return ClearAssessmentCommand(
      assessmentUuid = assessmentUuid,
      user = request.userDetails.toAAPUser(),
      properties = listOf("*_section_complete", "is_user_submitted_*"),
      collections = listOf("OFFENCE_ANALYSIS_VICTIM"),
      timeline = Timeline(
        type = "PATHWAY_CHANGE",
        data = mapOf("previousPathway" to previousPathway.name, "newPathway" to newPathway.name),
      ),
      hooks = listOf(updateOasysDataMappingHook(assessment.formVersion)),
    )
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

    fun createSanCommand(request: OasysCreateRequest, now: LocalDateTime): CreateAssessmentCommand {
      val formVersion = "v2.0"

      return CreateAssessmentCommand(
        assessmentType = AAPAssessmentType.STRENGTHS_AND_NEEDS.name,
        formVersion = formVersion,
        properties = mutableMapOf(
          "OASYS_CREATED" to PropertyValue(type = "Single", value = now.toAAPTimestamp()),
        ).also { properties ->
          request.sanAssessmentType?.let { properties["SAN_ASSESSMENT_TYPE"] = PropertyValue(type = "Single", value = it.name) }
        },
        identifiers = request.identifiers(),
        flags = request.assessmentType.toFlags(),
        user = request.userDetails.toAAPUser(),
        hooks = listOfNotNull(
          prepopulateFromOasysHook(request),
          updateOasysDataMappingHook(formVersion),
        ),
      )
    }

    fun prepopulateFromOasysHook(request: OasysCreateRequest) = request.oasysData
      ?.takeIf { request.sanAssessmentType != SanAssessmentType.CUSTODY && it.isNotEmpty() }
      ?.let(::PrepopulateFromOasys)

    fun updateOasysDataMappingHook(formVersion: String) = UpdateOasysDataMapping(
      formConfig = requireNotNull(Create::class.java.getResourceAsStream("/san/formconfig/$formVersion.json")) {
        "Missing form config resource: /san/formconfig/$formVersion.json"
      }.use { objectMapper.readValue(it, FormConfig::class.java) },
    )
  }
}
