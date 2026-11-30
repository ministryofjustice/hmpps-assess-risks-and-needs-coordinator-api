package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service

import org.apache.commons.lang3.StringUtils
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.config.Clock
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.AssessmentType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.CounterSignOutcome
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysCounterSignRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysCreateRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysGenericRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysMergeRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysRollbackRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysSignRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.SignType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysAssociationsResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysGetResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysMessageResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysVersionedEntityResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.VersionsResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.VersionsResponseFactory
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.CoordinatorEvent
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.OasysEventFactory
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.OasysEventPublisher
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.ConflictException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.CoordinatorException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.MissingEntityTypeException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoAssociationsException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoAssociationsForEntityException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoAssociationsForEntityUuidException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoDeletedAssociationsException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.AAPApi
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.AAPUser
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.AssessmentIdentifier
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.Command
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.PropertyValue
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.SoftDeleteAssessmentCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.Timeline
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.UndeleteAssessmentCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.UpdateAssessmentPropertiesCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.UpdateFlagsCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.promise.CommandPromise
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.promise.QueryPromise
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.promise.then
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.query.AssessmentVersionQuery
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.query.DailyVersionsQuery
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.VersionDetails
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysAssociationEntity
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysEvent
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysVersionEntity
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID

@Service
class OasysCoordinatorService(
  private val sentencePlanService: SentencePlanService,
  private val strengthsAndNeedsService: StrengthsAndNeedsService,
  private val oasysAssociationsService: OasysAssociationsService,
  private val oasysVersionService: OasysVersionService,
  private val oasysEventPublisher: OasysEventPublisher,
  private val oasysEventFactory: OasysEventFactory,
  private val aapApi: AAPApi,
  private val clock: Clock,
) {
  val coordinatorUser = AAPUser(id = "COORDINATOR_API", name = "Coordinator API User")

  @Transactional
  fun create(requestData: OasysCreateRequest): OasysVersionedEntityResponse {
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
    EntityType.AAP_PLAN -> sentencePlanService.create(requestData)
    EntityType.AAP_SAN -> strengthsAndNeedsService.create(requestData)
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
      sentencePlanService.reset(request, existingAssociation.entityUuid).then {}.run(commands::add)
    }

    return commands
  }

  @Transactional
  fun get(oasysAssessmentPk: String): OasysGetResponse = fetchLatest(associationsFor(oasysAssessmentPk))

  @Transactional
  fun getByEntityId(entityUuid: UUID, entityType: EntityType): OasysGetResponse {
    val oasysAssessmentPk = oasysAssociationsService.findOasysPkByEntityId(entityUuid)
      ?: throw NoAssociationsForEntityUuidException(entityUuid)

    val association = oasysAssociationsService.findAssociationsByPk(oasysAssessmentPk)
      .firstOrNull { it.entityType == entityType }
      ?: throw NoAssociationsForEntityException(entityType, oasysAssessmentPk)

    return fetchLatest(listOf(association))
  }

  private fun fetchLatest(associations: List<OasysAssociationEntity>): OasysGetResponse {
    val response = OasysGetResponse()

    EntityType.entries
      .mapNotNull { entityType -> associations.firstOrNull { it.entityType == entityType } }
      .map { association ->
        AssessmentVersionQuery(
          user = coordinatorUser,
          assessmentIdentifier = AssessmentIdentifier(association.entityUuid),
          timestamp = clock.now(),
        ).then { result ->
          when (association.requiredEntityType) {
            EntityType.AAP_PLAN -> response.withPlan(result)
            EntityType.AAP_SAN -> response.withSan(result)
          }
        }
      }
      .run(aapApi::query)

    return response
  }

  @Transactional
  fun lock(
    request: OasysGenericRequest,
    oasysAssessmentPk: String,
  ): OasysVersionedEntityResponse {
    val associations = associationsFor(oasysAssessmentPk)

    val response = associations.versionEach { oasysVersionService.createVersionFor(OasysEvent.LOCKED, it.entityUuid) }

    associations.plan()?.let { oasysEventPublisher.publish(oasysEventFactory.lockVersionEvent(it, response)) }

    log.info("Assessments locked by user ${request.userDetails.id}: ${associations.map { it.entityUuid }.joinToString()}")

    return response
  }

  @Transactional
  fun sign(
    request: OasysSignRequest,
    oasysAssessmentPk: String,
  ): OasysVersionedEntityResponse {
    val associations = associationsFor(oasysAssessmentPk)

    val event = when (request.signType) {
      SignType.SELF -> OasysEvent.SELF_SIGNED
      SignType.COUNTERSIGN -> OasysEvent.AWAITING_COUNTERSIGN
    }
    val response = associations.versionEach { oasysVersionService.createVersionFor(event, it.entityUuid) }

    associations.plan()?.let { oasysEventPublisher.publish(oasysEventFactory.signVersionEvent(it, request, response)) }

    return response
  }

  @Transactional
  fun rollback(
    request: OasysRollbackRequest,
    oasysAssessmentPk: String,
  ): OasysVersionedEntityResponse {
    val associations = associationsFor(oasysAssessmentPk)

    val response = associations.versionEach { association ->
      val entityType = association.requiredEntityType
      val version = when (entityType) {
        EntityType.AAP_PLAN -> request.sentencePlanVersionNumber
        EntityType.AAP_SAN -> request.sanVersionNumber
      } ?: throw CoordinatorException("$entityType version does not exist on the request")

      oasysVersionService.updateVersion(OasysEvent.ROLLED_BACK, association.entityUuid, version)
    }

    associations.plan()?.let { oasysEventPublisher.publish(oasysEventFactory.rollbackVersionEvent(it, response)) }

    return response
  }

  @Transactional
  fun counterSign(
    oasysAssessmentPk: String,
    request: OasysCounterSignRequest,
  ): OasysVersionedEntityResponse {
    val associations = associationsFor(oasysAssessmentPk)

    val event = when (request.outcome) {
      CounterSignOutcome.COUNTERSIGNED -> OasysEvent.COUNTERSIGNED
      CounterSignOutcome.AWAITING_DOUBLE_COUNTERSIGN -> OasysEvent.AWAITING_DOUBLE_COUNTERSIGN
      CounterSignOutcome.DOUBLE_COUNTERSIGNED -> OasysEvent.DOUBLE_COUNTERSIGNED
      CounterSignOutcome.REJECTED -> OasysEvent.REJECTED
    }
    val response = associations.versionEach { association ->
      val entityType = association.requiredEntityType
      val version = when (entityType) {
        EntityType.AAP_PLAN -> request.sentencePlanVersionNumber
        EntityType.AAP_SAN -> request.sanVersionNumber
      } ?: throw CoordinatorException("Unable to countersign, no version number provided for $entityType entity ${association.entityUuid}")

      oasysVersionService.updateVersion(event, association.entityUuid, version)
    }

    associations.plan()?.let { oasysEventPublisher.publish(oasysEventFactory.counterSignVersionEvent(it, request, response)) }

    return response
  }

  @Transactional
  fun getVersionsByEntityId(entityUuid: UUID): VersionsResponse {
    val oasysAssessmentPk = oasysAssociationsService.findOasysPkByEntityId(entityUuid)
      ?: throw NoAssociationsForEntityUuidException(entityUuid)

    val oasysVersions = mutableMapOf<EntityType, List<VersionDetails>>()
    val agreedVersions = mutableMapOf<EntityType, List<VersionDetails>>()
    val dailyVersions = mutableMapOf<EntityType, List<VersionDetails>>()
    val queries = mutableListOf<QueryPromise<*>>()

    oasysAssociationsService.findAssociationsByPk(oasysAssessmentPk).forEach { association ->
      val entityType = association.requiredEntityType

      oasysVersions[entityType] = oasysVersionService.fetchAllForEntityUuid(association.entityUuid)
        .map { VersionDetails.from(it, entityType) }

      queries += DailyVersionsQuery(
        user = coordinatorUser,
        assessmentIdentifier = AssessmentIdentifier(association.entityUuid),
      ).then { result -> dailyVersions[entityType] = result.versions.map { VersionDetails.from(it, entityType) } }

      if (entityType == EntityType.AAP_PLAN) {
        queries += sentencePlanService.agreements(association.entityUuid, coordinatorUser)
          .then { result -> agreedVersions[entityType] = result.toAgreedVersions() }
      }
    }

    aapApi.query(queries)

    val versionsResponseFactory = VersionsResponseFactory()

    oasysVersions.forEach { (entityType, versions) ->
      (versions + agreedVersions[entityType].orEmpty() + dailyVersions[entityType].orEmpty())
        .groupBy { it.updatedAt }
        .values
        .map { it.reduce(VersionDetails::mergedWith) }
        .run(versionsResponseFactory::addVersions)
    }

    return versionsResponseFactory.getVersionsResponse()
  }

  @Transactional
  fun getAssociations(oasysAssessmentPk: String, planVersion: Long? = null, assessmentVersion: Long? = null): OasysAssociationsResponse {
    val response = OasysAssociationsResponse()

    associationsFor(oasysAssessmentPk).forEach { association ->
      when (association.requiredEntityType) {
        EntityType.AAP_SAN -> response.apply {
          sanAssessmentId = association.entityUuid
          assessmentVersion?.let { sanAssessmentVersion = epochVersionOf(association, it) }
        }

        EntityType.AAP_PLAN -> response.apply {
          sentencePlanId = association.entityUuid
          planVersion?.let { sentencePlanVersion = epochVersionOf(association, it) }
        }
      }
    }

    return response
  }

  private fun epochVersionOf(association: OasysAssociationEntity, version: Long) = oasysVersionService
    .fetchVersion(association.entityUuid, version)
    ?.getEpochVersion()
    ?: throw CoordinatorException("OASys ${association.entityType} version not found for the provided entityUuid")

  @Transactional
  fun softDelete(
    request: OasysGenericRequest,
    oasysAssessmentPk: String,
  ): OasysVersionedEntityResponse {
    val response = OasysVersionedEntityResponse()
    val commands = mutableListOf<Command<*>>()
    val events = mutableListOf<CoordinatorEvent>()

    associationsFor(oasysAssessmentPk).forEach { association ->
      val entityType = association.requiredEntityType
      val versionFrom = association.baseVersion
      val versionTo = association.versionTo()

      if (versionTo == null) {
        commands += SoftDeleteAssessmentCommand(
          assessmentUuid = association.entityUuid,
          user = request.userDetails.toAAPUser(),
          pointInTime = versionFrom.toUtcDateTime(),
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

  @Transactional
  fun undelete(
    request: OasysGenericRequest,
    oasysAssessmentPk: String,
  ): OasysVersionedEntityResponse {
    val associations = oasysAssociationsService.findDeletedAssociations(oasysAssessmentPk)
      .ifEmpty { throw NoDeletedAssociationsException(oasysAssessmentPk) }

    val response = OasysVersionedEntityResponse()
    val commands = mutableListOf<Command<*>>()
    val events = mutableListOf<CoordinatorEvent>()

    associations.forEach { association ->
      val entityType = association.requiredEntityType
      val versionFrom = association.baseVersion
      val versionTo = association.versionTo()

      if (versionTo == null) {
        oasysVersionService.findDeletedVersions(association.entityUuid, versionFrom, versionTo)
          .ifEmpty { throw ConflictException("No deleted versions found to undelete for entity ${association.entityUuid}") }

        commands += UndeleteAssessmentCommand(
          assessmentUuid = association.entityUuid,
          user = request.userDetails.toAAPUser(),
          pointInTime = versionFrom.toUtcDateTime(),
        )
      }

      oasysVersionService.undeleteVersions(association.entityUuid, versionFrom, versionTo)
        .also { response.populate(it, entityType) }

      association.apply { deleted = false }.run(oasysAssociationsService::save)

      if (entityType == EntityType.AAP_PLAN) {
        events += oasysEventFactory.undeleteEvent(association, versionTo)
      }
    }

    commands.ifEmpty { null }?.run(aapApi::dispatch)
    events.forEach(oasysEventPublisher::publish)

    return response
  }

  @Transactional
  fun merge(request: OasysMergeRequest): OasysMessageResponse {
    val notFoundPKs = mutableListOf<String>()
    val conflictPKs = mutableListOf<String>()

    val resultsToMerge = request.merge.associate { merge ->
      oasysAssociationsService.findAssociationsByPk(merge.newOasysAssessmentPK).run {
        if (isNotEmpty()) conflictPKs.add(merge.newOasysAssessmentPK)
      }
      merge.newOasysAssessmentPK to oasysAssociationsService.findAssociationsByPk(merge.oldOasysAssessmentPK, includeDeleted = true)
        .also {
          if (it.isEmpty()) notFoundPKs.add(merge.oldOasysAssessmentPK)
        }
    }

    if (notFoundPKs.isNotEmpty()) {
      throw NoAssociationsException(*notFoundPKs.toTypedArray())
    }

    if (conflictPKs.isNotEmpty()) {
      throw ConflictException("Existing association(s) for ${conflictPKs.joinToString()}")
    }

    val commands = mutableMapOf<UUID, Command<*>>()

    resultsToMerge.map { (newOasysAssessmentPk, existingAssociations) ->
      existingAssociations.map { association ->
        association.apply { oasysAssessmentPk = newOasysAssessmentPk }
          .run(oasysAssociationsService::save)

        commands[association.entityUuid] = UpdateAssessmentPropertiesCommand(
          assessmentUuid = association.entityUuid,
          user = request.userDetails.toAAPUser(),
          added = mapOf("MERGED" to PropertyValue(type = "Single", value = "Y")),
          timeline = Timeline(type = "MERGED"),
        )
      }
    }

    aapApi.dispatch(commands.values.toList())

    log.info(StringUtils.normalizeSpace("Associations transferred by user ID ${request.userDetails.id}: ${request.merge.joinToString { "From ${it.oldOasysAssessmentPK} to ${it.newOasysAssessmentPK}" }}"))

    return OasysMessageResponse("Successfully processed all ${request.merge.size} merge elements")
  }

  private fun associationsFor(oasysAssessmentPk: String) = oasysAssociationsService
    .findAssociationsByPk(oasysAssessmentPk)
    .ifEmpty { throw NoAssociationsException(oasysAssessmentPk) }

  private fun OasysAssociationEntity.versionTo() = oasysAssociationsService
    .findAllIncludingDeleted(entityUuid)
    .filter { it.createdAt > createdAt }
    .minByOrNull { it.createdAt }
    ?.baseVersion

  private companion object {
    private val log = LoggerFactory.getLogger(this::class.java)
  }
}

private val OasysAssociationEntity.requiredEntityType: EntityType
  get() = entityType ?: throw MissingEntityTypeException(this)

private fun List<OasysAssociationEntity>.plan() = firstOrNull { it.entityType == EntityType.AAP_PLAN }

private fun List<OasysAssociationEntity>.versionEach(version: (OasysAssociationEntity) -> OasysVersionEntity) = OasysVersionedEntityResponse().also { response ->
  forEach { association -> response.populate(version(association), association.requiredEntityType) }
}

private fun Long.toUtcDateTime() = LocalDateTime.ofInstant(Instant.ofEpochMilli(this), ZoneOffset.UTC)
