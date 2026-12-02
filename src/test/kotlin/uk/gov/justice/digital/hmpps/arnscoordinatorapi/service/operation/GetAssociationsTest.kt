package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.CoordinatorException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoAssociationsException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysEvent
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysVersionEntity
import java.time.LocalDateTime
import java.time.ZoneOffset

class GetAssociationsTest : OperationTestBase() {
  private val operation = GetAssociations(oasysAssociationsService, oasysVersionService)

  @Test
  fun `throws not found when there are no associations`() {
    givenAssociations()

    assertThrows<NoAssociationsException> { operation.execute(oasysAssessmentPk) }
  }

  @Test
  fun `returns the entity ids without versions when no versions are requested`() {
    givenAssociations(association(EntityType.AAP_PLAN), association(EntityType.AAP_SAN))

    val response = operation.execute(oasysAssessmentPk)

    assertThat(response.sentencePlanId).isEqualTo(planUuid)
    assertThat(response.sanAssessmentId).isEqualTo(sanUuid)
    assertThat(response.sentencePlanVersion).isNull()
    assertThat(response.sanAssessmentVersion).isNull()
    verify(oasysVersionService, never()).fetchVersion(any(), any())
  }

  @Test
  fun `returns the epoch timestamps of the requested versions`() {
    givenAssociations(association(EntityType.AAP_PLAN), association(EntityType.AAP_SAN))
    val planCreatedAt = LocalDateTime.parse("2026-01-01T10:00:00")
    val sanCreatedAt = LocalDateTime.parse("2026-01-02T10:00:00")
    whenever(oasysVersionService.fetchVersion(planUuid, 5)).thenReturn(
      OasysVersionEntity(createdBy = OasysEvent.CREATED, version = 5, entityUuid = planUuid, createdAt = planCreatedAt),
    )
    whenever(oasysVersionService.fetchVersion(sanUuid, 7)).thenReturn(
      OasysVersionEntity(createdBy = OasysEvent.CREATED, version = 7, entityUuid = sanUuid, createdAt = sanCreatedAt),
    )

    val response = operation.execute(oasysAssessmentPk, planVersion = 5, assessmentVersion = 7)

    assertThat(response.sentencePlanVersion).isEqualTo(planCreatedAt.toInstant(ZoneOffset.UTC).toEpochMilli())
    assertThat(response.sanAssessmentVersion).isEqualTo(sanCreatedAt.toInstant(ZoneOffset.UTC).toEpochMilli())
  }

  @Test
  fun `throws when the requested plan version does not exist`() {
    givenAssociations(association(EntityType.AAP_PLAN))
    whenever(oasysVersionService.fetchVersion(planUuid, 5)).thenReturn(null)

    val exception = assertThrows<CoordinatorException> { operation.execute(oasysAssessmentPk, planVersion = 5) }
    assertThat(exception.message).isEqualTo("OASys AAP_PLAN version not found for the provided entityUuid")
  }

  @Test
  fun `throws when the requested SAN version does not exist`() {
    givenAssociations(association(EntityType.AAP_SAN))
    whenever(oasysVersionService.fetchVersion(sanUuid, 7)).thenReturn(null)

    val exception = assertThrows<CoordinatorException> { operation.execute(oasysAssessmentPk, assessmentVersion = 7) }
    assertThat(exception.message).isEqualTo("OASys AAP_SAN version not found for the provided entityUuid")
  }
}
