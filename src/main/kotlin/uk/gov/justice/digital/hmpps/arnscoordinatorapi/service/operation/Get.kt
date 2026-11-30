package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.config.Clock
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysGetResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.CoordinatorException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.AAPApi
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.AAPUser
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.AssessmentIdentifier
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.promise.then
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.query.AssessmentVersionQuery
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.AssessmentVersionQueryResult
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.SingleValue
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.plan.PlanState
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.plan.PlanType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysAssociationEntity
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysAssociationsService
import java.time.ZoneOffset

@Service
class Get(
  private val oasysAssociationsService: OasysAssociationsService,
  private val aapApi: AAPApi,
  private val clock: Clock,
) {
  @Transactional
  fun execute(oasysAssessmentPk: String): OasysGetResponse = fetchLatest(oasysAssociationsService.associationsFor(oasysAssessmentPk))

  /** The latest plan and SAN from AAP for the associations, at most one of each */
  fun fetchLatest(associations: List<OasysAssociationEntity>): OasysGetResponse {
    val response = OasysGetResponse()

    EntityType.entries
      .mapNotNull { entityType -> associations.firstOrNull { it.entityType == entityType } }
      .map { association ->
        AssessmentVersionQuery(
          user = AAPUser.COORDINATOR,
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

  companion object {
    private val objectMapper = jacksonObjectMapper()

    fun OasysGetResponse.withPlan(data: AssessmentVersionQueryResult) {
      this.sentencePlanId = data.assessmentUuid
      this.sentencePlanVersion = data.updatedAt.toInstant(ZoneOffset.UTC).toEpochMilli()
      this.planType = (data.properties["PLAN_TYPE"] as? SingleValue)?.let { PlanType.valueOf(it.value) }
        ?: throw CoordinatorException("No value for PLAN_TYPE for entity ${data.assessmentUuid}")
      this.planComplete = data.collections
        .find { it.name == "PLAN_AGREEMENTS" }
        ?.items
        ?.maxByOrNull { it.updatedAt }
        ?.let { (it.properties["status"] as? SingleValue) }
        ?.value
        ?.takeIf { it != "DRAFT" }
        ?.let { PlanState.COMPLETE }
        ?: PlanState.INCOMPLETE
      this.lastUpdatedTimestampSP = data.updatedAt
    }

    fun OasysGetResponse.withSan(data: AssessmentVersionQueryResult) {
      this.sanAssessmentId = data.assessmentUuid
      this.sanAssessmentVersion = data.updatedAt.toInstant(ZoneOffset.UTC).toEpochMilli()
      this.sanAssessmentData = objectMapper.readValue<Map<String, *>>(
        OasysGetResponse.unescapeHtmlEntities(
          objectMapper.writeValueAsString(
            data.properties.filterKeys { it.endsWith("_section_complete") } + data.answers,
          ),
        ),
      )
      this.sanOasysEquivalent = (data.properties["oasys_equivalent"] as? SingleValue)
        ?.value
        ?.let { objectMapper.readValue<Map<String, *>>(OasysGetResponse.unescapeHtmlEntities(it)) }
        ?: emptyMap<String, Any>()
      this.lastUpdatedTimestampSAN = data.updatedAt
    }
  }
}
