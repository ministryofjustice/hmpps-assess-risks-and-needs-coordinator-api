package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import org.mockito.kotlin.verify
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.CounterSignOutcome
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysCounterSignRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.CoordinatorException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoAssociationsException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysEvent
import java.util.stream.Stream

class CounterSignTest : OperationTestBase() {
  private val operation = CounterSign(oasysAssociationsService, oasysVersionService, oasysEventPublisher, oasysEventFactory)

  @ParameterizedTest
  @MethodSource("counterSignOutcomes")
  fun `marks the requested version of each entity with the outcome and publishes a plan event`(outcome: CounterSignOutcome, expectedEvent: OasysEvent) {
    givenAssociations(association(EntityType.AAP_PLAN), association(EntityType.AAP_SAN))

    val response = operation.execute(
      oasysAssessmentPk,
      OasysCounterSignRequest(sanVersionNumber = 11, sentencePlanVersionNumber = 22, outcome = outcome, userDetails = userDetails),
    )

    verify(oasysVersionService).updateVersion(expectedEvent, planUuid, 22)
    verify(oasysVersionService).updateVersion(expectedEvent, sanUuid, 11)
    assertThat(response.sentencePlanVersion).isEqualTo(22)
    assertThat(response.sanAssessmentVersion).isEqualTo(11)
    assertThat(versionPayloads().single().oasysEvent).isEqualTo(expectedEvent)
  }

  @Test
  fun `throws when the request has no version for an associated entity`() {
    givenAssociations(association(EntityType.AAP_PLAN))

    val exception = assertThrows<CoordinatorException> {
      operation.execute(
        oasysAssessmentPk,
        OasysCounterSignRequest(sanVersionNumber = 11, sentencePlanVersionNumber = null, outcome = CounterSignOutcome.COUNTERSIGNED, userDetails = userDetails),
      )
    }

    assertThat(exception.message).isEqualTo("Unable to countersign, no version number provided for AAP_PLAN entity $planUuid")
  }

  @Test
  fun `throws not found when there are no associations`() {
    givenAssociations()

    assertThrows<NoAssociationsException> {
      operation.execute(
        oasysAssessmentPk,
        OasysCounterSignRequest(sanVersionNumber = 1, sentencePlanVersionNumber = 1, outcome = CounterSignOutcome.COUNTERSIGNED, userDetails = userDetails),
      )
    }
  }

  companion object {
    @JvmStatic
    fun counterSignOutcomes(): Stream<Arguments> = Stream.of(
      Arguments.of(CounterSignOutcome.COUNTERSIGNED, OasysEvent.COUNTERSIGNED),
      Arguments.of(CounterSignOutcome.AWAITING_DOUBLE_COUNTERSIGN, OasysEvent.AWAITING_DOUBLE_COUNTERSIGN),
      Arguments.of(CounterSignOutcome.DOUBLE_COUNTERSIGNED, OasysEvent.DOUBLE_COUNTERSIGNED),
      Arguments.of(CounterSignOutcome.REJECTED, OasysEvent.REJECTED),
    )
  }
}
