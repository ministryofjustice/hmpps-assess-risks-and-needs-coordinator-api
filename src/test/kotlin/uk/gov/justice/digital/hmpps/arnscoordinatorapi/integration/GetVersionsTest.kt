package uk.gov.justice.digital.hmpps.arnscoordinatorapi.integration

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.VersionsResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.VersionDetails
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysAssociationEntity
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysEvent
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysVersionEntity
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.repository.OasysAssociationRepository
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.repository.OasysVersionRepository
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID

class GetVersionsTest : IntegrationTestBase() {

  @Autowired
  lateinit var oasysAssociationRepository: OasysAssociationRepository

  @Autowired
  lateinit var oasysVersionRepository: OasysVersionRepository

  private fun epoch(dateTime: LocalDateTime) = dateTime.toInstant(ZoneOffset.UTC).toEpochMilli()

  private fun getVersions(entityUuid: UUID) = webTestClient.get().uri("/entity/versions/$entityUuid")
    .headers(setAuthorisation(roles = listOf("ROLE_AAP__FRONTEND_RW")))
    .exchange()
    .expectStatus().isOk
    .expectBody(VersionsResponse::class.java)
    .returnResult()
    .responseBody!!

  /** The version AAP reports for the day the assessment was created, as the coordinator should return it. */
  private fun aapVersion(entityUuid: UUID, entityType: EntityType): VersionDetails {
    val daily = aap.dailyVersions(entityUuid).single()
    return VersionDetails(
      uuid = daily.lastTimelineItemUuid,
      version = epoch(daily.updatedAt),
      createdAt = daily.createdAt,
      updatedAt = daily.updatedAt,
      status = "UNSIGNED",
      planAgreementStatus = if (entityType == EntityType.AAP_PLAN) "" else null,
      entityType = entityType,
    )
  }

  @Test
  fun `it gets the SAN and SP versions for the OASys PK linked to either entity`() {
    val planUuid = aap.createPlan()
    val sanUuid = aap.createSan()
    val oasysAssessmentPk = getRandomOasysPk()
    oasysAssociationRepository.saveAll(
      listOf(
        OasysAssociationEntity(oasysAssessmentPk = oasysAssessmentPk, entityType = EntityType.AAP_PLAN, entityUuid = planUuid),
        OasysAssociationEntity(oasysAssessmentPk = oasysAssessmentPk, entityType = EntityType.AAP_SAN, entityUuid = sanUuid),
      ),
    )

    val planSignedAt = LocalDateTime.parse("2025-06-23T14:44:53.105")
    val sanLockedAt = LocalDateTime.parse("2025-06-23T13:22:54.105")
    val (localPlanVersion, localSanVersion) = oasysVersionRepository.saveAll(
      listOf(
        OasysVersionEntity(
          createdAt = planSignedAt,
          createdBy = OasysEvent.AWAITING_COUNTERSIGN,
          updatedAt = planSignedAt,
          version = epoch(planSignedAt),
          entityUuid = planUuid,
        ),
        OasysVersionEntity(
          createdAt = sanLockedAt,
          createdBy = OasysEvent.LOCKED,
          updatedAt = sanLockedAt,
          version = epoch(sanLockedAt),
          entityUuid = sanUuid,
        ),
      ),
    )

    val planResponse = getVersions(planUuid)
    val assessmentResponse = getVersions(sanUuid)

    assertThat(planResponse).isEqualTo(assessmentResponse)

    val expectedLocalPlanVersion = VersionDetails(
      uuid = localPlanVersion.uuid,
      version = epoch(planSignedAt),
      createdAt = planSignedAt,
      updatedAt = planSignedAt,
      status = "AWAITING_COUNTERSIGN",
      planAgreementStatus = "",
      entityType = EntityType.AAP_PLAN,
    )
    val expectedLocalSanVersion = VersionDetails(
      uuid = localSanVersion.uuid,
      version = epoch(sanLockedAt),
      createdAt = sanLockedAt,
      updatedAt = sanLockedAt,
      status = "LOCKED",
      planAgreementStatus = null,
      entityType = EntityType.AAP_SAN,
    )
    val aapPlanVersion = aapVersion(planUuid, EntityType.AAP_PLAN)
    val aapSanVersion = aapVersion(sanUuid, EntityType.AAP_SAN)

    assertThat(assessmentResponse.unaggregatedVersions).containsExactlyInAnyOrder(
      expectedLocalPlanVersion,
      expectedLocalSanVersion,
      aapPlanVersion,
      aapSanVersion,
    )

    val past = LocalDate.parse("2025-06-23")
    assertThat(assessmentResponse.allVersions[past]?.planVersion).isEqualTo(expectedLocalPlanVersion)
    assertThat(assessmentResponse.allVersions[past]?.assessmentVersion).isEqualTo(expectedLocalSanVersion)
    assertThat(assessmentResponse.allVersions[past]?.description).isEqualTo("Assessment and plan updated")

    val created = aapPlanVersion.updatedAt.toLocalDate()
    assertThat(assessmentResponse.allVersions[created]?.planVersion).isEqualTo(aapPlanVersion)
    assertThat(assessmentResponse.allVersions[created]?.assessmentVersion).isEqualTo(aapSanVersion)

    assertThat(assessmentResponse.countersignedVersions).isEmpty()
  }

  @Test
  fun `get versions by a non-existent entity UUID returns not found`() {
    webTestClient.get().uri("/entity/versions/${UUID.randomUUID()}")
      .headers(setAuthorisation(roles = listOf("ROLE_AAP__FRONTEND_RW")))
      .exchange()
      .expectStatus().isNotFound
  }
}
