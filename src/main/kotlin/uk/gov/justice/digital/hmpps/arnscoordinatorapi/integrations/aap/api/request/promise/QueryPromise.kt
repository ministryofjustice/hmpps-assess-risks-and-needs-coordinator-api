package uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.promise

import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.request.query.Query
import uk.gov.justice.digital.hmpps.arnscoordinatorapi.integrations.aap.api.response.query.QueryResult

class QueryPromise<R : QueryResult>(
  val query: Query<R>,
  private val onResult: (R) -> Unit,
) {
  fun resolve(result: QueryResult) = onResult(result as R)
}

fun <R : QueryResult> Query<R>.then(onResult: (R) -> Unit) = QueryPromise(this, onResult)
