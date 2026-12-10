package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysGenericRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoAssociationsException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysEvent

class LockTest : OperationTestBase() {
  private val operation = Lock(oasysAssociationsService, oasysVersionService, oasysEventPublisher, oasysEventFactory)

  @Test
  fun `throws not found when there are no associations`() {
    givenAssociations()

    assertThrows<NoAssociationsException> { operation.execute(OasysGenericRequest(userDetails), oasysAssessmentPk) }
    assertThat(publishedEvents).isEmpty()
  }

  @Test
  fun `creates a LOCKED version of each entity and publishes a plan event`() {
    givenAssociations(association(EntityType.AAP_PLAN), association(EntityType.AAP_SAN))

    val response = operation.execute(OasysGenericRequest(userDetails), oasysAssessmentPk)

    assertThat(createdVersions.map { it.createdBy to it.entityUuid })
      .containsExactly(OasysEvent.LOCKED to planUuid, OasysEvent.LOCKED to sanUuid)
    assertThat(response.sentencePlanVersion).isEqualTo(createdVersions[0].version)
    assertThat(response.sanAssessmentVersion).isEqualTo(createdVersions[1].version)
    assertThat(versionPayloads().single().oasysEvent).isEqualTo(OasysEvent.LOCKED)
  }

  @Test
  fun `does not publish an event when there is no plan`() {
    givenAssociations(association(EntityType.AAP_SAN))

    operation.execute(OasysGenericRequest(userDetails), oasysAssessmentPk)

    assertThat(publishedEvents).isEmpty()
  }
}
