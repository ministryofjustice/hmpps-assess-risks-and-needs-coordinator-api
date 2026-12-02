package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysMergeRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysTransferAssociation
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.ConflictException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoAssociationsException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.PropertyValue
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.Timeline
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.UpdateAssessmentPropertiesCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType

class MergeTest : OperationTestBase() {
  private val operation = Merge(oasysAssociationsService, aapApi)

  private fun request(vararg pairs: Pair<String, String>) = OasysMergeRequest(
    merge = pairs.map { (old, new) -> OasysTransferAssociation(oldOasysAssessmentPK = old, newOasysAssessmentPK = new) },
    userDetails = userDetails,
  )

  @Test
  fun `moves the associations to the new PK and marks the entities as merged`() {
    val plan = association(EntityType.AAP_PLAN, oasysAssessmentPk = "1")
    val san = association(EntityType.AAP_SAN, oasysAssessmentPk = "1")
    whenever(oasysAssociationsService.findAssociationsByPk("2")).thenReturn(emptyList())
    whenever(oasysAssociationsService.findAssociationsByPk("1", includeDeleted = true)).thenReturn(listOf(plan, san))

    val response = operation.execute(request("1" to "2"))

    assertThat(response.message).isEqualTo("Successfully processed all 1 merge elements")
    assertThat(plan.oasysAssessmentPk).isEqualTo("2")
    assertThat(san.oasysAssessmentPk).isEqualTo("2")
    verify(oasysAssociationsService, times(2)).save(any())
    assertThat(dispatchedCommands()).containsExactly(
      UpdateAssessmentPropertiesCommand(
        assessmentUuid = planUuid,
        user = aapUser,
        added = mapOf("MERGED" to PropertyValue(type = "Single", value = "Y")),
        timeline = Timeline(type = "MERGED"),
      ),
      UpdateAssessmentPropertiesCommand(
        assessmentUuid = sanUuid,
        user = aapUser,
        added = mapOf("MERGED" to PropertyValue(type = "Single", value = "Y")),
        timeline = Timeline(type = "MERGED"),
      ),
    )
  }

  @Test
  fun `throws not found listing every old PK without associations`() {
    whenever(oasysAssociationsService.findAssociationsByPk(any(), eq(false))).thenReturn(emptyList())
    whenever(oasysAssociationsService.findAssociationsByPk(any(), eq(true))).thenReturn(emptyList())

    val exception = assertThrows<NoAssociationsException> { operation.execute(request("1" to "2", "3" to "4")) }

    assertThat(exception.message).isEqualTo("The following association(s) could not be located: 1, 3 and the operation has not been actioned.")
    assertThat(dispatchedBatches).isEmpty()
  }

  @Test
  fun `throws a conflict listing every new PK that already has associations`() {
    whenever(oasysAssociationsService.findAssociationsByPk(any(), eq(false))).thenReturn(listOf(association(EntityType.AAP_PLAN)))
    whenever(oasysAssociationsService.findAssociationsByPk(any(), eq(true))).thenReturn(listOf(association(EntityType.AAP_PLAN)))

    val exception = assertThrows<ConflictException> { operation.execute(request("1" to "2", "3" to "4")) }

    assertThat(exception.message).isEqualTo("Existing association(s) for 2, 4")
    verify(oasysAssociationsService, never()).save(any())
    assertThat(dispatchedBatches).isEmpty()
  }
}
