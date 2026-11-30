package uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.operation

import org.apache.commons.lang3.StringUtils
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.request.OasysMergeRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.controller.response.OasysMessageResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.ConflictException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.NoAssociationsException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.AAPApi
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.Command
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.PropertyValue
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.Timeline
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.UpdateAssessmentPropertiesCommand
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.service.OasysAssociationsService
import java.util.UUID

@Service
class Merge(
  private val oasysAssociationsService: OasysAssociationsService,
  private val aapApi: AAPApi,
) {
  @Transactional
  fun execute(request: OasysMergeRequest): OasysMessageResponse {
    val notFoundPKs = mutableListOf<String>()
    val conflictPKs = mutableListOf<String>()

    val resultsToMerge = request.merge.associate { merge ->
      oasysAssociationsService.findAssociationsByPk(merge.newOasysAssessmentPK).run {
        if (isNotEmpty()) conflictPKs.add(merge.newOasysAssessmentPK)
      }
      merge.newOasysAssessmentPK to oasysAssociationsService.findAssociationsByPk(merge.oldOasysAssessmentPK, includeDeleted = true)
        .also {
          if (it.isEmpty()) notFoundPKs.add(merge.oldOasysAssessmentPK)
        }
    }

    if (notFoundPKs.isNotEmpty()) {
      throw NoAssociationsException(*notFoundPKs.toTypedArray())
    }

    if (conflictPKs.isNotEmpty()) {
      throw ConflictException("Existing association(s) for ${conflictPKs.joinToString()}")
    }

    val commands = mutableMapOf<UUID, Command<*>>()

    resultsToMerge.map { (newOasysAssessmentPk, existingAssociations) ->
      existingAssociations.map { association ->
        association.apply { oasysAssessmentPk = newOasysAssessmentPk }
          .run(oasysAssociationsService::save)

        commands[association.entityUuid] = UpdateAssessmentPropertiesCommand(
          assessmentUuid = association.entityUuid,
          user = request.userDetails.toAAPUser(),
          added = mapOf("MERGED" to PropertyValue(type = "Single", value = "Y")),
          timeline = Timeline(type = "MERGED"),
        )
      }
    }

    aapApi.dispatch(commands.values.toList())

    log.info(StringUtils.normalizeSpace("Associations transferred by user ID ${request.userDetails.id}: ${request.merge.joinToString { "From ${it.oldOasysAssessmentPK} to ${it.newOasysAssessmentPK}" }}"))

    return OasysMessageResponse("Successfully processed all ${request.merge.size} merge elements")
  }

  private companion object {
    private val log = LoggerFactory.getLogger(this::class.java)
  }
}
