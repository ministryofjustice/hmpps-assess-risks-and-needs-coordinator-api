package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysAssociationsResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.CoordinatorException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.model.EntityType
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.persistence.entity.OasysAssociationEntity
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysAssociationsService
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysVersionService

@Service
class GetAssociations(
  private val oasysAssociationsService: OasysAssociationsService,
  private val oasysVersionService: OasysVersionService,
) {
  @Transactional
  fun execute(oasysAssessmentPk: String, planVersion: Long? = null, assessmentVersion: Long? = null): OasysAssociationsResponse {
    val response = OasysAssociationsResponse()

    oasysAssociationsService.associationsFor(oasysAssessmentPk).forEach { association ->
      when (association.requiredEntityType) {
        EntityType.AAP_SAN -> response.apply {
          sanAssessmentId = association.entityUuid
          assessmentVersion?.let { sanAssessmentVersion = epochVersionOf(association, it) }
        }

        EntityType.AAP_PLAN -> response.apply {
          sentencePlanId = association.entityUuid
          planVersion?.let { sentencePlanVersion = epochVersionOf(association, it) }
        }
      }
    }

    return response
  }

  private fun epochVersionOf(association: OasysAssociationEntity, version: Long) = oasysVersionService
    .fetchVersion(association.entityUuid, version)
    ?.getEpochVersion()
    ?: throw CoordinatorException("OASys ${association.entityType} version not found for the provided entityUuid")
}
