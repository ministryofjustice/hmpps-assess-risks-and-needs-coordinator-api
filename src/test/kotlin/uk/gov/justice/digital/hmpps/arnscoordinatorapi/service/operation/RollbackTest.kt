package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.verify
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysRollbackRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.CoordinatorException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoAssociationsException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysEvent

class RollbackTest : OperationTestBase() {
  private val operation = Rollback(oasysAssociationsService, oasysVersionService, oasysEventPublisher, oasysEventFactory)

  @Test
  fun `marks the requested version of each entity as ROLLED_BACK and publishes a plan event`() {
    givenAssociations(association(EntityType.AAP_PLAN), association(EntityType.AAP_SAN))

    val response = operation.execute(
      OasysRollbackRequest(sanVersionNumber = 11, sentencePlanVersionNumber = 22, userDetails = userDetails),
      oasysAssessmentPk,
    )

    verify(oasysVersionService).updateVersion(OasysEvent.ROLLED_BACK, planUuid, 22)
    verify(oasysVersionService).updateVersion(OasysEvent.ROLLED_BACK, sanUuid, 11)
    assertThat(response.sentencePlanVersion).isEqualTo(22)
    assertThat(response.sanAssessmentVersion).isEqualTo(11)
    assertThat(versionPayloads().single().oasysEvent).isEqualTo(OasysEvent.ROLLED_BACK)
  }

  @Test
  fun `throws when the request has no version for an associated entity`() {
    givenAssociations(association(EntityType.AAP_PLAN), association(EntityType.AAP_SAN))

    val exception = assertThrows<CoordinatorException> {
      operation.execute(OasysRollbackRequest(sanVersionNumber = null, sentencePlanVersionNumber = 22, userDetails = userDetails), oasysAssessmentPk)
    }

    assertThat(exception.message).isEqualTo("AAP_SAN version does not exist on the request")
    assertThat(publishedEvents).isEmpty()
  }

  @Test
  fun `throws not found when there are no associations`() {
    givenAssociations()

    assertThrows<NoAssociationsException> {
      operation.execute(OasysRollbackRequest(sanVersionNumber = 1, sentencePlanVersionNumber = 1, userDetails = userDetails), oasysAssessmentPk)
    }
  }
}
