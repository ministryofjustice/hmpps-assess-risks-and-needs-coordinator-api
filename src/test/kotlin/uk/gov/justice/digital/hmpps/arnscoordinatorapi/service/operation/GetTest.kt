package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.kotlin.any
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import tools.jackson.core.JacksonException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysGetResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.CoordinatorException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoAssociationsException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.AssessmentIdentifier
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.promise.QueryPromise
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.query.AssessmentVersionQuery
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.AssessmentVersionQueryResult
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.Collection
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.CollectionItem
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.MultiValue
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.SingleValue
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.Value
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.AAPAssessmentType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.plan.PlanState
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.plan.PlanType
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID
import java.util.stream.Stream

class GetTest : OperationTestBase() {
  private val operation = Get(oasysAssociationsService, aapApi, clock)

  private fun versionResult(entityUuid: UUID, assessmentType: AAPAssessmentType, properties: Map<String, SingleValue> = emptyMap()) = AssessmentVersionQueryResult(
    assessmentUuid = entityUuid,
    aggregateUuid = UUID.randomUUID(),
    assessmentType = assessmentType.name,
    formVersion = "v1.0",
    createdAt = now.minusDays(1),
    updatedAt = now.minusHours(1),
    answers = mapOf("q1" to SingleValue("a1")),
    properties = properties,
    collections = emptyList(),
    collaborators = emptySet(),
    identifiers = emptyMap(),
  )

  @BeforeEach
  fun registerQueryResults() {
    queryResults.add { query ->
      when (query.assessmentIdentifier.uuid) {
        planUuid -> versionResult(planUuid, AAPAssessmentType.SENTENCE_PLAN, mapOf("PLAN_TYPE" to SingleValue("REVIEW")))
        sanUuid -> versionResult(sanUuid, AAPAssessmentType.STRENGTHS_AND_NEEDS)
        else -> null
      }
    }
  }

  private val expectedVersion = now.minusHours(1).toInstant(ZoneOffset.UTC).toEpochMilli()

  @Test
  fun `throws not found when there are no associations`() {
    givenAssociations()

    assertThrows<NoAssociationsException> { operation.execute(oasysAssessmentPk) }
    verify(aapApi, never()).query(any<List<QueryPromise<*>>>())
  }

  @Test
  fun `returns the latest version of the plan and SAN`() {
    givenAssociations(association(EntityType.AAP_PLAN), association(EntityType.AAP_SAN))

    val response = operation.execute(oasysAssessmentPk)

    assertThat(dispatchedQueries()).containsExactly(
      AssessmentVersionQuery(user = coordinatorUser, assessmentIdentifier = AssessmentIdentifier(planUuid), timestamp = now),
      AssessmentVersionQuery(user = coordinatorUser, assessmentIdentifier = AssessmentIdentifier(sanUuid), timestamp = now),
    )
    assertThat(response.sentencePlanId).isEqualTo(planUuid)
    assertThat(response.sentencePlanVersion).isEqualTo(expectedVersion)
    assertThat(response.planType).isEqualTo(PlanType.REVIEW)
    assertThat(response.sanAssessmentId).isEqualTo(sanUuid)
    assertThat(response.sanAssessmentVersion).isEqualTo(expectedVersion)
    assertThat(response.sanAssessmentData).isEqualTo(mapOf("q1" to mapOf("value" to "a1")))
  }

  @Test
  fun `returns the plan when it is the only association`() {
    givenAssociations(association(EntityType.AAP_PLAN))

    val response = operation.execute(oasysAssessmentPk)

    assertThat(response.sentencePlanId).isEqualTo(planUuid)
    assertThat(response.sanAssessmentId).isEqualTo(UUID(0, 0))
  }

  @Test
  fun `returns the SAN when it is the only association`() {
    givenAssociations(association(EntityType.AAP_SAN))

    val response = operation.execute(oasysAssessmentPk)

    assertThat(response.sanAssessmentId).isEqualTo(sanUuid)
    assertThat(response.sentencePlanId).isEqualTo(UUID(0, 0))
  }

  @Nested
  inner class WithPlan {
    private val entityUuid = UUID.randomUUID()
    private val updatedAt = LocalDateTime.parse("2026-01-09T12:30:00")

    private fun agreement(status: String?, updatedAt: LocalDateTime) = CollectionItem(
      uuid = UUID.randomUUID(),
      createdAt = updatedAt,
      updatedAt = updatedAt,
      answers = emptyMap(),
      properties = status?.let { mapOf("status" to SingleValue(it)) } ?: emptyMap(),
      collections = emptyList(),
    )

    private fun result(
      properties: Map<String, Value> = mapOf("PLAN_TYPE" to SingleValue("INITIAL")),
      agreements: List<CollectionItem>? = null,
    ) = AssessmentVersionQueryResult(
      assessmentUuid = entityUuid,
      aggregateUuid = UUID.randomUUID(),
      assessmentType = "SENTENCE_PLAN",
      formVersion = "v1.0",
      createdAt = updatedAt.minusDays(1),
      updatedAt = updatedAt,
      answers = emptyMap(),
      properties = properties,
      collections = listOfNotNull(
        agreements?.let { Collection(uuid = UUID.randomUUID(), createdAt = updatedAt, updatedAt = updatedAt, name = "PLAN_AGREEMENTS", items = it) },
      ),
      collaborators = emptySet(),
      identifiers = emptyMap(),
    )

    private fun fetch(result: AssessmentVersionQueryResult) = OasysGetResponse().also { with(Get) { it.withPlan(result) } }

    @Test
    fun `maps the plan into the response`() {
      val response = fetch(result())

      assertThat(response.sentencePlanId).isEqualTo(entityUuid)
      assertThat(response.sentencePlanVersion).isEqualTo(updatedAt.toInstant(ZoneOffset.UTC).toEpochMilli())
      assertThat(response.lastUpdatedTimestampSP).isEqualTo(updatedAt)
      assertThat(response.planType).isEqualTo(PlanType.INITIAL)
    }

    @ParameterizedTest
    @EnumSource(PlanType::class)
    fun `maps every plan type`(planType: PlanType) {
      assertThat(fetch(result(properties = mapOf("PLAN_TYPE" to SingleValue(planType.name)))).planType).isEqualTo(planType)
    }

    @Test
    fun `throws when there is no PLAN_TYPE`() {
      val exception = assertThrows<CoordinatorException> { fetch(result(properties = emptyMap())) }

      assertThat(exception.message).isEqualTo("No value for PLAN_TYPE for entity $entityUuid")
    }

    @Test
    fun `throws when the PLAN_TYPE is not recognised`() {
      assertThrows<IllegalArgumentException> { fetch(result(properties = mapOf("PLAN_TYPE" to SingleValue("NOT_A_PLAN_TYPE")))) }
    }

    @Test
    fun `is INCOMPLETE when there is no PLAN_AGREEMENTS collection`() {
      assertThat(fetch(result()).planComplete).isEqualTo(PlanState.INCOMPLETE)
    }

    @Test
    fun `is INCOMPLETE when there are no agreements`() {
      assertThat(fetch(result(agreements = emptyList())).planComplete).isEqualTo(PlanState.INCOMPLETE)
    }

    @ParameterizedTest
    @ValueSource(strings = ["AGREED", "COULD_NOT_ANSWER", "DO_NOT_AGREE"])
    fun `is COMPLETE when the latest agreement is not a draft`(status: String) {
      assertThat(fetch(result(agreements = listOf(agreement(status, updatedAt)))).planComplete).isEqualTo(PlanState.COMPLETE)
    }

    @Test
    fun `is INCOMPLETE when the latest agreement is a draft`() {
      assertThat(fetch(result(agreements = listOf(agreement("DRAFT", updatedAt)))).planComplete).isEqualTo(PlanState.INCOMPLETE)
    }

    @Test
    fun `is INCOMPLETE when the latest agreement has no status`() {
      assertThat(fetch(result(agreements = listOf(agreement(null, updatedAt)))).planComplete).isEqualTo(PlanState.INCOMPLETE)
    }

    @Test
    fun `uses the most recently updated agreement`() {
      val olderAgreed = agreement("AGREED", updatedAt.minusDays(1))
      val newerDraft = agreement("DRAFT", updatedAt)

      assertThat(fetch(result(agreements = listOf(newerDraft, olderAgreed))).planComplete).isEqualTo(PlanState.INCOMPLETE)
      assertThat(fetch(result(agreements = listOf(agreement("DRAFT", updatedAt.minusDays(1)), agreement("AGREED", updatedAt)))).planComplete)
        .isEqualTo(PlanState.COMPLETE)
    }
  }

  @Nested
  inner class WithSan {
    private val entityUuid = UUID.randomUUID()
    private val updatedAt = LocalDateTime.parse("2026-01-09T12:30:00")

    private fun result(
      answers: Map<String, Value> = emptyMap(),
      properties: Map<String, Value> = emptyMap(),
    ) = AssessmentVersionQueryResult(
      assessmentUuid = entityUuid,
      aggregateUuid = UUID.randomUUID(),
      assessmentType = "STRENGTHS_AND_NEEDS",
      formVersion = "v1.0",
      createdAt = updatedAt.minusDays(1),
      updatedAt = updatedAt,
      answers = answers,
      properties = properties,
      collections = emptyList(),
      collaborators = emptySet(),
      identifiers = emptyMap(),
    )

    private fun fetch(result: AssessmentVersionQueryResult) = OasysGetResponse().also { with(Get) { it.withSan(result) } }

    @Test
    fun `maps the assessment into the response`() {
      val response = fetch(result(answers = mapOf("q1" to SingleValue("a1"), "q2" to MultiValue(listOf("a2", "a3")))))

      assertThat(response.sanAssessmentId).isEqualTo(entityUuid)
      assertThat(response.sanAssessmentVersion).isEqualTo(updatedAt.toInstant(ZoneOffset.UTC).toEpochMilli())
      assertThat(response.lastUpdatedTimestampSAN).isEqualTo(updatedAt)
      assertThat(response.sanAssessmentData).isEqualTo(
        mapOf(
          "q1" to mapOf("value" to "a1"),
          "q2" to mapOf("values" to listOf("a2", "a3")),
        ),
      )
    }

    @Test
    fun `includes only section complete properties in the assessment data`() {
      val response = fetch(
        result(
          answers = mapOf("alcohol_use_changes" to SingleValue("MADE_CHANGES")),
          properties = mapOf(
            "alcohol_use_section_complete" to SingleValue("YES"),
            "oasys_equivalent" to SingleValue("{}"),
            "extra_stuff_in_properties" to SingleValue("SHOULD_NOT_BE_INCLUDED"),
          ),
        ),
      )

      assertThat(response.sanAssessmentData).isEqualTo(
        mapOf(
          "alcohol_use_changes" to mapOf("value" to "MADE_CHANGES"),
          "alcohol_use_section_complete" to mapOf("value" to "YES"),
        ),
      )
    }

    @ParameterizedTest
    @MethodSource("uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation.GetTest#escapedCharacters")
    fun `unescapes HTML entities in the answers and OASys equivalent`(escaped: String, unescaped: String) {
      val response = fetch(
        result(
          answers = mapOf("q1" to SingleValue("before${escaped}after")),
          properties = mapOf("oasys_equivalent" to SingleValue("""{"o1":"before${escaped}after"}""")),
        ),
      )

      assertThat(response.sanAssessmentData).isEqualTo(mapOf("q1" to mapOf("value" to "before${unescaped}after")))
      assertThat(response.sanOasysEquivalent).isEqualTo(mapOf("o1" to "before${unescaped}after"))
    }

    @Test
    fun `unescapes a realistic free text answer`() {
      val response = fetch(result(answers = mapOf("q1" to SingleValue("¯&#x5C;_(ツ)_&#x2F;¯"))))

      assertThat(response.sanAssessmentData).isEqualTo(mapOf("q1" to mapOf("value" to "¯\\_(ツ)_/¯")))
    }

    @Test
    fun `OASys equivalent is empty when the property is absent`() {
      assertThat(fetch(result()).sanOasysEquivalent).isEmpty()
    }

    @Test
    fun `OASys equivalent is parsed from the stringified JSON property`() {
      val response = fetch(
        result(properties = mapOf("oasys_equivalent" to SingleValue("""{"1.2":"YES","2.1":["A","B"],"nested":{"key":"value"}}"""))),
      )

      assertThat(response.sanOasysEquivalent).isEqualTo(
        mapOf(
          "1.2" to "YES",
          "2.1" to listOf("A", "B"),
          "nested" to mapOf("key" to "value"),
        ),
      )
    }

    @Test
    fun `throws when the OASys equivalent is not valid JSON`() {
      assertThrows<JacksonException> { fetch(result(properties = mapOf("oasys_equivalent" to SingleValue("not-json")))) }
    }
  }

  companion object {
    @JvmStatic
    fun escapedCharacters(): Stream<Arguments> = Stream.of(
      Arguments.of("&amp;", "&"),
      Arguments.of("&#x27;", "'"),
      Arguments.of("&lt;", "<"),
      Arguments.of("&gt;", ">"),
      Arguments.of("&#x2F;", "/"),
      Arguments.of("&#x5C;", "\\"),
      Arguments.of("&#96;", "`"),
      Arguments.of("&quot;", "\""),
    )
  }
}
