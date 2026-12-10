package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.kotlin.whenever
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoAssociationsForEntityUuidException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.query.DailyVersionsQuery
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.query.TimelineQuery
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.DailyVersionDetails
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.DailyVersionsQueryResult
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.PageInfo
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.TimelineItem
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.TimelineQueryResult
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.VersionDetails
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysEvent
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysVersionEntity
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID

class GetVersionsTest : OperationTestBase() {
  private val operation = GetVersions(oasysAssociationsService, oasysVersionService, aapApi)

  private val day1 = LocalDateTime.parse("2025-06-01T10:00:00")
  private val day2 = LocalDateTime.parse("2025-06-02T10:00:00")
  private val day3 = LocalDateTime.parse("2025-06-03T10:00:00")

  private fun epoch(dateTime: LocalDateTime) = dateTime.toInstant(ZoneOffset.UTC).toEpochMilli()

  @Test
  fun `throws not found when the entity has no associations`() {
    whenever(oasysAssociationsService.findOasysPkByEntityId(planUuid)).thenReturn(null)

    assertThrows<NoAssociationsForEntityUuidException> { operation.execute(planUuid) }
  }

  @Test
  fun `merges local and AAP versions of each associated entity`() {
    whenever(oasysAssociationsService.findOasysPkByEntityId(sanUuid)).thenReturn(oasysAssessmentPk)
    givenAssociations(association(EntityType.AAP_PLAN), association(EntityType.AAP_SAN))

    val lockedPlanVersion = OasysVersionEntity(createdBy = OasysEvent.LOCKED, version = epoch(day1), entityUuid = planUuid, createdAt = day1, updatedAt = day1)
    whenever(oasysVersionService.fetchAllForEntityUuid(planUuid)).thenReturn(listOf(lockedPlanVersion))
    whenever(oasysVersionService.fetchAllForEntityUuid(sanUuid)).thenReturn(emptyList())

    val planDailyUuid = UUID.randomUUID()
    val agreedTimelineUuid = UUID.randomUUID()
    val sanDailyUuid = UUID.randomUUID()
    queryResults.add { query ->
      when {
        query is DailyVersionsQuery && query.assessmentIdentifier.uuid == planUuid -> DailyVersionsQueryResult(
          listOf(DailyVersionDetails(createdAt = day1, updatedAt = day1, lastTimelineItemUuid = planDailyUuid)),
        )
        query is TimelineQuery && query.assessmentIdentifier.uuid == planUuid -> TimelineQueryResult(
          timeline = listOf(
            TimelineItem(uuid = agreedTimelineUuid, timestamp = day2, user = aapUser, assessment = planUuid, event = null, customType = "PLAN_AGREEMENT_STATUS_CHANGED", customData = mapOf("status" to "AGREED")),
            TimelineItem(uuid = UUID.randomUUID(), timestamp = day3, user = aapUser, assessment = planUuid, event = null, customType = "PLAN_AGREEMENT_STATUS_CHANGED", customData = mapOf("status" to "DRAFT")),
          ),
          pageInfo = PageInfo(pageNumber = 0, totalPages = 1),
        )
        query is DailyVersionsQuery && query.assessmentIdentifier.uuid == sanUuid -> DailyVersionsQueryResult(
          listOf(DailyVersionDetails(createdAt = day3, updatedAt = day3, lastTimelineItemUuid = sanDailyUuid)),
        )
        else -> null
      }
    }

    val response = operation.execute(sanUuid)

    val queries = dispatchedQueries()
    assertThat(queries.map { it::class to it.assessmentIdentifier.uuid }).containsExactly(
      DailyVersionsQuery::class to planUuid,
      TimelineQuery::class to planUuid,
      DailyVersionsQuery::class to sanUuid,
    )
    assertThat((queries[1] as TimelineQuery).includeCustomTypes).containsExactly("PLAN_AGREEMENT_STATUS_CHANGED")

    assertThat(response.unaggregatedVersions).containsExactlyInAnyOrder(
      VersionDetails(
        uuid = lockedPlanVersion.uuid,
        version = epoch(day1),
        createdAt = day1,
        updatedAt = day1,
        status = "LOCKED",
        planAgreementStatus = "",
        entityType = EntityType.AAP_PLAN,
      ),
      VersionDetails(
        uuid = agreedTimelineUuid,
        version = epoch(day2),
        createdAt = day2,
        updatedAt = day2,
        status = "UNSIGNED",
        planAgreementStatus = "AGREED",
        entityType = EntityType.AAP_PLAN,
      ),
      VersionDetails(
        uuid = sanDailyUuid,
        version = epoch(day3),
        createdAt = day3,
        updatedAt = day3,
        status = "UNSIGNED",
        planAgreementStatus = null,
        entityType = EntityType.AAP_SAN,
      ),
    )
  }

  @Test
  fun `uses the update time as the version of legacy local versions`() {
    whenever(oasysAssociationsService.findOasysPkByEntityId(sanUuid)).thenReturn(oasysAssessmentPk)
    givenAssociations(association(EntityType.AAP_SAN))
    whenever(oasysVersionService.fetchAllForEntityUuid(sanUuid)).thenReturn(
      listOf(OasysVersionEntity(createdBy = OasysEvent.SELF_SIGNED, version = 3, entityUuid = sanUuid, createdAt = day1, updatedAt = day2)),
    )
    queryResults.add { DailyVersionsQueryResult(emptyList()) }

    val version = operation.execute(sanUuid).unaggregatedVersions.single()

    assertThat(version.version).isEqualTo(epoch(day2))
    assertThat(version.status).isEqualTo("SELF_SIGNED")
  }
}
