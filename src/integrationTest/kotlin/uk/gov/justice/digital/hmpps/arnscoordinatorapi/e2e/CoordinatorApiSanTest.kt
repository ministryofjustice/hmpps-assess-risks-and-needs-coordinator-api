package uk.gov.justice.digital.hmpps.arnscoordinatorapi.e2e

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.MethodOrderer
import org.junit.jupiter.api.Order
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.TestMethodOrder
import org.springframework.http.MediaType
import org.springframework.test.web.reactive.server.expectBody
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysGenericRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.SanAssessmentType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.dto.OasysUserDetails
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysGetResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysVersionedEntityResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.e2e.command.UpdateCommandHelper.postUpdateCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.e2e.entity.GetEntityVersionsHelper.getEntityVersions
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.e2e.entity.GetEntityVersionsHelper.getEntityVersionsNotFound
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.e2e.oasys.CreateOasysHelper.createOasys
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.e2e.query.QueryApiHelper.getQueryResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.AssessmentVersionQueryResult
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.SingleValue
import java.time.Instant
import java.util.UUID
import kotlin.random.Random

@Tag("dev")
@Tag("test")
@DisplayName("Coordinator API Tests - SAN")
@TestMethodOrder(MethodOrderer.OrderAnnotation::class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CoordinatorApiSanTest : IntegrationTestBase() {
  private lateinit var sanAssessmentUuid: UUID

  val crn = Random.nextInt(0, 100000).toString().padStart(5, '0')
  val oasysPk = Random.nextInt(0, 1_000_000_000).toString()
  val oasysGenericRequest = OasysGenericRequest(
    userDetails = OasysUserDetails(name = "Test"),
  )

  private val createdOasysData = mapOf("o3-4" to "2", "o8-1" to "YES")
  private val linkedOasysData = mapOf("o3-4" to "0")

  @BeforeAll
  fun `create oasys and get entity`() {
    val createOasysResponse = createOasys(
      webTestClient,
      crn,
      oasysPk,
      sanAssessmentType = SanAssessmentType.COMMUNITY,
      oasysData = createdOasysData,
    )

    assertThat(createOasysResponse?.sanAssessmentId).isNotNull

    sanAssessmentUuid = createOasysResponse?.sanAssessmentId!!

    val getEntityResponse = webTestClient.get().uri("/entity/$sanAssessmentUuid/AAP_SAN")
      .accept(MediaType.APPLICATION_JSON)
      .exchange()
      .expectStatus().isOk
      .expectBody<OasysGetResponse>()
      .returnResult().responseBody

    assertThat(getEntityResponse?.sanAssessmentData).isNotNull
    postUpdateCommand(aapTestClient, sanAssessmentUuid)
  }

  @Test
  @Order(1)
  fun `soft-delete assessment`() {
    webTestClient.post().uri("/oasys/$oasysPk/soft-delete")
      .bodyValue(oasysGenericRequest)
      .accept(MediaType.APPLICATION_JSON)
      .exchange()
      .expectStatus().isOk
      .expectBody<OasysVersionedEntityResponse>()
      .returnResult().responseBody

    val getEntityVersionsResponse = getEntityVersionsNotFound(webTestClient, sanAssessmentUuid)
    assertThat(getEntityVersionsResponse?.userMessage).isEqualTo("No associations found for entity $sanAssessmentUuid")
  }

  @Test
  @Order(2)
  fun `undelete assessment`() {
    webTestClient.post().uri("/oasys/$oasysPk/undelete")
      .bodyValue(oasysGenericRequest)
      .accept(MediaType.APPLICATION_JSON)
      .exchange()
      .expectStatus().isOk
      .expectBody<OasysVersionedEntityResponse>()
      .returnResult().responseBody
  }

  @Test
  @Order(3)
  fun `query assessment`() {
    val queryResponse = getQueryResponse(aapTestClient, sanAssessmentUuid)
    val assessmentVersion = queryResponse?.queries[0]?.result as AssessmentVersionQueryResult
    assertThat(assessmentVersion.answers.keys).isNotEmpty()
  }

  @Test
  @Order(4)
  fun `get entity versions`() {
    val getEntityVersionsResponse = getEntityVersions(webTestClient, sanAssessmentUuid)
    assertThat(getEntityVersionsResponse?.unaggregatedVersions)
      .anyMatch { it.status == "UNSIGNED" }
  }

  @Test
  @Order(5)
  fun `created assessment persists SAN assessment type, created timestamp and OASys prepopulation data`() {
    val queryResponse = getQueryResponse(aapTestClient, sanAssessmentUuid)
    val assessmentVersion = queryResponse?.queries[0]?.result as AssessmentVersionQueryResult

    assertThat(assessmentVersion.properties["SAN_ASSESSMENT_TYPE"]).isEqualTo(SingleValue("COMMUNITY"))
    assertThat(Instant.parse((assessmentVersion.properties["OASYS_CREATED"] as SingleValue).value)).isBeforeOrEqualTo(Instant.now())
    assertThat(assessmentVersion.properties).doesNotContainKey("OASYS_LINKED")

    assessmentVersion.properties["oasys_prepopulation_data"]
      .let { it as SingleValue }.value
      .let { jacksonObjectMapper().readValue<Map<String, Any?>>(it) }
      .let { assertThat(it).isEqualTo(createdOasysData) }
  }

  @Test
  @Order(6)
  fun `linked assessment persists linked timestamp and new SAN assessment type and ignores OASys data`() {
    createOasys(
      webTestClient,
      crn,
      Random.nextInt(0, 1_000_000_000).toString(),
      previousOasysSanPk = oasysPk,
      sanAssessmentType = SanAssessmentType.CUSTODY,
      oasysData = linkedOasysData,
    )

    val queryResponse = getQueryResponse(aapTestClient, sanAssessmentUuid)
    val assessmentVersion = queryResponse?.queries[0]?.result as AssessmentVersionQueryResult
    val createdAt = Instant.parse((assessmentVersion.properties["OASYS_CREATED"] as SingleValue).value)
    val linkedAt = Instant.parse((assessmentVersion.properties["OASYS_LINKED"] as SingleValue).value)

    assertThat(assessmentVersion.properties["SAN_ASSESSMENT_TYPE"]).isEqualTo(SingleValue("CUSTODY"))
    assertThat(linkedAt).isAfterOrEqualTo(createdAt)

    assessmentVersion.properties["oasys_prepopulation_data"]
      .let { it as SingleValue }.value
      .let { jacksonObjectMapper().readValue<Map<String, Any?>>(it) }
      .let { assertThat(it).isEqualTo(createdOasysData) }
  }
}
