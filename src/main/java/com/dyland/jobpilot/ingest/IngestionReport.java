package com.dyland.jobpilot.ingest;

/**
 * @param unparsedEmails emails from no known board, or where the parser found nothing
 *                       (a sign the board changed its template)
 */
public record IngestionReport(int emailsRead, int emailsSkippedAlreadyProcessed, int unparsedEmails,
                              int offersParsed, int duplicates, int stored, int passedFilter) {
}
