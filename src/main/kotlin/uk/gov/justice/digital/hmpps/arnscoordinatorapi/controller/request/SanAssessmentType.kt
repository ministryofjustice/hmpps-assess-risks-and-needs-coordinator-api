package uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request

import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.AssessmentVersionQueryResult
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.SingleValue

enum class SanAssessmentType {
  COMMUNITY,
  CUSTODY,
  ;

  companion object {
    fun from(assessment: AssessmentVersionQueryResult) = (assessment.properties["SAN_ASSESSMENT_TYPE"] as? SingleValue)
      ?.value
      ?.let { value -> SanAssessmentType.entries.find { it.name == value } }
      ?: COMMUNITY // all SAN v1 assessments were COMMUNITY, so default to that when it isn't set
  }
}
