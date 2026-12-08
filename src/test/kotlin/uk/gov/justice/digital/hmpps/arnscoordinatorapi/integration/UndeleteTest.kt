package uk.gov.justice.digital.hmpps.arnscoordinatorapi.integration

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.test.web.reactive.server.expectBody
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysGenericRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.dto.OasysUserDetails
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysVersionedEntityResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysAssociationEntity
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysEvent
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysVersionEntity
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.repository.OasysAssociationRepository
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.repository.OasysVersionRepository
import uk.gov.justice.hmpps.kotlin.common.ErrorResponse
import java.time.LocalDateTime
import java.util.UUID

class UndeleteTest : IntegrationTestBase() {

  @Autowired
  lateinit var oasysAssociationRepository: OasysAssociationRepository

  @Autowired
  lateinit var oasysVersionRepository: OasysVersionRepository

  @Test
  fun `it successfully undeletes an existing SP and SAN for an oasys PK`() {
    val oasysAssessmentPk = getRandomOasysPk()
    val planUuid = aap.createPlan().also(aap::softDelete)
    val sanUuid = aap.createSan().also(aap::softDelete)

    oasysAssociationRepository.saveAll(
      listOf(
        OasysAssociationEntity(
          oasysAssessmentPk = oasysAssessmentPk,
          entityType = EntityType.AAP_PLAN,
          entityUuid = planUuid,
          deleted = true,
        ),
        OasysAssociationEntity(
          oasysAssessmentPk = oasysAssessmentPk,
          entityType = EntityType.AAP_SAN,
          entityUuid = sanUuid,
          deleted = true,
        ),
      ),
    )
    oasysVersionRepository.saveAll(
      listOf(
        OasysVersionEntity(
          createdBy = OasysEvent.LOCKED,
          entityUuid = planUuid,
          version = 0,
          deleted = true,
        ),
        OasysVersionEntity(
          createdBy = OasysEvent.LOCKED,
          entityUuid = sanUuid,
          version = 0,
          deleted = true,
        ),
      ),
    )

    val versionsBefore = oasysAssociationRepository.findAllByOasysAssessmentPk(oasysAssessmentPk).size

    val response = webTestClient.post().uri("/oasys/$oasysAssessmentPk/undelete")
      .header(HttpHeaders.CONTENT_TYPE, "application/json")
      .headers(setAuthorisation(roles = listOf("ROLE_STRENGTHS_AND_NEEDS_OASYS")))
      .bodyValue(
        OasysGenericRequest(userDetails = OasysUserDetails(id = "1", name = "Test Name")),
      )
      .exchange()
      .expectStatus().isOk
      .expectBody(OasysVersionedEntityResponse::class.java)
      .returnResult()
      .responseBody

    val versionsAfter = oasysAssociationRepository.findAllByOasysAssessmentPk(oasysAssessmentPk).size
    val planVersion = oasysVersionRepository.findByEntityUuidAndVersion(planUuid, 0)

    assertThat(versionsBefore).isEqualTo(0)
    assertThat(response?.sanAssessmentId).isEqualTo(sanUuid)
    assertThat(response?.sanAssessmentVersion).isEqualTo(0)
    assertThat(response?.sentencePlanId).isEqualTo(planUuid)
    assertThat(response?.sentencePlanVersion).isEqualTo(0)
    assertThat(versionsAfter).isEqualTo(2)
    assertThat(planVersion?.deleted).isFalse()
    assertThat(aap.dailyVersions(planUuid)).describedAs("AAP plan versions").isNotEmpty()
    assertThat(aap.dailyVersions(sanUuid)).describedAs("AAP SAN versions").isNotEmpty()
  }

  @Test
  fun `it only restores local versions when undeleting an older assessment sharing an AAP plan`() {
    val previousAssessmentPk = getRandomOasysPk()
    val currentAssessmentPk = getRandomOasysPk()
    val planUuid = aap.createPlan().also(aap::softDelete)
    val previousBaseVersion = 10L
    val currentBaseVersion = 20L

    oasysAssociationRepository.saveAll(
      listOf(
        OasysAssociationEntity(
          createdAt = LocalDateTime.now().minusDays(1),
          oasysAssessmentPk = previousAssessmentPk,
          entityType = EntityType.AAP_PLAN,
          entityUuid = planUuid,
          deleted = true,
          baseVersion = previousBaseVersion,
        ),
        OasysAssociationEntity(
          createdAt = LocalDateTime.now(),
          oasysAssessmentPk = currentAssessmentPk,
          entityType = EntityType.AAP_PLAN,
          entityUuid = planUuid,
          baseVersion = currentBaseVersion,
        ),
      ),
    )
    oasysVersionRepository.saveAll(
      listOf(
        OasysVersionEntity(
          createdBy = OasysEvent.CREATED,
          entityUuid = planUuid,
          version = previousBaseVersion,
          deleted = true,
        ),
        OasysVersionEntity(
          createdBy = OasysEvent.LOCKED,
          entityUuid = planUuid,
          version = currentBaseVersion,
        ),
      ),
    )

    val response = webTestClient.post().uri("/oasys/$previousAssessmentPk/undelete")
      .header(HttpHeaders.CONTENT_TYPE, "application/json")
      .headers(setAuthorisation(roles = listOf("ROLE_STRENGTHS_AND_NEEDS_OASYS")))
      .bodyValue(
        OasysGenericRequest(
          userDetails = OasysUserDetails(id = "1", name = "Test Name"),
        ),
      )
      .exchange()
      .expectStatus().isOk
      .expectBody(OasysVersionedEntityResponse::class.java)
      .returnResult()
      .responseBody

    assertThat(response?.sentencePlanId).isEqualTo(planUuid)
    assertThat(response?.sentencePlanVersion).isEqualTo(previousBaseVersion)
    assertThat(oasysVersionRepository.findByEntityUuidAndVersion(planUuid, previousBaseVersion)?.deleted).isFalse()
    assertThat(aap.dailyVersions(planUuid)).describedAs("AAP plan versions").isEmpty()
  }

  @Test
  fun `it returns a 409 without calling AAP when the sentence plan has no deleted versions to undelete`() {
    val oasysAssessmentPk = getRandomOasysPk()
    val planUuid = aap.createPlan().also(aap::softDelete)

    oasysAssociationRepository.saveAll(
      listOf(
        OasysAssociationEntity(
          oasysAssessmentPk = oasysAssessmentPk,
          entityType = EntityType.AAP_PLAN,
          entityUuid = planUuid,
          deleted = true,
        ),
      ),
    )

    val response = webTestClient.post().uri("/oasys/$oasysAssessmentPk/undelete")
      .header(HttpHeaders.CONTENT_TYPE, "application/json")
      .headers(setAuthorisation(roles = listOf("ROLE_STRENGTHS_AND_NEEDS_OASYS")))
      .bodyValue(
        OasysGenericRequest(userDetails = OasysUserDetails(id = "1", name = "Test Name")),
      )
      .accept(MediaType.APPLICATION_JSON)
      .exchange()
      .expectStatus().isEqualTo(409)
      .expectBody(ErrorResponse::class.java)
      .returnResult().responseBody

    assertThat(response?.userMessage).isEqualTo("No deleted versions found to undelete for entity $planUuid")
    assertThat(aap.dailyVersions(planUuid)).describedAs("AAP plan versions").isEmpty()
  }

  @Test
  fun `it returns a 404 when no deleted associations found`() {
    val oasysAssessmentPk = getRandomOasysPk()
    oasysAssociationRepository.saveAll(
      listOf(
        OasysAssociationEntity(
          oasysAssessmentPk = oasysAssessmentPk,
          entityType = EntityType.AAP_PLAN,
          entityUuid = UUID.fromString("5fa85f64-5717-4562-b3fc-2c963f66afa6"),
          deleted = false,
        ),
      ),
    )

    webTestClient.post().uri("/oasys/${getRandomOasysPk()}/undelete")
      .header(HttpHeaders.CONTENT_TYPE, "application/json")
      .headers(setAuthorisation(roles = listOf("ROLE_STRENGTHS_AND_NEEDS_OASYS")))
      .bodyValue(
        OasysGenericRequest(userDetails = OasysUserDetails(id = "1", name = "Test Name")),
      )
      .accept(MediaType.APPLICATION_JSON)
      .exchange()
      .expectStatus().isNotFound
  }

  @Test
  fun `it returns 400 when validation errors occur in the path parameter`() {
    val sixteenCharPk = "012345678901234A"

    val response = webTestClient.post().uri("/oasys/$sixteenCharPk/undelete")
      .header(HttpHeaders.CONTENT_TYPE, "application/json")
      .headers(setAuthorisation(roles = listOf("ROLE_STRENGTHS_AND_NEEDS_OASYS")))
      .bodyValue(
        OasysGenericRequest(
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
