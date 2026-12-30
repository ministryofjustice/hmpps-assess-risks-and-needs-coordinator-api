package uk.gov.justice.digital.hmpps.arnscoordinatorapi.integration

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.test.web.reactive.server.WebTestClient
import org.springframework.test.web.reactive.server.expectBody
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.sqs.SqsClient
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.AssessmentType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysCreateRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.SanAssessmentType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.dto.OasysUserDetails
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysVersionedEntityResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.SingleValue
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.plan.PlanType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysAssociationEntity
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.repository.OasysAssociationRepository
import uk.gov.justice.hmpps.kotlin.common.ErrorResponse
import java.net.URI
import java.time.Instant
import java.util.UUID

class CreateTest : IntegrationTestBase() {

  @Autowired
  lateinit var oasysAssociationRepository: OasysAssociationRepository

  @Value("\${hmpps.sqs.localstackUrl}")
  lateinit var localStackUrl: String

  val queueUrl get() = "$localStackUrl/000000000000/coordinator-queue"

  val sqsClient: SqsClient by lazy {
    SqsClient.builder()
      .endpointOverride(URI.create(localStackUrl))
      .region(Region.EU_WEST_2)
      .credentialsProvider(
        StaticCredentialsProvider.create(
          AwsBasicCredentials.create("test", "test"),
        ),
      )
      .build()
  }

  @BeforeEach
  fun clearQueue() {
    while (true) {
      val messages = sqsClient.receiveMessage {
        it.queueUrl(queueUrl)
          .maxNumberOfMessages(10)
          .waitTimeSeconds(0)
      }.messages()

      if (messages.isEmpty()) break

      messages.forEach { message ->
        sqsClient.deleteMessage {
          it.queueUrl(queueUrl).receiptHandle(message.receiptHandle())
        }
      }
    }
  }

  private fun request(
    oasysAssessmentPk: String,
    assessmentType: AssessmentType = AssessmentType.SAN_SP,
    previousOasysSanPk: String? = null,
    previousOasysSpPk: String? = null,
    newPeriodOfSupervision: String? = null,
    sanAssessmentType: SanAssessmentType? = null,
    oasysData: Map<String, Any?>? = null,
  ) = OasysCreateRequest(
    oasysAssessmentPk = oasysAssessmentPk,
    previousOasysSanPk = previousOasysSanPk,
    previousOasysSpPk = previousOasysSpPk,
    regionPrisonCode = "MDI",
    planType = PlanType.INITIAL,
    assessmentType = assessmentType,
    userDetails = OasysUserDetails(id = "1", name = "Test Name"),
    newPeriodOfSupervision = newPeriodOfSupervision,
    sanAssessmentType = sanAssessmentType,
    oasysData = oasysData,
  )

  private fun create(request: OasysCreateRequest): WebTestClient.ResponseSpec = webTestClient.post().uri("/oasys/create")
    .headers(setAuthorisation(roles = listOf("ROLE_STRENGTHS_AND_NEEDS_OASYS")))
    .bodyValue(request)
    .exchange()

  private fun WebTestClient.ResponseSpec.created(): OasysVersionedEntityResponse = expectStatus().isCreated
    .expectBody<OasysVersionedEntityResponse>()
    .returnResult()
    .responseBody!!

  private fun associate(oasysAssessmentPk: String, entityType: EntityType, entityUuid: UUID) = oasysAssociationRepository.save(
    OasysAssociationEntity(oasysAssessmentPk = oasysAssessmentPk, entityType = entityType, entityUuid = entityUuid),
  )

  private fun associations(oasysAssessmentPk: String) = oasysAssociationRepository.findAllByOasysAssessmentPk(oasysAssessmentPk)
    .associateBy { it.entityType }

  private fun flags(assessmentUuid: UUID) = aap.assessment(assessmentUuid).flags

  private fun receiveMessages(waitSeconds: Int) = sqsClient.receiveMessage {
    it.queueUrl(queueUrl)
      .messageAttributeNames("All")
      .maxNumberOfMessages(1)
      .waitTimeSeconds(waitSeconds)
  }.messages()

  @Test
  fun `it creates a new SP and SAN in AAP when there are no previous oasys PKs`() {
    val oasysAssessmentPk = getRandomOasysPk()

    val response = create(request(oasysAssessmentPk)).created()

    assertThat(response.sentencePlanVersion).isPositive()
    assertThat(response.sanAssessmentVersion).isPositive()

    val associations = associations(oasysAssessmentPk)
    assertThat(associations.keys).containsExactlyInAnyOrder(EntityType.AAP_PLAN, EntityType.AAP_SAN)
    assertThat(associations[EntityType.AAP_PLAN]?.entityUuid).isEqualTo(response.sentencePlanId)
    assertThat(associations[EntityType.AAP_SAN]?.entityUuid).isEqualTo(response.sanAssessmentId)
    assertThat(associations.values.map { it.regionPrisonCode }).containsOnly("MDI")

    val plan = aap.assessment(response.sentencePlanId)
    assertThat(plan.assessmentType).isEqualTo("SENTENCE_PLAN")
    assertThat(plan.properties["PLAN_TYPE"]).isEqualTo(SingleValue("INITIAL"))
    assertThat(flags(response.sentencePlanId)).containsExactly("SAN_BETA")

    assertThat(aap.assessment(response.sanAssessmentId).assessmentType).isEqualTo("STRENGTHS_AND_NEEDS")
    assertThat(flags(response.sanAssessmentId)).containsExactly("SAN_BETA")
  }

  @Test
  fun `it creates a v2 SAN recording the SAN assessment type and created timestamp`() {
    val requestStartedAt = Instant.now()

    val response = create(
      request(getRandomOasysPk(), sanAssessmentType = SanAssessmentType.COMMUNITY, oasysData = mapOf("o3-4" to "2")),
    ).created()

    val san = aap.assessment(response.sanAssessmentId)
    assertThat(san.formVersion).isEqualTo("v2.0")
    assertThat(san.properties["SAN_ASSESSMENT_TYPE"]).isEqualTo(SingleValue("COMMUNITY"))
    assertThat(Instant.parse((san.properties["OASYS_CREATED"] as SingleValue).value)).isBetween(requestStartedAt.minusSeconds(1), Instant.now())
    assertThat(san.properties).doesNotContainKey("OASYS_LINKED")
  }

  @Test
  fun `it publishes an OASYS_VERSION_EVENT to SQS when create succeeds`() {
    val oasysAssessmentPk = getRandomOasysPk()

    val response = create(request(oasysAssessmentPk)).created()

    val messages = receiveMessages(waitSeconds = 2)
    assertThat(messages).hasSize(1)
    assertThat(messages.first().messageAttributes()["eventType"]?.stringValue()).isEqualTo("OASYS_VERSION_EVENT")
    assertThat(messages.first().body()).contains(oasysAssessmentPk)
    assertThat(messages.first().body()).contains(response.sentencePlanId.toString())
    assertThat(messages.first().body()).contains("\"entityType\":\"AAP_PLAN\"")
  }

  @Test
  fun `it only creates a sentence plan for an SP assessment`() {
    val oasysAssessmentPk = getRandomOasysPk()

    val response = create(request(oasysAssessmentPk, assessmentType = AssessmentType.SP)).created()

    assertThat(response.sanAssessmentId).isEqualTo(UUID(0, 0))
    assertThat(associations(oasysAssessmentPk).keys).containsExactly(EntityType.AAP_PLAN)
    assertThat(flags(response.sentencePlanId)).isEmpty()
  }

  @Test
  fun `it links an existing SP and SAN when previous PKs are supplied`() {
    val previousOasysPk = getRandomOasysPk()
    val oasysAssessmentPk = getRandomOasysPk()
    val planUuid = aap.createPlan()
    val sanUuid = aap.createSan()
    associate(previousOasysPk, EntityType.AAP_PLAN, planUuid)
    associate(previousOasysPk, EntityType.AAP_SAN, sanUuid)

    val response = create(request(oasysAssessmentPk, previousOasysSpPk = previousOasysPk, previousOasysSanPk = previousOasysPk)).created()

    assertThat(response.sentencePlanId).isEqualTo(planUuid)
    assertThat(response.sanAssessmentId).isEqualTo(sanUuid)

    val associations = associations(oasysAssessmentPk)
    assertThat(associations[EntityType.AAP_PLAN]?.entityUuid).isEqualTo(planUuid)
    assertThat(associations[EntityType.AAP_PLAN]?.baseVersion).isEqualTo(response.sentencePlanVersion)
    assertThat(associations[EntityType.AAP_SAN]?.entityUuid).isEqualTo(sanUuid)
    assertThat(associations[EntityType.AAP_SAN]?.baseVersion).isEqualTo(response.sanAssessmentVersion)

    assertThat(flags(planUuid)).containsExactly("SAN_BETA")
    assertThat(flags(sanUuid)).containsExactly("SAN_BETA")
  }

  @Test
  fun `it records the OASys link and SAN assessment type on a linked SAN`() {
    val previousOasysPk = getRandomOasysPk()
    val sanUuid = aap.createSan()
    associate(previousOasysPk, EntityType.AAP_SAN, sanUuid)
    val requestStartedAt = Instant.now()

    create(request(getRandomOasysPk(), previousOasysSanPk = previousOasysPk, sanAssessmentType = SanAssessmentType.COMMUNITY)).created()

    val san = aap.assessment(sanUuid)
    assertThat(san.properties["SAN_ASSESSMENT_TYPE"]).isEqualTo(SingleValue("COMMUNITY"))
    assertThat(Instant.parse((san.properties["OASYS_LINKED"] as SingleValue).value)).isBetween(requestStartedAt.minusSeconds(1), Instant.now())
  }

  @Test
  fun `it clears a linked SAN when it moves to a different pathway`() {
    val previousOasysPk = getRandomOasysPk()
    val sanUuid = aap.createSan()
    aap.updateProperties(sanUuid, mapOf("accommodation_section_complete" to AAPTestClient.single("YES")))
    associate(previousOasysPk, EntityType.AAP_SAN, sanUuid)

    val response = create(request(getRandomOasysPk(), previousOasysSanPk = previousOasysPk, sanAssessmentType = SanAssessmentType.CUSTODY)).created()

    assertThat(response.sanAssessmentId).isEqualTo(sanUuid)
    val san = aap.assessment(sanUuid)
    assertThat(san.properties).doesNotContainKey("accommodation_section_complete")
    assertThat(san.properties["SAN_ASSESSMENT_TYPE"]).isEqualTo(SingleValue("CUSTODY"))
  }

  @Test
  fun `it keeps a linked SAN as it is when the pathway is unchanged`() {
    val previousOasysPk = getRandomOasysPk()
    val sanUuid = aap.createSan()
    aap.updateProperties(sanUuid, mapOf("accommodation_section_complete" to AAPTestClient.single("YES")))
    associate(previousOasysPk, EntityType.AAP_SAN, sanUuid)

    create(request(getRandomOasysPk(), previousOasysSanPk = previousOasysPk, sanAssessmentType = SanAssessmentType.COMMUNITY)).created()

    assertThat(aap.assessment(sanUuid).properties["accommodation_section_complete"]).isEqualTo(SingleValue("YES"))
  }

  @Test
  fun `it links an existing SP and creates a new SAN`() {
    val previousOasysPk = getRandomOasysPk()
    val oasysAssessmentPk = getRandomOasysPk()
    val planUuid = aap.createPlan()
    associate(previousOasysPk, EntityType.AAP_PLAN, planUuid)

    val response = create(request(oasysAssessmentPk, previousOasysSpPk = previousOasysPk)).created()

    assertThat(response.sentencePlanId).isEqualTo(planUuid)
    assertThat(response.sanAssessmentId).isNotEqualTo(UUID(0, 0))

    val associations = associations(oasysAssessmentPk)
    assertThat(associations[EntityType.AAP_PLAN]?.entityUuid).isEqualTo(planUuid)
    assertThat(associations[EntityType.AAP_SAN]?.entityUuid).isEqualTo(response.sanAssessmentId)
    assertThat(aap.assessment(response.sanAssessmentId).assessmentType).isEqualTo("STRENGTHS_AND_NEEDS")
    assertThat(flags(planUuid)).containsExactly("SAN_BETA")
  }

  @Test
  fun `it clears the AAP flags when an SP assessment links an existing sentence plan`() {
    val previousOasysPk = getRandomOasysPk()
    val oasysAssessmentPk = getRandomOasysPk()
    val planUuid = aap.createPlan(flags = listOf("SAN_BETA"))
    associate(previousOasysPk, EntityType.AAP_PLAN, planUuid)

    create(request(oasysAssessmentPk, assessmentType = AssessmentType.SP, previousOasysSpPk = previousOasysPk)).created()

    assertThat(flags(planUuid)).isEmpty()
  }

  @Test
  fun `it keeps the existing sentence plan for a new period of supervision`() {
    val previousOasysPk = getRandomOasysPk()
    val oasysAssessmentPk = getRandomOasysPk()
    val planUuid = aap.createPlan()
    associate(previousOasysPk, EntityType.AAP_PLAN, planUuid)

    val response = create(
      request(oasysAssessmentPk, assessmentType = AssessmentType.SP, previousOasysSpPk = previousOasysPk, newPeriodOfSupervision = "Y"),
    ).created()

    assertThat(response.sentencePlanId).isEqualTo(planUuid)
    assertThat(associations(oasysAssessmentPk)[EntityType.AAP_PLAN]?.entityUuid).isEqualTo(planUuid)
  }

  @Test
  fun `it creates a new sentence plan for a new period of supervision when there is no previous SP`() {
    val oasysAssessmentPk = getRandomOasysPk()

    val response = create(request(oasysAssessmentPk, assessmentType = AssessmentType.SP, newPeriodOfSupervision = "Y")).created()

    assertThat(associations(oasysAssessmentPk)[EntityType.AAP_PLAN]?.entityUuid).isEqualTo(response.sentencePlanId)
    assertThat(aap.assessment(response.sentencePlanId).assessmentType).isEqualTo("SENTENCE_PLAN")
  }

  @Test
  fun `it returns a 500, stores nothing and publishes no event when AAP fails`() {
    // The previous association points at an assessment AAP doesn't have, so AAP rejects the batch.
    val previousOasysPk = getRandomOasysPk()
    val oasysAssessmentPk = getRandomOasysPk()
    associate(previousOasysPk, EntityType.AAP_PLAN, UUID.randomUUID())

    create(request(oasysAssessmentPk, previousOasysSpPk = previousOasysPk)).expectStatus().is5xxServerError

    assertThat(oasysAssociationRepository.findAllByOasysAssessmentPk(oasysAssessmentPk)).isEmpty()
    assertThat(receiveMessages(waitSeconds = 1)).isEmpty()
  }

  @Test
  fun `it returns a 400 status where no oasysAssessmentPk provided`() {
    webTestClient.post().uri("/oasys/create")
      .headers(setAuthorisation(roles = listOf("ROLE_STRENGTHS_AND_NEEDS_WRITE")))
      .exchange()
      .expectStatus().isBadRequest
  }

  @Test
  fun `it returns a conflict status where an association already exists with the oasys PK`() {
    val oasysAssessmentPk = getRandomOasysPk()
    associate(oasysAssessmentPk, EntityType.AAP_SAN, UUID.randomUUID())

    create(request(oasysAssessmentPk)).expectStatus().isEqualTo(409)
  }

  @Test
  fun `it returns a 404 not found when a previous oasys PK is supplied that does not have an association`() {
    create(request(getRandomOasysPk(), previousOasysSanPk = getRandomOasysPk())).expectStatus().isNotFound
  }

  @Test
  fun `it returns 400 when validation errors occur in the body`() {
    val invalidPk = "012345678901234A"

    val response = create(request(invalidPk, previousOasysSanPk = invalidPk))
      .expectStatus().isBadRequest
      .expectBody<ErrorResponse>()
      .returnResult()

    assertThat(response.responseBody?.developerMessage).contains("previousOasysSanPk - Must only contain numeric characters")
    assertThat(response.responseBody?.developerMessage).contains("previousOasysSanPk - size must be between 1 and 15")
    assertThat(response.responseBody?.developerMessage).contains("oasysAssessmentPk - Must only contain numeric characters")
    assertThat(response.responseBody?.developerMessage).contains("oasysAssessmentPk - size must be between 1 and 15")
  }
}
