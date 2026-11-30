package uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.promise

import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.Command
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.command.CommandResult

class CommandPromise<R : CommandResult>(
  val command: Command<R>,
  private val onResult: (R) -> Unit,
) {
  fun resolve(result: CommandResult) = onResult(result as R)
}

fun <R : CommandResult> Command<R>.then(onResult: (R) -> Unit) = CommandPromise(this, onResult)
