package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysGenericRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.events.DeleteFlagUpdatePayload
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.ConflictException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoDeletedAssociationsException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.UndeleteAssessmentCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysEvent
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysVersionEntity
import java.time.LocalDateTime
import java.time.ZoneOffset

class UndeleteTest : OperationTestBase() {
  private val operation = Undelete(oasysAssociationsService, oasysVersionService, oasysEventPublisher, oasysEventFactory, aapApi)

  private val request = OasysGenericRequest(userDetails)

  @Test
  fun `throws not found when there are no deleted associations`() {
    whenever(oasysAssociationsService.findDeletedAssociations(oasysAssessmentPk)).thenReturn(emptyList())

    assertThrows<NoDeletedAssociationsException> { operation.execute(request, oasysAssessmentPk) }
  }

  @Test
  fun `undeletes the AAP assessment and local versions of the latest association`() {
    val baseVersion = LocalDateTime.parse("2026-01-01T09:00:00").toInstant(ZoneOffset.UTC).toEpochMilli()
    val plan = association(EntityType.AAP_PLAN, baseVersion = baseVersion, deleted = true)
    whenever(oasysAssociationsService.findDeletedAssociations(oasysAssessmentPk)).thenReturn(listOf(plan))
    whenever(oasysAssociationsService.findAllIncludingDeleted(planUuid)).thenReturn(listOf(plan))
    whenever(oasysVersionService.findDeletedVersions(planUuid, baseVersion, null)).thenReturn(
      listOf(OasysVersionEntity(createdBy = OasysEvent.CREATED, version = baseVersion, entityUuid = planUuid, deleted = true)),
    )

    val response = operation.execute(request, oasysAssessmentPk)

    assertThat(dispatchedCommands()).containsExactly(
      UndeleteAssessmentCommand(assessmentUuid = planUuid, user = aapUser, pointInTime = LocalDateTime.parse("2026-01-01T09:00:00")),
    )
    verify(oasysVersionService).undeleteVersions(planUuid, baseVersion, null)
    assertThat(plan.deleted).isFalse()
    assertThat(response.sentencePlanId).isEqualTo(planUuid)
    assertThat(publishedEvents.single().message).isEqualTo(DeleteFlagUpdatePayload(deleted = false, versionFrom = baseVersion, versionTo = null))
  }

  @Test
  fun `throws a conflict without calling AAP when the latest association has no deleted versions`() {
    val plan = association(EntityType.AAP_PLAN, deleted = true)
    whenever(oasysAssociationsService.findDeletedAssociations(oasysAssessmentPk)).thenReturn(listOf(plan))
    whenever(oasysAssociationsService.findAllIncludingDeleted(planUuid)).thenReturn(listOf(plan))
    whenever(oasysVersionService.findDeletedVersions(planUuid, 0, null)).thenReturn(emptyList())

    val exception = assertThrows<ConflictException> { operation.execute(request, oasysAssessmentPk) }

    assertThat(exception.message).isEqualTo("No deleted versions found to undelete for entity $planUuid")
    assertThat(dispatchedBatches).isEmpty()
    verify(oasysVersionService, never()).undeleteVersions(any(), any(), anyOrNull())
    assertThat(plan.deleted).isTrue()
  }

  @Test
  fun `only undeletes local versions up to the next association for an older association`() {
    val plan = association(EntityType.AAP_PLAN, baseVersion = 100, createdAt = now.minusDays(2), deleted = true)
    whenever(oasysAssociationsService.findDeletedAssociations(oasysAssessmentPk)).thenReturn(listOf(plan))
    whenever(oasysAssociationsService.findAllIncludingDeleted(planUuid)).thenReturn(
      listOf(plan, association(EntityType.AAP_PLAN, oasysAssessmentPk = "2002", baseVersion = 200, createdAt = now.minusDays(1))),
    )

    operation.execute(request, oasysAssessmentPk)

    verify(oasysVersionService).undeleteVersions(planUuid, 100, 200)
    verify(oasysVersionService, never()).findDeletedVersions(any(), any(), anyOrNull())
    assertThat(dispatchedBatches).isEmpty()
    assertThat(plan.deleted).isFalse()
  }
}
