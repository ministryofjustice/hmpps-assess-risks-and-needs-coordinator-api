package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysGenericRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.DeleteFlagUpdatePayload
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.CoordinatorException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoAssociationsException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.SoftDeleteAssessmentCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import java.time.LocalDateTime
import java.time.ZoneOffset

class SoftDeleteTest : OperationTestBase() {
  private val operation = SoftDelete(oasysAssociationsService, oasysVersionService, oasysEventPublisher, oasysEventFactory, aapApi)

  private val request = OasysGenericRequest(userDetails)

  @Test
  fun `throws not found when there are no associations`() {
    givenAssociations()

    assertThrows<NoAssociationsException> { operation.execute(request, oasysAssessmentPk) }
    assertThat(dispatchedBatches).isEmpty()
  }

  @Test
  fun `soft-deletes the AAP assessment and local versions of the latest association`() {
    val baseVersion = LocalDateTime.parse("2026-01-01T09:00:00").toInstant(ZoneOffset.UTC).toEpochMilli()
    val plan = association(EntityType.AAP_PLAN, baseVersion = baseVersion)
    val san = association(EntityType.AAP_SAN, baseVersion = baseVersion)
    givenAssociations(plan, san)
    whenever(oasysAssociationsService.findAllIncludingDeleted(any())).thenReturn(emptyList())

    val response = operation.execute(request, oasysAssessmentPk)

    assertThat(dispatchedCommands()).containsExactly(
      SoftDeleteAssessmentCommand(assessmentUuid = planUuid, user = aapUser, pointInTime = LocalDateTime.parse("2026-01-01T09:00:00")),
      SoftDeleteAssessmentCommand(assessmentUuid = sanUuid, user = aapUser, pointInTime = LocalDateTime.parse("2026-01-01T09:00:00")),
    )
    verify(oasysVersionService).softDeleteVersions(planUuid, baseVersion, null)
    verify(oasysVersionService).softDeleteVersions(sanUuid, baseVersion, null)
    assertThat(plan.deleted).isTrue()
    assertThat(san.deleted).isTrue()
    assertThat(response.sentencePlanId).isEqualTo(planUuid)
    assertThat(response.sanAssessmentId).isEqualTo(sanUuid)

    assertThat(publishedEvents.single().message).isEqualTo(DeleteFlagUpdatePayload(deleted = true, versionFrom = baseVersion, versionTo = null))
  }

  @Test
  fun `only soft-deletes local versions up to the next association for an older association`() {
    val plan = association(EntityType.AAP_PLAN, baseVersion = 100, createdAt = now.minusDays(2))
    givenAssociations(plan)
    whenever(oasysAssociationsService.findAllIncludingDeleted(planUuid)).thenReturn(
      listOf(plan, association(EntityType.AAP_PLAN, oasysAssessmentPk = "2002", baseVersion = 200, createdAt = now.minusDays(1))),
    )

    operation.execute(request, oasysAssessmentPk)

    verify(oasysVersionService).softDeleteVersions(planUuid, 100, 200)
    assertThat(dispatchedBatches).isEmpty()
    assertThat(plan.deleted).isTrue()
    assertThat(publishedEvents.single().message).isEqualTo(DeleteFlagUpdatePayload(deleted = true, versionFrom = 100, versionTo = 200))
  }

  @Test
  fun `does not publish an event when AAP fails`() {
    givenAssociations(association(EntityType.AAP_PLAN))
    whenever(oasysAssociationsService.findAllIncludingDeleted(any())).thenReturn(emptyList())
    givenAapIsDown()

    assertThrows<CoordinatorException> { operation.execute(request, oasysAssessmentPk) }

    assertThat(publishedEvents).isEmpty()
  }
}
