package uk.gov.justice.digital.hmpps.arnscoordinatorapi.model

import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.DailyVersionDetails
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysVersionEntity
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID

data class VersionDetails(
  val uuid: UUID,
  val version: Long,
  val createdAt: LocalDateTime,
  val updatedAt: LocalDateTime,
  val status: String,
  val planAgreementStatus: String? = null,
  val entityType: EntityType,
) {
  fun mergedWith(next: VersionDetails) = copy(
    status = status.ifBlank { next.status },
    planAgreementStatus = planAgreementStatus?.takeIf { it.isNotBlank() } ?: next.planAgreementStatus,
  )

  companion object {
    fun from(entity: OasysVersionEntity, entityType: EntityType) = with(entity) {
      VersionDetails(
        uuid = uuid,
        version = if (version > 1000L) version else updatedAt.toEpochMilli(),
        createdAt = createdAt,
        updatedAt = updatedAt,
        status = createdBy.name,
        planAgreementStatus = planAgreementStatusFor(entityType),
        entityType = entityType,
      )
    }

    fun from(dailyVersion: DailyVersionDetails, entityType: EntityType) = with(dailyVersion) {
      VersionDetails(
        uuid = lastTimelineItemUuid,
        version = updatedAt.toEpochMilli(),
        createdAt = createdAt,
        updatedAt = updatedAt,
        status = "UNSIGNED",
        planAgreementStatus = planAgreementStatusFor(entityType),
        entityType = entityType,
      )
    }

    private fun planAgreementStatusFor(entityType: EntityType) = if (entityType == EntityType.AAP_PLAN) "" else null
    private fun LocalDateTime.toEpochMilli() = toInstant(ZoneOffset.UTC).toEpochMilli()
  }
}
