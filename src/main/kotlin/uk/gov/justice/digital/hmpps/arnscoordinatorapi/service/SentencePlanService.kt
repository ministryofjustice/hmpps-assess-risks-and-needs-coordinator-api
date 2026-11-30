package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service

import org.springframework.stereotype.Service
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysCreateRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysGetResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.CoordinatorException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.AAPUser
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.AssessmentIdentifier
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.CreateAssessmentCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.PropertyValue
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.UpdateAssessmentPropertiesCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.hook.StartNewPeriodOfSupervision
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.query.TimelineQuery
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.AssessmentVersionQueryResult
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.SingleValue
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.TimelineQueryResult
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.AAPAssessmentType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.VersionDetails
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.plan.PlanState
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.plan.PlanType
import java.time.ZoneOffset
import java.util.UUID

@Service
class SentencePlanService {
  fun create(request: OasysCreateRequest) = CreateAssessmentCommand(
    assessmentType = AAPAssessmentType.SENTENCE_PLAN.name,
    formVersion = "v1.0",
    properties = mapOf(
      "PLAN_TYPE" to PropertyValue(type = "Single", value = request.planType.name),
    ),
    identifiers = request.identifiers(),
    flags = request.assessmentType.toFlags(),
    user = request.userDetails.toAAPUser(),
  )

  fun reset(request: OasysCreateRequest, entityUuid: UUID) = UpdateAssessmentPropertiesCommand(
    assessmentUuid = entityUuid,
    user = request.userDetails.toAAPUser(),
    hooks = listOf(StartNewPeriodOfSupervision),
  )

  fun agreements(planUuid: UUID, user: AAPUser) = TimelineQuery(
    user = user,
    assessmentIdentifier = AssessmentIdentifier(planUuid),
    pageSize = 99999,
    includeCustomTypes = setOf("PLAN_AGREEMENT_STATUS_CHANGED"),
  )
}

fun TimelineQueryResult.toAgreedVersions() = timeline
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
