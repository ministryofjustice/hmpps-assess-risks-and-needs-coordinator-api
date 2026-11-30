package uk.gov.justice.digital.hmpps.arnscoordinatorapi.integration

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysGetResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysAssociationEntity
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.repository.OasysAssociationRepository
import java.util.UUID

class EntityGetTest : IntegrationTestBase() {

  @Autowired
  lateinit var oasysAssociationRepository: OasysAssociationRepository

  private fun get(entityUuid: UUID, entityType: String) = webTestClient.get().uri("/entity/$entityUuid/$entityType")
    .headers(setAuthorisation(roles = listOf("ROLE_STRENGTHS_AND_NEEDS_OASYS")))
    .exchange()

  @Test
  fun `it only gets the requested entity type for the oasys PK linked to a given entity id`() {
    val planUuid = aap.createPlan()
    val sanUuid = aap.createSan()
    val oasysAssessmentPk = getRandomOasysPk()
    oasysAssociationRepository.saveAll(
      listOf(
        OasysAssociationEntity(oasysAssessmentPk = oasysAssessmentPk, entityType = EntityType.AAP_PLAN, entityUuid = planUuid),
        OasysAssociationEntity(oasysAssessmentPk = oasysAssessmentPk, entityType = EntityType.AAP_SAN, entityUuid = sanUuid),
      ),
    )

    // Looked up via the SAN's UUID, but only the plan is requested (and vice versa)
    val sentencePlanResponse = get(sanUuid, "AAP_PLAN")
      .expectStatus().isOk
      .expectBody(OasysGetResponse::class.java)
      .returnResult()
      .responseBody

    val assessmentResponse = get(planUuid, "AAP_SAN")
      .expectStatus().isOk
      .expectBody(OasysGetResponse::class.java)
      .returnResult()
      .responseBody

    assertThat(sentencePlanResponse?.sentencePlanId).isEqualTo(planUuid)
    assertThat(sentencePlanResponse?.sanAssessmentId).isEqualTo(UUID(0, 0))

    assertThat(assessmentResponse?.sanAssessmentId).isEqualTo(sanUuid)
    assertThat(assessmentResponse?.sentencePlanId).isEqualTo(UUID(0, 0))
  }

  @Test
  fun `get by entity id returns bad request for an unsupported entity type`() {
    get(UUID.randomUUID(), "INVALID").expectStatus().isBadRequest
  }

  @Test
  fun `get by entity id returns not found when the entity has no associations`() {
    get(UUID.randomUUID(), "AAP_PLAN").expectStatus().isNotFound
  }

  @Test
  fun `get by entity id returns not found when the PK has no association of the requested type`() {
    val planUuid = aap.createPlan()
    oasysAssociationRepository.save(
      OasysAssociationEntity(oasysAssessmentPk = getRandomOasysPk(), entityType = EntityType.AAP_PLAN, entityUuid = planUuid),
    )

    get(planUuid, "AAP_SAN").expectStatus().isNotFound
  }
}
