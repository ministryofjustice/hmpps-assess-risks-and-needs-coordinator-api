package uk.gov.justice.digital.hmpps.arnscoordinatorapi.integration

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.test.web.reactive.server.expectBody
import tools.jackson.databind.json.JsonMapper
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysGetResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integration.AAPTestClient.Companion.single
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.plan.PlanState
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.plan.PlanType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysAssociationEntity
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.repository.OasysAssociationRepository
import uk.gov.justice.hmpps.kotlin.common.ErrorResponse
import java.time.ZoneOffset
import java.util.UUID

class GetTest : IntegrationTestBase() {

  @Autowired
  lateinit var oasysAssociationRepository: OasysAssociationRepository

  private val escapedAnswer = "Question answer &amp;, &#x27;, &lt;, &gt;, &#x2F;, &#x5C;, &#96;, &quot;"
  private val unescapedAnswer = "Question answer &, ', <, >, /, \\, `, \""

  private fun associate(oasysAssessmentPk: String, entityType: EntityType, entityUuid: UUID) = oasysAssociationRepository.save(
    OasysAssociationEntity(oasysAssessmentPk = oasysAssessmentPk, entityType = entityType, entityUuid = entityUuid),
  )

  private fun get(oasysAssessmentPk: String) = webTestClient.get().uri("/oasys/$oasysAssessmentPk")
    .headers(setAuthorisation(roles = listOf("ROLE_STRENGTHS_AND_NEEDS_OASYS")))
    .exchange()

  private fun versionOf(assessmentUuid: UUID) = aap.assessment(assessmentUuid).updatedAt.toInstant(ZoneOffset.UTC).toEpochMilli()

  @Test
  fun `it gets the latest SP and SAN for an oasys PK`() {
    val planUuid = aap.createPlan(planType = "REVIEW").also { aap.addPlanAgreement(it, "AGREED") }
    val sanUuid = aap.createSan()
    aap.updateAnswers(sanUuid, mapOf("q2" to single(escapedAnswer)))
    aap.updateProperties(
      sanUuid,
      mapOf(
        "accommodation_section_complete" to single("YES"),
        "oasys_equivalent" to single("""{"q2":"$escapedAnswer"}"""),
      ),
    )
    val oasysAssessmentPk = getRandomOasysPk()
    associate(oasysAssessmentPk, EntityType.AAP_PLAN, planUuid)
    associate(oasysAssessmentPk, EntityType.AAP_SAN, sanUuid)

    val response = get(oasysAssessmentPk)
      .expectStatus().isOk
      .expectBody(OasysGetResponse::class.java)
      .returnResult()
      .responseBody!!

    assertThat(response.sanAssessmentId).isEqualTo(sanUuid)
    assertThat(response.sanAssessmentVersion).isEqualTo(versionOf(sanUuid))
    assertThat(response.sanAssessmentData).isEqualTo(
      mapOf(
        "q2" to mapOf("value" to unescapedAnswer),
        "accommodation_section_complete" to mapOf("value" to "YES"),
      ),
    )
    assertThat(response.sanOasysEquivalent).isEqualTo(mapOf("q2" to unescapedAnswer))

    assertThat(response.sentencePlanId).isEqualTo(planUuid)
    assertThat(response.sentencePlanVersion).isEqualTo(versionOf(planUuid))
    assertThat(response.planType).isEqualTo(PlanType.REVIEW)
    assertThat(response.planComplete).isEqualTo(PlanState.COMPLETE)
  }

  @Test
  fun `it reports a plan without an agreement as incomplete`() {
    val oasysAssessmentPk = getRandomOasysPk()
    associate(oasysAssessmentPk, EntityType.AAP_PLAN, aap.createPlan())

    val response = get(oasysAssessmentPk).expectStatus().isOk.expectBody(OasysGetResponse::class.java).returnResult().responseBody

    assertThat(response?.planComplete).isEqualTo(PlanState.INCOMPLETE)
  }

  @Test
  fun `it gets the sentence plan when it is the only association`() {
    val planUuid = aap.createPlan()
    val oasysAssessmentPk = getRandomOasysPk()
    associate(oasysAssessmentPk, EntityType.AAP_PLAN, planUuid)

    val response = get(oasysAssessmentPk).expectStatus().isOk.expectBody(OasysGetResponse::class.java).returnResult().responseBody

    assertThat(response?.sentencePlanId).isEqualTo(planUuid)
    assertThat(response?.sanAssessmentId).isEqualTo(UUID(0, 0))
  }

  @Test
  fun `it escapes non-ASCII characters so the response is pure ASCII`() {
    val text = "£5 café € ‘quoted’ “double” – — … • Gwŷn 😀"
    val sanUuid = aap.createSan()
    aap.updateProperties(sanUuid, mapOf("oasys_equivalent" to single(JsonMapper().writeValueAsString(mapOf("o1-1" to text)))))
    val oasysAssessmentPk = getRandomOasysPk()
    associate(oasysAssessmentPk, EntityType.AAP_SAN, sanUuid)

    val body = get(oasysAssessmentPk)
      .expectStatus().isOk
      .expectBody()
      .returnResult()
      .responseBody!!

    assertThat(body.all { it >= 0 }).isTrue()
    assertThat(String(body)).contains("\\u00A3", "\\u2018", "\\uD83D\\uDE00")
    assertThat(JsonMapper().readValue(body, OasysGetResponse::class.java).sanOasysEquivalent).isEqualTo(mapOf("o1-1" to text))
  }

  @Test
  fun `it returns 404 when there are no associations for the oasys PK`() {
    val oasysAssessmentPk = getRandomOasysPk()

    val response = get(oasysAssessmentPk)
      .expectStatus().isNotFound
      .expectBody<ErrorResponse>()
      .returnResult()
      .responseBody

    assertThat(response?.userMessage).isEqualTo("No associations found for PK $oasysAssessmentPk")
  }

  @Test
  fun `it returns 500 when AAP fails`() {
    // Associated with an assessment AAP doesn't have
    val oasysAssessmentPk = getRandomOasysPk()
    associate(oasysAssessmentPk, EntityType.AAP_PLAN, UUID.randomUUID())

    val response = get(oasysAssessmentPk)
      .expectStatus().is5xxServerError
      .expectBody<ErrorResponse>()
      .returnResult()
      .responseBody

    assertThat(response?.userMessage).startsWith("Call to Assessment Platform API failed with status 404")
  }

  @Test
  fun `it returns 400 when validation errors occur in the path parameter`() {
    val invalidSixteenCharPk = "012345678901234A"

    val response = webTestClient.get().uri("/oasys/$invalidSixteenCharPk")
      .header(HttpHeaders.CONTENT_TYPE, "application/json")
      .headers(setAuthorisation(roles = listOf("ROLE_STRENGTHS_AND_NEEDS_OASYS")))
      .exchange()
      .expectStatus().isBadRequest
      .expectBody<ErrorResponse>()
      .returnResult()

    assertThat(response.responseBody?.developerMessage).contains("oasysAssessmentPK - size must be between 1 and 15")
    assertThat(response.responseBody?.developerMessage).contains("oasysAssessmentPK - Must only contain numeric characters")
  }
}
