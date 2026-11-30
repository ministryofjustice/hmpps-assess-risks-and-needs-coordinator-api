package uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api

import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.reactive.function.client.ClientResponse
import org.springframework.web.reactive.function.client.WebClient
import reactor.core.publisher.Mono
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.ConflictException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.exception.CoordinatorException
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.Command
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.command.CommandsRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.promise.CommandPromise
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.promise.QueryPromise
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.query.QueriesRequest
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.query.Query
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.command.CommandResult
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.command.CommandsResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.QueriesResponse
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.QueryResult
import uk.gov.justice.hmpps.kotlin.common.ErrorResponse

@Component
class AAPApi(
  @param:Qualifier("aapApiWebClient")
  private val aapApiWebClient: WebClient,
) {
  fun dispatch(commands: List<Command<*>>): CommandsResponse = aapApiWebClient
    .post()
    .uri("/command")
    .bodyValue(CommandsRequest(commands))
    .retrieve()
    .onStatus({ it.isError }, ::toCoordinatorException)
    .bodyToMono(CommandsResponse::class.java)
    .block()
    ?: throw CoordinatorException("Empty response from Assessment Platform API")

  fun <R : CommandResult> dispatch(command: Command<R>): R = dispatch(listOf(command)).commands.single().result as R

  fun dispatch(commandPromises: List<CommandPromise<*>>) {
    dispatch(commandPromises.map { it.command }).commands.zip(commandPromises).forEach { (response, promise) -> promise.resolve(response.result) }
  }

  fun query(queries: List<Query<*>>): QueriesResponse = aapApiWebClient
    .post()
    .uri("/query")
    .bodyValue(QueriesRequest(queries))
    .retrieve()
    .onStatus({ it.isError }, ::toCoordinatorException)
    .bodyToMono(QueriesResponse::class.java)
    .block()
    ?: throw CoordinatorException("Empty response from Assessment Platform API")

  fun <R : QueryResult> query(query: Query<R>): R = query(listOf(query)).queries.single().result as R

  fun query(queryPromises: List<QueryPromise<*>>) {
    query(queryPromises.map { it.query }).queries.zip(queryPromises).forEach { (response, promise) -> promise.resolve(response.result) }
  }

  private fun toCoordinatorException(response: ClientResponse): Mono<Throwable> = response
    .bodyToMono(ErrorResponse::class.java)
    .map { it.developerMessage ?: it.userMessage.orEmpty() }
    .onErrorResume { Mono.empty() }
    .defaultIfEmpty("")
    .map { detail ->
      val message = "Call to Assessment Platform API failed with status ${response.statusCode().value()}: $detail"
      when (response.statusCode().value()) {
        HttpStatus.CONFLICT.value() -> ConflictException(message)
        else -> CoordinatorException(message = message, developerMessage = message)
      }
    }
}
