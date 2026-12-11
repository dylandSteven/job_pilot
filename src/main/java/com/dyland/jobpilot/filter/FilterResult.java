package com.dyland.jobpilot.filter;

import java.util.List;

public record FilterResult(boolean passed, List<String> reasons) {

    public FilterResult {
        reasons = List.copyOf(reasons);
    }

    public String reasonsAsText() {
        return String.join("; ", reasons);
    }
}
