package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.mockito.kotlin.whenever
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoAssociationsForEntityException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoAssociationsForEntityUuidException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.AssessmentVersionQueryResult
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.SingleValue
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import java.util.UUID

class GetByEntityIdTest : OperationTestBase() {
  private val operation = GetByEntityId(oasysAssociationsService, Get(oasysAssociationsService, aapApi, clock))

  @BeforeEach
  fun registerQueryResults() {
    queryResults.add { query ->
      AssessmentVersionQueryResult(
        assessmentUuid = query.assessmentIdentifier.uuid,
        aggregateUuid = UUID.randomUUID(),
        assessmentType = "ANY",
        formVersion = "v1.0",
        createdAt = now,
        updatedAt = now,
        answers = emptyMap(),
        properties = mapOf("PLAN_TYPE" to SingleValue("INITIAL")),
        collections = emptyList(),
        collaborators = emptySet(),
        identifiers = emptyMap(),
      )
    }
  }

  @Test
  fun `throws not found when the entity has no associations`() {
    whenever(oasysAssociationsService.findOasysPkByEntityId(planUuid)).thenReturn(null)

    assertThrows<NoAssociationsForEntityUuidException> { operation.execute(planUuid, EntityType.AAP_PLAN) }
  }

  @Test
  fun `throws not found when the PK has no association of the requested type`() {
    whenever(oasysAssociationsService.findOasysPkByEntityId(planUuid)).thenReturn(oasysAssessmentPk)
    givenAssociations(association(EntityType.AAP_PLAN))

    assertThrows<NoAssociationsForEntityException> { operation.execute(planUuid, EntityType.AAP_SAN) }
  }

  @ParameterizedTest
  @EnumSource(EntityType::class)
  fun `only fetches the requested entity type`(entityType: EntityType) {
    whenever(oasysAssociationsService.findOasysPkByEntityId(planUuid)).thenReturn(oasysAssessmentPk)
    givenAssociations(association(EntityType.AAP_PLAN), association(EntityType.AAP_SAN))

    val response = operation.execute(planUuid, entityType)

    val expectedUuid = if (entityType == EntityType.AAP_PLAN) planUuid else sanUuid
    assertThat(dispatchedQueries().map { it.assessmentIdentifier.uuid }).containsExactly(expectedUuid)
    assertThat(response.sentencePlanId).isEqualTo(if (entityType == EntityType.AAP_PLAN) planUuid else UUID(0, 0))
    assertThat(response.sanAssessmentId).isEqualTo(if (entityType == EntityType.AAP_SAN) sanUuid else UUID(0, 0))
  }
}
