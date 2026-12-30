package com.spiraleyes.fhirviewer.ui;

import java.util.ArrayList;
import java.util.List;

/**
 * Finds every non-overlapping occurrence of a query in a text, ignoring case, and keeps
 * track of which match is current so Next and Previous can wrap around.
 *
 * <p>Pure Java, so the match count and the navigation order can be tested without a
 * display.</p>
 */
final class TextMatcher {

    private final List<Integer> offsets = new ArrayList<>();
    private String query = "";
    private int index = -1;

    /** Replaces the matches for the new query and returns the match count. */
    int update(String text, String newQuery) {
        query = newQuery == null ? "" : newQuery;
        offsets.clear();
        index = -1;
        if (!query.isEmpty() && text != null) {
            int step = Math.max(1, query.length());
            for (int position = 0; position + query.length() <= text.length(); position++) {
                if (text.regionMatches(true, position, query, 0, query.length())) {
                    offsets.add(position);
                    position += step - 1;
                }
            }
        }
        if (!offsets.isEmpty()) {
            index = 0;
        }
        return offsets.size();
    }

    int count() {
        return offsets.size();
    }

    /** The 1-based current match number, or 0 when there are no matches. */
    int current() {
        return index + 1;
    }

    /** The character offset of the current match, or -1 when there is none. */
    int currentOffset() {
        return index < 0 ? -1 : offsets.get(index);
    }

    String query() {
        return query;
    }

    /** Advances to the next match, wrapping around; false when there are no matches. */
    boolean next() {
        if (offsets.isEmpty()) {
            return false;
        }
        index = (index + 1) % offsets.size();
        return true;
    }

    /** Steps back to the previous match, wrapping around; false when there are none. */
    boolean previous() {
        if (offsets.isEmpty()) {
            return false;
        }
        index = (index - 1 + offsets.size()) % offsets.size();
        return true;
    }
}
