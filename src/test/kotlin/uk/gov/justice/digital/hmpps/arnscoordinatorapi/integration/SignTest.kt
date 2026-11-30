package uk.gov.justice.digital.hmpps.arnscoordinatorapi.integration

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.web.reactive.server.expectBody
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysSignRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.SignType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.dto.OasysUserDetails
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysVersionedEntityResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysAssociationEntity
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysEvent
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.repository.OasysAssociationRepository
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.repository.OasysVersionRepository
import uk.gov.justice.hmpps.kotlin.common.ErrorResponse
import java.util.UUID

class SignTest : IntegrationTestBase() {

  @Autowired
  lateinit var oasysAssociationRepository: OasysAssociationRepository

  @Autowired
  lateinit var oasysVersionRepository: OasysVersionRepository

  @Test
  fun `it successfully signs an existing SP and SAN for an oasys PK`() {
    val oasysAssessmentPk = getRandomOasysPk()
    val planUuid = UUID.randomUUID()
    val sanUuid = UUID.randomUUID()

    val (_, sanAssociation) = oasysAssociationRepository.saveAll(
      listOf(
        OasysAssociationEntity(
          oasysAssessmentPk = oasysAssessmentPk,
          entityType = EntityType.AAP_PLAN,
          entityUuid = planUuid,
        ),
        OasysAssociationEntity(
          oasysAssessmentPk = oasysAssessmentPk,
          entityType = EntityType.AAP_SAN,
          entityUuid = sanUuid,
        ),
      ),
    )

    val response = webTestClient.post().uri("/oasys/$oasysAssessmentPk/sign")
      .header(HttpHeaders.CONTENT_TYPE, "application/json")
      .headers(setAuthorisation(roles = listOf("ROLE_STRENGTHS_AND_NEEDS_OASYS")))
      .bodyValue(
        OasysSignRequest(
          signType = SignType.COUNTERSIGN,
          userDetails = OasysUserDetails(id = "1", name = "Test Name"),
        ),
      )
      .exchange()
      .expectStatus().isOk
      .expectBody(OasysVersionedEntityResponse::class.java)
      .returnResult()
      .responseBody

    val planVersions = oasysVersionRepository.findAllByEntityUuid(planUuid)
    val sanVersions = oasysVersionRepository.findAllByEntityUuid(sanUuid)

    assertThat(response?.sanAssessmentId).isEqualTo(sanAssociation.entityUuid)
    assertThat(sanVersions).hasSize(1)
    assertThat(sanVersions.first().createdBy).isEqualTo(OasysEvent.AWAITING_COUNTERSIGN)
    assertThat(response?.sanAssessmentVersion).isEqualTo(sanVersions.first().version)
    assertThat(response?.sentencePlanId).isEqualTo(planUuid)
    assertThat(planVersions).hasSize(1)
    assertThat(planVersions.first().createdBy).isEqualTo(OasysEvent.AWAITING_COUNTERSIGN)
    assertThat(response?.sentencePlanVersion).isEqualTo(planVersions.first().version)
  }

  @Test
  fun `it successfully signs an existing sentence plan without SAN`() {
    val oasysAssessmentPk = getRandomOasysPk()
    val planUuid = UUID.randomUUID()

    oasysAssociationRepository.saveAll(
      listOf(
        OasysAssociationEntity(
          oasysAssessmentPk = oasysAssessmentPk,
          entityType = EntityType.AAP_PLAN,
          entityUuid = planUuid,
        ),
      ),
    )

    val response = webTestClient.post().uri("/oasys/$oasysAssessmentPk/sign")
      .header(HttpHeaders.CONTENT_TYPE, "application/json")
      .headers(setAuthorisation(roles = listOf("ROLE_STRENGTHS_AND_NEEDS_OASYS")))
      .bodyValue(
        OasysSignRequest(
          signType = SignType.COUNTERSIGN,
          userDetails = OasysUserDetails(id = "1", name = "Test Name"),
        ),
      )
      .exchange()
      .expectStatus().isOk
      .expectBody(OasysVersionedEntityResponse::class.java)
      .returnResult()
      .responseBody

    val planVersions = oasysVersionRepository.findAllByEntityUuid(planUuid)

    assertThat(response?.sanAssessmentId).isEqualTo(UUID(0, 0))
    assertThat(response?.sentencePlanId).isEqualTo(planUuid)
    assertThat(planVersions).hasSize(1)
    assertThat(planVersions.first().createdBy).isEqualTo(OasysEvent.AWAITING_COUNTERSIGN)
    assertThat(response?.sentencePlanVersion).isEqualTo(planVersions.first().version)
  }

  @Test
  fun `it returns a 404 when no associations found`() {
    val request = OasysSignRequest(
      signType = SignType.COUNTERSIGN,
      userDetails = OasysUserDetails(id = "1", name = "Test Name"),
    )

    webTestClient.post().uri("/oasys/999/sign")
      .header(HttpHeaders.CONTENT_TYPE, "application/json")
      .headers(setAuthorisation(roles = listOf("ROLE_STRENGTHS_AND_NEEDS_OASYS")))
      .bodyValue(request)
      .accept(MediaType.APPLICATION_JSON)
      .exchange()
      .expectStatus().isNotFound
  }

  @Test
  fun `it returns 400 when validation errors occur in the path parameter`() {
    val sixteenCharPk = "012345678901234A"

    val response = webTestClient.post().uri("/oasys/$sixteenCharPk/sign")
      .header(HttpHeaders.CONTENT_TYPE, "application/json")
      .headers(setAuthorisation(roles = listOf("ROLE_STRENGTHS_AND_NEEDS_OASYS")))
      .bodyValue(
        OasysSignRequest(
          signType = SignType.COUNTERSIGN,
          userDetails = OasysUserDetails(id = "1", name = "Test Name"),
        ),
      )
      .accept(MediaType.APPLICATION_JSON)
      .exchange()
      .expectStatus().isBadRequest
      .expectBody<ErrorResponse>()
      .returnResult()

    assertThat(response.responseBody?.developerMessage).contains("oasysAssessmentPK - Must only contain numeric characters")
    assertThat(response.responseBody?.developerMessage).contains("oasysAssessmentPK - size must be between 1 and 15")
  }
}
