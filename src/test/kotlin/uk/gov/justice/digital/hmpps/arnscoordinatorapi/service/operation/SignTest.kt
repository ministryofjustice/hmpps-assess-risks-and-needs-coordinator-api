package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysSignRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.SignType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoAssociationsException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysEvent
import java.util.stream.Stream

class SignTest : OperationTestBase() {
  private val operation = Sign(oasysAssociationsService, oasysVersionService, oasysEventPublisher, oasysEventFactory)

  @ParameterizedTest
  @MethodSource("signOutcomes")
  fun `creates a signed version of each entity and publishes a plan event`(signType: SignType, expectedEvent: OasysEvent) {
    givenAssociations(association(EntityType.AAP_PLAN), association(EntityType.AAP_SAN))

    val response = operation.execute(OasysSignRequest(signType = signType, userDetails = userDetails), oasysAssessmentPk)

    assertThat(createdVersions.map { it.createdBy to it.entityUuid })
      .containsExactly(expectedEvent to planUuid, expectedEvent to sanUuid)
    assertThat(response.sentencePlanId).isEqualTo(planUuid)
    assertThat(response.sanAssessmentId).isEqualTo(sanUuid)
    assertThat(versionPayloads().single().oasysEvent).isEqualTo(expectedEvent)
  }

  @Test
  fun `throws not found when there are no associations`() {
    givenAssociations()

    assertThrows<NoAssociationsException> {
      operation.execute(OasysSignRequest(signType = SignType.SELF, userDetails = userDetails), oasysAssessmentPk)
    }
    assertThat(publishedEvents).isEmpty()
  }

  companion object {
    @JvmStatic
    fun signOutcomes(): Stream<Arguments> = Stream.of(
      Arguments.of(SignType.SELF, OasysEvent.SELF_SIGNED),
      Arguments.of(SignType.COUNTERSIGN, OasysEvent.AWAITING_COUNTERSIGN),
    )
  }
}
