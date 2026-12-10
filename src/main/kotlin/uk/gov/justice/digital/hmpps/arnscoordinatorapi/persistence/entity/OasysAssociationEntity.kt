package uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import org.hibernate.annotations.SQLRestriction
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.MissingEntityTypeException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID

@Entity
@Table(name = "oasys_associations", schema = "coordinator")
@SQLRestriction("deleted IS FALSE")
data class OasysAssociationEntity(
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  val id: Long? = null,

  @Column(nullable = false)
  val uuid: UUID? = UUID.randomUUID(),

  @Column(name = "created_at", nullable = false)
  val createdAt: LocalDateTime = LocalDateTime.now(),

  @Enumerated(EnumType.STRING)
  @Column(name = "entity_type", nullable = false)
  var entityType: EntityType? = null,

  @Column(name = "entity_uuid", nullable = false)
  var entityUuid: UUID = UUID.randomUUID(),

  @Column(name = "oasys_assessment_pk", length = 64, nullable = false)
  var oasysAssessmentPk: String? = null,

  @Column(name = "region_prison_code", length = 64)
  val regionPrisonCode: String? = null,

  @Column(nullable = false)
  var deleted: Boolean = false,

  @Column(nullable = false)
  var baseVersion: Long = 0,
) {
  val requiredEntityType: EntityType
    get() = entityType ?: throw MissingEntityTypeException(this)

  val baseVersionTimestamp: LocalDateTime
    get() = LocalDateTime.ofInstant(Instant.ofEpochMilli(baseVersion), ZoneOffset.UTC)
}
