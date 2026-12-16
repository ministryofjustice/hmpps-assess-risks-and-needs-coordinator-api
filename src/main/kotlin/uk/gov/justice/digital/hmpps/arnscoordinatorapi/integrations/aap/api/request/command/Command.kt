package uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.AAPUser
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.hook.Hook
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.command.CommandResult

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
@JsonSubTypes(
  JsonSubTypes.Type(value = AddCollectionItemCommand::class, name = "AddCollectionItemCommand"),
  JsonSubTypes.Type(value = ClearAssessmentCommand::class, name = "ClearAssessmentCommand"),
  JsonSubTypes.Type(value = CreateAssessmentCommand::class, name = "CreateAssessmentCommand"),
  JsonSubTypes.Type(value = CreateCollectionCommand::class, name = "CreateCollectionCommand"),
  JsonSubTypes.Type(value = SoftDeleteAssessmentCommand::class, name = "SoftDeleteCommand"),
  JsonSubTypes.Type(value = UndeleteAssessmentCommand::class, name = "UndeleteCommand"),
  JsonSubTypes.Type(value = UpdateAssessmentAnswersCommand::class, name = "UpdateAssessmentAnswersCommand"),
  JsonSubTypes.Type(value = UpdateAssessmentPropertiesCommand::class, name = "UpdateAssessmentPropertiesCommand"),
  JsonSubTypes.Type(value = UpdateFlagsCommand::class, name = "UpdateFlagsCommand"),
)
sealed interface Command<out R : CommandResult> {
  val user: AAPUser
  val hooks: List<Hook>?
}
