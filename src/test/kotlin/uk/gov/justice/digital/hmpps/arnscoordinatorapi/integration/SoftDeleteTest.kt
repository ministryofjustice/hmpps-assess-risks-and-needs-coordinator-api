package uk.gov.justice.digital.hmpps.arnscoordinatorapi.integration

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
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

class SoftDeleteTest : IntegrationTestBase() {

  @Autowired
  lateinit var oasysAssociationRepository: OasysAssociationRepository

  @Autowired
  lateinit var oasysVersionRepository: OasysVersionRepository

  @Test
  fun `it successfully soft-deletes an existing association`() {
    val oasysAssessmentPk = getRandomOasysPk()
    val unaffectedOasysAssessmentPk = getRandomOasysPk()
    val assessmentUuid = aap.createSan()
    val planUuid = aap.createPlan()
    oasysAssociationRepository.saveAll(
      listOf(
        OasysAssociationEntity(
          createdAt = LocalDateTime.now().minusDays(1),
          oasysAssessmentPk = unaffectedOasysAssessmentPk,
          entityType = EntityType.AAP_PLAN,
          entityUuid = planUuid,
          baseVersion = 1,
        ),
        OasysAssociationEntity(
          createdAt = LocalDateTime.now().minusDays(1),
          oasysAssessmentPk = unaffectedOasysAssessmentPk,
          entityType = EntityType.AAP_SAN,
          entityUuid = assessmentUuid,
          baseVersion = 1,
        ),
        OasysAssociationEntity(
          oasysAssessmentPk = oasysAssessmentPk,
          entityType = EntityType.AAP_PLAN,
          entityUuid = planUuid,
          baseVersion = 2,
        ),
        OasysAssociationEntity(
          oasysAssessmentPk = oasysAssessmentPk,
          entityType = EntityType.AAP_SAN,
          entityUuid = assessmentUuid,
          baseVersion = 2,
        ),
      ),
    )

    oasysVersionRepository.saveAll(
      listOf(
        OasysVersionEntity(
          createdBy = OasysEvent.CREATED,
          entityUuid = planUuid,
          version = 1,
        ),
        OasysVersionEntity(
          createdBy = OasysEvent.LOCKED,
          entityUuid = planUuid,
          version = 2,
        ),
        OasysVersionEntity(
          createdBy = OasysEvent.CREATED,
          entityUuid = assessmentUuid,
          version = 1,
        ),
        OasysVersionEntity(
          createdBy = OasysEvent.AWAITING_COUNTERSIGN,
          entityUuid = assessmentUuid,
          version = 2,
        ),
        OasysVersionEntity(
          createdBy = OasysEvent.LOCKED,
          entityUuid = assessmentUuid,
          version = 3,
        ),
      ),
    )

    val response = webTestClient.post().uri("/oasys/$oasysAssessmentPk/soft-delete")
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

    val deletedPlanVersions = oasysVersionRepository.findAllDeletedByEntityUuidAndVersionBetween(planUuid, 0, Long.MAX_VALUE)
    val deletedSanVersions = oasysVersionRepository.findAllDeletedByEntityUuidAndVersionBetween(assessmentUuid, 0, Long.MAX_VALUE)
    val activePlanVersions = oasysVersionRepository.findAllByEntityUuid(planUuid)
    val activeSanVersion = oasysVersionRepository.findAllByEntityUuid(assessmentUuid)

    assertThat(response?.sanAssessmentId).isEqualTo(assessmentUuid)
    assertThat(response?.sanAssessmentVersion).isEqualTo(3)
    assertThat(response?.sentencePlanId).isEqualTo(planUuid)
    assertThat(response?.sentencePlanVersion).isEqualTo(2)
    assertThat(activeSanVersion).hasSize(1)
    assertThat(activeSanVersion.map { it.version }).isEqualTo(listOf<Long>(1))
    assertThat(deletedSanVersions).hasSize(2)
    assertThat(deletedSanVersions.map { it.version }).isEqualTo(listOf<Long>(2, 3))
    assertThat(activePlanVersions).hasSize(1)
    assertThat(activePlanVersions.map { it.version }).isEqualTo(listOf<Long>(1))
    assertThat(deletedPlanVersions).hasSize(1)
    assertThat(deletedPlanVersions.map { it.version }).isEqualTo(listOf<Long>(2))

    oasysAssociationRepository.findAllByEntityUuidIncludingDeleted(assessmentUuid).run {
      assertEquals(2, count())
      map {
        assertTrue(
          when (it.baseVersion) {
            1L -> !it.deleted
            2L, 3L -> it.deleted
            else -> false
          },
        )
      }
    }

    assertThat(aap.dailyVersions(planUuid)).describedAs("AAP plan versions").isEmpty()
    assertThat(aap.dailyVersions(assessmentUuid)).describedAs("AAP SAN versions").isEmpty()

    oasysAssociationRepository.findAllByEntityUuidIncludingDeleted(planUuid).run {
      assertEquals(2, count())
      map {
        assertTrue(
          when (it.baseVersion) {
            1L -> !it.deleted
            2L -> it.deleted
            else -> false
          },
        )
      }
    }
  }

  @Test
  fun `it successfully soft-deletes the only existing association`() {
    val oasysAssessmentPk = getRandomOasysPk()
    val assessmentUuid = aap.createSan()
    val planUuid = aap.createPlan()

    oasysAssociationRepository.saveAll(
      listOf(
        OasysAssociationEntity(
          oasysAssessmentPk = oasysAssessmentPk,
          entityType = EntityType.AAP_PLAN,
          entityUuid = planUuid,
          baseVersion = 0,
        ),
        OasysAssociationEntity(
          oasysAssessmentPk = oasysAssessmentPk,
          entityType = EntityType.AAP_SAN,
          entityUuid = assessmentUuid,
          baseVersion = 0,
        ),
      ),
    )
    oasysVersionRepository.saveAll(
      listOf(
        OasysVersionEntity(
          createdBy = OasysEvent.CREATED,
          entityUuid = planUuid,
          version = 0,
        ),
        OasysVersionEntity(
          createdBy = OasysEvent.CREATED,
          entityUuid = assessmentUuid,
          version = 0,
        ),
      ),
    )

    val response = webTestClient.post().uri("/oasys/$oasysAssessmentPk/soft-delete")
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

    val deletedPlanVersions = oasysVersionRepository.findAllDeletedByEntityUuidAndVersionBetween(planUuid, 0, Long.MAX_VALUE)
    val deletedAssessmentVersions = oasysVersionRepository.findAllDeletedByEntityUuidAndVersionBetween(assessmentUuid, 0, Long.MAX_VALUE)

    assertThat(response!!.sanAssessmentId).isEqualTo(assessmentUuid)
    assertThat(response.sanAssessmentVersion).isEqualTo(0)
    assertThat(response.sentencePlanId).isEqualTo(planUuid)
    assertThat(response.sentencePlanVersion).isEqualTo(0)
    assertThat(deletedAssessmentVersions).hasSize(1)
    assertThat(deletedAssessmentVersions.map { it.version }).isEqualTo(listOf<Long>(0))
    assertThat(deletedPlanVersions).hasSize(1)
    assertThat(deletedPlanVersions.map { it.version }).isEqualTo(listOf<Long>(0))

    oasysAssociationRepository.findAllByEntityUuidIncludingDeleted(assessmentUuid).run {
      assertEquals(1, count())
      assertTrue(all { it.deleted })
    }

    assertThat(aap.dailyVersions(planUuid)).describedAs("AAP plan versions").isEmpty()
    assertThat(aap.dailyVersions(assessmentUuid)).describedAs("AAP SAN versions").isEmpty()

    oasysAssociationRepository.findAllByEntityUuidIncludingDeleted(planUuid).run {
      assertEquals(1, count())
      assertTrue(all { it.deleted })
    }
  }

  @Test
  fun `it returns a 500 when the sentence plan has no versions to soft-delete`() {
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

    val response = webTestClient.post().uri("/oasys/$oasysAssessmentPk/soft-delete")
      .header(HttpHeaders.CONTENT_TYPE, "application/json")
      .headers(setAuthorisation(roles = listOf("ROLE_STRENGTHS_AND_NEEDS_OASYS")))
      .bodyValue(
        OasysGenericRequest(
          userDetails = OasysUserDetails(id = "1", name = "Test Name"),
        ),
      )
      .accept(MediaType.APPLICATION_JSON)
      .exchange()
      .expectStatus().is5xxServerError
      .expectBody(ErrorResponse::class.java)
      .returnResult().responseBody

    assertThat(response?.userMessage).startsWith("No versions found for entity $planUuid between 0 to ")
  }

  @Test
  fun `it returns a 404 when no associations found`() {
    webTestClient.post().uri("/oasys/${getRandomOasysPk()}/soft-delete")
      .header(HttpHeaders.CONTENT_TYPE, "application/json")
      .headers(setAuthorisation(roles = listOf("ROLE_STRENGTHS_AND_NEEDS_OASYS")))
      .bodyValue(
        OasysGenericRequest(
          userDetails = OasysUserDetails(id = "1", name = "Test Name"),
        ),
      )
      .accept(MediaType.APPLICATION_JSON)
      .exchange()
      .expectStatus().isNotFound
  }

  @Test
  fun `it returns 400 when validation errors occur in the path parameter`() {
    val sixteenCharPk = "012345678901234A"

    val response = webTestClient.post().uri("/oasys/$sixteenCharPk/soft-delete")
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
