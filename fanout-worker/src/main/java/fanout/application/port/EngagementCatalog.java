package fanout.application.port;

import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * What the planner needs to know without loading any engagement. Assumed available:
 * which firms use a template, and a cheap paged list of a firm's engagement ids.
 */
public interface EngagementCatalog {

    /** Cursor to pass for the first page. */
    String FIRST_PAGE = "";

    List<String> listFirmsUsingTemplate(String templateId);

    /** @param cursor {@link #FIRST_PAGE}, or the {@link Page#nextCursor()} of the previous page */
    Page listUnindexedEngagements(String firmId, String cursor, int pageSize);

    /** @param nextCursor empty when this is the last page */
    record Page(List<String> engagementIds, Optional<String> nextCursor) {

        public Page {
            engagementIds = List.copyOf(engagementIds);
        }
    }

    /** Reads page by page, so a firm with 40,000 engagements is never held in memory at once. */
    default Stream<String> streamUnindexedEngagementIds(String firmId, int pageSize) {
        Optional<Page> firstPage = Optional.of(listUnindexedEngagements(firmId, FIRST_PAGE, pageSize));
        return Stream.iterate(firstPage, Optional::isPresent,
                        page -> fetchPageAfter(page.orElseThrow(), firmId, pageSize))
                .map(Optional::orElseThrow)
                .flatMap(page -> page.engagementIds().stream());
    }

    /** Empty when {@code page} was the last one. */
    private Optional<Page> fetchPageAfter(Page page, String firmId, int pageSize) {
        return page.nextCursor()
                .map(cursor -> listUnindexedEngagements(firmId, cursor, pageSize));
    }
}
