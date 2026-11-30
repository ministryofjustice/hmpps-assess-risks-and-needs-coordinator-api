package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.VersionsResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.VersionsResponseFactory
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoAssociationsForEntityUuidException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.AAPApi
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.AAPUser
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.AssessmentIdentifier
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.promise.QueryPromise
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.promise.then
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.query.DailyVersionsQuery
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.query.TimelineQuery
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.TimelineQueryResult
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.VersionDetails
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysAssociationsService
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysVersionService
import java.time.ZoneOffset
import java.util.UUID

@Service
class GetVersions(
  private val oasysAssociationsService: OasysAssociationsService,
  private val oasysVersionService: OasysVersionService,
  private val aapApi: AAPApi,
) {
  @Transactional
  fun execute(entityUuid: UUID): VersionsResponse {
    val oasysAssessmentPk = oasysAssociationsService.findOasysPkByEntityId(entityUuid)
      ?: throw NoAssociationsForEntityUuidException(entityUuid)

    val oasysVersions = mutableMapOf<EntityType, List<VersionDetails>>()
    val agreedVersions = mutableMapOf<EntityType, List<VersionDetails>>()
    val dailyVersions = mutableMapOf<EntityType, List<VersionDetails>>()
    val queries = mutableListOf<QueryPromise<*>>()

    oasysAssociationsService.findAssociationsByPk(oasysAssessmentPk).forEach { association ->
      val entityType = association.requiredEntityType
      val assessmentIdentifier = AssessmentIdentifier(association.entityUuid)

      oasysVersions[entityType] = oasysVersionService.fetchAllForEntityUuid(association.entityUuid)
        .map { VersionDetails.from(it, entityType) }

      queries += DailyVersionsQuery(user = AAPUser.COORDINATOR, assessmentIdentifier = assessmentIdentifier)
        .then { result -> dailyVersions[entityType] = result.versions.map { VersionDetails.from(it, entityType) } }

      if (entityType == EntityType.AAP_PLAN) {
        queries += TimelineQuery(
          user = AAPUser.COORDINATOR,
          assessmentIdentifier = assessmentIdentifier,
          pageSize = 99999,
          includeCustomTypes = setOf("PLAN_AGREEMENT_STATUS_CHANGED"),
        ).then { result -> agreedVersions[entityType] = result.toAgreedVersions() }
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

  /** The plan's agreements, as versions */
  private fun TimelineQueryResult.toAgreedVersions() = timeline
    .filter { it.customData?.get("status") == "AGREED" }
    .map {
      VersionDetails(
        uuid = it.uuid,
        version = it.timestamp.toInstant(ZoneOffset.UTC).toEpochMilli(),
        createdAt = it.timestamp,
        updatedAt = it.timestamp,
        status = "UNSIGNED",
        planAgreementStatus = "AGREED",
        entityType = EntityType.AAP_PLAN,
      )
    }
}
