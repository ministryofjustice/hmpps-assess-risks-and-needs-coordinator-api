package uk.gov.justice.digital.hmpps.arnscoordinatorapi.integration

import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.AAPApi
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.AAPUser
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.AssessmentIdentifier
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.AddCollectionItemCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.CreateAssessmentCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.CreateCollectionCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.SoftDeleteAssessmentCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.Timeline
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.UpdateAssessmentAnswersCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.UpdateAssessmentPropertiesCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.query.AssessmentVersionQuery
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.query.DailyVersionsQuery
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.DailyVersionDetails
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.SingleValue
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.Value
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.AAPAssessmentType
import java.time.LocalDateTime
import java.util.UUID

class AAPTestClient(
  private val aapApi: AAPApi,
) {
  private val user = AAPUser(id = "INTEGRATION_TEST", name = "Integration Test")

  fun createPlan(planType: String = "INITIAL", flags: List<String> = emptyList()): UUID = createAssessment(
    assessmentType = AAPAssessmentType.SENTENCE_PLAN,
    properties = mapOf("PLAN_TYPE" to single(planType)),
    flags = flags,
    formVersion = "v1.0",
  )

  fun createSan(flags: List<String> = emptyList()): UUID = createAssessment(
    assessmentType = AAPAssessmentType.STRENGTHS_AND_NEEDS,
    flags = flags,
    formVersion = "v1.0",
  )

  fun createAssessment(
    assessmentType: AAPAssessmentType,
    properties: Map<String, Value> = emptyMap(),
    flags: List<String> = emptyList(),
    formVersion: String,
  ): UUID = aapApi.dispatch(
    CreateAssessmentCommand(
      assessmentType = assessmentType.name,
      formVersion = formVersion,
      properties = properties,
      flags = flags,
      user = user,
    ),
  ).assessmentUuid

  fun updateAnswers(assessmentUuid: UUID, answers: Map<String, Value>) = aapApi.dispatch(
    UpdateAssessmentAnswersCommand(assessmentUuid = assessmentUuid, user = user, added = answers),
  )

  fun updateProperties(assessmentUuid: UUID, properties: Map<String, Value>) = aapApi.dispatch(
    UpdateAssessmentPropertiesCommand(
      assessmentUuid = assessmentUuid,
      user = user,
      added = properties,
      timeline = Timeline(type = "INTEGRATION_TEST"),
    ),
  )

  fun addPlanAgreement(planUuid: UUID, status: String) {
    val collectionUuid = aapApi.dispatch(
      CreateCollectionCommand(name = "PLAN_AGREEMENTS", assessmentUuid = planUuid, user = user),
    ).collectionUuid

    aapApi.dispatch(
      AddCollectionItemCommand(
        collectionUuid = collectionUuid,
        assessmentUuid = planUuid,
        user = user,
        properties = mapOf("status" to single(status)),
      ),
    )
  }

  fun softDelete(assessmentUuid: UUID) = aapApi.dispatch(
    SoftDeleteAssessmentCommand(assessmentUuid = assessmentUuid, user = user, pointInTime = LocalDateTime.of(1970, 1, 1, 0, 0)),
  )

  fun assessment(assessmentUuid: UUID) = aapApi.query(
    AssessmentVersionQuery(user = user, assessmentIdentifier = AssessmentIdentifier(assessmentUuid)),
  )

  fun dailyVersions(assessmentUuid: UUID): List<DailyVersionDetails> = aapApi.query(
    DailyVersionsQuery(user = user, assessmentIdentifier = AssessmentIdentifier(assessmentUuid)),
  ).versions

  companion object {
    fun single(value: String) = SingleValue(value)
  }
}
